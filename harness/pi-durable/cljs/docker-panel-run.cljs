(ns docker-panel-run
  "Parallel Docker specialist panel runner powered by dockerode (Docker Engine API).
   Receives a pre-resolved execution plan from `loyly.panel-vm` via `--plan-json`,
   launches each specialist check concurrently inside its own hardened,
   network-isolated Docker container (`NetworkMode: 'none'`, `CapDrop: ['ALL']`,
   `SecurityOpt: ['no-new-privileges:true']`, read-only `/candidate` and `/worker`,
   private writable `/out`), attaches a bound `Docker container execution receipt`
   to each Allure result, and writes the `loyly.panel-vm-run.v1` manifest.
   Authored in Clojure and compiled with squint-cljs to docker-panel-run.mjs."
  (:require ["./docker-common.mjs" :refer [isRootUser
                                           parseDockerResources
                                           parseMemoryBytes
                                           readManifestOciImage
                                           resolveGuestUser
                                           safeContainerTag]]
            ["dockerode$default" :as Docker]
            ["node:crypto" :refer [createHash randomBytes randomUUID]]
            ["node:fs" :refer [existsSync mkdirSync readdirSync readFileSync writeFileSync]]
            ["node:path" :refer [join resolve]]
            ["node:stream" :refer [PassThrough]]
            ["node:util" :refer [parseArgs]]))

(def ^:private PANEL_VM_RUN "loyly.panel-vm-run.v1")
(def ^:private docker (Docker.))
(def ^:private active-containers (js/Set.))

(defn- trimmed [v]
  (if (string? v) (.trim v) ""))

(defn- non-empty? [v]
  (pos? (.-length (trimmed v))))

(defn- file-sha [file-path]
  (-> (createHash "sha256") (.update (readFileSync file-path)) (.digest "hex")))

(defn- assert! [ok? msg]
  (when-not ok? (throw (js/Error. msg))))

(defn- ^:async resolve-docker-image [image-dir]
  (let [manifest-path (join image-dir "manifest.json")]
    (assert! (existsSync manifest-path) (str "panel image manifest missing: " manifest-path))
    (let [env (.-env js/process)
          image-digest (str "sha256:" (file-sha manifest-path))
          candidates [(trimmed (.-LOYLY_PANEL_DOCKER_IMAGE env))
                      (trimmed (.-LOYLY_DOCKER_IMAGE env))
                      (trimmed (readManifestOciImage image-dir))
                      "node:22-alpine"]
          docker-image (some #(when (pos? (.-length %)) %) candidates)]
      (try
        (await (.inspect (.getImage docker docker-image)))
        (catch :default error
          (throw (js/Error. (str "panel Docker image not available locally (" docker-image "): "
                                 (if (instance? js/Error error) (.-message error) (str error)))))))
      {:imageDigest image-digest :dockerImage docker-image})))

(defn- ^:async cleanup-containers! []
  (let [tasks []]
    (doseq [c active-containers]
      (.delete active-containers c)
      (.push tasks (.catch (.remove c {:force true}) (fn [] nil))))
    (await (js/Promise.allSettled tasks))))

(doseq [[sig code] [["SIGTERM" 143] ["SIGINT" 130]]]
  (.once js/process sig
         (fn []
           (.finally (cleanup-containers!) (fn [] (.exit js/process code))))))

(def ^:private result-file-re (js/RegExp. "^[0-9a-f-]{36}-result\\.json$" "i"))
(def ^:private cljs-ext-re #"\.cljs$")
(def ^:private slash-re (js/RegExp. "/" "g"))
(def ^:private underscore-re (js/RegExp. "_" "g"))

(defn- write-worker-config! [dir worker candidate-sha]
  (mkdirSync dir {:recursive true})
  (let [cfg {:candidate_sha256 candidate-sha
             :source_files_sha256 candidate-sha
             :item (.-item worker)
             :feature (.-feature worker)
             :tool (.-tool worker)
             :technique (.-technique worker)}]
    (when (.-probe worker) (aset cfg "probe" (.-probe worker)))
    (writeFileSync (join dir "config.json") (js/JSON.stringify cfg))))

(defn- resolve-worker-command [bundle here script]
  (let [loyly-clj-dir (resolve here ".." "loyly-clj")
        builtin-cljs? (and (not (.-sha256 bundle)) (.endsWith script ".cljs"))
        cljs-module (when builtin-cljs?
                      (str "loyly." (-> script (.replace cljs-ext-re "") (.replace slash-re ".") (.replace underscore-re "-"))))]
    {:loyly-clj-dir loyly-clj-dir
     :worker-cmd (if cljs-module
                   ["node" "/loyly-clj/node_modules/nbb/cli.js" "-cp" "/loyly-clj/src" "-m" cljs-module]
                   ["node" (str "/worker/" script)])
     :script-host-path (if builtin-cljs?
                         (join loyly-clj-dir "src" "loyly" script)
                         (join (.-root bundle) script))
     :support-host-path (join loyly-clj-dir "src" "loyly" "panel" "candidate.cljs")
     :node-path (if (.-sha256 bundle)
                  "/worker/node_modules:/harness/node_modules:/loyly-clj/node_modules"
                  "/worker/node_modules:/loyly-clj/node_modules")}))

(defn- build-worker-container-spec [opts dir cmd-info]
  (let [{:keys [loyly-clj-dir worker-cmd node-path]} cmd-info
        worker (.-worker opts)
        bundle (.-bundle opts)
        resources (.-resources opts)
        guest-user (resolveGuestUser nil)
        host-cfg {:Init true
                  :NetworkMode "none"
                  :Memory (parseMemoryBytes (.-memory resources))
                  :NanoCpus (js/Math.round (* (js/Number (.-cpus resources)) 1e9))
                  :PidsLimit (js/Number (.-pidsLimit resources))
                  :SecurityOpt ["no-new-privileges:true"]
                  :CapDrop ["ALL"]
                  :Binds [(str (.-candidate opts) ":/candidate:ro")
                          (str (.-here opts) ":/harness:ro")
                          (str loyly-clj-dir ":/loyly-clj:ro")
                          (str (.-root bundle) ":/worker:ro")
                          (str dir ":/out:rw")]}]
    (when (isRootUser guest-user)
      (aset host-cfg "CapAdd" ["DAC_OVERRIDE" "FOWNER" "CHOWN"]))
    {:name (str "loyly-panel-" (safeContainerTag (.-id worker) 24 "worker") "-" (.toString (randomBytes 4) "hex"))
     :Image (.-dockerImage opts)
     :User guest-user
     :WorkingDir "/worker"
     :Env [(str "NODE_PATH=" node-path) "HOME=/tmp"]
     :Cmd worker-cmd
     :AttachStdout true
     :AttachStderr true
     :HostConfig host-cfg}))

(defn- ^:async run-worker-container [container timeout-ms]
  (let [started (js/Date.now)
        stdout-chunks []
        stderr-chunks []
        state {:timed_out false :exit_code 1}]
    (.add active-containers container)
    (try
      (let [stream (await (.attach container {:stream true :stdout true :stderr true}))
            out-pass (PassThrough.)
            err-pass (PassThrough.)]
        (.on out-pass "data" (fn [chunk] (.push stdout-chunks chunk)))
        (.on err-pass "data" (fn [chunk] (.push stderr-chunks chunk)))
        (.demuxStream (.-modem docker) stream out-pass err-pass)
        (await (.start container))
        (let [timer (js/setTimeout
                     (fn [] (aset state "timed_out" true) (.catch (.kill container) (fn [] nil)))
                     timeout-ms)]
          (try
            (let [waited (await (.wait container))]
              (aset state "exit_code" (if (some? (.-StatusCode waited)) (.-StatusCode waited) 1)))
            (finally (js/clearTimeout timer)))))
      (finally
        (.delete active-containers container)
        (await (.catch (.remove container {:force true}) (fn [] nil)))))
    {:started started :stopped (js/Date.now)
     :out-buf (js/Buffer.concat stdout-chunks)
     :err-buf (js/Buffer.concat stderr-chunks)
     :exit-code (.-exit_code state)
     :timed-out (.-timed_out state)}))

(defn- attach-runtime-profile-hashes! [receipt loyly-clj-dir here]
  (let [cljc-validator (join loyly-clj-dir "src" "loyly" "runtime_profile_evidence.cljc")
        validator-path (if (existsSync cljc-validator) cljc-validator (join here "runtime-profile-evidence.mjs"))]
    (aset receipt "profile_validator_sha256" (file-sha validator-path))
    (aset receipt "profile_otel_schema_sha256" (file-sha (join here "panel-otel-metrics.schema.json")))))

(defn- runtime-worker? [worker]
  (let [script (.-script worker)]
    (or (= script "panel/runtime.cljs") (= script "panel-runtime.mjs"))))

(defn- attach-optional-receipt-hashes! [receipt opts loyly-clj-dir]
  (let [worker (.-worker opts)
        bundle (.-bundle opts)
        here (.-here opts)
        package-lock (join here "package-lock.json")
        otel-path (join here "panel-otel-instrumentation.mjs")]
    (when (.-sha256 bundle) (aset receipt "worker_bundle_sha256" (.-sha256 bundle)))
    (when (existsSync package-lock) (aset receipt "package_lock_sha256" (file-sha package-lock)))
    (when (and (= "telemetry" (.-id worker)) (existsSync otel-path))
      (aset receipt "instrumentation_sha256" (file-sha otel-path)))
    (when (and (not (.-sha256 bundle)) (runtime-worker? worker))
      (attach-runtime-profile-hashes! receipt loyly-clj-dir here))
    receipt))

(defn- build-execution-receipt [opts cmd-info run-res]
  (let [{:keys [loyly-clj-dir worker-cmd script-host-path support-host-path]} cmd-info
        worker (.-worker opts)
        receipt {:schema "loyly.panel-vm-execution.v1"
                 :worker (.-id worker)
                 :candidate_sha256 (.-candidateSha256 opts)
                 :imageDigest (.-imageDigest opts)
                 :image_manifest_sha256 (.slice (.-imageDigest opts) 7)
                 :oci_image (.-dockerImage opts)
                 :worker_script_sha256 (file-sha script-host-path)
                 :worker_support_sha256 (file-sha support-host-path)
                 :vm_exit_code (:exit-code run-res)
                 :isolation "docker-container"
                 :mounts {:candidate "read-only" :worker "read-only" :output "read-write"}
                 :network "none"
                 :started (:started run-res)
                 :stopped (:stopped run-res)
                 :command worker-cmd}]
    (attach-optional-receipt-hashes! receipt opts loyly-clj-dir)))

(defn- attach-receipt-and-hash! [dir opts cmd-info run-res]
  (let [worker (.-worker opts)
        result-files (.filter (readdirSync dir) (fn [nm] (.test result-file-re nm)))]
    (assert! (= 1 (.-length result-files))
             (str (.-id worker) ": Docker container exited " (:exit-code run-res)
                  " without one Allure result: " (.toString (:err-buf run-res))))
    (let [result-file (aget result-files 0)
          result (js/JSON.parse (readFileSync (join dir result-file) "utf8"))
          receipt-name (str (randomUUID) "-attachment.receipt.json")
          receipt (build-execution-receipt opts cmd-info run-res)]
      (writeFileSync (join dir receipt-name) (str (js/JSON.stringify receipt nil 2) "\n"))
      (when-not (.-attachments result) (aset result "attachments" []))
      (.push (.-attachments result)
             {:name "Docker container execution receipt" :source receipt-name :type "application/json"})
      (writeFileSync (join dir result-file) (str (js/JSON.stringify result nil 2) "\n"))
      (let [files (.concat [result-file] (.map (.-attachments result) (fn [a] (.-source a))))
            hashes {}]
        (doseq [nm files] (aset hashes nm (file-sha (join dir nm))))
        {:id (.-id worker) :tool (.-tool worker) :item (str "@item-" (.-item worker))
         :status (.-status result) :result result-file
         :start (.-start result) :stop (.-stop result)
         :started (:started run-res) :stopped (:stopped run-res)
         :image_digest (.-imageDigest opts)
         :execution_receipt_sha256 (aget hashes receipt-name) :files hashes}))))

(defn- ^:async run-worker [opts]
  (let [worker (.-worker opts)
        dir (join (.-out opts) (.-id worker))
        cmd-info (resolve-worker-command (.-bundle opts) (.-here opts) (.-script worker))]
    (write-worker-config! dir worker (.-candidateSha256 opts))
    (let [container (await (.createContainer docker (build-worker-container-spec opts dir cmd-info)))
          run-res (await (run-worker-container container (.-timeoutMs (.-resources opts))))]
      (writeFileSync (join dir "vm-stdout.log") (:out-buf run-res))
      (writeFileSync (join dir "vm-stderr.log") (:err-buf run-res))
      (assert! (not (:timed-out run-res))
               (str (.-id worker) ": Docker panel container timed out after " (.-timeoutMs (.-resources opts)) "ms"))
      (attach-receipt-and-hash! dir opts cmd-info run-res))))

(def ^:private pos-int-re #"^[1-9]\d*$")

(defn- resolve-panel-resources []
  (let [env (.-env js/process)
        t-in (trimmed (.-LOYLY_PANEL_TIMEOUT_MS env))
        timeout-raw (if (pos? (.-length t-in)) t-in "180000")]
    (assert! (.test pos-int-re timeout-raw) (str "docker-panel: invalid timeout " timeout-raw))
    (let [base-res (parseDockerResources
                    {:prefix "docker-panel"
                     :memory (if (some? (.-LOYLY_PANEL_VM_MEMORY env)) (.-LOYLY_PANEL_VM_MEMORY env) (.-LOYLY_VM_MEMORY env))
                     :cpus (if (some? (.-LOYLY_PANEL_VM_CPUS env)) (.-LOYLY_PANEL_VM_CPUS env) (.-LOYLY_VM_CPUS env))
                     :pidsLimit (.-LOYLY_DOCKER_PIDS_LIMIT env)
                     :defaultMemory "2G" :defaultCpus 2})]
      {:memory (.-memory base-res) :cpus (.-cpus base-res)
       :pidsLimit (.-pidsLimit base-res) :timeoutMs (js/Number timeout-raw)})))

(defn- collect-settled-producers [settled]
  (let [failures []
        producers []]
    (doseq [row settled]
      (if (= "rejected" (.-status row))
        (.push failures (str (.-reason row)))
        (.push producers (.-value row))))
    (assert! (zero? (.-length failures))
             (str "Docker panel worker failed: " (.join failures "; ")))
    producers))

(defn- verify-overlap-and-score! [plan producers]
  (let [min-stopped (apply js/Math.min (.map producers (fn [r] (.-stopped r))))
        max-started (apply js/Math.max (.map producers (fn [r] (.-started r))))
        overlap (- min-stopped max-started)
        score-path (.-score_path plan)
        score-after (when (and (non-empty? score-path) (existsSync score-path)) (file-sha score-path))]
    (assert! (pos? overlap) (str "panel Docker containers did not overlap (overlap=" overlap "ms)"))
    (assert! (= score-after (.-score_sha256 plan)) "score changed during Docker panel grading")
    overlap))

(defn- write-panel-manifest! [{:keys [out plan here img-info overlap producers]}]
  (let [manifest {:schema PANEL_VM_RUN
                  :source_commit (.-source_commit plan)
                  :candidate_sha256 (.-candidate_sha256 plan)
                  :original_score_sha256 (.-score_sha256 plan)
                  :allure_schema_sha256 (.-allure_schema_sha256 plan)
                  :plan_sha256 (.-plan_sha256 plan)
                  :image_digest (.-imageDigest img-info)
                  :worker_support_sha256 (file-sha (join (resolve here ".." "loyly-clj")
                                                         "src" "loyly" "panel" "candidate.cljs"))
                  :parallel_overlap_ms overlap
                  :original_score_unchanged true
                  :score_state (if (.-score_sha256 plan) "filed" "pre-score")
                  :producers producers}]
    (when (.-sha256 (.-bundle plan))
      (aset manifest "worker_bundle_sha256" (.-sha256 (.-bundle plan))))
    (writeFileSync (join out "manifest.json") (str (js/JSON.stringify manifest nil 2) "\n"))))

(defn- ^:async main []
  (let [parsed (parseArgs {:args (.slice (.-argv js/process) 2)
                           :options {"plan-json" {:type "string"}} :strict true})
        plan-json-path (aget (.-values parsed) "plan-json")]
    (assert! (and (non-empty? plan-json-path) (existsSync plan-json-path))
             "usage: docker-panel-run.mjs --plan-json <resolved-plan.json>")
    (let [plan (js/JSON.parse (readFileSync plan-json-path "utf8"))
          out (resolve (.-out plan))
          here (resolve (.-pi_durable plan))]
      (assert! (not (existsSync out)) (str "panel VM output already exists: " out))
      (let [img-info (await (resolve-docker-image (resolve (.-image plan))))
            resources (resolve-panel-resources)
            candidate (join (resolve (.-original plan)) "fenced-room" "impl")]
        (mkdirSync out {:recursive true})
        (let [settled (await (js/Promise.allSettled
                              (.map (.-workers plan)
                                    (fn [worker]
                                      (run-worker {:worker worker :bundle (.-bundle plan) :here here
                                                   :dockerImage (.-dockerImage img-info)
                                                   :imageDigest (.-imageDigest img-info)
                                                   :candidate candidate :out out
                                                   :candidateSha256 (.-candidate_sha256 plan)
                                                   :resources resources})))))
              producers (collect-settled-producers settled)
              overlap (verify-overlap-and-score! plan producers)]
          (write-panel-manifest! {:out out :plan plan :here here :img-info img-info
                                  :overlap overlap :producers producers})
          (.write (.-stdout js/process)
                  (str (js/JSON.stringify
                        {:out out :image_digest (.-imageDigest img-info)
                         :oci_image (.-dockerImage img-info) :parallel_overlap_ms overlap
                         :workers (.map producers (fn [p] {:id (.-id p) :status (.-status p)}))})
                       "\n")))))))

(.catch (main)
        (fn [error]
          (.finally (cleanup-containers!)
                    (fn []
                      (.write (.-stderr js/process)
                              (str "docker-panel-run: "
                                   (if (instance? js/Error error) (.-message error) (str error))
                                   "\n"))
                      (.exit js/process 1)))))
