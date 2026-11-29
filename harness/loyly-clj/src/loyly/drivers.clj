(ns loyly.drivers
  "Unified production cycle CLI: Pi durable live driver + minimal adapter core.

  Pure/local actions (Pi --check, driver-agnostic adapter candidate|decide|evidence|panel)
  run via shared .cljc modules (loyly.live-contract, loyly.adapters).
  Node async & @earendil-works/pi-durable actions delegate through loyly.node.cli via nbb.
  Agent-specific orchestration (Codex, Cursor, etc.) lives in skills/loyly-cycle/SKILL.md."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]
            [loyly.adapters :as adapters]
            [loyly.cycle-oci :as cycle-oci]
            [loyly.digest :as d]
            [loyly.grading-room :as gr]
            [loyly.hjson :as hjson]
            [loyly.live-contract :as live]
            [loyly.measure-allure :as measure]
            [loyly.sandbox :as sandbox]))

(def PI-ACTIONS
  ["--check" "--run"])

(def SANDBOX-ACTIONS
  ["detect" "validate-compose" "plan" "run"])

(def GRADING-ROOM-ACTIONS
  ["prepare" "verify"])

(def CYCLE-OCI-ACTIONS
  ["plan" "build" "verify" "push" "attach-provenance" "verify-provenance" "capture-transcript"])

(def MEASURE-ACTIONS
  ["list" "run" "summary" "diff"])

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
     :usage "loyly-clj cycle pi --check <live-run.json>
  loyly-clj cycle pi --run <live-run.json>
  loyly-clj panel-reassess --check|--run <reassess.json>"}
    {:id "adapter"
     :kind "skill-adapter"
     :skill "skills/loyly-cycle/SKILL.md"
     :backend "loyly-clj"
     :sandboxes sandbox/BACKENDS
     :cljc-actions adapters/ACTIONS
     :cljs-node-actions []
     :actions adapters/ACTIONS
     :usage "loyly-clj adapter candidate|decide|evidence|panel <input.json>
  loyly-clj sandbox detect|plan|run [<spec.json>]"}]})

(defn- die!
  [msg]
  (binding [*out* *err*]
    (println msg))
  (System/exit 2))

(defn- resolve-repo
  [root]
  (let [root (str (fs/absolutize (or root ".")))]
    (cond
      (fs/directory? (fs/path root "harness" "pi-durable")) root
      (fs/directory? (fs/path root ".." ".." "harness" "pi-durable"))
      (str (fs/absolutize (fs/path root ".." "..")))
      :else (die! (str "not a Löyly repo root (missing harness/pi-durable): " root)))))

(defn- resolve-nbb
  [repo]
  (let [local (fs/path repo "harness" "loyly-clj" "node_modules" ".bin" "nbb")]
    (cond
      (fs/regular-file? local) (str local)
      (fs/which "nbb") (str (fs/which "nbb"))
      :else nil)))

(defn- run-cljs-node!
  "Delegate to ClojureScript Node wrapper (nbb -m loyly.node.cli ...)."
  [{:keys [repo args]}]
  (let [nbb (resolve-nbb repo)
        pkg-dir (str (fs/path repo "harness" "loyly-clj"))
        cmd (if nbb
              (into [nbb "-m" "loyly.node.cli"] args)
              (into ["npx" "--yes" "nbb" "-m" "loyly.node.cli"] args))
        result @(p/process cmd
                           {:dir pkg-dir
                            :env (into {} (System/getenv))
                            :in :inherit
                            :out :inherit
                            :err :inherit})]
    (:exit result)))

(defn- invoke-pi-check-cljc!
  "Validate a pinned live-run via shared .cljc check-live-run."
  [{:keys [repo contract]}]
  (when-not (fs/regular-file? contract)
    (die! (str "missing live-run contract: " contract)))
  (try
    (live/check-live-run
     (hjson/read-json (slurp (str (fs/absolutize contract)) :encoding "UTF-8"))
     :root repo
     :pi-durable (str (fs/path repo "harness" "pi-durable")))
    (println "pinned cycle contract verified")
    0
    (catch Exception e
      (binding [*out* *err*]
        (println (or (ex-message e) (str e))))
      1)))

(defn- invoke-adapter-cljc!
  [{:keys [action input]}]
  (when-not (fs/regular-file? input)
    (die! (str "missing input JSON: " input)))
  (try
    (let [report (adapters/dispatch action (str (fs/absolutize input)))]
      (println (hjson/compact-json report))
      0)
    (catch Exception e
      (binding [*out* *err*]
        (println (or (ex-message e) (str e))))
      1)))

(defn- invoke-sandbox-cljc!
  [{:keys [repo action args]}]
  (let [[input service] args]
    (try
      (case action
        "detect"
        (do (println (hjson/compact-json (sandbox/detect-backends)))
            0)

        "validate-compose"
        (do (when-not (and input (fs/regular-file? input))
              (die! "usage: loyly-clj sandbox validate-compose <compose.yml> [<service>]"))
            (println (hjson/compact-json (sandbox/inspect-compose input service)))
            0)

        "plan"
        (do (when-not (and input (fs/regular-file? input))
              (die! "usage: loyly-clj sandbox plan <spec.json>"))
            (let [spec (merge {"repo" repo}
                              (hjson/read-json (slurp (str (fs/absolutize input)) :encoding "UTF-8")))]
              (println (hjson/compact-json (sandbox/build-command spec)))
              0))

        "run"
        (do (when-not (and input (fs/regular-file? input))
              (die! "usage: loyly-clj sandbox run <spec.json>"))
            (let [spec (merge {"repo" repo}
                              (hjson/read-json (slurp (str (fs/absolutize input)) :encoding "UTF-8")))
                  res (sandbox/exec! spec)]
              (when (seq (:out res)) (print (:out res)) (flush))
              (when (seq (:err res))
                (binding [*out* *err*] (print (:err res)) (flush)))
              (:exit res)))

        (die! (str "sandbox actions: " (str/join "|" SANDBOX-ACTIONS))))
      (catch Exception e
        (binding [*out* *err*]
          (println (or (ex-message e) (str e))))
        1))))

(defn- invoke-grading-room-cljc!
  [{:keys [repo action args]}]
  (try
    (case action
      "prepare"
      (let [[cand-room checklist-file out-dir source-room] args]
        (when-not (and cand-room checklist-file out-dir)
          (die! "usage: loyly-clj grading-room prepare <candidate-room> <checklist.json> <out-dir> [<source-room>]"))
        (let [cand-abs (str (fs/absolutize cand-room))
              src-abs (str (fs/absolutize (or source-room cand-room)))
              cl-abs (str (fs/absolutize checklist-file))
              out-abs (str (fs/absolutize out-dir))
              schema-abs (str (fs/path repo "harness" "pi-durable" "allure-lifecycle-result.schema.json"))
              receipt (gr/prepare-grading-room
                       {:source-room src-abs
                        :candidate-room cand-abs
                        :checklist-file cl-abs
                        :schema-file schema-abs
                        :out out-abs
                        :candidate-sha256 (gr/candidate-digest cand-abs)
                        :checklist-sha256 (d/file-sha256 cl-abs)
                        :schema-sha256 (d/file-sha256 schema-abs)})]
          (println (hjson/compact-json receipt))
          0))

      "verify"
      (let [[room-dir] args]
        (when-not room-dir
          (die! "usage: loyly-clj grading-room verify <grading-room>"))
        (let [room-abs (str (fs/absolutize room-dir))
              receipt (hjson/read-json (slurp (str (fs/path room-abs ".grading-room.json")) :encoding "UTF-8"))
              verified (gr/verify-grading-room
                        {:out room-abs
                         :candidate-sha256 (get receipt "candidateSha256")
                         :checklist-sha256 (get receipt "checklistSha256")
                         :schema-sha256 (get receipt "schemaSha256")
                         :project (or (get receipt "project") "loyly")
                         :blind-review (if (contains? receipt "blindReview")
                                         (get receipt "blindReview")
                                         true)})]
          (println (hjson/compact-json verified))
          0))

      (die! (str "grading-room actions: " (str/join "|" GRADING-ROOM-ACTIONS))))
    (catch Exception e
      (binding [*out* *err*]
        (println (or (ex-message e) (str e))))
      1)))

(defn- oci-spec-from-file [path]
  (let [raw (hjson/read-json (slurp (str (fs/absolutize path)) :encoding "UTF-8"))]
    {:base-image (get raw "base_image")
     :user (or (get raw "user") "node")
     :port (or (get raw "port") 8901)
     :source-url (get raw "source_url")
     :source-commit (get raw "source_commit")
     :cycle (get raw "cycle")
     :slice (get raw "slice")
     :score (get raw "score")
     :panel-outcome (get raw "panel_outcome")
     :candidate-sha256 (get raw "candidate_sha256")
     :checklist-sha256 (get raw "checklist_sha256")
     :scores-sha256 (get raw "scores_sha256")
     :image (get raw "image")
     :app-dir (get raw "app_dir")
     :cycle-dir (get raw "cycle_dir")
     :tar-out (get raw "tar_out")}))

(defn- exec-checked! [cmd]
  (let [res @(p/process cmd {:out :string :err :string})]
    (when-not (zero? (:exit res))
      (throw (ex-info (str (first cmd) " failed: " (str/trim (str (:err res) " " (:out res))))
                      {:cmd cmd :exit (:exit res)})))
    (str/trim (:out res))))

(defn- invoke-cycle-oci-cljc!
  [{:keys [repo action args]}]
  (try
    (case action
      "plan"
      (let [[spec-file] args]
        (when-not (and spec-file (fs/regular-file? spec-file))
          (die! "usage: loyly-clj cycle-oci plan <spec.json>"))
        (print (cycle-oci/render-dockerfile (oci-spec-from-file spec-file)))
        0)

      "build"
      (let [[spec-file] args]
        (when-not (and spec-file (fs/regular-file? spec-file))
          (die! "usage: loyly-clj cycle-oci build <spec.json>"))
        (let [spec (oci-spec-from-file spec-file)
              staged (cycle-oci/validate-cycle-dir (:cycle-dir spec))
              _ (when-not (= (:checklist-sha256 staged) (:checklist-sha256 spec))
                  (throw (ex-info "staged /cycle checklist.json differs from spec checklist_sha256" {})))
              _ (when-not (= (:scores-sha256 staged) (:scores-sha256 spec))
                  (throw (ex-info "staged /cycle scores.json differs from spec scores_sha256" {})))
              df (cycle-oci/render-dockerfile spec)
              ctx (str (fs/create-temp-dir {:prefix "loyly-oci-ctx-"}))]
          (try
            (fs/copy-tree (:app-dir spec) (fs/path ctx "app"))
            (fs/copy-tree (:cycle-dir spec) (fs/path ctx "cycle"))
            (spit (str (fs/path ctx "Dockerfile")) df :encoding "UTF-8")
            (exec-checked! ["docker" "build" "-q" "-t" (:image spec) ctx])
            (let [img-id (exec-checked! ["docker" "image" "inspect" (:image spec) "--format" "{{.Id}}"])
                  img-size (Long/parseLong (exec-checked! ["docker" "image" "inspect" (:image spec) "--format" "{{.Size}}"]))
                  tar-sha (when-let [t (:tar-out spec)]
                            (exec-checked! ["docker" "save" (:image spec) "-o" t])
                            (d/file-sha256 t))
                  receipt (cycle-oci/validate-receipt
                           (cond-> (array-map
                                    "schema" cycle-oci/SCHEMA
                                    "cycle" (:cycle spec)
                                    "slice" (:slice spec)
                                    "image" (:image spec)
                                    "image_id" img-id
                                    "image_size_bytes" img-size
                                    "source_commit" (:source-commit spec)
                                    "candidate_sha256" (:candidate-sha256 spec)
                                    "checklist_sha256" (:checklist-sha256 spec)
                                    "scores_sha256" (:scores-sha256 spec)
                                    "score" (:score spec)
                                    "panel_outcome" (:panel-outcome spec)
                                    "pushed" false)
                             tar-sha (assoc "oci_archive_sha256" tar-sha)))
                  oci-file (str (fs/path repo "harness" "cycles" (:cycle spec) "oci.json"))]
              (hjson/spit-utf8 oci-file (str (hjson/compact-json receipt) "\n"))
              (println (hjson/compact-json receipt))
              0)
            (finally
              (fs/delete-tree ctx)))))

      "verify"
      (let [[cycle] args]
        (when-not cycle
          (die! "usage: loyly-clj cycle-oci verify <CC>"))
        (println (hjson/compact-json (cycle-oci/verify-filed-receipt repo cycle)))
        0)

      "push"
      (let [[cycle] args]
        (when-not cycle
          (die! "usage: loyly-clj cycle-oci push <CC>"))
        (let [receipt (cycle-oci/verify-filed-receipt repo cycle)
              image (get receipt "image")
              out (exec-checked! ["docker" "push" image])
              digest (second (re-find #"digest:\s*(sha256:[0-9a-f]{64})" out))]
          (when-not digest
            (throw (ex-info "docker push succeeded without reporting a sha256 digest" {:out out})))
          (let [updated (cycle-oci/validate-receipt
                         (assoc receipt "pushed" true "image_digest" digest))
                oci-file (str (fs/path repo "harness" "cycles" cycle "oci.json"))]
            (hjson/spit-utf8 oci-file (str (hjson/compact-json updated) "\n"))
            (println (hjson/compact-json updated))
            0)))

      "attach-provenance"
      (let [[spec-file] args]
        (when-not (and spec-file (fs/regular-file? spec-file))
          (die! "usage: loyly-clj cycle-oci attach-provenance <spec.json>"))
        (let [raw (hjson/read-json (slurp spec-file :encoding "UTF-8"))
              cycle (get raw "cycle")
              receipt (when cycle (cycle-oci/verify-filed-receipt repo cycle))
              layout-dir (get raw "layout_dir")
              cycle-sqlite (get raw "cycle_sqlite")
              session-sqlite (get raw "session_sqlite")
              update-receipt? (true? (get raw "update_receipt"))
              _ (when-not (and layout-dir cycle-sqlite (fs/regular-file? cycle-sqlite))
                  (throw (ex-info "attach-provenance requires layout_dir and existing cycle_sqlite" {})))
              _ (when (and session-sqlite (not (fs/regular-file? session-sqlite)))
                  (throw (ex-info (str "session_sqlite not found: " session-sqlite) {})))
              snap-dir (str (fs/create-temp-dir {:prefix "loyly-sqlite-snap-"}))
              vacuum! (fn [src dst]
                        (let [js (str "import { DatabaseSync } from 'node:sqlite';"
                                      "const [s, d] = process.argv.slice(1);"
                                      "const db = new DatabaseSync(s, { readOnly: true });"
                                      "try {"
                                      "  const ic = db.prepare('PRAGMA integrity_check').get();"
                                      "  if (!ic || Object.values(ic)[0] !== 'ok') throw new Error('integrity_check failed: ' + JSON.stringify(ic));"
                                      "  db.exec(`VACUUM INTO '${d.replace(/'/g, \"''\")}'`);"
                                      "} finally { db.close(); }"
                                      "const snap = new DatabaseSync(d, { readOnly: true });"
                                      "try {"
                                      "  const ic2 = snap.prepare('PRAGMA integrity_check').get();"
                                      "  if (!ic2 || Object.values(ic2)[0] !== 'ok') throw new Error('snapshot integrity_check failed: ' + JSON.stringify(ic2));"
                                      "} finally { snap.close(); }")]
                          (exec-checked! ["node" "--input-type=module" "-e" js src dst])
                          dst))]
          (try
            (let [audit-snap (vacuum! (str (fs/absolutize cycle-sqlite))
                                      (str (fs/path snap-dir "cycle-audit.sqlite")))
                  session-snap (when session-sqlite
                                 (vacuum! (str (fs/absolutize session-sqlite))
                                          (str (fs/path snap-dir "session-lineage.sqlite"))))
                  subject-digest (or (get raw "subject_digest")
                                     (get receipt "image_digest")
                                     (get receipt "image_id"))
                  subject-size (or (get raw "subject_size")
                                   (get receipt "image_size_bytes")
                                   1)
                  attached (cycle-oci/write-provenance-layout!
                            (cond-> {:layout-dir layout-dir
                                     :cycle (or cycle (get receipt "cycle"))
                                     :slice (or (get raw "slice") (get receipt "slice"))
                                     :source-commit (or (get raw "source_commit") (get receipt "source_commit"))
                                     :candidate-sha256 (or (get raw "candidate_sha256") (get receipt "candidate_sha256"))
                                     :checklist-sha256 (or (get raw "checklist_sha256") (get receipt "checklist_sha256"))
                                     :scores-sha256 (or (get raw "scores_sha256") (get receipt "scores_sha256"))
                                     :score (or (get raw "score") (get receipt "score"))
                                     :panel-outcome (or (get raw "panel_outcome") (get receipt "panel_outcome"))
                                     :subject-digest subject-digest
                                     :subject-size subject-size
                                     :cycle-sqlite audit-snap
                                     :models (get raw "models")}
                              session-snap (assoc :session-sqlite session-snap)))
                  verified (cycle-oci/verify-provenance-layout layout-dir)]
              (when (and update-receipt? receipt cycle)
                (let [updated (cycle-oci/validate-receipt
                               (cond-> (assoc receipt
                                              "provenance_manifest_digest" (get attached "provenance_manifest_digest")
                                              "pi_audit_sqlite_sha256" (get attached "pi_audit_sqlite_sha256"))
                                 (get attached "pi_session_sqlite_sha256")
                                 (assoc "pi_session_sqlite_sha256" (get attached "pi_session_sqlite_sha256"))))
                      oci-file (str (fs/path repo "harness" "cycles" cycle "oci.json"))]
                  (hjson/spit-utf8 oci-file (str (hjson/compact-json updated) "\n"))))
              (println (hjson/compact-json (merge attached verified)))
              0)
            (finally
              (fs/delete-tree snap-dir)))))

      "verify-provenance"
      (let [[layout-dir] args]
        (when-not layout-dir
          (die! "usage: loyly-clj cycle-oci verify-provenance <layout-dir>"))
        (println (hjson/compact-json (cycle-oci/verify-provenance-layout layout-dir)))
        0)

      "capture-transcript"
      (let [opts (loop [xs args acc {}]
                   (if (empty? xs)
                     acc
                     (let [[k v & more] xs]
                       (case k
                         "--scratch" (recur more (assoc acc :scratch v))
                         "--file" (recur more (assoc acc :file v))
                         "--role" (recur more (assoc acc :role v))
                         "--session-id" (recur more (assoc acc :session-id v))
                         "--harness" (recur more (assoc acc :harness v))
                         "--event" (recur more (assoc acc :event v))
                         "--cwd" (recur more (assoc acc :cwd v))
                         (throw (ex-info (str "unknown capture-transcript option: " k) {:opt k}))))))
            stdin-text (when (and (nil? (:file opts))
                                  (nil? (System/console)))
                         (let [s (slurp *in*)]
                           (when-not (str/blank? s) s)))
            raw-payload (if stdin-text (hjson/read-json stdin-text) {})
            norm0 (cycle-oci/normalize-hook-payload raw-payload)
            norm {:transcript-path (or (:file opts) (:transcript-path norm0))
                  :session-id (or (:session-id opts) (:session-id norm0))
                  :harness (or (:harness opts) (:harness norm0))
                  :role (or (:role opts) (:role norm0))
                  :event (or (:event opts) (:event norm0))
                  :cwd (or (:cwd opts) (:cwd norm0) repo)}
            env-map (into {} (System/getenv))
            scratch (cycle-oci/resolve-active-cycle-scratch
                     {:scratch (:scratch opts) :cwd (:cwd norm) :env-map env-map})]
        (cond
          (nil? scratch)
          (do (println (hjson/compact-json {"captured" false "reason" "no-active-cycle"}))
              0)

          (or (nil? (:transcript-path norm))
              (not (fs/regular-file? (:transcript-path norm))))
          (do (println (hjson/compact-json {"captured" false
                                            "reason" "missing-transcript"
                                            "session_id" (:session-id norm)}))
              0)

          :else
          (let [raw-text (slurp (:transcript-path norm) :encoding "UTF-8")
                redacted (cycle-oci/redact-transcript-text
                          raw-text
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
            (let [js (str "import { DatabaseSync } from 'node:sqlite';"
                          "import { readFileSync } from 'node:fs';"
                          "const [dbPath, sid, role, harness, ev, sha, lines, bytes, at, txFile] = process.argv.slice(1);"
                          "const body = readFileSync(txFile, 'utf8');"
                          "const db = new DatabaseSync(dbPath);"
                          "try {"
                          "  db.exec('PRAGMA journal_mode=WAL; PRAGMA busy_timeout=5000;"
                          "    CREATE TABLE IF NOT EXISTS transcripts ("
                          "      session_id TEXT NOT NULL, role TEXT NOT NULL, harness TEXT NOT NULL,"
                          "      last_event TEXT NOT NULL, sha256 TEXT NOT NULL, line_count INTEGER NOT NULL,"
                          "      byte_size INTEGER NOT NULL, captured_at TEXT NOT NULL, transcript_jsonl TEXT NOT NULL,"
                          "      PRIMARY KEY (session_id, role));"
                          "    CREATE TABLE IF NOT EXISTS capture_events ("
                          "      id INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT NOT NULL, role TEXT NOT NULL,"
                          "      harness TEXT NOT NULL, event TEXT NOT NULL, sha256 TEXT NOT NULL,"
                          "      line_count INTEGER NOT NULL, captured_at TEXT NOT NULL);');"
                          "  db.prepare('INSERT INTO transcripts(session_id,role,harness,last_event,sha256,line_count,byte_size,captured_at,transcript_jsonl)"
                          "    VALUES(?,?,?,?,?,?,?,?,?) ON CONFLICT(session_id,role) DO UPDATE SET"
                          "    harness=excluded.harness, last_event=excluded.last_event, sha256=excluded.sha256,"
                          "    line_count=excluded.line_count, byte_size=excluded.byte_size,"
                          "    captured_at=excluded.captured_at, transcript_jsonl=excluded.transcript_jsonl')"
                          "    .run(sid, role, harness, ev, sha, Number(lines), Number(bytes), at, body);"
                          "  db.prepare('INSERT INTO capture_events(session_id,role,harness,event,sha256,line_count,captured_at) VALUES(?,?,?,?,?,?,?)')"
                          "    .run(sid, role, harness, ev, sha, Number(lines), at);"
                          "} finally { db.close(); }")]
              (exec-checked! ["node" "--input-type=module" "-e" js
                              db-path (:session-id norm) (:role norm) (:harness norm)
                              (:event norm) sha (str line-count) (str byte-size)
                              captured-at tx-file]))
            (println (hjson/compact-json
                      (array-map "captured" true
                                 "session_id" (:session-id norm)
                                 "role" (:role norm)
                                 "harness" (:harness norm)
                                 "event" (:event norm)
                                 "sha256" sha
                                 "line_count" line-count
                                 "byte_size" byte-size
                                 "transcript_file" tx-file
                                 "sqlite" db-path)))
            0)))

      (die! (str "cycle-oci actions: " (str/join "|" CYCLE-OCI-ACTIONS))))
    (catch Exception e
      (binding [*out* *err*]
        (println (or (ex-message e) (str e))))
      1)))

(defn- invoke-measure-cljc!
  [{:keys [repo action args]}]
  (try
    (case action
      "list"
      (do (println (hjson/compact-json
                    {"schema" measure/SCHEMA
                     "default_profile" measure/DEFAULT-PROFILE
                     "lifecycles" (vec (sort measure/LIFECYCLES))
                     "profiles" measure/PROFILES
                     "by_lifecycle" measure/BY-LIFECYCLE
                     "pre_build" measure/PRE-BUILD-CHECKS
                     "post_build" measure/POST-BUILD-CHECKS
                     "all" measure/ALL-CHECKS}))
          0)

      "run"
      (let [[spec-file] args]
        (when-not (and spec-file (fs/regular-file? spec-file))
          (die! "usage: loyly-clj measure run <spec.json>"))
        (let [raw (hjson/read-json (slurp (str (fs/absolutize spec-file)) :encoding "UTF-8"))
              ctx {:repo (or (get raw "repo") repo)
                   :cycle (get raw "cycle")
                   :slice (get raw "slice")
                   :app-dir (get raw "app_dir")
                   :compose (get raw "compose")
                   :service (get raw "service")
                   :cycle-dir (get raw "cycle_dir")
                   :contract-file (get raw "contract_file")
                   :image (get raw "image")
                   :target-image (boolean (get raw "target_image"))
                   :port (get raw "port")
                   :out-dir (get raw "out_dir")
                   :profile (get raw "profile")
                   :lifecycle (get raw "lifecycle")
                   :suite (get raw "suite")
                   :techniques (get raw "techniques")
                   :checks (get raw "checks")}
              summary (measure/run-suite! ctx)]
          (println (hjson/compact-json summary))
          (if (zero? (get summary "failed")) 0 1)))

      "summary"
      (do (when (empty? args)
            (die! "usage: loyly-clj measure summary <allure-results-dir> [<dir2> ...]"))
          (let [sum (measure/summarize-dirs args)]
            (println (hjson/compact-json sum))
            (if (and (= (get sum "total") (get sum "schema_valid"))
                     (zero? (get sum "missing_attachments")))
              0
              1)))

      "diff"
      (let [[base-dir curr-dir] args]
        (when-not (and base-dir curr-dir)
          (die! "usage: loyly-clj measure diff <baseline-allure-dir> <current-allure-dir>"))
        (let [base-sum (measure/summarize-dirs [base-dir])
              curr-sum (measure/summarize-dirs [curr-dir])]
          (println (hjson/compact-json (measure/diff-summaries base-sum curr-sum)))
          0))

      (die! (str "measure actions: " (str/join "|" MEASURE-ACTIONS))))
    (catch Exception e
      (binding [*out* *err*]
        (println (or (ex-message e) (str e))))
      1)))

(defn invoke!
  "Dispatch to pi, adapter, sandbox, grading-room, cycle-oci, or measure. Returns process exit code."
  [{:keys [driver action args root] :as opts}]
  (let [repo (resolve-repo root)
        opts (assoc opts :repo repo)]
    (case (keyword driver)
      :pi
      (let [[contract] args]
        (when-not contract
          (die! "usage: loyly-clj cycle pi --check|--run <live-run.json>"))
        (case action
          "--check" (invoke-pi-check-cljc! (assoc opts :contract contract))
          "--run" (run-cljs-node!
                   {:repo repo
                    :args ["cycle" "pi" "--run" (str (fs/absolutize contract)) "--root" repo]})
          (die! (str "pi actions: " (str/join "|" PI-ACTIONS)))))

      :adapter
      (let [[input] args]
        (when-not (some #{action} adapters/ACTIONS)
          (die! (str "adapter actions: " (str/join "|" adapters/ACTIONS))))
        (when-not input
          (die! "usage: loyly-clj adapter candidate|decide|evidence|panel <input.json>"))
        (invoke-adapter-cljc! {:action action :input input}))

      :sandbox
      (invoke-sandbox-cljc! {:repo repo :action action :args args})

      :grading-room
      (invoke-grading-room-cljc! {:repo repo :action action :args args})

      :cycle-oci
      (invoke-cycle-oci-cljc! {:repo repo :action action :args args})

      :measure
      (invoke-measure-cljc! {:repo repo :action action :args args})

      (die! (str "unknown driver: " driver " (expected pi|adapter|sandbox|grading-room|cycle-oci|measure)")))))

(defn- print-help []
  (binding [*out* *err*]
    (println "usage:")
    (println "  loyly-clj cycle list")
    (println "  loyly-clj cycle pi --check|--run <live-run.json>")
    (println "  loyly-clj adapter candidate|decide|evidence|panel <input.json>")
    (println "  loyly-clj grading-room prepare|verify <args...>")
    (println "  loyly-clj cycle-oci plan|build|verify|push|attach-provenance|verify-provenance|capture-transcript <arg>")
    (println "  loyly-clj measure list|run|summary|diff [<args...>]")
    (println "  loyly-clj sandbox detect|validate-compose|plan|run [<file>]")
    (println)
    (println "All core/adapter/sandbox logic runs in shared .cljc; Pi --run delegates to loyly.node.cli (.cljs).")
    (println "Agent-agnostic cycle workflow: skills/loyly-cycle/SKILL.md")
    (println "Options: --root <repo>")))

(defn- parse-opts
  [args]
  (loop [args (vec args) acc {:args []}]
    (if-let [a (first args)]
      (cond
        (= a "--root")
        (recur (nnext args) (assoc acc :root (second args)))
        (#{"-h" "--help" "help"} a)
        (assoc acc :help true)
        :else
        (recur (next args) (update acc :args conj a)))
      acc)))

(defn -main
  [& argv]
  (let [{:keys [args root help]} (parse-opts argv)]
    (when (or help (empty? args))
      (print-help)
      (System/exit (if help 0 2)))
    (let [[driver & more] args]
      (when (= driver "list")
        (println (hjson/compact-json (catalog)))
        (System/exit 0))
      (when-not (#{"pi" "adapter" "sandbox" "grading-room" "cycle-oci" "measure"} driver)
        (print-help)
        (die! (str "unknown driver: " driver)))
      (when (empty? more)
        (print-help)
        (System/exit 2))
      (let [[action & rest] more
            code (invoke! {:driver driver
                           :action action
                           :args (vec rest)
                           :root root})]
        (System/exit (or code 1))))))
