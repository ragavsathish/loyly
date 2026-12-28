(ns loyly.panel-vm
  "PoC port of specialist worker resolution from harness/pi-durable/panel-vm-run.ts.
  VM launch / QEMU stay on the TS side."
  (:require [clojure.string :as str]
            [loyly.contracts :as contracts]
            [loyly.digest :as d]
            [loyly.evidence.validate-schema :as schema]
            [loyly.grading-room :as room]
            [loyly.hjson :as hjson]
            [loyly.platform :as plat]
            [loyly.runtime-profile-evidence :as profile]
            [loyly.score-receipt :as receipt]))

(def LEGACY_WORKERS
  [{:id "browser" :script "panel/browser.cljs" :tool "Playwright" :item "01-003"}
   {:id "protocol" :script "panel/protocol.cljs" :tool "Node.js" :item "01-010"}
   {:id "telemetry" :script "panel/telemetry.cljs" :tool "OpenTelemetry" :item "01-003"}])

(defn- runtime-worker-script? [script]
  (contains? #{"panel/runtime.cljs" "panel-runtime.mjs"} script))

(defn- resolve-worker-script-path [bundle here script]
  (if (and (not (:sha256 bundle)) (str/ends-with? (str script) ".cljs"))
    (let [senses (plat/path here ".." ".." "plugins" "senses-allure" "src" "loyly" script)
          legacy (plat/path here ".." "loyly-clj" "src" "loyly" script)]
      (if (plat/regular-file? senses) senses legacy))
    (plat/path (:root bundle) script)))

(defn- label [result name]
  (some (fn [entry]
          (when (= name (get entry "name"))
            (get entry "value")))
        (get result "labels")))

(defn- check!
  ([ok? msg] (check! ok? msg {}))
  ([ok? msg data] (when-not ok? (throw (ex-info msg data)))))

(defn- valid-v2-bundle-plan? [plan]
  (and (= (get plan "schema") "harness.grading-panel-plan.v2")
       (some? (re-matches #"[a-z][a-z0-9/-]*" (str (get-in plan ["bundle" "path"]))))
       (some? (re-matches #"[0-9a-f]{64}" (str (get-in plan ["bundle" "sha256"]))))))

(defn worker-bundle
  "Resolve specialist script root. `here` is the pi-durable directory."
  [plan here]
  (if (= (get plan "schema") contracts/LEGACY_PANEL_PLAN)
    {:root (str here) :sha256 nil}
    (do
      (check! (valid-v2-bundle-plan? plan) "panel needs a pinned project worker bundle")
      (let [root (plat/path here (get-in plan ["bundle" "path"]))
            digest (d/tree-digest root "bundle")]
        (check! (= digest (get-in plan ["bundle" "sha256"]))
                "project worker bundle differs from the panel plan")
        {:root (str root) :sha256 (get-in plan ["bundle" "sha256"])}))))

(defn- legacy-check-matches? [check legacy]
  (or (some? (get check "script"))
      (and (some? legacy)
           (= (:tool legacy) (get check "tool"))
           (= (:item legacy) (first (get check "items"))))))

(defn- specialist-check-valid? [{:keys [bundle here check legacy script]}]
  (and (some? script)
       (some? (re-matches #"[a-z][a-z0-9/-]*\.(cljs|mjs)" script))
       (plat/regular-file? (resolve-worker-script-path bundle here script))
       (= 1 (count (get check "items")))
       (legacy-check-matches? check legacy)))

(defn- resolve-specialist-check [plan bundle here check]
  (let [legacy (when (= (get plan "schema") contracts/LEGACY_PANEL_PLAN)
                 (first (filter #(= (:id %) (get check "id")) LEGACY_WORKERS)))
        script (or (get check "script") (:script legacy))]
    (check! (specialist-check-valid? {:bundle bundle :here here :check check :legacy legacy :script script})
            (str (get check "id") ": specialist script or item differs from the panel plan")
            {:id (get check "id")})
    {:id (get check "id")
     :script script
     :tool (get check "tool")
     :item (first (get check "items"))
     :technique (get check "technique")
     :feature (or (get check "feature") (get plan "feature"))
     :probe (get check "probe")}))

(defn specialist-workers
  "Resolve specialist checks to runnable worker descriptors."
  [plan here]
  (let [bundle (worker-bundle plan here)
        checks (filterv #(= "specialist" (get % "source")) (or (get plan "checks") []))]
    (check! (and (seq checks) (= (count checks) (count (set (map #(get % "id") checks)))))
            "panel needs unique specialist checks")
    (mapv #(resolve-specialist-check plan bundle here %) checks)))

(defn- run-binding
  "Port of runBinding(original): score-input or cut HEAD + candidate digest."
  [original]
  (let [input (plat/path original "score-input.json")]
    (if (plat/regular-file? input)
      (hjson/read-json (plat/read-text input))
      (let [cut (plat/path original "cut" "project")
            head (d/git cut "rev-parse" "HEAD")]
        (check! (some? (re-matches #"[0-9a-f]{40}" head)) "panel needs a pinned source cut")
        (array-map "source_commit" head
                   "candidate_sha256"
                   (room/candidate-digest (plat/path original "fenced-room")))))))

(defn- score-digest
  "SHA-256 of the bound cycle scores.json, or nil."
  [original]
  (let [input (plat/path original "score-input.json")]
    (when (plat/regular-file? input)
      (let [cycle (receipt/score-cycle-for original)
            score (plat/path original "instrument" "harness" "cycles" cycle "scores.json")]
        (when (plat/regular-file? score)
          (d/file-sha256 score))))))

(defn panel-score-context
  "Binding + optional score digest for a panel original room (pre-VM)."
  [original]
  {:binding (run-binding original)
   :score-sha256 (score-digest original)})

(defn- manifest-score-binding-ok? [manifest score-sha256]
  (let [state (or (get manifest "score_state") "filed")
        recorded (get manifest "original_score_sha256")]
    (cond
      (= state "filed") (= recorded score-sha256)
      (= state "pre-score") (nil? recorded)
      :else true)))

(defn- manifest-pins-ok?
  [{:keys [manifest score-input candidate-sha256 plan-sha256 bundle workers schema-file image-digest]}]
  (and (= (get manifest "schema") contracts/PANEL_VM_RUN)
       (= (get manifest "source_commit") (get score-input "source_commit"))
       (= (get manifest "candidate_sha256") candidate-sha256)
       (= (get manifest "plan_sha256") plan-sha256)
       (or (nil? (:sha256 bundle)) (= (get manifest "worker_bundle_sha256") (:sha256 bundle)))
       (= (get manifest "allure_schema_sha256") (d/file-sha256 schema-file))
       (= (get manifest "original_score_unchanged") true)
       (or (nil? image-digest) (= (get manifest "image_digest") image-digest))
       (= (count (get manifest "producers")) (count workers))))

(defn- assert-panel-vm-manifest [{:keys [manifest score-sha256] :as ctx}]
  (check! (and (manifest-score-binding-ok? manifest score-sha256)
               (manifest-pins-ok? ctx))
          "panel VM manifest differs from the scored cut, plan, schema or image"))

(defn- assert-panel-producer-row [worker producer manifest]
  (check! (and (some? producer)
               (= (get producer "tool") (:tool worker))
               (= (get producer "item") (str "@item-" (:item worker)))
               (= (get producer "image_digest") (get manifest "image_digest"))
               (integer? (get producer "started"))
               (integer? (get producer "stopped"))
               (<= (get producer "started") (get producer "stopped")))
          (str (:id worker) ": panel producer receipt differs")
          {:id (:id worker)}))

(def EXECUTION_RECEIPT_ATTACHMENT_BY_ISOLATION
  {"gondolin-qemu-vm" "Gondolin VM execution receipt"
   "docker-container" "Docker container execution receipt"})

(def EXECUTION_RECEIPT_ATTACHMENT_NAMES
  (set (vals EXECUTION_RECEIPT_ATTACHMENT_BY_ISOLATION)))

(defn- producer-files-ok? [dir producer files]
  (and (= (count (set files)) (count files))
       (= (count files) (count (get producer "files")))
       (every? (fn [name]
                 (and (some? (re-matches #"[A-Za-z0-9._-]+" name))
                      (plat/regular-file? (plat/path dir name))
                      (= (get-in producer ["files" name])
                         (d/file-sha256 (plat/path dir name)))))
               files)))

(defn- producer-allure-metadata-ok? [worker producer result candidate-sha256]
  (and (= (str (get result "uuid") "-result.json") (get producer "result"))
       (= (get result "status") (get producer "status"))
       (= (get result "stage") "finished")
       (= (label result "tool") (:tool worker))
       (= (label result "tag") (get producer "item"))
       (= (label result "feature") (:feature worker))
       (= (label result "technique") (:technique worker))
       (= candidate-sha256
          (some #(when (= "candidate_sha256" (get % "name")) (get % "value"))
                (get result "parameters")))))

(defn- assert-panel-producer-allure
  [{:keys [worker producer result dir candidate-sha256 validate]}]
  (let [receipt-attachment (some #(when (contains? EXECUTION_RECEIPT_ATTACHMENT_NAMES (get % "name")) %)
                                 (get result "attachments"))
        receipt-file (get receipt-attachment "source")
        files (into [(get producer "result")] (map #(get % "source") (get result "attachments")))]
    (validate result (get producer "result"))
    (check! (and (producer-allure-metadata-ok? worker producer result candidate-sha256)
                 (some? receipt-file)
                 (producer-files-ok? dir producer files)
                 (= (get producer "execution_receipt_sha256")
                    (d/file-sha256 (plat/path dir receipt-file))))
            (str (:id worker) ": Allure result or attachment changed")
            {:id (:id worker)})
    {:file receipt-file :name (get receipt-attachment "name")}))

(defn- runtime-profile-receipt-ok? [bundle here worker receipt]
  (if (and (not (:sha256 bundle)) (runtime-worker-script? (:script worker)))
    (let [cljc (plat/path here ".." "loyly-clj" "src" "loyly" "runtime_profile_evidence.cljc")
          validator-path (if (plat/regular-file? cljc) cljc (plat/path here "runtime-profile-evidence.mjs"))]
      (and (= (get receipt "profile_validator_sha256") (d/file-sha256 validator-path))
           (= (get receipt "profile_otel_schema_sha256")
              (d/file-sha256 (plat/path here "panel-otel-metrics.schema.json")))))
    true))

(defn- execution-receipt-core-ok?
  [{:keys [worker manifest receipt receipt-name result candidate-sha256 bundle here]}]
  (let [expected-attachment (get EXECUTION_RECEIPT_ATTACHMENT_BY_ISOLATION (get receipt "isolation"))]
    (and (= (get receipt "worker") (:id worker))
         (= (get receipt "candidate_sha256") candidate-sha256)
         (= (get receipt "imageDigest") (get manifest "image_digest"))
         (= (get receipt "worker_script_sha256")
            (d/file-sha256 (resolve-worker-script-path bundle here (:script worker))))
         (or (nil? (:sha256 bundle)) (= (get receipt "worker_bundle_sha256") (:sha256 bundle)))
         (or (nil? (get manifest "worker_support_sha256"))
             (= (get receipt "worker_support_sha256") (get manifest "worker_support_sha256")))
         (some? expected-attachment)
         (= receipt-name expected-attachment)
         (= (get-in receipt ["mounts" "candidate"]) "read-only")
         (= (get-in receipt ["mounts" "worker"]) "read-only")
         (= (= (get receipt "vm_exit_code") 0) (= (get result "status") "passed")))))

(defn- assert-execution-receipt [{:keys [worker bundle here receipt] :as ctx}]
  (check! (and (execution-receipt-core-ok? ctx)
               (runtime-profile-receipt-ok? bundle here worker receipt))
          (str (:id worker) ": execution receipt changed")
          {:id (:id worker)}))

(defn- verify-panel-vm-producer
  [{:keys [worker manifest out candidate-sha256 bundle validate here]}]
  (let [producer (first (filter #(= (:id worker) (get % "id")) (get manifest "producers")))
        dir (plat/path out (:id worker))]
    (assert-panel-producer-row worker producer manifest)
    (let [results (filterv #(re-matches (plat/re-flags "i" "^[0-9a-f-]{36}-result\\.json$") %)
                           (map plat/file-name (plat/list-dir dir)))]
      (when (or (not= 1 (count results)) (not= (first results) (get producer "result")))
        (throw (ex-info (str (:id worker) ": expected one result") {:id (:id worker)})))
      (let [result (hjson/read-json (plat/read-text (plat/path dir (first results))))]
        (when (runtime-worker-script? (:script worker))
          (profile/verify-runtime-profile-evidence
           {:dir (str dir) :result result :candidate-sha256 candidate-sha256 :probe (:probe worker)}))
        (let [{receipt-file :file receipt-name :name}
              (assert-panel-producer-allure
               {:worker worker :producer producer :result result
                :dir (str dir) :candidate-sha256 candidate-sha256 :validate validate})
              receipt (hjson/read-json (plat/read-text (plat/path dir receipt-file)))]
          (assert-execution-receipt
           {:worker worker :manifest manifest :receipt receipt :receipt-name receipt-name
            :result result :candidate-sha256 candidate-sha256 :bundle bundle :here here}))))))

(defn verify-panel-vm-run
  "Reconcile a completed panel VM or Docker container attempt directory."
  [{:keys [original out image-digest plan-file schemas-dir pi-durable]
    :or {plan-file "booking-core.panel.json"
         pi-durable "harness/pi-durable"}}]
  (let [original (str (plat/absolutize original))
        out (str (plat/absolutize out))
        here (if (plat/absolute? pi-durable)
               pi-durable
               (plat/path original pi-durable))
        manifest (hjson/read-json (plat/read-text (plat/path out "manifest.json")))
        score-input (run-binding original)
        candidate-sha256 (room/candidate-digest (plat/path original "fenced-room"))
        score-sha256 (score-digest original)
        plan-path (if (plat/absolute? (plat/path plan-file))
                    (plat/path plan-file)
                    (plat/path here plan-file))
        plan-sha256 (d/file-sha256 plan-path)
        plan (hjson/read-json (plat/read-text plan-path))
        bundle (worker-bundle plan (str here))
        workers (specialist-workers plan (str here))
        schema-file (contracts/schema-file "allure-lifecycle-result.schema.json"
                                           {:schemas-dir (or schemas-dir (str (plat/path here ".." "schemas")))
                                            :pi-durable (str here)})
        validate (schema/compile-allure-schema nil)]
    (assert-panel-vm-manifest
     {:manifest manifest :score-input score-input :candidate-sha256 candidate-sha256
      :score-sha256 score-sha256 :plan-sha256 plan-sha256 :bundle bundle :workers workers
      :schema-file (str schema-file) :image-digest image-digest})
    (doseq [worker workers]
      (verify-panel-vm-producer
       {:worker worker :manifest manifest :out out :candidate-sha256 candidate-sha256
        :bundle bundle :validate validate :here (str here)}))
    (let [overlap (- (apply min (map #(get % "stopped") (get manifest "producers")))
                     (apply max (map #(get % "started") (get manifest "producers"))))]
      (when (or (<= overlap 0) (not= overlap (get manifest "parallel_overlap_ms")))
        (throw (ex-info "panel VM overlap receipt changed" {})))
      {:out out :manifest manifest})))

(defn- score-path-for [original]
  (let [input (plat/path original "score-input.json")]
    (when (plat/regular-file? input)
      (let [cycle (receipt/score-cycle-for original)
            score (plat/path original "instrument" "harness" "cycles" cycle "scores.json")]
        (when (plat/regular-file? score) (str score))))))

(defn- default-docker-panel-launcher
  [{:keys [original image out plan-file pi-durable]}]
  (let [backend (some-> (plat/getenv "LOYLY_SANDBOX_BACKEND") str/trim str/lower-case)]
    (when (= "gondolin" backend)
      (throw (ex-info "Gondolin panel VM launch needs an explicit :gondolin-fn (or set LOYLY_SANDBOX_BACKEND=docker|auto)" {})))
    (let [here (if (plat/absolute? pi-durable) pi-durable (plat/path original pi-durable))
          runner (plat/path here "docker-panel-run.mjs")
          _ (when-not (plat/regular-file? runner)
              (throw (ex-info (str "Docker panel runner missing: " runner) {:runner runner})))
          score-input (run-binding original)
          candidate-sha256 (room/candidate-digest (plat/path original "fenced-room"))
          _ (when-not (= candidate-sha256 (get score-input "candidate_sha256"))
              (throw (ex-info "candidate differs from the scored cut" {})))
          plan-path (if (plat/absolute? (plat/path plan-file))
                      (plat/path plan-file)
                      (plat/path here plan-file))
          plan (hjson/read-json (plat/read-text plan-path))
          bundle (worker-bundle plan (str here))
          workers (specialist-workers plan (str here))
          score-path (score-path-for original)
          plan-json (plat/path (plat/temp-dir) (str "loyly-panel-plan-" (plat/random-uuid-str) ".json"))
          payload (array-map
                   "original" (str original)
                   "image" (str image)
                   "out" (str out)
                   "pi_durable" (str here)
                   "source_commit" (get score-input "source_commit")
                   "candidate_sha256" candidate-sha256
                   "score_sha256" (when score-path (d/file-sha256 score-path))
                   "score_path" score-path
                   "plan_sha256" (d/file-sha256 plan-path)
                   "allure_schema_sha256" (d/file-sha256 (plat/path here "allure-lifecycle-result.schema.json"))
                   "bundle" (array-map "root" (:root bundle) "sha256" (:sha256 bundle))
                   "workers" (mapv (fn [w]
                                     (cond-> (array-map "id" (:id w) "script" (:script w)
                                                        "tool" (:tool w) "item" (:item w)
                                                        "technique" (:technique w) "feature" (:feature w))
                                       (:probe w) (assoc "probe" (:probe w))))
                                   workers))]
      (plat/write-text plan-json (str (hjson/compact-json payload) "\n"))
      (try
        (let [res (plat/exec-sync ["node" (str runner) "--plan-json" (str plan-json)]
                                  {:dir (str here)})]
          (when-not (zero? (:exit res))
            (throw (ex-info (str "Docker panel runner failed: " (:err res)) res)))
          {:image-digest (str "sha256:" (d/file-sha256 (plat/path image "manifest.json")))})
        (finally
          (try (plat/delete-tree plan-json) (catch #?(:clj Exception :cljs :default) _ nil)))))))

(defn run-panel-vms
  "Launch parallel specialist panel workers via injectable `:gondolin-fn`,
  defaulting to the hardened parallel Docker runner (`docker-panel-run.mjs`)."
  [{:keys [original image out plan-file pi-durable gondolin-fn]
    :or {plan-file "booking-core.panel.json"
         pi-durable "harness/pi-durable"}}]
  (let [original (str (plat/absolutize original))
        image (str (plat/absolutize image))
        out (str (plat/absolutize out))
        launcher (or gondolin-fn default-docker-panel-launcher)]
    (when (plat/exists? out)
      (throw (ex-info "panel VM output already exists" {:out out})))
    (let [result (launcher {:original original :image image :out out
                            :plan-file plan-file :pi-durable pi-durable})]
      (verify-panel-vm-run (assoc result :original original :out out
                                  :plan-file plan-file :pi-durable pi-durable)))))
