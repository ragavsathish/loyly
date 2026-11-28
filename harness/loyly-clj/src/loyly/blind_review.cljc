(ns loyly.blind-review
  "PoC port of harness/pi-durable/blind-review.ts.
  Probe spawn/HTTP is injectable via `:probe-fn` / `:fetch-fn`."
  (:require [clojure.string :as str]
            [loyly.allure-results :as allure]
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

(def ^:private node-probe-script
  (str
   "const {spawn}=require('node:child_process'),net=require('node:net'),fs=require('node:fs');"
   "const [dir,reqPath,reqBody]=process.argv.slice(1);"
   "const freePort=()=>new Promise((res,rej)=>{const s=net.createServer();s.listen(0,'127.0.0.1',()=>{const p=s.address().port;s.close(()=>res(p));});s.on('error',rej);});"
   "(async()=>{"
   "const port=await freePort();"
   "const srv=spawn(dir+'/start.sh',[String(port)],{cwd:dir,env:{...process.env,LOYLY_DATA_FILE:dir+'/probe-data.json'},stdio:['ignore','pipe','pipe']});"
   "const kill=()=>{try{srv.kill('SIGTERM');}catch{}};"
   "try{"
   "let ready=false;"
   "for(let i=0;i<25;i++){try{const r=await fetch('http://127.0.0.1:'+port+'/');if(r.ok){ready=true;break;}}catch{}await new Promise(r=>setTimeout(r,250));}"
   "if(!ready)throw new Error('candidate server did not answer on / within timeout');"
   "let targetPath=reqPath,body=reqBody,ctype=reqBody.trim().startsWith('{')?'application/json':'application/x-www-form-urlencoded';"
   "if(reqPath==='@booking-form'){"
   "const home=await (await fetch('http://127.0.0.1:'+port+'/')).text();"
   "const fm=home.match(/<form[^>]*action=\"([^\"]+)\"[^>]*>([\\s\\S]*?)<\\/form>/i);"
   "targetPath=fm?fm[1]:'/bookings';"
   "const fh=fm?fm[2]:home;"
   "const inParams=new URLSearchParams(reqBody);"
   "const outParams=new URLSearchParams();"
   "const selects=[...fh.matchAll(/<select[^>]*name=\"([^\"]+)\"[^>]*>([\\s\\S]*?)<\\/select>/gi)];"
   "const inputs=[...fh.matchAll(/<input[^>]*name=\"([^\"]+)\"[^>]*>/gi)];"
   "for(const [k,v] of inParams.entries()){"
   "const rm=v.match(/^@room:(\\d+)$/);"
   "if(rm){"
   "const re=new RegExp('\\\\b'+rm[1]+'\\\\b');"
   "let matched=false;"
   "for(const s of selects){"
   "const opts=[...s[2].matchAll(/<option[^>]*value=\"([^\"]*)\"[^>]*>([^<]*)<\\/option>/gi)];"
   "const hit=opts.find(o=>re.test(o[1])||re.test(o[2]));"
   "if(hit){outParams.set(s[1],hit[1]);matched=true;break;}"
   "}"
   "if(!matched)outParams.set(k,rm[1]);"
   "}else{"
   "let matched=false;"
   "for(const s of selects){"
   "const opts=[...s[2].matchAll(/<option[^>]*value=\"([^\"]*)\"[^>]*>([^<]*)<\\/option>/gi)];"
   "const hit=opts.find(o=>o[1].toLowerCase()===v.toLowerCase()||o[2].trim().toLowerCase()===v.toLowerCase());"
   "if(hit){outParams.set(s[1],hit[1]);matched=true;break;}"
   "}"
   "if(!matched){"
   "const ih=inputs.find(i=>i[1].toLowerCase()===k.toLowerCase())||inputs[0];"
   "outParams.set(ih?ih[1]:k,v);"
   "}"
   "}"
   "}"
   "body=outParams.toString();"
   "ctype='application/x-www-form-urlencoded';"
   "}"
   "const res=await fetch('http://127.0.0.1:'+port+targetPath,{method:'POST',headers:{'content-type':ctype},body});"
   "const text=await res.text();"
   "console.log(JSON.stringify({path:targetPath,body,http_status:res.status,response_text:text}));"
   "}finally{kill();}"
   "})().catch(e=>{console.error(String(e));process.exit(1);});"))

(defn- default-probe-fn
  [{:keys [packet packet-sha256 review-sha256 grading-room request out]}]
  (let [runtime-dir (plat/path (plat/temp-dir)
                               (str "loyly-blind-probe-" (plat/random-uuid-str)))
        req-path (get request "path" (:path request))
        req-body (get request "body" (:body request))]
    (plat/copy-tree (plat/path grading-room "impl") runtime-dir)
    (try
      (let [res (plat/exec-sync ["node" "-e" node-probe-script runtime-dir req-path req-body]
                                {:dir runtime-dir})]
        (when-not (zero? (:exit res))
          (throw (ex-info (str "blind HTTP probe failed: "
                               (str/trim (str (:err res) " " (:out res))))
                          {:exit (:exit res)})))
        (let [obs (hjson/read-json (str/trim (:out res)))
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
          verification))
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
          result (array-map
                  "uuid" uuid
                  "name" (get item "name")
                  "fullName" full-name
                  "testCaseId" full-name
                  "historyId" full-name
                  "status" status
                  "stage" "finished"
                  "start" (get review "reviewed_at")
                  "stop" (get review "reviewed_at")
                  "statusDetails"
                  {"message"
                   (str (get review "reason") " Answer: " (get review "answer")
                        (when (= false (get verification "accepted"))
                          (str " HTTP " (get verification "http_status")
                               " did not confirm the suggested request.")))}
                  "labels" [{"name" "lifecycle" "value" "pre-production"}
                            {"name" "technique" "value" "usability"}
                            {"name" "tool" "value" "fresh blind subagent"}
                            {"name" "feature" "value" "Booking core"}
                            {"name" "story" "value" (get item "rule")}
                            {"name" "tag" "value" (str "@item-" loyly/BLIND_ITEM_ID)}]
                  "steps" [{"name" "Given the fresh subagent had no configuration and saw only the refusal"
                            "status" "passed" "stage" "finished"}
                           {"name" "When the reviewer named an expected accepted request"
                            "status" "passed" "stage" "finished"}
                           {"name" "Then the refusal was judged usable"
                            "status" status "stage" "finished"}]
                  "attachments"
                  (cond-> [{"name" "Blind review and packet digests"
                            "source" attachment
                            "type" "application/json"}]
                    response-attachment
                    (conj {"name" "Independent HTTP confirmation"
                           "source" response-attachment
                           "type" "text/plain"}))
                  "parameters" [{"name" "candidate_sha256" "value" (get packet "candidate_sha256")}
                               {"name" "grader_allure_sha256"
                                "value" (get packet "allure_results_sha256")}])]
      ((schema/compile-allure-schema nil) result "blind-result")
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
        result-files (filterv #(re-matches
                                #"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}-result\.json"
                                %)
                              names)]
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
