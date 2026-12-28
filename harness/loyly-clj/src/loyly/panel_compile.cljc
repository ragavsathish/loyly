(ns loyly.panel-compile
  "PoC port of pure helpers from harness/pi-durable/panel-compile.ts.
  Full Allure report compilation stays on the TS side."
  (:require [clojure.string :as str]
            [loyly.allure :as allure-cli]
            [loyly.allure-results :as allure]
            [loyly.contracts :as contracts]
            [loyly.digest :as d]
            [loyly.evidence.panel-policy :as panel-pol]
            [loyly.evidence.validate-schema :as schema]
            [loyly.grading-room :as room]
            [loyly.hjson :as hjson]
            [loyly.platform :as plat]
            [loyly.score-receipt :as receipt]))

(defn- check!
  ([ok? msg] (check! ok? msg {}))
  ([ok? msg data] (when-not ok? (throw (ex-info msg data)))))

(defn label
  "Allure label value by name."
  [result name]
  (first (allure-cli/label-values result name)))

(defn- panel-vm-score-bound? [manifest score-sha256]
  (let [state (or (get manifest "score_state") "filed")
        orig (get manifest "original_score_sha256")]
    (or (and (= state "pre-score") (nil? orig))
        (and (= state "filed") (= orig score-sha256)))))

(defn- manifest-schema-bound? [manifest plan plan-sha256 score-sha256]
  (let [s (get manifest "schema")]
    (cond
      (= s "loyly.supplemental-grade.v1")
      (and (= (get manifest "original_score_sha256") score-sha256)
           (= (get manifest "original_score_unchanged") true))

      (= s contracts/PANEL_VM_RUN)
      (and (panel-vm-score-bound? manifest score-sha256)
           (= (get manifest "plan_sha256") plan-sha256)
           (or (not= (get plan "schema") "harness.grading-panel-plan.v2")
               (= (get manifest "worker_bundle_sha256") (get-in plan ["bundle" "sha256"]))))

      :else false)))

(defn- assert-specialist-manifest-bound
  [{:keys [plan plan-sha256 manifest candidate-sha256 schema-sha256 score-sha256 source-commit specs]}]
  (check! (and (manifest-schema-bound? manifest plan plan-sha256 score-sha256)
               (= (get manifest "source_commit") source-commit)
               (= (get manifest "candidate_sha256") candidate-sha256)
               (= (get manifest "allure_schema_sha256") schema-sha256)
               (= (count (get manifest "producers")) (count specs)))
          "specialist manifest is not bound to this scored candidate and plan"))

(defn- panel-vm-isolation [receipt]
  (when (and (integer? (get receipt "vm_exit_code"))
             (#{"docker-compose" "gondolin-qemu-vm" "docker-container"} (get receipt "isolation"))
             (= (get-in receipt ["mounts" "candidate"]) "read-only")
             (= (get-in receipt ["mounts" "worker"]) "read-only"))
    (get receipt "isolation")))

(defn- legacy-specialist-runtime [spec-id receipt]
  (cond
    (and (= spec-id "protocol") (= (get receipt "vm_exit_code") 0))
    "gondolin-qemu-vm"

    (and (= spec-id "browser")
         (= (get receipt "exitCode") 0)
         (= (get-in receipt ["candidateMount" "RW"]) false)
         (= (get receipt "readOnlyRootFilesystem") true)
         (= (get receipt "networkMode") "none"))
    "docker-shared-linux-vm"

    (and (= spec-id "telemetry")
         (get receipt "containerId")
         (re-find #"Docker Desktop Linux VM" (str (get receipt "isolation"))))
    "docker-shared-linux-vm"

    :else nil))

(defn specialist-runtime
  "Infer runtime label from execution receipt + manifest schema."
  [spec receipt manifest]
  (or (when (= (get manifest "schema") contracts/PANEL_VM_RUN)
        (panel-vm-isolation receipt))
      (legacy-specialist-runtime (get spec "id" (:id spec)) receipt)))

(defn- assert-specialist-overlap [manifest observations]
  (let [intervals (if (= (get manifest "schema") contracts/PANEL_VM_RUN)
                    (mapv #(hash-map :start (get % "started") :stop (get % "stopped")) (get manifest "producers"))
                    (mapv #(hash-map :start (get % "start" (:start %)) :stop (get % "stop" (:stop %))) observations))
        overlap (- (apply min (map :stop intervals)) (apply max (map :start intervals)))]
    (check! (and (pos? overlap) (= overlap (get manifest "parallel_overlap_ms")))
            "the recorded specialist execution overlap is false")))

(defn verify-specialist-bindings
  "Assert manifest binding + recorded overlap (TS specialistResults checks)."
  [opts observations]
  (assert-specialist-manifest-bound opts)
  (assert-specialist-overlap (:manifest opts) observations)
  true)

(defn build-panel-summary-shape
  "Minimal panel-summary object fields the TS compiler emits (sans Allure I/O)."
  [{:keys [candidate-sha256 plan-sha256 original-score-sha256 evaluation]}]
  (array-map
   "schema" contracts/PANEL_SUMMARY
   "candidate_sha256" candidate-sha256
   "plan_sha256" plan-sha256
   "original_score_sha256" original-score-sha256
   "panel_outcome" (get evaluation :panel-outcome (:panel-outcome evaluation))
   "gaps" (get evaluation :gaps (:gaps evaluation))
   "checks" (mapv #(get % "id") (get evaluation :checks (:checks evaluation)))
   "items" (get evaluation :items (:items evaluation))))

(defn- find-bound-producer [manifest spec]
  (let [sid (get spec "id")
        producer (first (filter #(= sid (get % "id")) (get manifest "producers")))]
    (check! (and producer
                 (= (get producer "tool") (get spec "tool"))
                 (= (count (get spec "items")) 1)
                 (= (get producer "item") (str "@item-" (first (get spec "items")))))
            (str sid ": missing or incorrect specialist producer")
            {:id sid})
    producer))

(defn- read-single-specialist-result [dir producer spec]
  (let [sid (get spec "id")
        result-files (filterv #(re-matches (plat/re-flags "i" "^[0-9a-f-]{36}-result\\.json$") %)
                              (map plat/file-name (plat/list-dir dir)))]
    (check! (and (= 1 (count result-files)) (= (first result-files) (get producer "result")))
            (str sid ": expected exactly one result") {:id sid})
    (hjson/read-json (plat/read-text (plat/path dir (first result-files))))))

(defn- assert-result-identity! [{:keys [result producer spec plan candidate-sha256]}]
  (let [sid (get spec "id")
        cand-param (some #(when (= "candidate_sha256" (get % "name")) (get % "value"))
                         (get result "parameters"))]
    (check! (and (= (get producer "result") (str (get result "uuid") "-result.json"))
                 (= (get result "status") (get producer "status"))
                 (= (get result "stage") "finished")
                 (= (label result "tag") (get producer "item"))
                 (= (label result "tool") (get spec "tool"))
                 (= (label result "technique") (get spec "technique"))
                 (= (label result "feature") (or (get spec "feature") (get plan "feature")))
                 (= candidate-sha256 cand-param)
                 (seq (get-in result ["statusDetails" "message"]))
                 (seq (get result "steps")))
            (str sid ": specialist identity or observation differs")
            {:id sid})))

(defn- safe-file-matches? [dir producer name]
  (and (boolean (re-matches #"[A-Za-z0-9._-]+" name))
       (plat/regular-file? (plat/path dir name))
       (= (get-in producer ["files" name]) (d/file-sha256 (plat/path dir name)))))

(defn- find-and-verify-receipt-file [dir result producer sid]
  (let [receipt-file (some #(when (and (re-find #"execution receipt" (str (get % "name")))
                                       (= "application/json" (get % "type")))
                              (get % "source"))
                           (get result "attachments"))
        files (into [(get producer "result")] (map #(get % "source") (get result "attachments")))]
    (check! (and receipt-file
                 (= (count (set files)) (count files))
                 (= (count files) (count (get producer "files")))
                 (every? #(safe-file-matches? dir producer %) files)
                 (= (get producer "execution_receipt_sha256") (d/file-sha256 (plat/path dir receipt-file))))
            (str sid ": result or attachment bytes differ")
            {:id sid})
    receipt-file))

(defn- read-bound-execution-receipt [{:keys [dir receipt-file producer candidate-sha256 sid]}]
  (let [rcpt (hjson/read-json (plat/read-text (plat/path dir receipt-file)))
        image-digest (or (get rcpt "imageDigest") (get rcpt "image_oci_digest"))
        cand-sha (or (get rcpt "candidate_sha256")
                     (get rcpt "candidateSha")
                     (get-in rcpt ["result" "candidateSha256"]))]
    (check! (and (= cand-sha candidate-sha256)
                 (= image-digest (get producer "image_digest"))
                 (boolean (re-matches #"^sha256:[0-9a-f]{64}$" (str image-digest)))
                 (= (get producer "execution_receipt_sha256") (d/file-sha256 (plat/path dir receipt-file))))
            (str sid ": execution receipt is not candidate bound")
            {:id sid})
    rcpt))

(defn- collect-specialist-observation
  [{:keys [specialists plan manifest candidate-sha256 validate spec]}]
  (let [sid (get spec "id")
        producer (find-bound-producer manifest spec)
        dir (plat/path specialists sid)
        result (read-single-specialist-result dir producer spec)]
    (validate result (str sid " Allure result"))
    (assert-result-identity! {:result result :producer producer :spec spec :plan plan :candidate-sha256 candidate-sha256})
    (let [receipt-file (find-and-verify-receipt-file dir result producer sid)
          rcpt (read-bound-execution-receipt {:dir dir :receipt-file receipt-file :producer producer
                                              :candidate-sha256 candidate-sha256 :sid sid})
          runtime (specialist-runtime spec rcpt manifest)]
      (check! runtime (str sid ": runtime receipt is incomplete") {:id sid})
      {:dir (str dir)
       :observation {"id" sid "item" (first (get spec "items"))
                     "tool" (get spec "tool") "technique" (get spec "technique")
                     "status" (get result "status") "runtime" runtime
                     "result_sha256" (d/file-sha256 (plat/path dir (get producer "result")))
                     "message" (get-in result ["statusDetails" "message"])
                     "start" (get result "start") "stop" (get result "stop")}})))

(defn specialist-results
  "Collect specialist Allure observations bound to a VM manifest."
  [{:keys [specialists plan plan-sha256 manifest candidate-sha256 schema-sha256
           score-sha256 source-commit validate]}]
  (let [specs (filterv #(= "specialist" (get % "source")) (get plan "checks"))
        overlap-rows (mapv #(hash-map :start (get % "started") :stop (get % "stopped"))
                           (get manifest "producers"))]
    (verify-specialist-bindings
     {:plan plan :plan-sha256 plan-sha256 :manifest manifest
      :candidate-sha256 candidate-sha256 :schema-sha256 schema-sha256
      :score-sha256 score-sha256 :source-commit source-commit :specs specs}
     overlap-rows)
    (let [collected (mapv #(collect-specialist-observation
                            {:specialists specialists :plan plan :manifest manifest
                             :candidate-sha256 candidate-sha256 :validate validate :spec %})
                          specs)]
      {:directories (mapv :dir collected)
       :observations (mapv :observation collected)})))

(defn- default-allure-generate! [here original {:keys [out directories]}]
  (plat/create-dirs out)
  (:stats (allure-cli/generate-report!
           {:pi-durable here :result-dirs directories
            :out (plat/path out "allure-report") :receipt-dir original})))

(defn- load-compile-context [{:keys [original specialists plan-file pi-durable]}]
  (let [plan-path (if (plat/absolute? (plat/path plan-file))
                    (plat/path plan-file)
                    (plat/path original pi-durable plan-file))
        plan (hjson/read-json (plat/read-text plan-path))
        score-input (hjson/read-json (plat/read-text (plat/path original "score-input.json")))
        verdicts-file (plat/path original (if (= (get plan "schema") contracts/LEGACY_PANEL_PLAN)
                                            "final-verdicts.json" "verdicts.json"))
        candidate-sha256 (room/candidate-digest (plat/path original "fenced-room"))
        _ (check! (= candidate-sha256 (get score-input "candidate_sha256")) "candidate changed after scoring")
        scored (receipt/verify-scored-cycle
                {:scratch original :instrument (str (plat/path original "instrument"))
                 :verdicts-file (str verdicts-file) :cycle (receipt/score-cycle-for original)})
        here (if (plat/absolute? pi-durable) pi-durable (plat/path original pi-durable))
        manifest-file (if (plat/regular-file? (plat/path specialists "manifest.json"))
                        (plat/path specialists "manifest.json")
                        (plat/path specialists "combined" "manifest.json"))]
    {:plan-path plan-path :plan plan :score-input score-input :candidate-sha256 candidate-sha256
     :scored scored :room (str (plat/path original "grading-room")) :here here
     :schema-sha256 (d/file-sha256 (plat/path here "allure-lifecycle-result.schema.json"))
     :manifest-file manifest-file :manifest (hjson/read-json (plat/read-text manifest-file))}))

(defn- write-compiled-panel! [{:keys [out summary rows manifest-file observations stats]}]
  (let [audit-sha (if (seq rows)
                    (d/sha256-string (str/join "\n" (map hjson/compact-json rows)))
                    (apply str (repeat 64 "0")))]
    (plat/create-dirs out)
    (hjson/spit-utf8 (plat/path out "panel-summary.json") (str (hjson/compact-json summary) "\n"))
    (let [manifest (array-map "schema" contracts/PANEL_REPORT
                              "panel_summary_sha256" (d/file-sha256 (plat/path out "panel-summary.json"))
                              "report_html_sha256" (d/file-sha256 (plat/path out "allure-report" "index.html"))
                              "audit_entries_sha256" audit-sha
                              "specialist_manifest_sha256" (d/file-sha256 manifest-file)
                              "result_count" (count observations)
                              "original_score_unchanged" true)]
      (hjson/spit-utf8 (plat/path out "panel-manifest.json") (str (hjson/compact-json manifest) "\n"))
      {:out out :summary summary :manifest manifest :stats stats})))

(defn compile-panel
  "Compile panel report via injectable `:allure-cli-fn` (defaulting to the
  official Allure CLI in `pi-durable`) and `:audit-rows-fn`."
  [{:keys [original specialists out plan-file pi-durable allure-cli-fn audit-rows-fn]
    :or {pi-durable "harness/pi-durable"}}]
  (check! (not (plat/exists? out)) "panel output already exists" {:out out})
  (let [original (str (plat/absolutize original))
        specialists (str (plat/absolutize specialists))
        out (str (plat/absolutize out))
        {:keys [plan-path plan score-input candidate-sha256 scored room here
                schema-sha256 manifest-file manifest]}
        (load-compile-context {:original original :specialists specialists
                               :plan-file plan-file :pi-durable pi-durable})
        _ (allure/read-allure-results room)
        rows (if audit-rows-fn (audit-rows-fn original) [])
        extra (specialist-results {:specialists specialists :plan plan :plan-sha256 (d/file-sha256 plan-path)
                                   :manifest manifest :candidate-sha256 candidate-sha256
                                   :schema-sha256 schema-sha256 :score-sha256 (:score-sha256 scored)
                                   :source-commit (get score-input "source_commit")
                                   :validate (schema/compile-allure-schema nil)})
        observations (:observations extra)
        summary (build-panel-summary-shape
                 {:candidate-sha256 candidate-sha256 :plan-sha256 (d/file-sha256 plan-path)
                  :original-score-sha256 (:score-sha256 scored)
                  :evaluation (panel-pol/evaluate-panel plan (:items scored) observations)})
        run-allure (or allure-cli-fn (partial default-allure-generate! (str here) original))
        stats (run-allure {:out out :directories (into [(str (plat/path room "work" "allure-results"))]
                                                       (:directories extra))
                           :observations observations})]
    (write-compiled-panel! {:out out :summary summary :rows rows :manifest-file manifest-file
                            :observations observations :stats stats})))

(defn verify-compiled-panel
  [{:keys [original out plan-file]}]
  (let [original (str (plat/absolutize original))
        out (str (plat/absolutize out))
        summary (hjson/read-json (plat/read-text (plat/path out "panel-summary.json")))
        manifest (hjson/read-json (plat/read-text (plat/path out "panel-manifest.json")))
        plan (hjson/read-json (plat/read-text (plat/path plan-file)))
        legacy (= (get plan "schema") contracts/LEGACY_PANEL_PLAN)
        score (receipt/verify-scored-cycle
               {:scratch original
                :instrument (str (plat/path original "instrument"))
                :verdicts-file (str (plat/path original (if legacy "final-verdicts.json" "verdicts.json")))
                :cycle (receipt/score-cycle-for original)})]
    ((schema/compile-schema :panel-summary nil) summary "panel summary")
    (check! (and (= (get manifest "schema") contracts/PANEL_REPORT)
                 (= (get manifest "panel_summary_sha256") (d/file-sha256 (plat/path out "panel-summary.json")))
                 (= (get manifest "report_html_sha256") (d/file-sha256 (plat/path out "allure-report" "index.html")))
                 (= (get manifest "result_count") (count (get summary "checks")))
                 (= (get manifest "original_score_unchanged") true)
                 (= (get summary "original_score_sha256") (:score-sha256 score))
                 (= (get summary "candidate_sha256") (room/candidate-digest (plat/path original "fenced-room")))
                 (= (get summary "plan_sha256") (d/file-sha256 (plat/path plan-file))))
            "compiled panel report changed after filing")
    {:out out :summary summary :manifest manifest
     :stats (hjson/read-json (plat/read-text (plat/path out "allure-report" "summary.json")))}))
