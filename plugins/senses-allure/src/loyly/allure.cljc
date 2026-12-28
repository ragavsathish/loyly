(ns loyly.allure
  "Unified Allure 3 result builder, attachment writer, and CLI wrapper (.cljc).

   Provides one canonical, schema-validated Allure lifecycle emitter shared by
   loyly.measure-allure, loyly.blind-review, and loyly.panel.*, plus official
   Allure 3 CLI wrappers (generate with plugin-agent + LoylyReceiptPlugin,
   results pack/unpack, and quality-gate)."
  (:require [clojure.string :as str]
            [loyly.evidence.validate-schema :as schema]
            [loyly.hjson :as hjson]
            [loyly.platform :as plat]))

(def LIFECYCLES #{"pre-production" "deploy" "release" "post-release"})

(def RESULT-FILE-RE
  (plat/re-flags "i" "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}-result\\.json$"))

(def ATTACHMENT-SOURCE-RE
  #"^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}-attachment\.[A-Za-z0-9]+(?:[._-][A-Za-z0-9]+)*$")

(defn result-files-in
  "Return sorted full paths to *-result.json files inside `dir`."
  [dir]
  (let [abs (plat/absolutize dir)]
    (when-not (plat/directory? abs)
      (throw (ex-info (str "Allure results directory does not exist: " abs) {:dir abs})))
    (->> (plat/list-dir abs)
         (filter #(and (plat/regular-file? %)
                       (str/ends-with? (plat/file-name %) "-result.json")))
         sort
         vec)))

(defn label-values
  "Return sequence of label values matching label name `k` on an Allure result map."
  [result k]
  (for [l (or (get result "labels") [])
        :when (= k (get l "name"))]
    (get l "value")))

(defn- check!
  ([ok? msg] (check! ok? msg {}))
  ([ok? msg data] (when-not ok? (throw (ex-info msg data)))))

(defn- param-excluded-flag [p default-excluded?]
  (cond
    (contains? p "excluded") [(boolean (get p "excluded")) true]
    (contains? p :excluded) [(boolean (:excluded p)) true]
    default-excluded? [true true]
    :else [nil false]))

(defn- normalize-param [default-excluded? p]
  (let [base (array-map
              "name" (str (or (get p "name") (:name p)))
              "value" (str (if (contains? p "value") (get p "value") (:value p))))
        [ex-val include-ex?] (param-excluded-flag p default-excluded?)]
    (if include-ex?
      (assoc base "excluded" ex-val)
      base)))

(defn- normalize-params [params default-excluded?]
  (mapv #(normalize-param default-excluded? %) (or params [])))

(defn- normalize-step [default-status s]
  (let [sd (or (get s "statusDetails") (:statusDetails s))
        start-v (or (get s "start") (:start s))
        stop-v (or (get s "stop") (:stop s))]
    (cond-> (array-map
             "name" (str (or (get s "name") (:name s)))
             "status" (str (or (get s "status") (:status s) default-status))
             "stage" (str (or (get s "stage") (:stage s) "finished")))
      start-v (assoc "start" start-v)
      stop-v (assoc "stop" stop-v)
      (map? sd) (assoc "statusDetails" sd))))

(defn- normalize-steps [{:keys [steps fallback-name status start stop]}]
  (if (seq steps)
    (mapv #(normalize-step status %) steps)
    [(array-map "name" fallback-name "status" status "stage" "finished" "start" start "stop" stop)]))

(defn- validate-result-inputs! [{:keys [lifecycle technique tool name attachments]}]
  (check! (contains? LIFECYCLES lifecycle) (str "invalid Allure lifecycle: " lifecycle) {:lifecycle lifecycle})
  (doseq [[v msg] [[technique "Allure technique label must be a non-empty string"]
                   [tool "Allure tool label must be a non-empty string"]
                   [name "Allure result requires a non-empty name"]]]
    (check! (and (string? v) (not (str/blank? v))) msg {:value v}))
  (doseq [a (or attachments []) :let [src (get a "source")]]
    (check! (and (string? src) (re-matches ATTACHMENT-SOURCE-RE src))
            (str "invalid canonical Allure attachment source: " src) {:attachment a})))

(defn- build-labels [lifecycle technique tool labels]
  (into [(array-map "name" "lifecycle" "value" lifecycle)
         (array-map "name" "technique" "value" technique)
         (array-map "name" "tool" "value" tool)]
        (map (fn [l]
               (array-map "name" (str (or (get l "name") (:name l)))
                          "value" (str (or (get l "value") (:value l)))))
             (or labels []))))

(defn- resolve-result-ids-and-times
  [{:keys [uuid full-name history-id test-case-id lifecycle technique start stop]}]
  (let [now (plat/now-ms)
        t0 (or start now)
        id-base (or full-name (str "loyly.measure." lifecycle "." technique))]
    {:rid (or uuid (plat/random-uuid-str))
     :id-base id-base
     :history-id (or history-id id-base)
     :test-case-id (or test-case-id id-base)
     :t0 t0
     :t1 (max t0 (or stop now))}))

(defn build-result
  "Construct and formally validate a canonical Allure lifecycle result map."
  [{:keys [name lifecycle technique tool status stage message labels parameters
           exclude-params? steps attachments]
    :or {stage "finished" exclude-params? false}
    :as spec}]
  (validate-result-inputs! spec)
  (let [{:keys [rid id-base history-id test-case-id t0 t1]} (resolve-result-ids-and-times spec)]
    (schema/validate-allure-lifecycle
     (array-map
      "uuid" rid
      "historyId" history-id
      "testCaseId" test-case-id
      "fullName" id-base
      "name" name
      "status" status
      "stage" stage
      "statusDetails" (array-map "message" (str (or message "")))
      "start" t0
      "stop" t1
      "labels" (build-labels lifecycle technique tool labels)
      "parameters" (normalize-params parameters exclude-params?)
      "steps" (normalize-steps {:steps steps :fallback-name name :status status :start t0 :stop t1})
      "attachments" (vec (or attachments []))))))

(defn write-result!
  "Write attachment payloads (canonical UUID filenames) and validated {uuid}-result.json into out-dir."
  [out-dir {:keys [attachment-payloads] :as spec}]
  (plat/create-dirs out-dir)
  (let [written-atts
        (mapv (fn [{:keys [name ext type body]}]
                (let [fname (str (plat/random-uuid-str) "-attachment." (or ext "json"))
                      content (if (string? body) body (str (hjson/compact-json body) "\n"))]
                  (plat/write-text (plat/path out-dir fname) content)
                  (array-map "name" name "source" fname "type" (or type "application/json"))))
              (or attachment-payloads []))
        result (build-result (assoc spec :attachments (into (vec (:attachments spec)) written-atts)))]
    (plat/write-text (plat/path out-dir (str (get result "uuid") "-result.json"))
                     (str (hjson/compact-json result) "\n"))
    result))

;; ---------------------------------------------------------------- Allure 3 CLI wrappers

(defn allure-bin
  "Resolve the installed Allure 3 CLI under `pi-durable`."
  [pi-durable]
  (let [cli (plat/path (plat/absolutize pi-durable) "node_modules" ".bin" "allure")]
    (check! (plat/exists? cli) "Allure CLI missing; install dependencies in harness/pi-durable" {:cli cli})
    cli))

(defn resolve-summary-file
  "Locate Allure 3 summary.json for either single-plugin (out/summary.json)
   or multi-plugin (out/awesome/summary.json) report layouts."
  [report-dir]
  (let [candidates [(plat/path report-dir "summary.json")
                    (plat/path report-dir "awesome" "summary.json")]]
    (or (first (filter plat/regular-file? candidates))
        (throw (ex-info (str "Allure report summary.json not found in " report-dir)
                        {:report-dir report-dir :checked candidates})))))

(defn generate-report!
  "Invoke Allure 3 `generate` with allurerc.mjs (awesome + dashboard + log +
   LoylyReceiptPlugin + LoylyGapPlugin + plugin-agent) and return parsed summary and artifact paths."
  [{:keys [pi-durable result-dirs out receipt-dir oci-receipt scores-file
           history-path cycle-ledger report-name agent-out quality-gate? allow-qg-failure?]}]
  (let [here (plat/absolutize pi-durable)
        cli (allure-bin here)
        out-abs (plat/absolutize out)
        resolved-agent-out (or agent-out (plat/path out-abs "agent"))
        env (cond-> (assoc (plat/getenv) "LOYLY_ALLURE_AGENT_OUT" (plat/absolutize resolved-agent-out))
              receipt-dir (assoc "LOYLY_RECEIPT_DIR" (plat/absolutize receipt-dir))
              oci-receipt (assoc "LOYLY_OCI_RECEIPT" (plat/absolutize oci-receipt))
              scores-file (assoc "LOYLY_SCORES_FILE" (plat/absolutize scores-file))
              history-path (assoc "LOYLY_ALLURE_HISTORY_PATH" (plat/absolutize history-path))
              cycle-ledger (assoc "LOYLY_CYCLE_LEDGER" (plat/absolutize cycle-ledger))
              report-name (assoc "LOYLY_ALLURE_REPORT_NAME" (str report-name))
              quality-gate? (assoc "LOYLY_ALLURE_QUALITY_GATE" "1"))
        cmd (into [cli "generate"]
                  (concat (mapv plat/absolutize result-dirs)
                          ["--config" (plat/path here "allurerc.mjs")
                           "--output" out-abs
                           "--clean"]))
        res (plat/exec-sync cmd {:dir here :env env})
        report-index (plat/path out-abs "index.html")]
    (check! (or (zero? (:exit res))
                (and allow-qg-failure? (plat/regular-file? report-index)))
            (str "Allure render failed: " (str/trim (str (:err res) "\n" (:out res)))) res)
    (let [summary-file (resolve-summary-file out-abs)
          summary (hjson/read-json (plat/read-text summary-file))
          receipt-file (plat/path out-abs "loylyReceipt" "loyly-receipt.json")]
      {:out out-abs
       :summary-file summary-file
       :summary summary
       :stats (or (get summary "stats") {})
       :agent-dir (plat/absolutize resolved-agent-out)
       :receipt-file (when (plat/regular-file? receipt-file) receipt-file)})))

(defn pack-results!
  "Pack an Allure results directory into a .zip archive via `allure results pack`."
  [{:keys [pi-durable results-dir out-zip]}]
  (let [here (plat/absolutize pi-durable)
        cli (allure-bin here)
        src-abs (plat/absolutize results-dir)
        zip-abs (plat/absolutize out-zip)
        zip-parent (plat/parent zip-abs)
        zip-name (plat/file-name zip-abs)]
    (check! (plat/directory? src-abs) (str "Allure results directory not found: " src-abs) {:results-dir src-abs})
    (plat/create-dirs zip-parent)
    (let [res (plat/exec-sync [cli "results" "pack" src-abs "--name" zip-name "--cwd" zip-parent]
                              {:dir here})]
      (check! (and (zero? (:exit res)) (plat/regular-file? zip-abs))
              (str "Allure results pack failed: " (str/trim (str (:err res) "\n" (:out res)))) res)
      {"schema" "loyly.allure-pack.v1"
       "source_dir" src-abs
       "archive" zip-abs
       "size_bytes" (plat/size zip-abs)
       "sha256" (plat/file-sha256 zip-abs)})))

(defn- validate-archives! [arch-abs]
  (check! (seq arch-abs) "unpack-results! requires at least one archive")
  (doseq [a arch-abs]
    (check! (plat/regular-file? a) (str "Allure results archive not found: " a) {:archive a})))

(defn unpack-results!
  "Unpack one or more Allure .zip archives via `allure results unpack`."
  [{:keys [pi-durable archives out-dir]}]
  (let [here (plat/absolutize pi-durable)
        cli (allure-bin here)
        out-abs (plat/absolutize out-dir)
        arch-abs (mapv plat/absolutize archives)]
    (validate-archives! arch-abs)
    (plat/create-dirs out-abs)
    (let [cmd (into [cli "results" "unpack" "--output" out-abs] arch-abs)
          res (plat/exec-sync cmd {:dir here})]
      (check! (zero? (:exit res))
              (str "Allure results unpack failed: " (str/trim (str (:err res) "\n" (:out res)))) res)
      {"schema" "loyly.allure-unpack.v1"
       "archives" arch-abs
       "out_dir" out-abs
       "result_count" (count (result-files-in out-abs))})))

(defn- format-rate [v]
  (if (and (number? v) (== v (long v)))
    (str (long v))
    (str v)))

(defn run-quality-gate!
  "Evaluate Allure 3 `quality-gate` rules over one or more result directories."
  [{:keys [pi-durable result-dirs max-failures min-tests-count success-rate]}]
  (let [here (plat/absolutize pi-durable)
        cli (allure-bin here)
        dirs-abs (mapv plat/absolutize result-dirs)
        work-dir (plat/path (plat/temp-dir) (str "loyly-allure-qg-" (plat/random-uuid-str)))]
    (plat/create-dirs work-dir)
    (try
      (let [cmd (cond-> (into [cli "quality-gate"] dirs-abs)
                  true (into ["--cwd" work-dir])
                  (some? max-failures) (into ["--max-failures" (str (long max-failures))])
                  (some? min-tests-count) (into ["--min-tests-count" (str (long min-tests-count))])
                  (some? success-rate) (into ["--success-rate" (format-rate success-rate)]))
            res (plat/exec-sync cmd {:dir work-dir})
            qg-file (plat/path work-dir "allure-report" "quality-gate.json")
            issues (if (plat/regular-file? qg-file)
                     (hjson/read-json (plat/read-text qg-file))
                     [])]
        {"schema" "loyly.allure-quality-gate.v1"
         "dirs" dirs-abs
         "passed" (zero? (:exit res))
         "exit" (:exit res)
         "issues" issues
         "output" (str/trim (str (:out res) (when-not (str/blank? (:err res)) (str "\n" (:err res)))))})
      (finally
        (plat/delete-tree work-dir)))))
