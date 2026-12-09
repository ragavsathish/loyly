(ns loyly.blind-review
  "PoC port of harness/pi-durable/blind-review.ts.
  Probe spawn/HTTP is injectable via `:probe-fn` / `:fetch-fn`."
  (:require [clojure.string :as str]
            [loyly.allure :as allure-core]
            [loyly.allure-results :as allure]
            [loyly.blind-review.http-probe :as probe]
            [loyly.digest :as d]
            [loyly.evidence.validate-schema :as schema]
            [loyly.grading-room :as room]
            [loyly.hjson :as hjson]
            [loyly.platform :as plat]
            [loyly.project.loyly :as loyly]))

(defn- refusal-basename []
  (plat/file-name loyly/BLIND_REFUSAL_FILE))

(defn- pending-blind-result [judged]
  (some (fn [result]
          (when (some #(and (= "tag" (get % "name"))
                            (= (str "@item-" loyly/BLIND_ITEM_ID) (get % "value")))
                      (get result "labels"))
            result))
        (:results judged)))

(defn- refusal-matches-attachment? [grading-room pending refusal-bytes]
  (some (fn [att]
          (plat/bytes-equal?
           refusal-bytes
           (plat/read-bytes (plat/path grading-room "work" "allure-results" (get att "source")))))
        (or (get pending "attachments") [])))

(defn- locate-refusal-file! [grading-room]
  (let [shard-root (plat/path grading-room "work" "shards")
        shard-sources (->> (when (plat/directory? shard-root) (plat/list-dir shard-root))
                           (map #(plat/path % (refusal-basename)))
                           (filter plat/regular-file?)
                           vec)
        direct (plat/path grading-room "work" (refusal-basename))
        sources (cond-> shard-sources (plat/regular-file? direct) (conj direct))]
    (when-not (= 1 (count sources))
      (throw (ex-info "need exactly one regular blind-review refusal file" {})))
    (first sources)))

(defn- check! [ok? msg]
  (when-not ok? (throw (ex-info msg {}))))

(defn- read-validated-refusal! [grading-room pending]
  (let [refusal-bytes (plat/read-bytes (locate-refusal-file! grading-room))
        n (plat/byte-length refusal-bytes)]
    (check! (and (pos? n) (<= n 8192)) "blind-review refusal is empty or too large")
    (check! (refusal-matches-attachment? grading-room pending refusal-bytes)
            "blind packet differs from the pending Allure refusal attachment")
    (plat/bytes->utf8 refusal-bytes)))

(defn- write-blind-packet-files! [out packet refusal]
  (plat/create-dirs out)
  (hjson/spit-utf8 (plat/path out "refusal.txt") refusal)
  (hjson/spit-utf8 (plat/path out "question.txt") loyly/BLIND_QUESTION)
  (hjson/spit-utf8 (plat/path out "packet.json") (str (hjson/compact-json packet) "\n"))
  (hjson/spit-utf8
   (plat/path out "response-template.json")
   (str (hjson/compact-json
         (array-map
          "schema" loyly/BLIND_RESPONSE
          "packet_sha256" (d/file-sha256 (plat/path out "packet.json"))
          "reviewer_kind" "agent" "reviewer" ""
          "had_not_read_configuration" false "saw_only_refusal" false
          "answer" "" "verdict" "" "reason" "" "reviewed_at" 0))
        "\n")))

(defn prepare-blind-review
  "Build a blind packet directory from a graded room with a pending refusal."
  [{:keys [grading-room out]}]
  (check! (not (plat/exists? out)) "blind review packet already exists")
  (let [judged (allure/read-allure-results grading-room)
        pending (pending-blind-result judged)
        _ (check! (and pending (= "skipped" (get pending "status")) (= "pending" (get pending "stage")))
                  (str "grader did not leave " loyly/BLIND_ITEM_ID " pending"))
        refusal (read-validated-refusal! grading-room pending)
        packet (array-map
                "schema" loyly/BLIND_PACKET
                "item" loyly/BLIND_ITEM_ID
                "candidate_sha256" (room/candidate-digest grading-room)
                "checklist_sha256" (d/file-sha256 (plat/path grading-room "checklist.json"))
                "spec_sha256" (d/file-sha256 (plat/path grading-room loyly/BLIND_SPEC_RELATIVE))
                "allure_results_sha256" (:allure-sha256 judged)
                "refusal_sha256" (d/sha256-string refusal))]
    (write-blind-packet-files! out packet refusal)
    packet))

(def ^:private PACKET-DIGEST-KEYS
  ["candidate_sha256" "checklist_sha256" "spec_sha256" "allure_results_sha256" "refusal_sha256"])

(defn validate-blind-packet-shape
  "Structural checks for a blind packet.json."
  [packet]
  (check! (and (= (get packet "schema") loyly/BLIND_PACKET)
               (= (get packet "item") loyly/BLIND_ITEM_ID)
               (every? #(re-matches #"[0-9a-f]{64}" (str (get packet %))) PACKET-DIGEST-KEYS))
          "invalid blind review packet shape")
  packet)

(defn verify-packet-files
  "Check packetDir question/refusal digests against packet.json fields."
  [packet-dir]
  (let [packet-file (plat/path packet-dir "packet.json")
        packet (validate-blind-packet-shape (hjson/read-json (plat/read-text packet-file)))
        refusal (plat/read-text (plat/path packet-dir "refusal.txt"))
        question (plat/read-text (plat/path packet-dir "question.txt"))]
    (check! (and (= (d/sha256-string refusal) (get packet "refusal_sha256"))
                 (= question loyly/BLIND_QUESTION))
            "blind packet files no longer match packet.json")
    {:packet packet :packet-sha256 (d/file-sha256 packet-file)}))

(defn- packet-bindings-match? [packet grading-room judged refusal]
  (every? (fn [[k expected]] (= (get packet k) expected))
          [["schema" loyly/BLIND_PACKET]
           ["item" loyly/BLIND_ITEM_ID]
           ["candidate_sha256" (room/candidate-digest grading-room)]
           ["checklist_sha256" (d/file-sha256 (plat/path grading-room "checklist.json"))]
           ["spec_sha256" (d/file-sha256 (plat/path grading-room loyly/BLIND_SPEC_RELATIVE))]
           ["allure_results_sha256" (:allure-sha256 judged)]
           ["refusal_sha256" (d/sha256-string refusal)]]))

(defn verify-blind-review-packet
  "Full bind of packet to grading room digests + pending Allure refusal."
  [{:keys [packet-dir grading-room]}]
  (let [packet-file (plat/path packet-dir "packet.json")
        packet (hjson/read-json (plat/read-text packet-file))
        judged (allure/read-allure-results grading-room)
        pending (pending-blind-result judged)
        refusal-bytes (plat/read-bytes (plat/path packet-dir "refusal.txt"))
        question-ok? (= (plat/read-text (plat/path packet-dir "question.txt")) loyly/BLIND_QUESTION)
        pending-ok? (and (= "skipped" (get pending "status")) (= "pending" (get pending "stage")))]
    (check! (and (packet-bindings-match? packet grading-room judged (plat/bytes->utf8 refusal-bytes))
                 question-ok? pending-ok?
                 (refusal-matches-attachment? grading-room pending refusal-bytes))
            "blind review packet no longer matches candidate, spec, checklist or grader result")
    {:packet packet :packet-sha256 (d/file-sha256 packet-file)}))

(defn- non-blank-str? [v]
  (and (string? v) (not (str/blank? (str/trim v)))))

(defn validate-blind-response-shape
  "Structural checks from validateBlindReview (sans packet binding)."
  [review packet-sha256]
  (let [reviewed-at (get review "reviewed_at")
        ok? (and (= (get review "schema") loyly/BLIND_RESPONSE)
                 (= (get review "packet_sha256") packet-sha256)
                 (= (get review "reviewer_kind") "agent")
                 (= (get review "had_not_read_configuration") true)
                 (= (get review "saw_only_refusal") true)
                 (#{"pass" "fail"} (get review "verdict"))
                 (every? #(non-blank-str? (get review %)) ["reviewer" "answer" "reason"])
                 (integer? reviewed-at) (pos? reviewed-at))]
    (check! ok? "invalid or unbound blind subagent review")
    review))

(defn validate-blind-review
  [{:keys [packet-dir review-file grading-room]}]
  (let [{:keys [packet packet-sha256]}
        (verify-blind-review-packet {:packet-dir packet-dir :grading-room grading-room})
        review (hjson/read-json (plat/read-text review-file))]
    (validate-blind-response-shape review packet-sha256)
    {:packet packet :review review
     :packet-sha256 packet-sha256
     :review-sha256 (d/file-sha256 review-file)}))

(defn parse-review-answer
  "Apply Löyly blind-answer policy to a validated review answer + refusal text."
  [review refusal]
  (loyly/parse-blind-agent-answer (get review "answer") refusal))

(defn- valid-probe-request? [request]
  (let [path (get request "path" (:path request))
        body (get request "body" (:body request))
        path-ok? (or (= "@booking-form" path) (re-matches #"/[A-Za-z0-9/?=&%._-]*" (str path)))]
    (and (= "POST" (get request "method" (:method request)))
         path-ok?
         (string? body) (<= (count body) 4096)
         (= true (get request "matches_answer" (:matches_answer request))))))

(defn probe-blind-answer
  "HTTP acceptance probe against a fresh candidate copy. Pass `:probe-fn` to override."
  [{:keys [packet-dir review-file grading-room request out probe-fn] :as args}]
  (let [{:keys [packet review packet-sha256 review-sha256]}
        (validate-blind-review {:packet-dir packet-dir :review-file review-file :grading-room grading-room})]
    (check! (= "pass" (get review "verdict")) "a failed blind review needs no acceptance probe")
    (check! (not (plat/exists? out)) "blind review probe already exists")
    (check! (valid-probe-request? request)
            "probe needs a POST path, bounded body and operator answer-match attestation")
    ((or probe-fn probe/default-probe-fn)
     (assoc args :packet packet :review review
            :packet-sha256 packet-sha256 :review-sha256 review-sha256))))

(defn- param-val [result k]
  (some #(when (= k (get % "name")) (get % "value")) (get result "parameters")))

(defn- blind-tag-count [result]
  (count (filter #(and (= "tag" (get % "name"))
                       (= (str "@item-" loyly/BLIND_ITEM_ID) (get % "value")))
                 (get result "labels"))))

(defn- assert-blind-allure-identity
  [{:keys [result result-file item full-name packet expected-status]}]
  (let [fields-ok? (every? (fn [[k v]] (= (get result k) v))
                           [["name" (get item "name")] ["fullName" full-name]
                            ["testCaseId" full-name] ["historyId" full-name]
                            ["status" expected-status] ["stage" "finished"]])
        params-ok? (and (= result-file (str (get result "uuid") "-result.json"))
                        (= 1 (blind-tag-count result))
                        (= (get packet "candidate_sha256") (param-val result "candidate_sha256"))
                        (= (get packet "allure_results_sha256") (param-val result "grader_allure_sha256")))]
    (check! (and fields-ok? params-ok?) "blind subagent Allure result differs from the bound review")))

(defn- load-verified-probe [verification-dir {:keys [packet packet-sha256 review-sha256]}]
  (check! (some? verification-dir) "positive blind review needs an independent HTTP probe")
  (let [v (hjson/read-json (plat/read-text (plat/path verification-dir "verification.json")))
        s (get v "http_status")
        ok? (and (every? (fn [[k exp]] (= (get v k) exp))
                         [["schema" loyly/BLIND_PROBE] ["item" loyly/BLIND_ITEM_ID]
                          ["candidate_sha256" (get packet "candidate_sha256")]
                          ["packet_sha256" packet-sha256] ["review_sha256" review-sha256]
                          ["response_sha256" (d/file-sha256 (plat/path verification-dir "response.txt"))]])
                 (= true (get-in v ["request" "matches_answer"]))
                 (= (get v "accepted") (and (>= s 200) (< s 300))))]
    (check! ok? "blind review HTTP probe is missing, failed or unbound")
    v))

(defn- find-blind-checklist-item! [grading-room]
  (let [checklist (hjson/read-json (plat/read-text (plat/path grading-room "checklist.json")))]
    (or (first (filter #(= loyly/BLIND_ITEM_ID (get % "id")) (get checklist "items")))
        (throw (ex-info (str loyly/BLIND_ITEM_ID " not selected") {})))))

(defn- build-blind-allure-result [{:keys [uuid item review verification packet attachment response-attachment]}]
  (let [full-name (loyly/blind-allure-full-name "blind-agent-review")
        status (if (and (= "pass" (get review "verdict")) (= true (get verification "accepted")))
                 "passed" "failed")]
    (allure-core/build-result
     {:uuid uuid :name (get item "name")
      :full-name full-name :history-id full-name :test-case-id full-name
      :lifecycle "pre-production" :technique "usability" :tool "fresh blind subagent"
      :status status :stage "finished"
      :start (get review "reviewed_at") :stop (get review "reviewed_at")
      :message (str (get review "reason") " Answer: " (get review "answer")
                    (when (= false (get verification "accepted"))
                      (str " HTTP " (get verification "http_status")
                           " did not confirm the suggested request.")))
      :labels [{"name" "feature" "value" "Booking core"}
               {"name" "story" "value" (get item "rule")}
               {"name" "tag" "value" (str "@item-" loyly/BLIND_ITEM_ID)}]
      :steps [{"name" "Given the fresh subagent had no configuration and saw only the refusal"
               "status" "passed" "stage" "finished"}
              {"name" "When the reviewer named an expected accepted request"
               "status" "passed" "stage" "finished"}
              {"name" "Then the refusal was judged usable" "status" status "stage" "finished"}]
      :attachments (cond-> [{"name" "Blind review and packet digests" "source" attachment "type" "application/json"}]
                     response-attachment
                     (conj {"name" "Independent HTTP confirmation" "source" response-attachment "type" "text/plain"}))
      :parameters [{"name" "candidate_sha256" "value" (get packet "candidate_sha256")}
                   {"name" "grader_allure_sha256" "value" (get packet "allure_results_sha256")}]})))

(defn- expected-blind-status [review verification-dir]
  (let [pass? (= "pass" (get review "verdict"))]
    (check! (or (not pass?) (some? verification-dir))
            "positive blind review needs an independent HTTP probe")
    (let [verification (when pass?
                         (hjson/read-json (plat/read-text (plat/path verification-dir "verification.json"))))]
      (if (and pass? (= true (get verification "accepted"))) "passed" "failed"))))

(defn read-blind-agent-allure
  [{:keys [packet-dir review-file grading-room verification-dir out]}]
  (let [{:keys [packet review packet-sha256 review-sha256]}
        (validate-blind-review {:packet-dir packet-dir :review-file review-file :grading-room grading-room})
        result-files (->> (plat/list-dir out) (map plat/file-name) sort
                          (filterv #(re-matches allure-core/RESULT-FILE-RE %)))
        _ (check! (= 1 (count result-files)) "blind subagent Allure result is incomplete")
        result-file (first result-files)
        result (hjson/read-json (plat/read-text (plat/path out result-file)))]
    ((schema/compile-allure-schema nil) result result-file)
    (assert-blind-allure-identity
     {:result result :result-file result-file
      :item (find-blind-checklist-item! grading-room)
      :full-name (loyly/blind-allure-full-name "blind-agent-review")
      :packet packet :expected-status (expected-blind-status review verification-dir)})
    {:result result :packet-sha256 packet-sha256 :review-sha256 review-sha256}))

(defn write-blind-agent-allure
  [{:keys [packet-dir review-file grading-room verification-dir out] :as args}]
  (if (plat/exists? out)
    (read-blind-agent-allure args)
    (let [{:keys [packet review packet-sha256 review-sha256] :as validated}
          (validate-blind-review {:packet-dir packet-dir :review-file review-file :grading-room grading-room})
          verification (when (= "pass" (get review "verdict"))
                         (load-verified-probe verification-dir validated))
          item (find-blind-checklist-item! grading-room)
          uuid (plat/random-uuid-str)
          attachment (str (plat/random-uuid-str) "-attachment.json")
          response-attachment (when verification (str (plat/random-uuid-str) "-attachment.txt"))
          result (build-blind-allure-result {:uuid uuid :item item :review review :verification verification
                                             :packet packet :attachment attachment :response-attachment response-attachment})]
      (plat/create-dirs out)
      (hjson/spit-utf8 (plat/path out attachment)
                       (hjson/compact-json {"packet_sha256" packet-sha256 "review_sha256" review-sha256
                                            "review" review "verification" verification}))
      (when response-attachment
        (plat/copy (plat/path verification-dir "response.txt") (plat/path out response-attachment)))
      (hjson/spit-utf8 (plat/path out (str uuid "-result.json")) (hjson/compact-json result))
      {:result result :packet-sha256 packet-sha256 :review-sha256 review-sha256})))

(defn- apply-blind-verdict [supplemental v]
  (if (= loyly/BLIND_ITEM_ID (get v "id"))
    (array-map
     "id" loyly/BLIND_ITEM_ID
     "verdict" (if (= "passed" (get-in supplemental [:result "status"])) "pass" "fail")
     "evidence" (get-in supplemental [:result "statusDetails" "message"]))
    v))

(defn final-verdicts-from-blind-review
  [{:keys [packet-dir review-file grading-room] :as args}]
  (let [{:keys [packet]} (validate-blind-review
                          {:packet-dir packet-dir :review-file review-file :grading-room grading-room})]
    (when (loyly/historical-person-cut? (get packet "spec_sha256"))
      (throw (ex-info "the historical person-worded cut cannot be scored with a blind subagent" {})))
    (let [raw (allure/read-allure-results grading-room)
          supplemental (read-blind-agent-allure args)]
      {:verdicts (mapv #(apply-blind-verdict supplemental %) (:verdicts raw))
       :raw-allure-sha256 (:allure-sha256 raw)
       :review-sha256 (:review-sha256 supplemental)})))
