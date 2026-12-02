(ns loyly.blind-review
  "PoC port of harness/pi-durable/blind-review.ts.
  Probe spawn/HTTP is injectable via `:probe-fn` / `:fetch-fn`."
  (:require [clojure.string :as str]
            [loyly.allure :as allure-core]
            [loyly.allure-results :as allure]
            [loyly.digest :as d]
            [loyly.evidence.validate-schema :as schema]
            [loyly.grading-room :as room]
            [loyly.hjson :as hjson]
            [loyly.platform :as plat]
            [loyly.project.loyly :as loyly]
            #?@(:clj [[babashka.http-client :as http]
                      [babashka.process :as p]
                      [hickory.core :as hickory]
                      [hickory.select :as hsel]]))
  #?(:clj (:import [java.net ServerSocket])))

(defn- refusal-basename []
  (plat/file-name loyly/BLIND_REFUSAL_FILE))

(defn- pending-blind-result [judged]
  (some (fn [result]
          (when (some #(and (= "tag" (get % "name"))
                            (= (str "@item-" loyly/BLIND_ITEM_ID) (get % "value")))
                      (get result "labels"))
            result))
        (:results judged)))

(defn- bytes-equal? [a b]
  (plat/bytes-equal? a b))

(defn prepare-blind-review
  "Build a blind packet directory from a graded room with a pending refusal."
  [{:keys [grading-room out]}]
  (when (plat/exists? out)
    (throw (ex-info "blind review packet already exists" {})))
  (let [judged (allure/read-allure-results grading-room)
        pending (pending-blind-result judged)]
    (when-not (and pending
                   (= "skipped" (get pending "status"))
                   (= "pending" (get pending "stage")))
      (throw (ex-info (str "grader did not leave " loyly/BLIND_ITEM_ID " pending") {})))
    (let [shard-root (plat/path grading-room "work" "shards")
          shard-sources (->> (when (plat/directory? shard-root) (plat/list-dir shard-root))
                             (map #(plat/path % (refusal-basename)))
                             (filter plat/regular-file?)
                             vec)
          direct (plat/path grading-room "work" (refusal-basename))
          sources (cond-> shard-sources
                    (plat/regular-file? direct) (conj direct))]
      (when-not (= 1 (count sources))
        (throw (ex-info "need exactly one regular blind-review refusal file" {})))
      (let [refusal-bytes (plat/read-bytes (first sources))
            refusal (plat/bytes->utf8 refusal-bytes)]
        (when (or (zero? (plat/byte-length refusal-bytes))
                  (> (plat/byte-length refusal-bytes) 8192))
          (throw (ex-info "blind-review refusal is empty or too large" {})))
        (when-not (some (fn [att]
                          (bytes-equal?
                           refusal-bytes
                           (plat/read-bytes
                            (plat/path grading-room "work" "allure-results" (get att "source")))))
                        (or (get pending "attachments") []))
          (throw (ex-info "blind packet differs from the pending Allure refusal attachment" {})))
        (let [packet (array-map
                      "schema" loyly/BLIND_PACKET
                      "item" loyly/BLIND_ITEM_ID
                      "candidate_sha256" (room/candidate-digest grading-room)
                      "checklist_sha256" (d/file-sha256 (plat/path grading-room "checklist.json"))
                      "spec_sha256" (d/file-sha256 (plat/path grading-room loyly/BLIND_SPEC_RELATIVE))
                      "allure_results_sha256" (:allure-sha256 judged)
                      "refusal_sha256" (d/sha256-string refusal))]
          (plat/create-dirs out)
          (hjson/spit-utf8 (plat/path out "refusal.txt") refusal)
          (hjson/spit-utf8 (plat/path out "question.txt") loyly/BLIND_QUESTION)
          (hjson/spit-utf8 (plat/path out "packet.json")
                           (str (hjson/compact-json packet) "\n"))
          (hjson/spit-utf8
           (plat/path out "response-template.json")
           (str (hjson/compact-json
                 (array-map
                  "schema" loyly/BLIND_RESPONSE
                  "packet_sha256" (d/file-sha256 (plat/path out "packet.json"))
                  "reviewer_kind" "agent"
                  "reviewer" ""
                  "had_not_read_configuration" false
                  "saw_only_refusal" false
                  "answer" ""
                  "verdict" ""
                  "reason" ""
                  "reviewed_at" 0))
                "\n"))
          packet)))))

(defn validate-blind-packet-shape
  "Structural checks for a blind packet.json."
  [packet]
  (when (or (not= (get packet "schema") loyly/BLIND_PACKET)
            (not= (get packet "item") loyly/BLIND_ITEM_ID)
            (not (re-matches #"[0-9a-f]{64}" (str (get packet "candidate_sha256"))))
            (not (re-matches #"[0-9a-f]{64}" (str (get packet "checklist_sha256"))))
            (not (re-matches #"[0-9a-f]{64}" (str (get packet "spec_sha256"))))
            (not (re-matches #"[0-9a-f]{64}" (str (get packet "allure_results_sha256"))))
            (not (re-matches #"[0-9a-f]{64}" (str (get packet "refusal_sha256")))))
    (throw (ex-info "invalid blind review packet shape" {})))
  packet)

(defn verify-packet-files
  "Check packetDir question/refusal digests against packet.json fields."
  [packet-dir]
  (let [packet-file (plat/path packet-dir "packet.json")
        packet (hjson/read-json (plat/read-text packet-file))
        refusal (plat/read-text (plat/path packet-dir "refusal.txt"))
        question (plat/read-text (plat/path packet-dir "question.txt"))]
    (validate-blind-packet-shape packet)
    (when (or (not= (d/sha256-string refusal) (get packet "refusal_sha256"))
              (not= question loyly/BLIND_QUESTION))
      (throw (ex-info "blind packet files no longer match packet.json" {})))
    {:packet packet
     :packet-sha256 (d/file-sha256 packet-file)}))

(defn verify-blind-review-packet
  "Full bind of packet to grading room digests + pending Allure refusal."
  [{:keys [packet-dir grading-room]}]
  (let [packet-file (plat/path packet-dir "packet.json")
        packet (hjson/read-json (plat/read-text packet-file))
        judged (allure/read-allure-results grading-room)
        pending (pending-blind-result judged)
        refusal-bytes (plat/read-bytes (plat/path packet-dir "refusal.txt"))
        refusal (plat/bytes->utf8 refusal-bytes)]
    (when (or (not= (get packet "schema") loyly/BLIND_PACKET)
              (not= (get packet "item") loyly/BLIND_ITEM_ID)
              (not= (get packet "candidate_sha256") (room/candidate-digest grading-room))
              (not= (get packet "checklist_sha256")
                    (d/file-sha256 (plat/path grading-room "checklist.json")))
              (not= (get packet "spec_sha256")
                    (d/file-sha256 (plat/path grading-room loyly/BLIND_SPEC_RELATIVE)))
              (not= (get packet "allure_results_sha256") (:allure-sha256 judged))
              (not= (get packet "refusal_sha256") (d/sha256-string refusal))
              (not= (plat/read-text (plat/path packet-dir "question.txt"))
                    loyly/BLIND_QUESTION)
              (not= "skipped" (get pending "status"))
              (not= "pending" (get pending "stage"))
              (not (some (fn [att]
                           (bytes-equal?
                            refusal-bytes
                            (plat/read-bytes
                             (plat/path grading-room "work" "allure-results" (get att "source")))))
                         (or (get pending "attachments") []))))
      (throw (ex-info
              "blind review packet no longer matches candidate, spec, checklist or grader result"
              {})))
    {:packet packet
     :packet-sha256 (d/file-sha256 packet-file)}))

(defn validate-blind-response-shape
  "Structural checks from validateBlindReview (sans packet binding)."
  [review packet-sha256]
  (when (or (not= (get review "schema") loyly/BLIND_RESPONSE)
            (not= (get review "packet_sha256") packet-sha256)
            (not= (get review "reviewer_kind") "agent")
            (not (string? (get review "reviewer")))
            (str/blank? (str/trim (str (get review "reviewer"))))
            (not= (get review "had_not_read_configuration") true)
            (not= (get review "saw_only_refusal") true)
            (not (string? (get review "answer")))
            (str/blank? (str/trim (str (get review "answer"))))
            (not (#{"pass" "fail"} (get review "verdict")))
            (not (string? (get review "reason")))
            (str/blank? (str/trim (str (get review "reason"))))
            (not (integer? (get review "reviewed_at")))
            (not (pos? (get review "reviewed_at"))))
    (throw (ex-info "invalid or unbound blind subagent review" {})))
  review)

(defn validate-blind-review
  [{:keys [packet-dir review-file grading-room]}]
  (let [{:keys [packet packet-sha256]}
        (verify-blind-review-packet {:packet-dir packet-dir :grading-room grading-room})
        review (hjson/read-json (plat/read-text review-file))]
    (validate-blind-response-shape review packet-sha256)
    {:packet packet
     :review review
     :packet-sha256 packet-sha256
     :review-sha256 (d/file-sha256 review-file)}))

(defn parse-review-answer
  "Apply Löyly blind-answer policy to a validated review answer + refusal text."
  [review refusal]
  (loyly/parse-blind-agent-answer (get review "answer") refusal))

#?(:clj
   (defn- hickory-text [node]
     (cond
       (string? node) node
       (map? node) (apply str (map hickory-text (:content node)))
       :else "")))

#?(:clj
   (defn- resolve-booking-form-clj [html req-body]
     (let [dom (hickory/as-hickory (hickory/parse (str html)))
           forms (hsel/select (hsel/tag :form) dom)
           post? #(= "post" (str/lower-case (or (get-in % [:attrs :method]) "")))
           has-action? #(some? (get-in % [:attrs :action]))
           has-select? #(boolean (seq (hsel/select (hsel/tag :select) %)))
           form (or (first (filter #(and (post? %) (has-action? %) (has-select? %)) forms))
                    (first (filter #(and (post? %) (has-action? %)) forms))
                    (first (filter has-action? forms))
                    (first forms))
           target-path (or (get-in form [:attrs :action]) "/bookings")
           scope (or form dom)
           selects (vec (for [sel (hsel/select (hsel/tag :select) scope)
                              :let [nm (get-in sel [:attrs :name])]
                              :when nm]
                          {:name nm
                           :options (vec (for [opt (hsel/select (hsel/tag :option) sel)
                                               :let [txt (str/trim (hickory-text opt))]]
                                           {:value (or (get-in opt [:attrs :value]) txt)
                                            :text txt}))}))
           input-els (vec (for [inp (hsel/select (hsel/tag :input) scope)
                                :let [nm (get-in inp [:attrs :name])]
                                :when nm]
                            {:name nm :value (or (get-in inp [:attrs :value]) "")}))
           inputs (mapv :name input-els)
           in-pairs (->> (str/split (str req-body) #"&")
                         (remove str/blank?)
                         (map (fn [pair]
                                (let [[k v] (str/split pair #"=" 2)]
                                  [(plat/url-decode (or k "")) (plat/url-decode (or v ""))]))))
           out-pairs
           (mapv (fn [[k v]]
                   (if-let [[_ room-num] (re-matches #"^@room:(\d+)$" v)]
                     (let [re (re-pattern (str "\\b" room-num "\\b"))
                           hit (some (fn [{:keys [name options]}]
                                       (when-let [o (some #(when (or (re-find re (:value %))
                                                                     (re-find re (:text %))) %)
                                                          options)]
                                         [name (:value o)]))
                                     selects)
                           inp-hit (when-not hit
                                     (when-let [inp (some #(when (re-matches #"(?i)(dressing[-_]?room|resource|room)" (:name %)) %)
                                                          input-els)]
                                       [(:name inp)
                                        (if (re-find #"\d+" (:value inp))
                                          (str/replace (:value inp) #"\d+" room-num)
                                          room-num)]))]
                       (or hit inp-hit [k room-num]))
                     (let [vl (str/lower-case v)
                           hit (some (fn [{:keys [name options]}]
                                       (when-let [o (some #(when (or (= vl (str/lower-case (:value %)))
                                                                     (= vl (str/lower-case (:text %)))) %)
                                                          options)]
                                         [name (:value o)]))
                                     selects)]
                       (or hit
                           [(or (some #(when (= (str/lower-case %) (str/lower-case k)) %) inputs)
                                (first inputs)
                                k)
                            v]))))
                 in-pairs)]
       {:path target-path
        :body (str/join "&" (map (fn [[k v]] (str (plat/url-encode k) "=" (plat/url-encode v))) out-pairs))})))

#?(:clj
   (defn- run-blind-http-probe-clj [runtime-dir req-path req-body]
     (let [port (with-open [s (ServerSocket. 0)] (.getLocalPort s))
           base (str "http://127.0.0.1:" port)
           srv (p/process [(plat/path runtime-dir "start.sh") (str port)]
                          {:dir runtime-dir
                           :extra-env {"LOYLY_DATA_FILE" (plat/path runtime-dir "probe-data.json")}
                           :out :string :err :string})]
       (try
         (let [home (loop [i 0]
                      (if (>= i 25)
                        (throw (ex-info "candidate server did not answer on / within timeout" {}))
                        (let [r (try (http/get (str base "/") {:throw false :connect-timeout 1000 :timeout 2000})
                                     (catch Exception _ nil))]
                          (if (and r (>= (:status r) 200) (< (:status r) 300))
                            (:body r)
                            (do (plat/sleep-ms 250) (recur (inc i)))))))
               {:keys [path body ctype]}
               (if (= "@booking-form" req-path)
                 (assoc (resolve-booking-form-clj home req-body)
                        :ctype "application/x-www-form-urlencoded")
                 {:path req-path
                  :body req-body
                  :ctype (if (str/starts-with? (str/trim (str req-body)) "{")
                           "application/json"
                           "application/x-www-form-urlencoded")})
               res (http/post (str base path)
                              {:headers {"content-type" ctype}
                               :body body
                               :throw false
                               :timeout 5000})]
           {"path" path "body" body "http_status" (:status res) "response_text" (str (:body res))})
         (finally
           (try (p/destroy srv) (catch Exception _ nil)))))))

#?(:cljs
   (defn- run-blind-http-probe-cljs [runtime-dir req-path req-body]
     (let [cwd (plat/cwd)
           clj-dir (first (filter #(plat/regular-file? (plat/path % "node_modules" "nbb" "cli.js"))
                                  [(plat/path cwd "harness" "loyly-clj")
                                   cwd
                                   (plat/path cwd "..")
                                   "/loyly-clj"]))
           _ (when-not clj-dir
               (throw (ex-info "could not locate harness/loyly-clj for nbb blind-probe" {:cwd cwd})))
           res (plat/exec-sync ["node" (plat/path clj-dir "node_modules" "nbb" "cli.js")
                                "-cp" (plat/path clj-dir "src")
                                "-m" "loyly.probes.pre-build" "blind-probe"
                                runtime-dir req-path req-body]
                               {:dir clj-dir})]
       (when-not (zero? (:exit res))
         (throw (ex-info (str "blind HTTP probe failed: "
                              (str/trim (str (:err res) " " (:out res))))
                         {:exit (:exit res)})))
       (hjson/read-json (str/trim (:out res))))))

(defn- default-probe-fn
  [{:keys [packet packet-sha256 review-sha256 grading-room request out]}]
  (let [runtime-dir (plat/path (plat/temp-dir)
                               (str "loyly-blind-probe-" (plat/random-uuid-str)))
        req-path (get request "path" (:path request))
        req-body (get request "body" (:body request))]
    (plat/copy-tree (plat/path grading-room "impl") runtime-dir)
    (try
      (let [obs #?(:clj (run-blind-http-probe-clj runtime-dir req-path req-body)
                   :cljs (run-blind-http-probe-cljs runtime-dir req-path req-body))
            status (get obs "http_status")
            accepted (and (integer? status) (>= status 200) (< status 300))
            resp-file (plat/path out "response.txt")
            _ (plat/create-dirs out)
            _ (hjson/spit-utf8 resp-file (str (get obs "response_text") ""))
            verification (array-map
                          "schema" loyly/BLIND_PROBE
                          "item" loyly/BLIND_ITEM_ID
                          "candidate_sha256" (get packet "candidate_sha256")
                          "packet_sha256" packet-sha256
                          "review_sha256" review-sha256
                          "request" (array-map
                                     "method" "POST"
                                     "path" (get obs "path")
                                     "body" (get obs "body")
                                     "matches_answer" true)
                          "http_status" status
                          "accepted" accepted
                          "response_sha256" (d/file-sha256 resp-file))]
        (hjson/spit-utf8 (plat/path out "verification.json")
                         (str (hjson/compact-json verification) "\n"))
        verification)
      (finally
        (try (plat/delete-tree runtime-dir)
             (catch #?(:clj Exception :cljs :default) _ nil))))))

(defn probe-blind-answer
  "HTTP acceptance probe against a fresh candidate copy. Pass `:probe-fn` to override."
  [{:keys [packet-dir review-file grading-room request out probe-fn] :as args}]
  (let [{:keys [packet review packet-sha256 review-sha256]}
        (validate-blind-review {:packet-dir packet-dir
                                :review-file review-file
                                :grading-room grading-room})]
    (when-not (= "pass" (get review "verdict"))
      (throw (ex-info "a failed blind review needs no acceptance probe" {})))
    (when (plat/exists? out)
      (throw (ex-info "blind review probe already exists" {})))
    (when (or (not= "POST" (get request "method" (:method request)))
              (let [path (get request "path" (:path request))]
                (and (not= "@booking-form" path)
                     (not (re-matches #"/[A-Za-z0-9/?=&%._-]*" (str path)))))
              (not (string? (get request "body" (:body request))))
              (> (count (str (get request "body" (:body request)))) 4096)
              (not= true (get request "matches_answer" (:matches_answer request))))
      (throw (ex-info
              "probe needs a POST path, bounded body and operator answer-match attestation"
              {})))
    ((or probe-fn default-probe-fn)
     (assoc args
            :packet packet
            :review review
            :packet-sha256 packet-sha256
            :review-sha256 review-sha256))))

(defn- assert-blind-allure-identity
  [result result-file item full-name packet expected-status]
  (when (or (not= result-file (str (get result "uuid") "-result.json"))
            (not= (get result "name") (get item "name"))
            (not= (get result "fullName") full-name)
            (not= (get result "testCaseId") full-name)
            (not= (get result "historyId") full-name)
            (not= (get result "status") expected-status)
            (not= (get result "stage") "finished")
            (not= 1 (count (filter #(and (= "tag" (get % "name"))
                                         (= (str "@item-" loyly/BLIND_ITEM_ID) (get % "value")))
                                  (get result "labels"))))
            (not= (get packet "candidate_sha256")
                  (some #(when (= "candidate_sha256" (get % "name")) (get % "value"))
                        (get result "parameters")))
            (not= (get packet "allure_results_sha256")
                  (some #(when (= "grader_allure_sha256" (get % "name")) (get % "value"))
                        (get result "parameters"))))
    (throw (ex-info "blind subagent Allure result differs from the bound review" {}))))

(declare read-blind-agent-allure)

(defn write-blind-agent-allure
  [{:keys [packet-dir review-file grading-room verification-dir out]}]
  (if (plat/exists? out)
    (read-blind-agent-allure
     {:packet-dir packet-dir :review-file review-file :grading-room grading-room
      :verification-dir verification-dir :out out})
    (let [{:keys [packet review packet-sha256 review-sha256]}
          (validate-blind-review {:packet-dir packet-dir
                                  :review-file review-file
                                  :grading-room grading-room})
          verification
          (when (= "pass" (get review "verdict"))
            (when-not verification-dir
              (throw (ex-info "positive blind review needs an independent HTTP probe" {})))
            (let [v (hjson/read-json
                     (plat/read-text (plat/path verification-dir "verification.json")))]
              (when (or (not= (get v "schema") loyly/BLIND_PROBE)
                        (not= (get v "item") loyly/BLIND_ITEM_ID)
                        (not= (get v "candidate_sha256") (get packet "candidate_sha256"))
                        (not= (get v "packet_sha256") packet-sha256)
                        (not= (get v "review_sha256") review-sha256)
                        (not= true (get-in v ["request" "matches_answer"]))
                        (not= (get v "response_sha256")
                              (d/file-sha256 (plat/path verification-dir "response.txt")))
                        (not= (get v "accepted")
                              (let [s (get v "http_status")]
                                (and (>= s 200) (< s 300)))))
                (throw (ex-info "blind review HTTP probe is missing, failed or unbound" {})))
              v))
          checklist (hjson/read-json
                     (plat/read-text (plat/path grading-room "checklist.json")))
          item (first (filter #(= loyly/BLIND_ITEM_ID (get % "id")) (get checklist "items")))
          _ (when-not item
              (throw (ex-info (str loyly/BLIND_ITEM_ID " not selected") {})))
          uuid (plat/random-uuid-str)
          attachment (str (plat/random-uuid-str) "-attachment.json")
          response-attachment (when verification (str (plat/random-uuid-str) "-attachment.txt"))
          full-name (loyly/blind-allure-full-name "blind-agent-review")
          status (if (and (= "pass" (get review "verdict"))
                          (= true (get verification "accepted")))
                   "passed" "failed")
          result (allure-core/build-result
                  {:uuid uuid
                   :name (get item "name")
                   :full-name full-name
                   :history-id full-name
                   :test-case-id full-name
                   :lifecycle "pre-production"
                   :technique "usability"
                   :tool "fresh blind subagent"
                   :status status
                   :stage "finished"
                   :start (get review "reviewed_at")
                   :stop (get review "reviewed_at")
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
                           {"name" "Then the refusal was judged usable"
                            "status" status "stage" "finished"}]
                   :attachments (cond-> [{"name" "Blind review and packet digests"
                                          "source" attachment
                                          "type" "application/json"}]
                                  response-attachment
                                  (conj {"name" "Independent HTTP confirmation"
                                         "source" response-attachment
                                         "type" "text/plain"}))
                   :parameters [{"name" "candidate_sha256" "value" (get packet "candidate_sha256")}
                                {"name" "grader_allure_sha256"
                                 "value" (get packet "allure_results_sha256")}]})]
      (plat/create-dirs out)
      (hjson/spit-utf8 (plat/path out attachment)
                       (hjson/compact-json
                        {"packet_sha256" packet-sha256
                         "review_sha256" review-sha256
                         "review" review
                         "verification" verification}))
      (when response-attachment
        (plat/copy (plat/path verification-dir "response.txt")
                   (plat/path out response-attachment)))
      (hjson/spit-utf8 (plat/path out (str uuid "-result.json"))
                       (hjson/compact-json result))
      {:result result :packet-sha256 packet-sha256 :review-sha256 review-sha256})))

(defn read-blind-agent-allure
  [{:keys [packet-dir review-file grading-room verification-dir out]}]
  (let [{:keys [packet review packet-sha256 review-sha256]}
        (validate-blind-review {:packet-dir packet-dir
                                :review-file review-file
                                :grading-room grading-room})
        names (sort (map plat/file-name (plat/list-dir out)))
        result-files (filterv #(re-matches allure-core/RESULT-FILE-RE %) names)]
    (when-not (= 1 (count result-files))
      (throw (ex-info "blind subagent Allure result is incomplete" {})))
    (let [result-file (first result-files)
          result (hjson/read-json (plat/read-text (plat/path out result-file)))
          checklist (hjson/read-json
                     (plat/read-text (plat/path grading-room "checklist.json")))
          item (first (filter #(= loyly/BLIND_ITEM_ID (get % "id")) (get checklist "items")))
          full-name (loyly/blind-allure-full-name "blind-agent-review")
          _ (when (and (= "pass" (get review "verdict")) (nil? verification-dir))
              (throw (ex-info "positive blind review needs an independent HTTP probe" {})))
          verification (when (= "pass" (get review "verdict"))
                         (hjson/read-json
                          (plat/read-text (plat/path verification-dir "verification.json"))))
          expected (if (and (= "pass" (get review "verdict"))
                            (= true (get verification "accepted")))
                     "passed" "failed")]
      ((schema/compile-allure-schema nil) result result-file)
      (assert-blind-allure-identity result result-file item full-name packet expected)
      {:result result :packet-sha256 packet-sha256 :review-sha256 review-sha256})))

(defn final-verdicts-from-blind-review
  [args]
  (let [{:keys [packet-dir review-file grading-room]} args
        {:keys [packet]} (validate-blind-review
                          {:packet-dir packet-dir
                           :review-file review-file
                           :grading-room grading-room})]
    (when (loyly/historical-person-cut? (get packet "spec_sha256"))
      (throw (ex-info
              "the historical person-worded cut cannot be scored with a blind subagent"
              {})))
    (let [raw (allure/read-allure-results grading-room)
          supplemental (read-blind-agent-allure args)]
      {:verdicts
       (mapv (fn [v]
               (if (= loyly/BLIND_ITEM_ID (get v "id"))
                 (array-map
                  "id" loyly/BLIND_ITEM_ID
                  "verdict" (if (= "passed" (get-in supplemental [:result "status"]))
                              "pass" "fail")
                  "evidence" (get-in supplemental [:result "statusDetails" "message"]))
                 v))
             (:verdicts raw))
       :raw-allure-sha256 (:allure-sha256 raw)
       :review-sha256 (:review-sha256 supplemental)})))
