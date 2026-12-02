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

(defn- ^:async resolve-docker-image [image-dir]
  (let [manifest-path (join image-dir "manifest.json")]
    (when-not (existsSync manifest-path)
      (throw (js/Error. (str "panel image manifest missing: " manifest-path))))
    (let [env (.-env js/process)
          image-digest (str "sha256:" (file-sha manifest-path))
          p-img (trimmed (.-LOYLY_PANEL_DOCKER_IMAGE env))
          d-img (trimmed (.-LOYLY_DOCKER_IMAGE env))
          m-img (trimmed (readManifestOciImage image-dir))
          docker-image (cond
                         (pos? (.-length p-img)) p-img
                         (pos? (.-length d-img)) d-img
                         (pos? (.-length m-img)) m-img
                         :else "node:22-alpine")]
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

(defn- ^:async run-worker [opts]
  (let [worker (.-worker opts)
        bundle (.-bundle opts)
        here (.-here opts)
        docker-image (.-dockerImage opts)
        image-digest (.-imageDigest opts)
        candidate (.-candidate opts)
        out (.-out opts)
        candidate-sha (.-candidateSha256 opts)
        resources (.-resources opts)
        dir (join out (.-id worker))]
    (mkdirSync dir {:recursive true})
    (let [cfg {:candidate_sha256 candidate-sha
               :source_files_sha256 candidate-sha
               :item (.-item worker)
               :feature (.-feature worker)
               :tool (.-tool worker)
               :technique (.-technique worker)}]
      (when (.-probe worker)
        (aset cfg "probe" (.-probe worker)))
      (writeFileSync (join dir "config.json") (js/JSON.stringify cfg)))
    (let [container-name (str "loyly-panel-"
                              (safeContainerTag (.-id worker) 24 "worker")
                              "-"
                              (.toString (randomBytes 4) "hex"))
          guest-user (resolveGuestUser nil)
          loyly-clj-dir (resolve here ".." "loyly-clj")
          script (.-script worker)
          builtin-cljs? (and (not (.-sha256 bundle)) (.endsWith script ".cljs"))
          cljs-module (when builtin-cljs?
                        (str "loyly."
                             (-> script
                                 (.replace cljs-ext-re "")
                                 (.replace slash-re ".")
                                 (.replace underscore-re "-"))))
          worker-cmd (if cljs-module
                       ["node" "/loyly-clj/node_modules/nbb/cli.js" "-cp" "/loyly-clj/src" "-m" cljs-module]
                       ["node" (str "/worker/" script)])
          script-host-path (if builtin-cljs?
                             (join loyly-clj-dir "src" "loyly" script)
                             (join (.-root bundle) script))
          support-host-path (join loyly-clj-dir "src" "loyly" "panel" "candidate.cljs")
          node-path (if (.-sha256 bundle)
                      "/worker/node_modules:/harness/node_modules:/loyly-clj/node_modules"
                      "/worker/node_modules:/loyly-clj/node_modules")
          host-cfg {:Init true
                    :NetworkMode "none"
                    :Memory (parseMemoryBytes (.-memory resources))
                    :NanoCpus (js/Math.round (* (js/Number (.-cpus resources)) 1e9))
                    :PidsLimit (js/Number (.-pidsLimit resources))
                    :SecurityOpt ["no-new-privileges:true"]
                    :CapDrop ["ALL"]
                    :Binds [(str candidate ":/candidate:ro")
                            (str here ":/harness:ro")
                            (str loyly-clj-dir ":/loyly-clj:ro")
                            (str (.-root bundle) ":/worker:ro")
                            (str dir ":/out:rw")]}]
      (when (isRootUser guest-user)
        (aset host-cfg "CapAdd" ["DAC_OVERRIDE" "FOWNER" "CHOWN"]))
      (let [container (await (.createContainer docker
                                               {:name container-name
                                                :Image docker-image
                                                :User guest-user
                                                :WorkingDir "/worker"
                                                :Env [(str "NODE_PATH=" node-path) "HOME=/tmp"]
                                                :Cmd worker-cmd
                                                :AttachStdout true
                                                :AttachStderr true
                                                :HostConfig host-cfg}))
            started (js/Date.now)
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
                         (fn []
                           (aset state "timed_out" true)
                           (.catch (.kill container) (fn [] nil)))
                         (.-timeoutMs resources))]
              (try
                (let [waited (await (.wait container))]
                  (aset state "exit_code" (if (some? (.-StatusCode waited)) (.-StatusCode waited) 1)))
                (finally
                  (js/clearTimeout timer)))))
          (finally
            (.delete active-containers container)
            (await (.catch (.remove container {:force true}) (fn [] nil)))))
        (let [stopped (js/Date.now)
              out-buf (js/Buffer.concat stdout-chunks)
              err-buf (js/Buffer.concat stderr-chunks)
              exit-code (.-exit_code state)]
          (writeFileSync (join dir "vm-stdout.log") out-buf)
          (writeFileSync (join dir "vm-stderr.log") err-buf)
          (when (.-timed_out state)
            (throw (js/Error. (str (.-id worker) ": Docker panel container timed out after " (.-timeoutMs resources) "ms"))))
          (let [result-files (.filter (readdirSync dir) (fn [nm] (.test result-file-re nm)))]
            (when-not (= 1 (.-length result-files))
              (throw (js/Error. (str (.-id worker) ": Docker container exited " exit-code
                                     " without one Allure result: " (.toString err-buf)))))
            (let [result-file (aget result-files 0)
                  result (js/JSON.parse (readFileSync (join dir result-file) "utf8"))
                  cljc-validator (join loyly-clj-dir "src" "loyly" "runtime_profile_evidence.cljc")
                  validator-path (if (existsSync cljc-validator)
                                   cljc-validator
                                   (join here "runtime-profile-evidence.mjs"))
                  package-lock (join here "package-lock.json")
                  receipt-name (str (randomUUID) "-attachment.receipt.json")
                  runtime-worker? (or (= script "panel/runtime.cljs") (= script "panel-runtime.mjs"))
                  receipt {:schema "loyly.panel-vm-execution.v1"
                           :worker (.-id worker)
                           :candidate_sha256 candidate-sha
                           :imageDigest image-digest
                           :image_manifest_sha256 (.slice image-digest 7)
                           :oci_image docker-image
                           :worker_script_sha256 (file-sha script-host-path)
                           :worker_support_sha256 (file-sha support-host-path)
                           :vm_exit_code exit-code
                           :isolation "docker-container"
                           :mounts {:candidate "read-only" :worker "read-only" :output "read-write"}
                           :network "none"
                           :started started
                           :stopped stopped
                           :command worker-cmd}]
              (when (.-sha256 bundle)
                (aset receipt "worker_bundle_sha256" (.-sha256 bundle)))
              (when (existsSync package-lock)
                (aset receipt "package_lock_sha256" (file-sha package-lock)))
              (let [otel-path (join here "panel-otel-instrumentation.mjs")]
                (when (and (= "telemetry" (.-id worker)) (existsSync otel-path))
                  (aset receipt "instrumentation_sha256" (file-sha otel-path))))
              (when (and (not (.-sha256 bundle)) runtime-worker?)
                (aset receipt "profile_validator_sha256" (file-sha validator-path))
                (aset receipt "profile_otel_schema_sha256" (file-sha (join here "panel-otel-metrics.schema.json"))))
              (writeFileSync (join dir receipt-name) (str (js/JSON.stringify receipt nil 2) "\n"))
              (when-not (.-attachments result)
                (aset result "attachments" []))
              (.push (.-attachments result)
                     {:name "Docker container execution receipt"
                      :source receipt-name
                      :type "application/json"})
              (writeFileSync (join dir result-file) (str (js/JSON.stringify result nil 2) "\n"))
              (let [files [result-file]
                    hashes {}]
                (doseq [a (.-attachments result)]
                  (.push files (.-source a)))
                (doseq [nm files]
                  (aset hashes nm (file-sha (join dir nm))))
                {:id (.-id worker)
                 :tool (.-tool worker)
                 :item (str "@item-" (.-item worker))
                 :status (.-status result)
                 :result result-file
                 :start (.-start result)
                 :stop (.-stop result)
                 :started started
                 :stopped stopped
                 :image_digest image-digest
                 :execution_receipt_sha256 (aget hashes receipt-name)
                 :files hashes}))))))))

(def ^:private pos-int-re #"^[1-9]\d*$")

(defn- ^:async main []
  (let [parsed (parseArgs {:args (.slice (.-argv js/process) 2)
                           :options {"plan-json" {:type "string"}}
                           :strict true})
        plan-json-path (aget (.-values parsed) "plan-json")]
    (when (or (not (non-empty? plan-json-path)) (not (existsSync plan-json-path)))
      (throw (js/Error. "usage: docker-panel-run.mjs --plan-json <resolved-plan.json>")))
    (let [plan (js/JSON.parse (readFileSync plan-json-path "utf8"))
          original (resolve (.-original plan))
          image (resolve (.-image plan))
          out (resolve (.-out plan))
          here (resolve (.-pi_durable plan))]
      (when (existsSync out)
        (throw (js/Error. (str "panel VM output already exists: " out))))
      (let [img-info (await (resolve-docker-image image))
            image-digest (.-imageDigest img-info)
            docker-image (.-dockerImage img-info)
            env (.-env js/process)
            t-in (trimmed (.-LOYLY_PANEL_TIMEOUT_MS env))
            timeout-raw (if (pos? (.-length t-in)) t-in "180000")]
        (when-not (.test pos-int-re timeout-raw)
          (throw (js/Error. (str "docker-panel: invalid timeout " timeout-raw))))
        (let [base-res (parseDockerResources
                        {:prefix "docker-panel"
                         :memory (if (some? (.-LOYLY_PANEL_VM_MEMORY env))
                                   (.-LOYLY_PANEL_VM_MEMORY env)
                                   (.-LOYLY_VM_MEMORY env))
                         :cpus (if (some? (.-LOYLY_PANEL_VM_CPUS env))
                                 (.-LOYLY_PANEL_VM_CPUS env)
                                 (.-LOYLY_VM_CPUS env))
                         :pidsLimit (.-LOYLY_DOCKER_PIDS_LIMIT env)
                         :defaultMemory "2G"
                         :defaultCpus 2})
              resources {:memory (.-memory base-res)
                         :cpus (.-cpus base-res)
                         :pidsLimit (.-pidsLimit base-res)
                         :timeoutMs (js/Number timeout-raw)}
              candidate (join original "fenced-room" "impl")]
          (mkdirSync out {:recursive true})
          (let [settled (await (js/Promise.allSettled
                                (.map (.-workers plan)
                                      (fn [worker]
                                        (run-worker {:worker worker
                                                     :bundle (.-bundle plan)
                                                     :here here
                                                     :dockerImage docker-image
                                                     :imageDigest image-digest
                                                     :candidate candidate
                                                     :out out
                                                     :candidateSha256 (.-candidate_sha256 plan)
                                                     :resources resources})))))
                failures []
                producers []]
            (doseq [row settled]
              (if (= "rejected" (.-status row))
                (.push failures (str (.-reason row)))
                (.push producers (.-value row))))
            (when (pos? (.-length failures))
              (throw (js/Error. (str "Docker panel worker failed: " (.join failures "; ")))))
            (let [min-stopped (apply js/Math.min (.map producers (fn [r] (.-stopped r))))
                  max-started (apply js/Math.max (.map producers (fn [r] (.-started r))))
                  overlap (- min-stopped max-started)]
              (when (<= overlap 0)
                (throw (js/Error. (str "panel Docker containers did not overlap (overlap=" overlap "ms)"))))
              (let [score-path (.-score_path plan)
                    score-after (if (and (non-empty? score-path) (existsSync score-path))
                                  (file-sha score-path)
                                  nil)]
                (when-not (= score-after (.-score_sha256 plan))
                  (throw (js/Error. "score changed during Docker panel grading")))
                (let [manifest {:schema PANEL_VM_RUN
                                :source_commit (.-source_commit plan)
                                :candidate_sha256 (.-candidate_sha256 plan)
                                :original_score_sha256 (.-score_sha256 plan)
                                :allure_schema_sha256 (.-allure_schema_sha256 plan)
                                :plan_sha256 (.-plan_sha256 plan)
                                :image_digest image-digest
                                :worker_support_sha256 (file-sha (join (resolve here ".." "loyly-clj")
                                                                       "src" "loyly" "panel" "candidate.cljs"))
                                :parallel_overlap_ms overlap
                                :original_score_unchanged true
                                :score_state (if (.-score_sha256 plan) "filed" "pre-score")
                                :producers producers}]
                  (when (.-sha256 (.-bundle plan))
                    (aset manifest "worker_bundle_sha256" (.-sha256 (.-bundle plan))))
                  (writeFileSync (join out "manifest.json") (str (js/JSON.stringify manifest nil 2) "\n"))
                  (.write (.-stdout js/process)
                          (str (js/JSON.stringify
                                {:out out
                                 :image_digest image-digest
                                 :oci_image docker-image
                                 :parallel_overlap_ms overlap
                                 :workers (.map producers (fn [p] {:id (.-id p) :status (.-status p)}))})
                               "\n")))))))))))

(.catch (main)
        (fn [error]
          (.finally (cleanup-containers!)
                    (fn []
                      (.write (.-stderr js/process)
                              (str "docker-panel-run: "
                                   (if (instance? js/Error error) (.-message error) (str error))
                                   "\n"))
                      (.exit js/process 1)))))
