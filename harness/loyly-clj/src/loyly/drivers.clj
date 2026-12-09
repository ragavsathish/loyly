(ns loyly.drivers
  "Unified production cycle CLI: Pi durable live driver + minimal adapter core.

  Pure/local actions (Pi --check, driver-agnostic adapter candidate|decide|evidence|panel)
  run via shared .cljc modules (loyly.live-contract, loyly.adapters).
  Node async & @earendil-works/pi-durable actions delegate through loyly.node.cli via nbb.
  Agent-specific orchestration (Codex, Cursor, etc.) lives in skills/loyly-cycle/SKILL.md."
  (:require [babashka.cli :as cli]
            [babashka.fs :as fs]
            [babashka.pods :as pods]
            [babashka.process :as p]
            [clojure.string :as str]
            [loyly.adapters :as adapters]
            [loyly.allure :as allure]
            [loyly.cycle-oci :as cycle-oci]
            [loyly.digest :as d]
            [loyly.grading-room :as gr]
            [loyly.hjson :as hjson]
            [loyly.live-contract :as live]
            [loyly.measure-allure :as measure]
            [loyly.sandbox :as sandbox]))

(def PI-ACTIONS ["--check" "--run"])
(def SANDBOX-ACTIONS ["detect" "validate-compose" "plan" "run"])
(def GRADING-ROOM-ACTIONS ["prepare" "verify"])
(def CYCLE-OCI-ACTIONS
  ["plan" "build" "verify" "push" "deploy"
   "attach-provenance" "verify-provenance"
   "attach-infra-state" "verify-infra-state"
   "capture-transcript"
   "scan-secrets" "discover" "oras-attach" "push-referrers"])
(def MEASURE-ACTIONS ["list" "run" "summary" "diff" "pack" "unpack" "gate" "render"])

(defn- nbb-cmd [repo module args]
  (let [local (fs/path repo "harness" "loyly-clj" "node_modules" ".bin" "nbb")
        nbb (cond (fs/regular-file? local) (str local)
                  (fs/which "nbb") (str (fs/which "nbb")))]
    (into (if nbb [nbb "-m" module] ["npx" "--yes" "nbb" "-m" module]) args)))

(defn catalog
  "Closed description of the cycle driver and minimal skill-adapter surface."
  []
  {:schema "loyly.cycle-drivers.v1"
   :backend "loyly-clj"
   :runtime "cljc+cljs-node"
   :drivers
   [{:id "pi"
     :kind "durable-live"
     :backend "loyly-clj"
     :extension "harness/pi-durable/pi-extension.ts"
     :cljc-actions ["--check"]
     :cljs-node-actions ["--run" "panel-reassess" "worker" "builder-host" "export-replay" "render-allure" "blind-review"]
     :actions PI-ACTIONS
     :usage "loyly-clj cycle pi --check <live-run.json>\n  loyly-clj cycle pi --run <live-run.json>\n  loyly-clj panel-reassess --check|--run <reassess.json>"}
    {:id "adapter"
     :kind "skill-adapter"
     :skill "skills/loyly-cycle/SKILL.md"
     :backend "loyly-clj"
     :sandboxes sandbox/BACKENDS
     :cljc-actions adapters/ACTIONS
     :cljs-node-actions []
     :actions adapters/ACTIONS
     :usage "loyly-clj adapter candidate|decide|evidence|panel <input.json>\n  loyly-clj sandbox detect|plan|run [<spec.json>]"}]})

;; ---- Shared CLI helpers ----------------------------------------------------

(defn- die! [msg]
  (binding [*out* *err*] (println msg))
  (System/exit 2))

(defn- with-cli-errors [f]
  (try
    (f)
    (catch Exception e
      (binding [*out* *err*] (println (or (ex-message e) (str e))))
      1)))

(defn- require-file! [path msg]
  (when-not (and path (fs/regular-file? path)) (die! msg))
  (str (fs/absolutize path)))

(defn- read-json-file [path msg]
  (hjson/read-json (slurp (require-file! path msg) :encoding "UTF-8")))

(defn- emit-json! [data]
  (println (hjson/compact-json data))
  0)

(defn- snake->kebab-map [m]
  (into {}
        (map (fn [[k v]]
               [(keyword (str/replace (if (keyword? k) (name k) (str k)) "_" "-")) v]))
        m))

(defn- resolve-repo [root]
  (let [root (str (fs/absolutize (or root ".")))]
    (cond
      (fs/directory? (fs/path root "harness" "pi-durable")) root
      (fs/directory? (fs/path root ".." ".." "harness" "pi-durable"))
      (str (fs/absolutize (fs/path root ".." "..")))
      :else (die! (str "not a Löyly repo root (missing harness/pi-durable): " root)))))

(defn- run-cljs-node!
  "Delegate to ClojureScript Node wrapper (nbb -m loyly.node.cli ...)."
  [{:keys [repo args]}]
  (:exit @(p/process (nbb-cmd repo "loyly.node.cli" args)
                     {:dir (str (fs/path repo "harness" "loyly-clj"))
                      :env (into {} (System/getenv))
                      :in :inherit :out :inherit :err :inherit})))

(defn- exec-checked!
  ([cmd] (exec-checked! cmd nil))
  ([cmd dir]
   (let [res @(p/process cmd (cond-> {:out :string :err :string} dir (assoc :dir dir)))]
     (when-not (zero? (:exit res))
       (throw (ex-info (str (first cmd) " failed: " (str/trim (str (:err res) " " (:out res))))
                       {:cmd cmd :exit (:exit res)})))
     (str/trim (:out res)))))

(def ^:private sqlite-pod-fns
  (delay
    (let [pod-bin (or (when-let [p (fs/which "pod-babashka-go-sqlite3")] (str p))
                      (let [local (fs/path (fs/home) ".local" "bin" "pod-babashka-go-sqlite3")]
                        (when (fs/regular-file? local) (str local))))]
      (when pod-bin
        (pods/load-pod [pod-bin])
        {:execute! (requiring-resolve 'pod.babashka.go-sqlite3/execute!)
         :query (requiring-resolve 'pod.babashka.go-sqlite3/query)}))))

(defn- pod-check-integrity! [{:keys [query]} db-path]
  (let [rows (query db-path ["PRAGMA integrity_check"])
        val0 (some-> rows first vals first)]
    (when-not (= "ok" val0)
      (throw (ex-info (str "SQLite integrity_check failed: " (pr-str rows)) {:db db-path})))))

(defn- exec-sqlite-cljs! [repo action & args]
  (if-let [{:keys [execute!] :as pod} @sqlite-pod-fns]
    (case action
      "vacuum"
      (let [[src dst] args]
        (pod-check-integrity! pod src)
        (execute! src ["VACUUM INTO ?" dst])
        (pod-check-integrity! pod dst))

      "capture"
      (let [[db-path sid role harness ev sha lines bytes at tx-file] args
            body (slurp tx-file :encoding "UTF-8")]
        (execute! db-path ["PRAGMA journal_mode=WAL"])
        (execute! db-path ["PRAGMA busy_timeout=5000"])
        (execute! db-path
                  ["CREATE TABLE IF NOT EXISTS transcripts (
                      session_id TEXT NOT NULL, role TEXT NOT NULL, harness TEXT NOT NULL,
                      last_event TEXT NOT NULL, sha256 TEXT NOT NULL, line_count INTEGER NOT NULL,
                      byte_size INTEGER NOT NULL, captured_at TEXT NOT NULL, transcript_jsonl TEXT NOT NULL,
                      PRIMARY KEY (session_id, role))"])
        (execute! db-path
                  ["CREATE TABLE IF NOT EXISTS capture_events (
                      id INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT NOT NULL, role TEXT NOT NULL,
                      harness TEXT NOT NULL, event TEXT NOT NULL, sha256 TEXT NOT NULL,
                      line_count INTEGER NOT NULL, captured_at TEXT NOT NULL)"])
        (execute! db-path
                  ["INSERT INTO transcripts(session_id,role,harness,last_event,sha256,line_count,byte_size,captured_at,transcript_jsonl)
                    VALUES(?,?,?,?,?,?,?,?,?) ON CONFLICT(session_id,role) DO UPDATE SET
                    harness=excluded.harness, last_event=excluded.last_event, sha256=excluded.sha256,
                    line_count=excluded.line_count, byte_size=excluded.byte_size,
                    captured_at=excluded.captured_at, transcript_jsonl=excluded.transcript_jsonl"
                   sid role harness ev sha (Long/parseLong (str lines)) (Long/parseLong (str bytes)) at body])
        (execute! db-path
                  ["INSERT INTO capture_events(session_id,role,harness,event,sha256,line_count,captured_at)
                    VALUES(?,?,?,?,?,?,?)"
                   sid role harness ev sha (Long/parseLong (str lines)) at])))
    (exec-checked! (nbb-cmd repo "loyly.node.sqlite" (into [action] args))
                   (str (fs/path repo "harness" "loyly-clj")))))

;; ---- Subcommand handlers ---------------------------------------------------

(defn- invoke-sandbox-cljc! [{:keys [repo action args]}]
  (let [[input service] args]
    (with-cli-errors
      #(case action
         "detect" (emit-json! (sandbox/detect-backends))
         "validate-compose"
         (emit-json! (sandbox/inspect-compose
                      (require-file! input "usage: loyly-clj sandbox validate-compose <compose.yml> [<service>]")
                      service))
         "plan"
         (emit-json! (sandbox/build-command
                      (merge {"repo" repo} (read-json-file input "usage: loyly-clj sandbox plan <spec.json>"))))
         "run"
         (let [res (sandbox/exec! (merge {"repo" repo} (read-json-file input "usage: loyly-clj sandbox run <spec.json>")))]
           (when (seq (:out res)) (print (:out res)) (flush))
           (when (seq (:err res)) (binding [*out* *err*] (print (:err res)) (flush)))
           (:exit res))
         (die! (str "sandbox actions: " (str/join "|" SANDBOX-ACTIONS)))))))

(defn- invoke-grading-room-cljc! [{:keys [repo action args]}]
  (with-cli-errors
    #(case action
       "prepare"
       (let [[cand-room checklist-file out-dir source-room] args]
         (when-not (and cand-room checklist-file out-dir)
           (die! "usage: loyly-clj grading-room prepare <candidate-room> <checklist.json> <out-dir> [<source-room>]"))
         (let [cand-abs (str (fs/absolutize cand-room))
               cl-abs (str (fs/absolutize checklist-file))
               schema-abs (str (fs/path repo "harness" "pi-durable" "allure-lifecycle-result.schema.json"))]
           (emit-json! (gr/prepare-grading-room
                        {:source-room (str (fs/absolutize (or source-room cand-room)))
                         :candidate-room cand-abs :checklist-file cl-abs :schema-file schema-abs
                         :out (str (fs/absolutize out-dir))
                         :candidate-sha256 (gr/candidate-digest cand-abs)
                         :checklist-sha256 (d/file-sha256 cl-abs)
                         :schema-sha256 (d/file-sha256 schema-abs)}))))
       "verify"
       (let [[room-dir] args]
         (when-not room-dir (die! "usage: loyly-clj grading-room verify <grading-room>"))
         (let [room-abs (str (fs/absolutize room-dir))
               rcpt (hjson/read-json (slurp (str (fs/path room-abs ".grading-room.json")) :encoding "UTF-8"))]
           (emit-json! (gr/verify-grading-room
                        {:out room-abs
                         :candidate-sha256 (get rcpt "candidateSha256")
                         :checklist-sha256 (get rcpt "checklistSha256")
                         :schema-sha256 (get rcpt "schemaSha256")
                         :project (or (get rcpt "project") "loyly")
                         :blind-review (if (contains? rcpt "blindReview") (get rcpt "blindReview") true)}))))
       (die! (str "grading-room actions: " (str/join "|" GRADING-ROOM-ACTIONS))))))

(defn- oci-spec-from-file [path usage]
  (let [m (snake->kebab-map (read-json-file path usage))]
    (assoc m :user (or (:user m) "node") :port (or (:port m) 8901))))

(defn- write-oci-receipt! [repo cycle receipt]
  (let [oci-file (str (fs/path repo "harness" "cycles" cycle "oci.json"))]
    (hjson/spit-utf8 oci-file (str (hjson/compact-json receipt) "\n"))
    receipt))

(defn- capture-transcript! [repo args]
  (let [opts (cli/parse-opts args {:restrict [:scratch :file :role :session-id :harness :event :cwd]})
        stdin-text (when (and (nil? (:file opts)) (nil? (System/console)))
                     (let [s (slurp *in*)] (when-not (str/blank? s) s)))
        norm0 (cycle-oci/normalize-hook-payload (if stdin-text (hjson/read-json stdin-text) {}))
        norm {:transcript-path (or (:file opts) (:transcript-path norm0))
              :session-id (or (:session-id opts) (:session-id norm0))
              :harness (or (:harness opts) (:harness norm0))
              :role (or (:role opts) (:role norm0))
              :event (or (:event opts) (:event norm0))
              :cwd (or (:cwd opts) (:cwd norm0) repo)}
        scratch (cycle-oci/resolve-active-cycle-scratch
                 {:scratch (:scratch opts) :cwd (:cwd norm) :env-map (into {} (System/getenv))})]
    (cond
      (nil? scratch)
      (emit-json! {"captured" false "reason" "no-active-cycle"})

      (or (nil? (:transcript-path norm)) (not (fs/regular-file? (:transcript-path norm))))
      (emit-json! {"captured" false "reason" "missing-transcript" "session_id" (:session-id norm)})

      :else
      (let [{redacted :text scanner :scanner gl-redactions :gitleaks-redactions}
            (cycle-oci/gitleaks-redact-text
             (slurp (:transcript-path norm) :encoding "UTF-8")
             {:home-dir (System/getProperty "user.home")
              :repo-dir (str (fs/absolutize repo))
              :scratch-dir (str (fs/absolutize scratch))})
            sha (d/sha256-string redacted)
            line-count (if (str/blank? redacted) 0 (count (str/split-lines redacted)))
            byte-size (count (.getBytes redacted "UTF-8"))
            captured-at (str (java.time.Instant/now))
            tx-dir (str (fs/path scratch "transcripts"))
            tx-file (str (fs/path tx-dir (str (:role norm) "-" (:session-id norm) ".jsonl")))
            tmp-file (str tx-file ".tmp." (System/nanoTime))
            db-path (str (fs/path scratch "cycle-transcripts.sqlite"))]
        (fs/create-dirs tx-dir)
        (hjson/spit-utf8 tmp-file redacted)
        (fs/move tmp-file tx-file {:replace-existing true})
        (exec-sqlite-cljs! repo "capture"
                           db-path (:session-id norm) (:role norm) (:harness norm)
                           (:event norm) sha (str line-count) (str byte-size)
                           captured-at tx-file)
        (emit-json! (array-map "captured" true "session_id" (:session-id norm)
                               "role" (:role norm) "harness" (:harness norm)
                               "event" (:event norm) "sha256" sha
                               "line_count" line-count "byte_size" byte-size
                               "secret_scanner" scanner "gitleaks_redactions" gl-redactions
                               "transcript_file" tx-file "sqlite" db-path))))))

(defn- attach-infra-state!
  "Snapshot/redact infra state, attach OCI 1.1 referrer layer, optionally emit Allure evidence and update oci.json."
  [repo raw]
  (let [cycle (get raw "cycle")
        receipt (when cycle (cycle-oci/verify-filed-receipt repo cycle))
        {:strs [layout_dir engine state_file stack slice allure_out_dir]} raw
        redact? (if (contains? raw "redact") (boolean (get raw "redact")) true)
        _ (when-not (and layout_dir engine state_file (fs/regular-file? state_file))
            (throw (ex-info "attach-infra-state requires layout_dir, engine, and existing state_file" {})))
        eng-meta (get cycle-oci/INFRA-STATE-ENGINES (str/lower-case (str engine)))
        _ (when-not eng-meta
            (throw (ex-info (str "unsupported infra engine: " engine) {:engine engine})))
        snap-dir (str (fs/create-temp-dir {:prefix "loyly-infra-state-"}))]
    (try
      (let [[prepared-file snap-method]
            (case (:format eng-meta)
              :sqlite
              (let [dst (str (fs/path snap-dir (:title eng-meta)))]
                (exec-sqlite-cljs! repo "vacuum" (str (fs/absolutize state_file)) dst)
                [dst "VACUUM INTO"])
              :json
              (if redact?
                (let [dst (str (fs/path snap-dir (:title eng-meta)))
                      parsed (hjson/read-json (slurp state_file :encoding "UTF-8"))
                      clean (cycle-oci/redact-infra-state-json
                             parsed
                             {:home-dir (System/getProperty "user.home")
                              :repo-dir (str (fs/absolutize repo))})]
                  (hjson/spit-utf8 dst (str (hjson/compact-json clean) "\n"))
                  [dst "redacted-json"])
                [(str (fs/absolutize state_file)) "direct"])
              [(str (fs/absolutize state_file)) "direct"])
            merged (merge (snake->kebab-map (or receipt {})) (snake->kebab-map raw))
            attached (cycle-oci/write-infra-state-layout!
                      {:layout-dir layout_dir
                       :engine engine
                       :stack stack
                       :cycle (or cycle (:cycle merged))
                       :slice (or slice (:slice merged))
                       :subject-digest (or (:subject-digest merged) (:image-digest merged) (:image-id merged))
                       :subject-size (or (:subject-size merged) (:image-size-bytes merged) 1)
                       :state-file prepared-file
                       :redacted (and redact? (= :json (:format eng-meta)))
                       :snapshot-method snap-method
                       :summary (get raw "summary")})
            verified (cycle-oci/verify-infra-state-layout layout_dir)
            allure-res (when allure_out_dir
                         (measure/emit-infra-state-allure!
                          allure_out_dir
                          {:cycle (or cycle (:cycle merged))
                           :slice (or slice (:slice merged))
                           :attached attached
                           :summary (get raw "summary")}))]
        (when (and (true? (get raw "update_receipt")) receipt cycle)
          (write-oci-receipt!
           repo cycle
           (cycle-oci/validate-receipt
            (assoc receipt
                   "infra_state_manifest_digest" (get attached "infra_state_manifest_digest")
                   "infra_state_sha256" (get attached "infra_state_sha256")))))
        (cond-> (merge attached verified)
          allure-res (assoc "allure_result_uuid" (get allure-res "uuid")
                            "allure_out_dir" (str (fs/absolutize allure_out_dir)))))
      (finally (fs/delete-tree snap-dir)))))

(defn- invoke-cycle-oci-deploy!
  [repo sub spec-file]
  (let [spec-abs (require-file! spec-file "missing deploy spec JSON")
        raw (hjson/read-json (slurp spec-abs :encoding "UTF-8"))
        stack-script (str (fs/path repo "harness" "deploy" "cycle-stack.ts"))
        auto-attach? (and (= "up" sub) (some? (get raw "layout_dir")))
        tmp-dir (when auto-attach? (str (fs/create-temp-dir {:prefix "loyly-deploy-spec-"})))]
    (try
      (let [export-out (when auto-attach?
                         (or (get raw "export_state_out")
                             (str (fs/path (or (get raw "state_dir") tmp-dir) "pulumi-export.json"))))
            effective-spec (if auto-attach?
                             (let [p (str (fs/path tmp-dir "deploy-spec.json"))]
                               (hjson/spit-utf8 p (hjson/compact-json (assoc raw "export_state_out" export-out)))
                               p)
                             spec-abs)
            cmd (if (= "check" sub)
                  ["node" stack-script "--mode" "deploy" "--spec" effective-spec "--check-policy"]
                  ["node" stack-script "--mode" "deploy" "--action" sub "--spec" effective-spec])
            out (exec-checked! cmd)]
        (if auto-attach?
          (let [deploy-res (hjson/read-json out)
                state-file (or (get deploy-res "stateFile") export-out)
                infra-res (attach-infra-state!
                           repo
                           (cond-> {"layout_dir" (get raw "layout_dir")
                                    "engine" (or (get raw "infra_engine") "pulumi")
                                    "state_file" state-file
                                    "stack" (or (get raw "stack") (get deploy-res "stack"))
                                    "summary" (get deploy-res "resourceChanges")}
                             (get raw "cycle") (assoc "cycle" (get raw "cycle"))
                             (get raw "slice") (assoc "slice" (get raw "slice"))
                             (get raw "allure_out_dir") (assoc "allure_out_dir" (get raw "allure_out_dir"))
                             (contains? raw "redact") (assoc "redact" (get raw "redact"))
                             (contains? raw "update_receipt") (assoc "update_receipt" (get raw "update_receipt"))))]
            (emit-json! (assoc deploy-res "infra_state" infra-res)))
          (do (println out) 0)))
      (finally (when tmp-dir (fs/delete-tree tmp-dir))))))

(defn- invoke-cycle-oci-cljc! [{:keys [repo action args]}]
  (with-cli-errors
    #(case action
       "plan"
       (do (print (cycle-oci/render-dockerfile
                   (oci-spec-from-file (first args) "usage: loyly-clj cycle-oci plan <spec.json>")))
           0)

       "build"
       (let [spec (oci-spec-from-file (first args) "usage: loyly-clj cycle-oci build <spec.json>")
             staged (cycle-oci/validate-cycle-dir (:cycle-dir spec))
             _ (when-not (= (:checklist-sha256 staged) (:checklist-sha256 spec))
                 (throw (ex-info "staged /cycle checklist.json differs from spec checklist_sha256" {})))
             _ (when-not (= (:scores-sha256 staged) (:scores-sha256 spec))
                 (throw (ex-info "staged /cycle scores.json differs from spec scores_sha256" {})))
             df (cycle-oci/render-dockerfile spec)
             ctx (str (fs/create-temp-dir {:prefix "loyly-oci-ctx-"}))
             pulumi? (= "pulumi" (:engine spec))]
         (try
           (fs/copy-tree (:app-dir spec) (fs/path ctx "app"))
           (fs/copy-tree (:cycle-dir spec) (fs/path ctx "cycle"))
           (spit (str (fs/path ctx "Dockerfile")) df :encoding "UTF-8")
           (if pulumi?
             (let [build-spec (str (fs/path ctx "pulumi-build.json"))
                   stack-script (str (fs/path repo "harness" "deploy" "cycle-stack.ts"))]
               (hjson/spit-utf8
                build-spec
                (hjson/compact-json
                 (cond-> {"stack" (str "oci-build-cycle-" (:cycle spec))
                          "state_dir" (or (:state-dir spec) (str (fs/path ctx "pulumi-state")))
                          "context_dir" ctx
                          "image" (:image spec)
                          "push" false}
                   (:tar-out spec) (assoc "tar_out" (:tar-out spec)))))
               (exec-checked! ["node" stack-script "--mode" "build-oci" "--action" "up" "--spec" build-spec]))
             (exec-checked! ["docker" "build" "-q" "-t" (:image spec) ctx]))
           (let [img-id (exec-checked! ["docker" "image" "inspect" (:image spec) "--format" "{{.Id}}"])
                 img-size (Long/parseLong (exec-checked! ["docker" "image" "inspect" (:image spec) "--format" "{{.Size}}"]))
                 tar-sha (when-let [t (:tar-out spec)]
                           (when-not (and pulumi? (fs/regular-file? t))
                             (exec-checked! ["docker" "save" (:image spec) "-o" t]))
                           (d/file-sha256 t))
                 receipt (cycle-oci/validate-receipt
                          (cond-> (array-map "schema" cycle-oci/SCHEMA "cycle" (:cycle spec)
                                             "slice" (:slice spec) "image" (:image spec)
                                             "image_id" img-id "image_size_bytes" img-size
                                             "source_commit" (:source-commit spec)
                                             "candidate_sha256" (:candidate-sha256 spec)
                                             "checklist_sha256" (:checklist-sha256 spec)
                                             "scores_sha256" (:scores-sha256 spec)
                                             "score" (:score spec) "panel_outcome" (:panel-outcome spec)
                                             "pushed" false)
                            tar-sha (assoc "oci_archive_sha256" tar-sha)))]
             (emit-json! (write-oci-receipt! repo (:cycle spec) receipt)))
           (finally (fs/delete-tree ctx))))

       "deploy"
       (let [[sub spec-file] args]
         (when-not (and (#{"check" "preview" "up" "destroy" "outputs"} sub) spec-file)
           (die! "usage: loyly-clj cycle-oci deploy check|preview|up|destroy|outputs <spec.json>"))
         (invoke-cycle-oci-deploy! repo sub spec-file))

       "verify"
       (let [[cycle] args]
         (when-not cycle (die! "usage: loyly-clj cycle-oci verify <CC>"))
         (emit-json! (cycle-oci/verify-filed-receipt repo cycle)))

       "push"
       (let [[cycle] args]
         (when-not cycle (die! "usage: loyly-clj cycle-oci push <CC>"))
         (let [receipt (cycle-oci/verify-filed-receipt repo cycle)
               out (exec-checked! ["docker" "push" (get receipt "image")])
               digest (second (re-find #"digest:\s*(sha256:[0-9a-f]{64})" out))]
           (when-not digest
             (throw (ex-info "docker push succeeded without reporting a sha256 digest" {:out out})))
           (emit-json! (write-oci-receipt!
                        repo cycle
                        (cycle-oci/validate-receipt (assoc receipt "pushed" true "image_digest" digest))))))

       "attach-provenance"
       (let [raw (read-json-file (first args) "usage: loyly-clj cycle-oci attach-provenance <spec.json>")
             cycle (get raw "cycle")
             receipt (when cycle (cycle-oci/verify-filed-receipt repo cycle))
             {:strs [layout_dir cycle_sqlite session_sqlite]} raw
             _ (when-not (and layout_dir cycle_sqlite (fs/regular-file? cycle_sqlite))
                 (throw (ex-info "attach-provenance requires layout_dir and existing cycle_sqlite" {})))
             _ (when (and session_sqlite (not (fs/regular-file? session_sqlite)))
                 (throw (ex-info (str "session_sqlite not found: " session_sqlite) {})))
             snap-dir (str (fs/create-temp-dir {:prefix "loyly-sqlite-snap-"}))
             vacuum! (fn [src dst]
                       (exec-sqlite-cljs! repo "vacuum" (str (fs/absolutize src)) dst)
                       dst)]
         (try
           (let [audit-snap (vacuum! cycle_sqlite (str (fs/path snap-dir "cycle-audit.sqlite")))
                 session-snap (when session_sqlite
                                (vacuum! session_sqlite (str (fs/path snap-dir "session-lineage.sqlite"))))
                 merged (merge (snake->kebab-map (or receipt {})) (snake->kebab-map raw))
                 attached (cycle-oci/write-provenance-layout!
                           (cond-> (assoc merged
                                          :layout-dir layout_dir
                                          :subject-digest (or (:subject-digest merged) (:image-digest merged) (:image-id merged))
                                          :subject-size (or (:subject-size merged) (:image-size-bytes merged) 1)
                                          :cycle-sqlite audit-snap)
                             session-snap (assoc :session-sqlite session-snap)))
                 verified (cycle-oci/verify-provenance-layout layout_dir)]
             (when (and (true? (get raw "update_receipt")) receipt cycle)
               (write-oci-receipt!
                repo cycle
                (cycle-oci/validate-receipt
                 (cond-> (assoc receipt
                                "provenance_manifest_digest" (get attached "provenance_manifest_digest")
                                "pi_audit_sqlite_sha256" (get attached "pi_audit_sqlite_sha256"))
                   (get attached "pi_session_sqlite_sha256")
                   (assoc "pi_session_sqlite_sha256" (get attached "pi_session_sqlite_sha256"))))))
             (emit-json! (merge attached verified)))
           (finally (fs/delete-tree snap-dir))))

       "verify-provenance"
       (let [require-sessions? (boolean (some #{"--require-sessions"} args))
             layout-dir (first (remove #{"--require-sessions"} args))]
         (when-not layout-dir (die! "usage: loyly-clj cycle-oci verify-provenance [--require-sessions] <layout-dir>"))
         (emit-json! (cycle-oci/verify-provenance-layout layout-dir {:require-sessions? require-sessions?})))

       "attach-infra-state"
       (emit-json! (attach-infra-state!
                    repo
                    (read-json-file (first args) "usage: loyly-clj cycle-oci attach-infra-state <spec.json>")))

       "verify-infra-state"
       (let [[layout-dir] args]
         (when-not layout-dir (die! "usage: loyly-clj cycle-oci verify-infra-state <layout-dir>"))
         (emit-json! (cycle-oci/verify-infra-state-layout layout-dir)))

       "capture-transcript"
       (capture-transcript! repo args)

       "scan-secrets"
       (let [[target] args]
         (when-not target (die! "usage: loyly-clj cycle-oci scan-secrets <file>"))
         (let [res (cycle-oci/gitleaks-scan-text (slurp (require-file! target (str "missing file: " target)) :encoding "UTF-8"))]
           (println (hjson/compact-json (update res "findings" (fn [fs] (mapv (fn [f] (dissoc f "secret")) fs)))))
           (if (get res "clean") 0 1)))

       "discover"
       (let [{:keys [opts] pos :args}
             (cli/parse-args args {:coerce {:oci-layout :boolean :artifact-type :string}})]
         (when-not (first pos)
           (die! "usage: loyly-clj cycle-oci discover [--oci-layout] [--artifact-type <type>] <target>"))
         (emit-json! (cycle-oci/oras-discover {:target (first pos)
                                               :oci-layout? (boolean (:oci-layout opts))
                                               :artifact-type (:artifact-type opts)})))

       "oras-attach"
       (let [raw (read-json-file (first args) "usage: loyly-clj cycle-oci oras-attach <spec.json>")]
         (emit-json! (cycle-oci/oras-attach-layout!
                      {:layout-dir (get raw "layout_dir")
                       :subject (get raw "subject")
                       :artifact-type (get raw "artifact_type")
                       :annotations (get raw "annotations")
                       :files (get raw "files")})))

       "push-referrers"
       (let [[layout-ref target-ref] args]
         (when-not (and layout-ref target-ref)
           (die! "usage: loyly-clj cycle-oci push-referrers <layout-dir>:<ref> <target-ref>"))
         (emit-json! (cycle-oci/oras-push-referrers! {:layout-ref layout-ref :target-ref target-ref})))

       (die! (str "cycle-oci actions: " (str/join "|" CYCLE-OCI-ACTIONS))))))

(defn- invoke-measure-cljc! [{:keys [repo action args]}]
  (with-cli-errors
    #(case action
       "list"
       (emit-json! {"schema" measure/SCHEMA "default_profile" measure/DEFAULT-PROFILE
                    "lifecycles" (vec (sort measure/LIFECYCLES)) "profiles" measure/PROFILES
                    "by_lifecycle" measure/BY-LIFECYCLE "pre_build" measure/PRE-BUILD-CHECKS
                    "post_build" measure/POST-BUILD-CHECKS "all" measure/ALL-CHECKS})
       "run"
       (let [raw (snake->kebab-map (read-json-file (first args) "usage: loyly-clj measure run <spec.json>"))
             summary (measure/run-suite! (assoc raw
                                                :repo (or (:repo raw) repo)
                                                :target-image (boolean (:target-image raw))))]
         (println (hjson/compact-json summary))
         (if (zero? (get summary "failed")) 0 1))
       "summary"
       (do (when (empty? args) (die! "usage: loyly-clj measure summary <allure-results-dir> [<dir2> ...]"))
           (let [sum (measure/summarize-dirs args)]
             (println (hjson/compact-json sum))
             (if (and (= (get sum "total") (get sum "schema_valid"))
                      (zero? (get sum "missing_attachments")))
               0 1)))
       "diff"
       (let [[base-dir curr-dir] args]
         (when-not (and base-dir curr-dir)
           (die! "usage: loyly-clj measure diff <baseline-allure-dir> <current-allure-dir>"))
         (emit-json! (measure/diff-summaries (measure/summarize-dirs [base-dir])
                                             (measure/summarize-dirs [curr-dir]))))
       "pack"
       (let [[results-dir out-zip] args]
         (when-not (and results-dir out-zip)
           (die! "usage: loyly-clj measure pack <allure-results-dir> <out.zip>"))
         (emit-json! (allure/pack-results! {:pi-durable (str (fs/path repo "harness" "pi-durable"))
                                            :results-dir results-dir
                                            :out-zip out-zip})))
       "unpack"
       (let [[out-dir & archives] args]
         (when-not (and out-dir (seq archives))
           (die! "usage: loyly-clj measure unpack <out-dir> <archive.zip> [<archive2.zip> ...]"))
         (emit-json! (allure/unpack-results! {:pi-durable (str (fs/path repo "harness" "pi-durable"))
                                              :archives archives
                                              :out-dir out-dir})))
       "gate"
       (let [{:keys [opts] dirs :args}
             (cli/parse-args args {:coerce {:max-failures :long :min-tests-count :long :success-rate :double}})]
         (when (empty? dirs)
           (die! "usage: loyly-clj measure gate [--max-failures N] [--min-tests-count N] [--success-rate R] <dir1> [<dir2> ...]"))
         (let [res (allure/run-quality-gate!
                    (merge {:pi-durable (str (fs/path repo "harness" "pi-durable"))
                            :result-dirs dirs}
                           opts))]
           (println (hjson/compact-json res))
           (if (get res "passed") 0 1)))
       "render"
       (let [{:keys [opts] dirs :args}
             (cli/parse-args args {:coerce {:quality-gate :boolean}})]
         (when (or (empty? dirs) (nil? (:out opts)))
           (die! "usage: loyly-clj measure render --out <report-dir> [--receipt-dir <dir>] [--oci-receipt <file>] [--scores-file <file>] [--history-path <file>] [--name <title>] [--quality-gate] <dir1> [<dir2> ...]"))
         (let [res (allure/generate-report!
                    {:pi-durable (str (fs/path repo "harness" "pi-durable"))
                     :result-dirs dirs
                     :out (:out opts)
                     :receipt-dir (:receipt-dir opts)
                     :oci-receipt (:oci-receipt opts)
                     :scores-file (:scores-file opts)
                     :history-path (:history-path opts)
                     :report-name (:name opts)
                     :quality-gate? (boolean (:quality-gate opts))})]
           (emit-json! {"schema" "loyly.allure-render.v1"
                        "out" (:out res)
                        "summary_file" (:summary-file res)
                        "agent_dir" (:agent-dir res)
                        "receipt_file" (:receipt-file res)
                        "stats" (:stats res)})))
       (die! (str "measure actions: " (str/join "|" MEASURE-ACTIONS))))))

(defn invoke!
  "Dispatch to pi, adapter, sandbox, grading-room, cycle-oci, or measure. Returns process exit code."
  [{:keys [driver action args root]}]
  (let [repo (resolve-repo root)]
    (case (keyword driver)
      :pi
      (let [[contract] args]
        (when-not contract (die! "usage: loyly-clj cycle pi --check|--run <live-run.json>"))
        (case action
          "--check" (with-cli-errors
                      #(do (live/check-live-run (read-json-file contract (str "missing live-run contract: " contract))
                                                :root repo
                                                :pi-durable (str (fs/path repo "harness" "pi-durable")))
                           (println "pinned cycle contract verified")
                           0))
          "--run" (run-cljs-node! {:repo repo :args ["cycle" "pi" "--run" (str (fs/absolutize contract)) "--root" repo]})
          (die! (str "pi actions: " (str/join "|" PI-ACTIONS)))))

      :adapter
      (let [[input] args]
        (when-not (some #{action} adapters/ACTIONS)
          (die! (str "adapter actions: " (str/join "|" adapters/ACTIONS))))
        (when-not input (die! "usage: loyly-clj adapter candidate|decide|evidence|panel <input.json>"))
        (with-cli-errors
          #(emit-json! (adapters/dispatch action (require-file! input (str "missing input JSON: " input))))))

      :sandbox (invoke-sandbox-cljc! {:repo repo :action action :args args})
      :grading-room (invoke-grading-room-cljc! {:repo repo :action action :args args})
      :cycle-oci (invoke-cycle-oci-cljc! {:repo repo :action action :args args})
      :measure (invoke-measure-cljc! {:repo repo :action action :args args})
      (die! (str "unknown driver: " driver " (expected pi|adapter|sandbox|grading-room|cycle-oci|measure)")))))

(defn- print-help []
  (binding [*out* *err*]
    (println (str "usage:\n"
                  "  loyly-clj cycle list\n"
                  "  loyly-clj cycle pi --check|--run <live-run.json>\n"
                  "  loyly-clj adapter candidate|decide|evidence|panel <input.json>\n"
                  "  loyly-clj grading-room prepare|verify <args...>\n"
                  "  loyly-clj cycle-oci plan|build|verify|push|deploy|attach-provenance|verify-provenance|attach-infra-state|verify-infra-state|capture-transcript <arg>\n"
                  "  loyly-clj measure list|run|summary|diff|pack|unpack|gate|render [<args...>]\n"
                  "  loyly-clj sandbox detect|validate-compose|plan|run [<file>]\n\n"
                  "All core/adapter/sandbox logic runs in shared .cljc; Pi --run delegates to loyly.node.cli (.cljs).\n"
                  "Agent-agnostic cycle workflow: skills/loyly-cycle/SKILL.md\n"
                  "Options: --root <repo>"))))

(defn- split-root-opts [argv]
  (loop [xs (vec argv) kept [] root nil help? false]
    (if-let [a (first xs)]
      (cond
        (= a "--root") (recur (nnext xs) kept (second xs) help?)
        (and (empty? kept) (#{"-h" "--help" "help"} a)) (recur (next xs) kept root true)
        :else (recur (next xs) (conj kept a) root help?))
      {:args kept :root root :help help?})))

(defn -main [& argv]
  (let [{:keys [args root help]} (split-root-opts argv)]
    (when (or help (empty? args)) (print-help) (System/exit (if help 0 2)))
    (let [[driver & more] args]
      (when (= driver "list") (emit-json! (catalog)) (System/exit 0))
      (when-not (#{"pi" "adapter" "sandbox" "grading-room" "cycle-oci" "measure"} driver)
        (print-help) (die! (str "unknown driver: " driver)))
      (when (empty? more) (print-help) (System/exit 2))
      (System/exit (or (invoke! {:driver driver :action (first more) :args (vec (rest more)) :root root}) 1)))))
