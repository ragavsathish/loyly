(ns loyly.drivers.cycle-oci
  "Cycle OCI packaging, deploy, provenance, infra-state, and transcript CLI handlers."
  (:require [babashka.cli :as cli]
            [babashka.fs :as fs]
            [clojure.string :as str]
            [loyly.cycle-oci :as cycle-oci]
            [loyly.digest :as d]
            [loyly.drivers.cli-util :as u]
            [loyly.hjson :as hjson]
            [loyly.oci.scanner :as oci-scan]
            [loyly.oci.scanner-rules :as scan-rules]))

(def ACTIONS
  ["plan" "build" "verify" "push" "deploy"
   "attach-provenance" "verify-provenance"
   "attach-infra-state" "verify-infra-state"
   "attach-study" "verify-study"
   "capture-transcript"
   "scan-secrets" "scan-oci" "discover" "oras-attach" "push-referrers"])

(defn- oci-spec-from-file [path usage]
  (let [m (u/snake->kebab-map (u/read-json-file path usage))]
    (assoc m :user (or (:user m) "node") :port (or (:port m) 8901))))

(defn- read-stdin-if-piped [opts]
  (when (and (nil? (:file opts)) (nil? (System/console)))
    (let [s (slurp *in*)]
      (when-not (str/blank? s) s))))

(defn- merge-capture-fields [opts norm0 repo]
  (-> {:transcript-path (:file opts) :session-id (:session-id opts)
       :harness (:harness opts) :role (:role opts)
       :event (:event opts) :cwd (:cwd opts)}
      (->> (into {} (filter (comp some? val))))
      (->> (merge norm0))
      (update :cwd #(or % repo))))

(defn- normalize-capture-opts [repo args]
  (let [opts (cli/parse-opts args {:restrict [:scratch :file :role :session-id :harness :event :cwd]})
        stdin-text (read-stdin-if-piped opts)
        norm0 (cycle-oci/normalize-hook-payload (if stdin-text (hjson/read-json stdin-text) {}))
        norm (merge-capture-fields opts norm0 repo)]
    {:norm norm
     :scratch (cycle-oci/resolve-active-cycle-scratch
               {:scratch (:scratch opts) :cwd (:cwd norm) :env-map (into {} (System/getenv))})}))

(defn- sqlite-quote [s]
  (str "'" (str/replace (str s) "'" "''") "'"))

(defn- sqlite-vacuum! [src dst]
  (fs/delete-if-exists dst)
  (u/exec-checked! ["sqlite3" (str (fs/absolutize src)) (str "VACUUM INTO " (sqlite-quote dst) ";")])
  dst)

(defn- sqlite-capture-transcript! [db-path {:keys [session-id role harness event sha line-count byte-size captured-at tx-file]}]
  (let [ddl (str "CREATE TABLE IF NOT EXISTS transcripts ("
                 "session_id TEXT PRIMARY KEY, role TEXT, harness TEXT, event TEXT, "
                 "sha256 TEXT, line_count INTEGER, byte_size INTEGER, captured_at TEXT, transcript_file TEXT);")
        vals [(sqlite-quote session-id) (sqlite-quote role) (sqlite-quote harness)
              (sqlite-quote event) (sqlite-quote sha) line-count byte-size
              (sqlite-quote captured-at) (sqlite-quote tx-file)]
        ins (str "INSERT OR REPLACE INTO transcripts VALUES (" (str/join ", " vals) ");")]
    (u/exec-checked! ["sqlite3" db-path (str ddl " " ins)])))

(defn- write-captured-transcript! [repo scratch norm]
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
    (sqlite-capture-transcript! db-path {:session-id (:session-id norm) :role (:role norm)
                                         :harness (:harness norm) :event (:event norm)
                                         :sha sha :line-count line-count :byte-size byte-size
                                         :captured-at captured-at :tx-file tx-file})
    (array-map "captured" true "session_id" (:session-id norm)
               "role" (:role norm) "harness" (:harness norm)
               "event" (:event norm) "sha256" sha
               "line_count" line-count "byte_size" byte-size
               "secret_scanner" scanner "gitleaks_redactions" gl-redactions
               "transcript_file" tx-file "sqlite" db-path)))

(defn- handle-capture-transcript [repo args]
  (let [{:keys [norm scratch]} (normalize-capture-opts repo args)]
    (cond
      (nil? scratch)
      (u/emit-json! {"captured" false "reason" "no-active-cycle"})

      (or (nil? (:transcript-path norm)) (not (fs/regular-file? (:transcript-path norm))))
      (u/emit-json! {"captured" false "reason" "missing-transcript" "session_id" (:session-id norm)})

      :else
      (u/emit-json! (write-captured-transcript! repo scratch norm)))))

(defn- prepare-infra-state-file! [repo snap-dir {:keys [eng-meta state-file redact?]}]
  (case (:format eng-meta)
    :sqlite
    (let [dst (str (fs/path snap-dir (:title eng-meta)))]
      (sqlite-vacuum! state-file dst)
      [dst "VACUUM INTO"])
    :json
    (if redact?
      (let [dst (str (fs/path snap-dir (:title eng-meta)))
            parsed (hjson/read-json (slurp state-file :encoding "UTF-8"))
            clean (cycle-oci/redact-infra-state-json
                   parsed {:home-dir (System/getProperty "user.home")
                           :repo-dir (str (fs/absolutize repo))})]
        (hjson/spit-utf8 dst (str (hjson/compact-json clean) "\n"))
        [dst "redacted-json"])
      [(str (fs/absolutize state-file)) "direct"])
    [(str (fs/absolutize state-file)) "direct"]))

(defn- validate-infra-inputs! [raw]
  (let [{:strs [layout_dir engine state_file]} raw
        eng-meta (get cycle-oci/INFRA-STATE-ENGINES (str/lower-case (str engine)))]
    (cond
      (not (and layout_dir engine state_file (fs/regular-file? state_file)))
      (throw (ex-info "attach-infra-state requires layout_dir, engine, and existing state_file" {}))
      (nil? eng-meta)
      (throw (ex-info (str "unsupported infra engine: " engine) {:engine engine}))
      :else eng-meta)))

(defn- maybe-update-infra-receipt! [repo raw receipt attached]
  (when (and (true? (get raw "update_receipt")) receipt (get raw "cycle"))
    (u/write-oci-receipt!
     repo (get raw "cycle")
     (cycle-oci/validate-receipt
      (assoc receipt
             "infra_state_manifest_digest" (get attached "infra_state_manifest_digest")
             "infra_state_sha256" (get attached "infra_state_sha256"))))))

(defn- subject-meta [merged]
  {:subject-digest (or (:subject-digest merged) (:image-digest merged) (:image-id merged))
   :subject-size (or (:subject-size merged) (:image-size-bytes merged) 1)})

(defn- build-infra-layout-opts [{:keys [raw receipt eng-meta prepared-file snap-method redact?]}]
  (let [merged (merge (u/snake->kebab-map (or receipt {})) (u/snake->kebab-map raw))]
    (merge (subject-meta merged)
           {:layout-dir (get raw "layout_dir") :engine (get raw "engine") :stack (get raw "stack")
            :cycle (:cycle merged) :slice (:slice merged)
            :state-file prepared-file :redacted (and redact? (= :json (:format eng-meta)))
            :snapshot-method snap-method :summary (get raw "summary")})))

(defn- emit-infra-allure-json! [out-dir {:keys [cycle slice attached summary]}]
  (fs/create-dirs out-dir)
  (let [uuid (str (java.util.UUID/randomUUID))
        att-src (str (java.util.UUID/randomUUID) "-attachment.json")
        now (System/currentTimeMillis)
        payload {"schema" "loyly.allure-infra-state-binding.v1"
                 "cycle" cycle "slice" slice "attached" attached "summary" summary}
        result {"uuid" uuid "name" (str "OCI 1.1 infra-state referrer attached for cycle " cycle)
                "status" "passed" "stage" "finished" "start" now "stop" now
                "labels" [{"name" "lifecycle" "value" "deploy"}
                          {"name" "technique" "value" "configuration"}
                          {"name" "tool" "value" "loyly-oci-supply-chain"}]
                "attachments" [{"name" "OCI infra-state binding" "source" att-src "type" "application/json"}]}]
    (spit (str (fs/path out-dir att-src)) (str (hjson/write payload) "\n") :encoding "UTF-8")
    (spit (str (fs/path out-dir (str uuid "-result.json"))) (str (hjson/write result) "\n") :encoding "UTF-8")
    result))

(defn- maybe-emit-infra-allure! [raw layout-opts attached]
  (when-let [out-dir (get raw "allure_out_dir")]
    (let [res (emit-infra-allure-json!
               out-dir {:cycle (:cycle layout-opts) :slice (:slice layout-opts)
                        :attached attached :summary (get raw "summary")})]
      {"allure_result_uuid" (get res "uuid")
       "allure_out_dir" (str (fs/absolutize out-dir))})))

(defn- attach-infra-state! [repo raw]
  (let [eng-meta (validate-infra-inputs! raw)
        receipt (some->> (get raw "cycle") (cycle-oci/verify-filed-receipt repo))
        redact? (get raw "redact" true)
        snap-dir (str (fs/create-temp-dir {:prefix "loyly-infra-state-"}))]
    (try
      (let [[prepared-file snap-method]
            (prepare-infra-state-file! repo snap-dir {:eng-meta eng-meta :state-file (get raw "state_file") :redact? redact?})
            layout-opts (build-infra-layout-opts {:raw raw :receipt receipt :eng-meta eng-meta
                                                  :prepared-file prepared-file :snap-method snap-method :redact? redact?})
            attached (cycle-oci/write-infra-state-layout! layout-opts)
            verified (cycle-oci/verify-infra-state-layout (get raw "layout_dir"))]
        (maybe-update-infra-receipt! repo raw receipt attached)
        (merge attached verified (maybe-emit-infra-allure! raw layout-opts attached)))
      (finally (fs/delete-tree snap-dir)))))

(defn- build-deploy-infra-req [raw deploy-res state-file]
  (merge {"layout_dir" (get raw "layout_dir")
          "engine" (or (get raw "infra_engine") "pulumi")
          "state_file" state-file
          "stack" (or (get raw "stack") (get deploy-res "stack"))
          "summary" (get deploy-res "resourceChanges")}
         (select-keys raw ["cycle" "slice" "allure_out_dir" "redact" "update_receipt"])))

(defn- deploy-stack-script [repo]
  (str (fs/path repo "plugins" "oci-supply-chain" "deploy" "cycle-stack.ts")))

(defn- run-deploy-cmd! [repo sub effective-spec]
  (let [stack-script (deploy-stack-script repo)
        cmd (if (= "check" sub)
              ["node" stack-script "--mode" "deploy" "--spec" effective-spec "--check-policy"]
              ["node" stack-script "--mode" "deploy" "--action" sub "--spec" effective-spec])]
    (u/exec-checked! cmd)))

(defn- run-deploy-with-attach! [repo raw]
  (let [tmp-dir (str (fs/create-temp-dir {:prefix "loyly-deploy-spec-"}))]
    (try
      (let [export-out (or (get raw "export_state_out")
                           (str (fs/path (or (get raw "state_dir") tmp-dir) "pulumi-export.json")))
            spec-p (str (fs/path tmp-dir "deploy-spec.json"))
            _ (hjson/spit-utf8 spec-p (hjson/compact-json (assoc raw "export_state_out" export-out)))
            deploy-res (hjson/read-json (run-deploy-cmd! repo "up" spec-p))
            infra-res (attach-infra-state! repo (build-deploy-infra-req raw deploy-res (or (get deploy-res "stateFile") export-out)))]
        (u/emit-json! (assoc deploy-res "infra_state" infra-res)))
      (finally (fs/delete-tree tmp-dir)))))

(defn- handle-deploy [repo [sub spec-file]]
  (when-not (and (#{"check" "preview" "up" "destroy" "outputs"} sub) spec-file)
    (u/die! "usage: loyly-clj cycle-oci deploy check|preview|up|destroy|outputs <spec.json>"))
  (let [spec-abs (u/require-file! spec-file "missing deploy spec JSON")
        raw (hjson/read-json (slurp spec-abs :encoding "UTF-8"))]
    (if (and (= "up" sub) (some? (get raw "layout_dir")))
      (run-deploy-with-attach! repo raw)
      (do (println (run-deploy-cmd! repo sub spec-abs)) 0))))

(defn- verify-staged-digests! [spec]
  (let [staged (cycle-oci/validate-cycle-dir (:cycle-dir spec))]
    (cond
      (not= (:checklist-sha256 staged) (:checklist-sha256 spec))
      (throw (ex-info "staged /cycle checklist.json differs from spec checklist_sha256" {}))
      (not= (:scores-sha256 staged) (:scores-sha256 spec))
      (throw (ex-info "staged /cycle scores.json differs from spec scores_sha256" {})))))

(defn- run-oci-image-build! [repo spec ctx]
  (if (= "pulumi" (:engine spec))
    (let [build-spec (str (fs/path ctx "pulumi-build.json"))
          stack-script (deploy-stack-script repo)]
      (hjson/spit-utf8
       build-spec
       (hjson/compact-json
        (cond-> {"stack" (str "oci-build-cycle-" (:cycle spec))
                 "state_dir" (or (:state-dir spec) (str (fs/path ctx "pulumi-state")))
                 "context_dir" ctx "image" (:image spec) "push" false}
          (:tar-out spec) (assoc "tar_out" (:tar-out spec)))))
      (u/exec-checked! ["node" stack-script "--mode" "build-oci" "--action" "up" "--spec" build-spec]))
    (u/exec-checked! ["docker" "build" "-q" "-t" (:image spec) ctx])))

(defn- export-oci-tar-sha [spec]
  (when-let [t (:tar-out spec)]
    (when-not (and (= "pulumi" (:engine spec)) (fs/regular-file? t))
      (u/exec-checked! ["docker" "save" (:image spec) "-o" t]))
    (d/file-sha256 t)))

(defn- handle-build [repo [spec-file]]
  (let [spec (oci-spec-from-file spec-file "usage: loyly-clj cycle-oci build <spec.json>")
        _ (verify-staged-digests! spec)
        ctx (str (fs/create-temp-dir {:prefix "loyly-oci-ctx-"}))]
    (try
      (fs/copy-tree (:app-dir spec) (fs/path ctx "app"))
      (fs/copy-tree (:cycle-dir spec) (fs/path ctx "cycle"))
      (spit (str (fs/path ctx "Dockerfile")) (cycle-oci/render-dockerfile spec) :encoding "UTF-8")
      (run-oci-image-build! repo spec ctx)
      (let [img-id (u/exec-checked! ["docker" "image" "inspect" (:image spec) "--format" "{{.Id}}"])
            img-size (Long/parseLong (u/exec-checked! ["docker" "image" "inspect" (:image spec) "--format" "{{.Size}}"]))
            tar-sha (export-oci-tar-sha spec)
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
        (u/emit-json! (u/write-oci-receipt! repo (:cycle spec) receipt)))
      (finally (fs/delete-tree ctx)))))

(defn- handle-push [repo [cycle]]
  (when-not cycle (u/die! "usage: loyly-clj cycle-oci push <CC>"))
  (let [receipt (cycle-oci/verify-filed-receipt repo cycle)
        out (u/exec-checked! ["docker" "push" (get receipt "image")])
        digest (second (re-find #"digest:\s*(sha256:[0-9a-f]{64})" out))]
    (when-not digest
      (throw (ex-info "docker push succeeded without reporting a sha256 digest" {:out out})))
    (u/emit-json! (u/write-oci-receipt!
                   repo cycle
                   (cycle-oci/validate-receipt (assoc receipt "pushed" true "image_digest" digest))))))

(defn- maybe-update-prov-receipt! [repo raw receipt attached]
  (when (and (true? (get raw "update_receipt")) receipt (get raw "cycle"))
    (u/write-oci-receipt!
     repo (get raw "cycle")
     (cycle-oci/validate-receipt
      (cond-> (assoc receipt
                     "provenance_manifest_digest" (get attached "provenance_manifest_digest")
                     "pi_audit_sqlite_sha256" (get attached "pi_audit_sqlite_sha256"))
        (get attached "pi_session_sqlite_sha256")
        (assoc "pi_session_sqlite_sha256" (get attached "pi_session_sqlite_sha256")))))))

(defn- validate-provenance-inputs! [{:strs [layout_dir cycle_sqlite session_sqlite]}]
  (cond
    (not (and layout_dir cycle_sqlite (fs/regular-file? cycle_sqlite)))
    (throw (ex-info "attach-provenance requires layout_dir and existing cycle_sqlite" {}))
    (and session_sqlite (not (fs/regular-file? session_sqlite)))
    (throw (ex-info (str "session_sqlite not found: " session_sqlite) {}))))

(defn- vacuum-sqlite! [_repo src dst]
  (sqlite-vacuum! src dst))

(defn- handle-attach-provenance [repo [spec-file]]
  (let [raw (u/read-json-file spec-file "usage: loyly-clj cycle-oci attach-provenance <spec.json>")
        _ (validate-provenance-inputs! raw)
        receipt (some->> (get raw "cycle") (cycle-oci/verify-filed-receipt repo))
        {:strs [layout_dir cycle_sqlite session_sqlite]} raw
        snap-dir (str (fs/create-temp-dir {:prefix "loyly-sqlite-snap-"}))]
    (try
      (let [audit-snap (vacuum-sqlite! repo cycle_sqlite (str (fs/path snap-dir "cycle-audit.sqlite")))
            session-snap (when session_sqlite
                           (vacuum-sqlite! repo session_sqlite (str (fs/path snap-dir "session-lineage.sqlite"))))
            merged (merge (u/snake->kebab-map (or receipt {})) (u/snake->kebab-map raw))
            attached (cycle-oci/write-provenance-layout!
                      (cond-> (merge merged (subject-meta merged)
                                     {:layout-dir layout_dir :cycle-sqlite audit-snap})
                        session-snap (assoc :session-sqlite session-snap)))
            verified (cycle-oci/verify-provenance-layout layout_dir)]
        (maybe-update-prov-receipt! repo raw receipt attached)
        (u/emit-json! (merge attached verified)))
      (finally (fs/delete-tree snap-dir)))))

(defn- handle-plan [_ [spec-file]]
  (print (cycle-oci/render-dockerfile (oci-spec-from-file spec-file "usage: loyly-clj cycle-oci plan <spec.json>")))
  0)

(defn- handle-verify [repo [cycle]]
  (when-not cycle (u/die! "usage: loyly-clj cycle-oci verify <CC>"))
  (u/emit-json! (cycle-oci/verify-filed-receipt repo cycle)))

(defn- handle-verify-provenance [_ args]
  (let [require-sessions? (boolean (some #{"--require-sessions"} args))
        layout-dir (first (remove #{"--require-sessions"} args))]
    (when-not layout-dir (u/die! "usage: loyly-clj cycle-oci verify-provenance [--require-sessions] <layout-dir>"))
    (u/emit-json! (cycle-oci/verify-provenance-layout layout-dir {:require-sessions? require-sessions?}))))

(defn- handle-attach-infra-state [repo [spec-file]]
  (u/emit-json! (attach-infra-state!
                 repo (u/read-json-file spec-file "usage: loyly-clj cycle-oci attach-infra-state <spec.json>"))))

(defn- handle-verify-infra-state [_ [layout-dir]]
  (when-not layout-dir (u/die! "usage: loyly-clj cycle-oci verify-infra-state <layout-dir>"))
  (u/emit-json! (cycle-oci/verify-infra-state-layout layout-dir)))

(defn- handle-attach-study [repo [spec-file]]
  (let [raw (u/read-json-file spec-file "usage: loyly-clj cycle-oci attach-study <spec.json>")
        receipt (some->> (get raw "cycle") (cycle-oci/verify-filed-receipt repo))
        merged (merge (u/snake->kebab-map (or receipt {})) (u/snake->kebab-map raw))
        opts (merge (subject-meta merged)
                    {:layout-dir (get raw "layout_dir") :study-id (get raw "study_id")
                     :cycle (:cycle merged) :qdpx-file (get raw "qdpx_file")
                     :qdc-file (get raw "qdc_file") :summary (get raw "summary")})
        attached (cycle-oci/write-study-layout! opts)
        verified (cycle-oci/verify-study-layout (get raw "layout_dir"))]
    (u/emit-json! (merge attached verified))))

(defn- handle-verify-study [_ [layout-dir]]
  (when-not layout-dir (u/die! "usage: loyly-clj cycle-oci verify-study <layout-dir>"))
  (u/emit-json! (cycle-oci/verify-study-layout layout-dir)))

(defn- handle-scan-secrets [_ [target]]
  (when-not target (u/die! "usage: loyly-clj cycle-oci scan-secrets <file>"))
  (let [res (cycle-oci/gitleaks-scan-text (slurp (u/require-file! target (str "missing file: " target)) :encoding "UTF-8"))]
    (println (hjson/compact-json (update res "findings" (fn [fs] (mapv #(dissoc % "secret") fs)))))
    (if (get res "clean") 0 1)))

(defn- render-scan-output [report fmt]
  (case (str/lower-case (str (or fmt "json")))
    "json" (str (hjson/compact-json report) "\n")
    "table" (scan-rules/render-table report)
    "sarif" (scan-rules/render-sarif report)
    (u/die! (str "unsupported --format: " fmt " (expected json|table|sarif)"))))

(defn- resolve-out-path [p repo]
  (if (fs/absolute? p)
    p
    (str (fs/path (or (not-empty (System/getenv "LOYLY_CALLER_CWD")) repo) p))))

(defn- handle-scan-oci [repo args]
  (let [{:keys [opts] pos :args}
        (cli/parse-args args {:coerce {:format :string :fail-on :string :out :string
                                       :all-paths :boolean :no-referrers :boolean}})
        target (first pos)]
    (when-not target
      (u/die! "usage: loyly-clj cycle-oci scan-oci [--format json|table|sarif] [--fail-on critical|high|medium|low] [--out <file>] [--all-paths] [--no-referrers] <oci-dir:|oci-archive:|docker:|registry:target>"))
    (let [report (oci-scan/scan-oci-target
                  target
                  {:repo repo
                   :fail-on (or (:fail-on opts) "MEDIUM")
                   :all-paths? (boolean (:all-paths opts))
                   :include-referrers? (not (:no-referrers opts))})
          rendered (render-scan-output report (:format opts))]
      (if-let [out-p (:out opts)]
        (let [abs-out (resolve-out-path out-p repo)]
          (fs/create-dirs (fs/parent abs-out))
          (hjson/spit-utf8 abs-out rendered))
        (print rendered))
      (flush)
      (if (get report "clean") 0 1))))

(defn- handle-discover [_ args]
  (let [{:keys [opts] pos :args}
        (cli/parse-args args {:coerce {:oci-layout :boolean :artifact-type :string}})]
    (when-not (first pos)
      (u/die! "usage: loyly-clj cycle-oci discover [--oci-layout] [--artifact-type <type>] <target>"))
    (u/emit-json! (cycle-oci/oras-discover {:target (first pos)
                                            :oci-layout? (boolean (:oci-layout opts))
                                            :artifact-type (:artifact-type opts)}))))

(defn- handle-oras-attach [_ [spec-file]]
  (let [raw (u/read-json-file spec-file "usage: loyly-clj cycle-oci oras-attach <spec.json>")]
    (u/emit-json! (cycle-oci/oras-attach-layout!
                   {:layout-dir (get raw "layout_dir") :subject (get raw "subject")
                    :artifact-type (get raw "artifact_type") :annotations (get raw "annotations")
                    :files (get raw "files")}))))

(defn- handle-push-referrers [_ [layout-ref target-ref]]
  (when-not (and layout-ref target-ref)
    (u/die! "usage: loyly-clj cycle-oci push-referrers <layout-dir>:<ref> <target-ref>"))
  (u/emit-json! (cycle-oci/oras-push-referrers! {:layout-ref layout-ref :target-ref target-ref})))

(def ^:private HANDLERS
  {"plan" handle-plan
   "build" handle-build
   "verify" handle-verify
   "push" handle-push
   "deploy" handle-deploy
   "attach-provenance" handle-attach-provenance
   "verify-provenance" handle-verify-provenance
   "attach-infra-state" handle-attach-infra-state
   "verify-infra-state" handle-verify-infra-state
   "attach-study" handle-attach-study
   "verify-study" handle-verify-study
   "capture-transcript" handle-capture-transcript
   "scan-secrets" handle-scan-secrets
   "scan-oci" handle-scan-oci
   "discover" handle-discover
   "oras-attach" handle-oras-attach
   "push-referrers" handle-push-referrers})

(defn invoke! [{:keys [repo action args]}]
  (u/with-cli-errors
    #(if-let [handler (get HANDLERS action)]
       (handler repo args)
       (u/die! (str "cycle-oci actions: " (str/join "|" ACTIONS))))))

(defn- parse-root-args [argv]
  (if (= "--root" (first argv))
    {:root (second argv) :args (vec (nnext argv))}
    {:root (str (fs/absolutize ".")) :args (vec argv)}))

(defn -main [& argv]
  (let [{:keys [root args]} (parse-root-args argv)
        [action & action-args] args]
    (System/exit (invoke! {:repo root :action action :args (vec action-args)}))))
