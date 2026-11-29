(ns loyly.cycle-oci
  "Pure Cycle-as-OCI-Image contract, Dockerfile planner, and receipt validator (.cljc).

   Packages a scored Löyly cycle into a runnable, audit-bound OCI image without
   committing generated impl/ or bulky Allure/Playwright artifacts to git.
   See harness/specs/cycle-oci.md and @cycle-020 / @cycle-021."
  (:require [clojure.string :as str]
            [loyly.digest :as d]
            [loyly.hjson :as hjson]
            [loyly.platform :as plat]))

(def SCHEMA "loyly.cycle-oci.v1")
(def PANEL-OUTCOMES #{"ready-for-review" "not-ready" "skipped"})

(def ^:private sha256-re #"^[0-9a-f]{64}$")
(def ^:private sha256-prefixed-re #"^sha256:[0-9a-f]{64}$")
(def ^:private commit40-re #"^[0-9a-f]{40}$")
(def ^:private cycle-re #"^[0-9]{2}$")
(def ^:private score-re #"^[0-9]+/[0-9]+$")
(def ^:private pinned-base-re #"^[^\s]+@sha256:[0-9a-f]{64}$")

(defn- str-val [m k]
  (let [v (or (get m k) (get m (keyword (str/replace k "_" "-"))))]
    (when (string? v) (str/trim v))))

(defn- assert-match! [v re msg]
  (when-not (and (string? v) (re-matches re v))
    (throw (ex-info msg {:value v})))
  v)

(defn validate-base-image
  "Require a digest-pinned OCI base image (<ref>@sha256:<64-hex>)."
  [base-image]
  (assert-match! base-image pinned-base-re
                 (str "cycle OCI base_image must be digest-pinned (<ref>@sha256:<64-hex>): " base-image)))

(defn validate-user
  "Require an explicit non-root container USER."
  [user]
  (let [u (when (string? user) (str/trim user))]
    (when (or (str/blank? u)
              (= u "root")
              (= u "0")
              (str/starts-with? u "0:"))
      (throw (ex-info (str "cycle OCI user must be non-root: " user) {:user user})))
    u))

(defn build-labels
  "Build canonical OCI + io.loyly.* labels for a scored cycle image."
  [{:keys [source-url source-commit cycle slice score panel-outcome
           candidate-sha256 checklist-sha256 scores-sha256]}]
  (when (or (not (string? source-url)) (str/blank? source-url))
    (throw (ex-info "cycle OCI requires a non-blank source-url" {})))
  (assert-match! source-commit commit40-re "cycle OCI source_commit must be 40 lowercase hex")
  (assert-match! cycle cycle-re "cycle OCI cycle must be two digits (e.g. 02)")
  (when (or (not (string? slice)) (str/blank? slice))
    (throw (ex-info "cycle OCI requires a non-blank slice" {})))
  (assert-match! score score-re "cycle OCI score must be <passed>/<total>")
  (when-not (contains? PANEL-OUTCOMES panel-outcome)
    (throw (ex-info (str "invalid cycle OCI panel_outcome: " panel-outcome) {:panel-outcome panel-outcome})))
  (assert-match! candidate-sha256 sha256-re "invalid candidate_sha256")
  (assert-match! checklist-sha256 sha256-re "invalid checklist_sha256")
  (assert-match! scores-sha256 sha256-re "invalid scores_sha256")
  (array-map
   "org.opencontainers.image.title" (str "Löyly Cycle " cycle " (" slice ")")
   "org.opencontainers.image.source" source-url
   "org.opencontainers.image.revision" source-commit
   "io.loyly.cycle" cycle
   "io.loyly.slice" slice
   "io.loyly.score" score
   "io.loyly.panel-outcome" panel-outcome
   "io.loyly.candidate-sha256" candidate-sha256
   "io.loyly.checklist-sha256" checklist-sha256
   "io.loyly.scores-sha256" scores-sha256))

(defn render-dockerfile
  "Purely render the canonical Dockerfile packing /app (sealed impl) and /cycle (audit bundle)."
  [{:keys [base-image user port] :or {user "node" port 8901} :as spec}]
  (let [base (validate-base-image base-image)
        run-user (validate-user user)
        labels (build-labels spec)
        _ (when-not (and (integer? port) (pos? port) (<= port 65535))
            (throw (ex-info "cycle OCI port must be 1..65535" {:port port})))
        label-lines (map (fn [[k v]]
                           (str "      " k "=\"" (str/replace v "\"" "\\\"") "\""))
                         labels)]
    (str "FROM " base "\n"
         "LABEL " (str/triml (str/join " \\\n" label-lines)) "\n"
         "WORKDIR /app\n"
         "COPY --chown=" run-user ":" run-user " app/ /app/\n"
         "COPY --chown=" run-user ":" run-user " cycle/ /cycle/\n"
         "ENV LOYLY_DATA_FILE=/tmp/loyly-data.json\n"
         "USER " run-user "\n"
         "EXPOSE " port "\n"
         "CMD [\"/app/start.sh\", \"" port "\"]\n")))

(defn validate-receipt
  "Validate a loyly.cycle-oci.v1 receipt map, enforcing digest format and honest push attestation."
  [receipt]
  (when-not (map? receipt)
    (throw (ex-info "cycle OCI receipt must be a map" {})))
  (when-not (= SCHEMA (str-val receipt "schema"))
    (throw (ex-info (str "cycle OCI receipt schema must be " SCHEMA) {:schema (str-val receipt "schema")})))
  (assert-match! (str-val receipt "cycle") cycle-re "receipt cycle must be two digits")
  (when (str/blank? (or (str-val receipt "slice") ""))
    (throw (ex-info "receipt requires a non-blank slice" {})))
  (when (str/blank? (or (str-val receipt "image") ""))
    (throw (ex-info "receipt requires a non-blank image reference" {})))
  (assert-match! (str-val receipt "image_id") sha256-prefixed-re "receipt image_id must be sha256:<64-hex>")
  (assert-match! (str-val receipt "source_commit") commit40-re "receipt source_commit must be 40 hex")
  (assert-match! (str-val receipt "candidate_sha256") sha256-re "receipt candidate_sha256 must be 64 hex")
  (assert-match! (str-val receipt "checklist_sha256") sha256-re "receipt checklist_sha256 must be 64 hex")
  (assert-match! (str-val receipt "scores_sha256") sha256-re "receipt scores_sha256 must be 64 hex")
  (assert-match! (str-val receipt "score") score-re "receipt score must be <passed>/<total>")
  (let [outcome (str-val receipt "panel_outcome")
        pushed? (if (contains? receipt "pushed") (get receipt "pushed") (:pushed receipt))
        img-digest (str-val receipt "image_digest")]
    (when-not (contains? PANEL-OUTCOMES outcome)
      (throw (ex-info (str "invalid receipt panel_outcome: " outcome) {:panel-outcome outcome})))
    (when-not (boolean? pushed?)
      (throw (ex-info "receipt pushed must be boolean" {})))
    (when (and pushed? (not (and img-digest (re-matches sha256-prefixed-re img-digest))))
      (throw (ex-info "receipt claiming pushed: true requires a registry image_digest (sha256:<64-hex>)" {})))
    (when (and img-digest (not (re-matches sha256-prefixed-re img-digest)))
      (throw (ex-info "receipt image_digest must be sha256:<64-hex>" {:image-digest img-digest})))
    (when-let [prov-digest (str-val receipt "provenance_manifest_digest")]
      (assert-match! prov-digest sha256-prefixed-re
                     "receipt provenance_manifest_digest must be sha256:<64-hex>"))
    (doseq [k ["pi_audit_sqlite_sha256" "pi_session_sqlite_sha256" "provenance_layout_sha256"]]
      (when-let [v (str-val receipt k)]
        (assert-match! v sha256-re (str "receipt " k " must be 64 hex")))))
  receipt)

(def PROVENANCE-SCHEMA "loyly.cycle-provenance.v1")
(def OCI-IMAGE-MANIFEST-MEDIA-TYPE "application/vnd.oci.image.manifest.v1+json")
(def OCI-IMAGE-INDEX-MEDIA-TYPE "application/vnd.oci.image.index.v1+json")
(def OCI-EMPTY-CONFIG-MEDIA-TYPE "application/vnd.oci.empty.v1+json")
(def OCI-PROVENANCE-ARTIFACT-TYPE "application/vnd.loyly.pi-provenance.v1")
(def MEDIA-TYPE-PROVENANCE-JSON "application/vnd.loyly.cycle-provenance.v1+json")
(def MEDIA-TYPE-CYCLE-AUDIT-SQLITE "application/vnd.loyly.pi-cycle-audit.v1+sqlite3")
(def MEDIA-TYPE-SESSION-LINEAGE-SQLITE "application/vnd.loyly.pi-session-lineage.v1+sqlite3")
(def OCI-EMPTY-CONFIG-BYTES "{}")
(def OCI-EMPTY-CONFIG-DIGEST "sha256:44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a")

(def ^:private sqlite-magic-prefix "SQLite format 3\u0000")

(def ACTIVE-CYCLE-FILE ".loyly-active-cycle.json")

(def ^:private secret-patterns
  [{:id "anthropic-key" :re #"sk-ant-[A-Za-z0-9_-]{16,}"}
   {:id "openai-proj-key" :re #"sk-proj-[A-Za-z0-9_-]{16,}"}
   {:id "github-classic-pat" :re #"ghp_[A-Za-z0-9]{20,}"}
   {:id "github-fine-pat" :re #"github_pat_[A-Za-z0-9_]{20,}"}
   {:id "aws-access-key" :re #"AKIA[0-9A-Z]{16}"}
   {:id "pem-private-key" :re #"-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----"}
   {:id "pem-private-header" :re #"-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----"}])

(def ^:private redact-extra-patterns
  [#"Bearer\s+[A-Za-z0-9._-]{20,}"
   #"(?i)(api[_-]?key|password|passwd|secret|token)\s*[:=]\s*['\"]?[A-Za-z0-9._/+-]{12,}['\"]?"])

(defn scan-secret-patterns
  "Return vector of matched credential pattern IDs found in `text`, or empty vector when clean."
  [text]
  (let [s (str text)]
    (vec (keep (fn [{:keys [id re]}]
                 (when (re-find re s) id))
               secret-patterns))))

(defn redact-transcript-text
  "Scrub raw credential patterns and optional host path prefixes from a transcript string."
  ([text] (redact-transcript-text text nil))
  ([text {:keys [home-dir repo-dir scratch-dir]}]
   (let [s0 (reduce (fn [acc {:keys [re]}]
                      (str/replace acc re "[REDACTED_SECRET]"))
                    (str text)
                    secret-patterns)
         s1 (reduce (fn [acc re]
                      (str/replace acc re "[REDACTED_SECRET]"))
                    s0
                    redact-extra-patterns)
         replacements (remove (fn [[prefix _]] (str/blank? (str prefix)))
                              [[scratch-dir "<scratch>"]
                               [repo-dir "<repo>"]
                               [home-dir "$HOME"]])]
     (reduce (fn [acc [prefix tag]]
               (str/replace acc (str prefix) tag))
             s1
             replacements))))

(defn- safe-id [s]
  (let [cleaned (str/replace (str/trim (str s)) #"[^A-Za-z0-9._-]+" "-")]
    (if (str/blank? cleaned) "session" (subs cleaned 0 (min 64 (count cleaned))))))

(defn normalize-hook-payload
  "Normalize stdin JSON hook payloads from Claude Code, OpenAI Codex CLI, and Google Antigravity
   into a canonical {:transcript-path :session-id :harness :role :event :cwd} map."
  [payload]
  (let [m (if (map? payload) payload {})
        first-non-blank (fn [& vals]
                          (some (fn [v]
                                  (when (and (string? v) (not (str/blank? v)))
                                    (str/trim v)))
                                vals))
        tpath (first-non-blank (get m "agent_transcript_path")
                               (get m "transcript_path")
                               (get m "transcriptPath"))
        sid (first-non-blank (get m "agent_id")
                             (get m "session_id")
                             (get m "conversationId")
                             (get m "thread_id"))
        ws (get m "workspacePaths")
        cwd (first-non-blank (get m "cwd")
                             (when (sequential? ws) (first ws)))
        event (or (first-non-blank (get m "hook_event_name")
                                   (get m "event"))
                  "manual")
        harness (or (first-non-blank (get m "harness"))
                    (cond
                      (or (contains? m "transcriptPath") (contains? m "conversationId"))
                      "antigravity"
                      (or (contains? m "agent_type")
                          (contains? m "permission_mode")
                          (and tpath (str/includes? tpath "/.claude/")))
                      "claude-code"
                      (or (contains? m "thread_id")
                          (and tpath (str/includes? tpath "/.codex/")))
                      "codex"
                      :else "generic"))
        role (or (first-non-blank (get m "agent_type")
                                  (get m "role"))
                 (if (or (contains? m "agent_id")
                         (str/starts-with? (str/lower-case event) "subagent"))
                   "subagent"
                   "main"))]
    {:transcript-path tpath
     :session-id (safe-id (or sid "unknown"))
     :harness harness
     :role (safe-id role)
     :event event
     :cwd cwd}))

(defn resolve-active-cycle-scratch
  "Resolve active cycle scratch directory from explicit `scratch`, `LOYLY_CYCLE_SCRATCH` env,
   or `<cwd>/.loyly-active-cycle.json`. Returns nil when no cycle is active."
  [{:keys [scratch cwd env-map]}]
  (let [explicit (when (and (string? scratch) (not (str/blank? scratch))) (str/trim scratch))
        from-env (let [v (get env-map "LOYLY_CYCLE_SCRATCH")]
                   (when (and (string? v) (not (str/blank? v))) (str/trim v)))]
    (or explicit
        from-env
        (when (and (string? cwd) (not (str/blank? cwd)))
          (let [marker (plat/path cwd ACTIVE-CYCLE-FILE)]
            (when (plat/regular-file? marker)
              (let [doc (hjson/read-json (plat/read-text marker))
                    s (get doc "scratch")]
                (when (and (string? s) (not (str/blank? s))) (str/trim s)))))))))

(defn assert-sqlite-header!
  "Verify that `file-path` begins with the canonical 16-byte SQLite3 magic header."
  [file-path]
  (when-not (plat/regular-file? file-path)
    (throw (ex-info (str "SQLite artifact does not exist: " file-path) {:path file-path})))
  (let [bs (plat/read-bytes file-path)
        n (plat/byte-length bs)]
    (when (< n 16)
      (throw (ex-info (str "SQLite artifact is too small (< 16 bytes): " file-path) {:path file-path :size n})))
    (let [head (plat/bytes->utf8 bs)]
      (when-not (str/starts-with? head sqlite-magic-prefix)
        (throw (ex-info (str "file does not have a valid SQLite format 3 header: " file-path)
                        {:path file-path})))))
  file-path)

(defn- assert-no-secrets-in-file! [file-path role]
  (let [hits (scan-secret-patterns (plat/bytes->utf8 (plat/read-bytes file-path)))]
    (when (seq hits)
      (throw (ex-info (str "refusing to package " role " into OCI layout: secret pattern(s) detected: "
                           (str/join ", " hits))
                      {:role role :patterns hits}))))
  file-path)

(defn- write-blob-text! [layout-dir text]
  (let [hex (d/sha256-string text)
        blob-dir (plat/path layout-dir "blobs" "sha256")
        dst (plat/path blob-dir hex)]
    (plat/create-dirs blob-dir)
    (plat/write-text dst text)
    {:digest (str "sha256:" hex)
     :hex hex
     :size (plat/size dst)
     :path dst}))

(defn- write-blob-file! [layout-dir src-path]
  (let [hex (d/file-sha256 src-path)
        blob-dir (plat/path layout-dir "blobs" "sha256")
        dst (plat/path blob-dir hex)]
    (plat/create-dirs blob-dir)
    (when-not (plat/exists? dst)
      (plat/copy src-path dst))
    {:digest (str "sha256:" hex)
     :hex hex
     :size (plat/size dst)
     :path dst}))

(defn write-provenance-layout!
  "Write an OCI 1.1 Image Layout referrer artifact binding Pi durable SQLite provenance
   (`cycle-sqlite`, optional `session-sqlite`) and `provenance.json` to a cycle image `subject`.
   Merges non-destructively into an existing `index.json` when present."
  [{:keys [layout-dir cycle slice source-commit candidate-sha256 checklist-sha256 scores-sha256
           score panel-outcome subject-digest subject-size subject-media-type
           cycle-sqlite session-sqlite models snapshot-method]
    :or {subject-media-type OCI-IMAGE-MANIFEST-MEDIA-TYPE
         snapshot-method "VACUUM INTO"}}]
  (when (str/blank? (str layout-dir))
    (throw (ex-info "provenance layout requires layout-dir" {})))
  (assert-match! cycle cycle-re "provenance cycle must be two digits")
  (when (str/blank? (str slice))
    (throw (ex-info "provenance requires non-blank slice" {})))
  (assert-match! source-commit commit40-re "provenance source_commit must be 40 hex")
  (assert-match! candidate-sha256 sha256-re "provenance candidate_sha256 must be 64 hex")
  (assert-match! checklist-sha256 sha256-re "provenance checklist_sha256 must be 64 hex")
  (assert-match! scores-sha256 sha256-re "provenance scores_sha256 must be 64 hex")
  (assert-match! score score-re "provenance score must be <passed>/<total>")
  (when-not (contains? PANEL-OUTCOMES panel-outcome)
    (throw (ex-info (str "invalid provenance panel_outcome: " panel-outcome) {})))
  (assert-match! subject-digest sha256-prefixed-re
                 "provenance subject_digest must be sha256:<64-hex>")
  (when-not (and (integer? subject-size) (pos? subject-size))
    (throw (ex-info "provenance subject_size must be a positive integer" {:subject-size subject-size})))
  (assert-sqlite-header! cycle-sqlite)
  (assert-no-secrets-in-file! cycle-sqlite "cycle-audit.sqlite")
  (when session-sqlite
    (assert-sqlite-header! session-sqlite)
    (assert-no-secrets-in-file! session-sqlite "session-lineage.sqlite"))
  (plat/create-dirs layout-dir)
  (plat/write-text (plat/path layout-dir "oci-layout")
                   (str (hjson/compact-json (array-map "imageLayoutVersion" "1.0.0")) "\n"))
  (let [empty-cfg (write-blob-text! layout-dir OCI-EMPTY-CONFIG-BYTES)
        audit-blob (write-blob-file! layout-dir cycle-sqlite)
        session-blob (when session-sqlite (write-blob-file! layout-dir session-sqlite))
        sqlite-entries (cond-> [(array-map
                                 "role" "cycle-audit"
                                 "title" "cycle-audit.sqlite"
                                 "mediaType" MEDIA-TYPE-CYCLE-AUDIT-SQLITE
                                 "digest" (:digest audit-blob)
                                 "size" (:size audit-blob)
                                 "snapshot_method" snapshot-method)]
                         session-blob
                         (conj (array-map
                                "role" "session-lineage"
                                "title" "session-lineage.sqlite"
                                "mediaType" MEDIA-TYPE-SESSION-LINEAGE-SQLITE
                                "digest" (:digest session-blob)
                                "size" (:size session-blob)
                                "snapshot_method" snapshot-method)))
        subject-desc (array-map
                      "mediaType" subject-media-type
                      "digest" subject-digest
                      "size" subject-size)
        prov-doc (cond-> (array-map
                          "schema" PROVENANCE-SCHEMA
                          "cycle" cycle
                          "slice" slice
                          "subject" subject-desc
                          "source_commit" source-commit
                          "candidate_sha256" candidate-sha256
                          "checklist_sha256" checklist-sha256
                          "scores_sha256" scores-sha256
                          "score" score
                          "panel_outcome" panel-outcome
                          "sqlite_artifacts" sqlite-entries)
                   (seq models) (assoc "models" models))
        prov-blob (write-blob-text! layout-dir (str (hjson/compact-json prov-doc) "\n"))
        layers (cond-> [(array-map
                         "mediaType" MEDIA-TYPE-PROVENANCE-JSON
                         "digest" (:digest prov-blob)
                         "size" (:size prov-blob)
                         "annotations" (array-map "org.opencontainers.image.title" "provenance.json"))
                        (array-map
                         "mediaType" MEDIA-TYPE-CYCLE-AUDIT-SQLITE
                         "digest" (:digest audit-blob)
                         "size" (:size audit-blob)
                         "annotations" (array-map "org.opencontainers.image.title" "cycle-audit.sqlite"))]
                 session-blob
                 (conj (array-map
                        "mediaType" MEDIA-TYPE-SESSION-LINEAGE-SQLITE
                        "digest" (:digest session-blob)
                        "size" (:size session-blob)
                        "annotations" (array-map "org.opencontainers.image.title" "session-lineage.sqlite"))))
        annotations (cond-> (array-map
                             "io.loyly.cycle" cycle
                             "io.loyly.slice" slice
                             "io.loyly.source-commit" source-commit
                             "io.loyly.candidate-sha256" candidate-sha256
                             "io.loyly.checklist-sha256" checklist-sha256
                             "io.loyly.scores-sha256" scores-sha256
                             "io.loyly.pi-audit-sqlite-sha256" (:hex audit-blob))
                      session-blob
                      (assoc "io.loyly.pi-session-sqlite-sha256" (:hex session-blob)))
        manifest (array-map
                  "schemaVersion" 2
                  "mediaType" OCI-IMAGE-MANIFEST-MEDIA-TYPE
                  "artifactType" OCI-PROVENANCE-ARTIFACT-TYPE
                  "config" (array-map
                            "mediaType" OCI-EMPTY-CONFIG-MEDIA-TYPE
                            "digest" (:digest empty-cfg)
                            "size" (:size empty-cfg))
                  "layers" layers
                  "subject" subject-desc
                  "annotations" annotations)
        manifest-blob (write-blob-text! layout-dir (str (hjson/compact-json manifest) "\n"))
        manifest-desc (array-map
                       "mediaType" OCI-IMAGE-MANIFEST-MEDIA-TYPE
                       "artifactType" OCI-PROVENANCE-ARTIFACT-TYPE
                       "digest" (:digest manifest-blob)
                       "size" (:size manifest-blob)
                       "annotations" (array-map
                                      "io.loyly.cycle" cycle
                                      "io.loyly.subject-digest" subject-digest))
        index-path (plat/path layout-dir "index.json")
        existing-manifests (if (plat/regular-file? index-path)
                             (let [idx (hjson/read-json (plat/read-text index-path))]
                               (vec (remove #(= (get % "digest") (:digest manifest-blob))
                                            (get idx "manifests" []))))
                             [])
        index-doc (array-map
                   "schemaVersion" 2
                   "mediaType" OCI-IMAGE-INDEX-MEDIA-TYPE
                   "manifests" (conj existing-manifests manifest-desc))]
    (plat/write-text index-path (str (hjson/compact-json index-doc) "\n"))
    (cond-> (array-map
             "schema" PROVENANCE-SCHEMA
             "layout_dir" (plat/absolutize layout-dir)
             "provenance_manifest_digest" (:digest manifest-blob)
             "subject_digest" subject-digest
             "pi_audit_sqlite_sha256" (:hex audit-blob)
             "provenance_json_sha256" (:hex prov-blob)
             "layer_count" (count layers))
      session-blob (assoc "pi_session_sqlite_sha256" (:hex session-blob)))))

(defn- verify-blob! [layout-dir desc label]
  (let [digest (get desc "digest")
        expected-size (get desc "size")]
    (assert-match! digest sha256-prefixed-re (str label " digest must be sha256:<64-hex>"))
    (let [hex (subs digest 7)
          p (plat/path layout-dir "blobs" "sha256" hex)]
      (when-not (plat/regular-file? p)
        (throw (ex-info (str "missing OCI blob for " label ": " digest) {:digest digest :path p})))
      (let [actual-hex (d/file-sha256 p)
            actual-size (plat/size p)]
        (when-not (= actual-hex hex)
          (throw (ex-info (str "OCI blob digest mismatch for " label ": expected " hex " got " actual-hex)
                          {:expected hex :actual actual-hex :path p})))
        (when (and (integer? expected-size) (not= actual-size expected-size))
          (throw (ex-info (str "OCI blob size mismatch for " label ": expected " expected-size " got " actual-size)
                          {:expected expected-size :actual actual-size :path p})))
        {:path p :hex hex :digest digest :size actual-size}))))

(defn verify-provenance-layout
  "Verify an OCI 1.1 provenance referrer layout: oci-layout, index.json, manifest,
   empty config, provenance.json, SQLite magic headers, and all blob SHA-256 digests."
  [layout-dir]
  (let [oci-layout-path (plat/path layout-dir "oci-layout")
        index-path (plat/path layout-dir "index.json")]
    (when-not (and (plat/regular-file? oci-layout-path) (plat/regular-file? index-path))
      (throw (ex-info (str "invalid OCI layout (missing oci-layout or index.json): " layout-dir)
                      {:layout-dir layout-dir})))
    (let [layout-meta (hjson/read-json (plat/read-text oci-layout-path))
          _ (when-not (= "1.0.0" (get layout-meta "imageLayoutVersion"))
              (throw (ex-info "unsupported oci-layout imageLayoutVersion" {:meta layout-meta})))
          index-doc (hjson/read-json (plat/read-text index-path))
          prov-descs (filter #(= OCI-PROVENANCE-ARTIFACT-TYPE (get % "artifactType"))
                             (get index-doc "manifests" []))]
      (when (empty? prov-descs)
        (throw (ex-info "OCI layout index.json has no loyly pi-provenance referrer manifest"
                        {:layout-dir layout-dir})))
      (let [desc (last prov-descs)
            mblob (verify-blob! layout-dir desc "provenance manifest")
            manifest (hjson/read-json (plat/read-text (:path mblob)))
            _ (when-not (= OCI-PROVENANCE-ARTIFACT-TYPE (get manifest "artifactType"))
                (throw (ex-info "manifest artifactType mismatch" {})))
            cfg-blob (verify-blob! layout-dir (get manifest "config") "empty config")
            _ (when-not (= OCI-EMPTY-CONFIG-DIGEST (:digest cfg-blob))
                (throw (ex-info "provenance manifest empty config digest mismatch"
                                {:expected OCI-EMPTY-CONFIG-DIGEST :actual (:digest cfg-blob)})))
            subject (get manifest "subject")
            _ (assert-match! (get subject "digest") sha256-prefixed-re
                             "provenance manifest subject.digest must be sha256:<64-hex>")
            layers (get manifest "layers" [])
            verified-layers (mapv (fn [l]
                                    (let [vb (verify-blob! layout-dir l (or (get-in l ["annotations" "org.opencontainers.image.title"])
                                                                            (get l "mediaType")))
                                          mt (get l "mediaType")]
                                      (when (or (= mt MEDIA-TYPE-CYCLE-AUDIT-SQLITE)
                                                (= mt MEDIA-TYPE-SESSION-LINEAGE-SQLITE))
                                        (assert-sqlite-header! (:path vb))
                                        (assert-no-secrets-in-file! (:path vb) mt))
                                      (assoc vb :media-type mt)))
                                  layers)
            prov-layer (first (filter #(= MEDIA-TYPE-PROVENANCE-JSON (:media-type %)) verified-layers))
            audit-layer (first (filter #(= MEDIA-TYPE-CYCLE-AUDIT-SQLITE (:media-type %)) verified-layers))
            session-layer (first (filter #(= MEDIA-TYPE-SESSION-LINEAGE-SQLITE (:media-type %)) verified-layers))]
        (when-not (and prov-layer audit-layer)
          (throw (ex-info "provenance manifest must include provenance.json and cycle-audit.sqlite layers" {})))
        (let [prov-doc (hjson/read-json (plat/read-text (:path prov-layer)))
              ann (get manifest "annotations")]
          (when-not (= PROVENANCE-SCHEMA (get prov-doc "schema"))
            (throw (ex-info "provenance.json schema mismatch" {})))
          (when-not (= (get-in prov-doc ["subject" "digest"]) (get subject "digest"))
            (throw (ex-info "provenance.json subject.digest differs from manifest subject.digest" {})))
          (when-not (= (:hex audit-layer) (get ann "io.loyly.pi-audit-sqlite-sha256"))
            (throw (ex-info "manifest annotation io.loyly.pi-audit-sqlite-sha256 differs from blob" {})))
          (cond-> (array-map
                   "ok" true
                   "schema" PROVENANCE-SCHEMA
                   "cycle" (get prov-doc "cycle")
                   "slice" (get prov-doc "slice")
                   "provenance_manifest_digest" (:digest mblob)
                   "subject_digest" (get subject "digest")
                   "pi_audit_sqlite_sha256" (:hex audit-layer)
                   "layer_count" (count verified-layers))
            session-layer (assoc "pi_session_sqlite_sha256" (:hex session-layer))))))))

(defn validate-cycle-dir
  "Validate a staged /cycle directory: require checklist.json, scores.json, and raw allure-results/,
   and refuse derived allure-report/ bundles."
  [cycle-dir]
  (when-not (plat/directory? cycle-dir)
    (throw (ex-info (str "staged cycle directory does not exist: " cycle-dir) {:cycle-dir cycle-dir})))
  (when (plat/exists? (plat/path cycle-dir "allure-report"))
    (throw (ex-info "derived 'allure-report/' must not be packaged in /cycle; store raw allure-results/ only"
                    {:cycle-dir cycle-dir})))
  (doseq [f ["checklist.json" "scores.json"]]
    (when-not (plat/regular-file? (plat/path cycle-dir f))
      (throw (ex-info (str "staged /cycle missing required file: " f) {:file f}))))
  (when-not (plat/directory? (plat/path cycle-dir "allure-results"))
    (throw (ex-info "staged /cycle missing required directory: allure-results" {:cycle-dir cycle-dir})))
  {:cycle-dir (plat/absolutize cycle-dir)
   :checklist-sha256 (d/file-sha256 (plat/path cycle-dir "checklist.json"))
   :scores-sha256 (d/file-sha256 (plat/path cycle-dir "scores.json"))})

(defn verify-filed-receipt
  "Verify harness/cycles/<CC>/oci.json against the filed checklist.json and scores.json on disk."
  [repo cycle]
  (assert-match! cycle cycle-re "cycle must be two digits")
  (let [dir (plat/path repo "harness" "cycles" cycle)
        cl-path (plat/path dir "checklist.json")
        sc-path (plat/path dir "scores.json")
        oci-path (plat/path dir "oci.json")]
    (doseq [p [cl-path sc-path oci-path]]
      (when-not (plat/regular-file? p)
        (throw (ex-info (str "missing cycle filing file: " p) {:path p}))))
    (let [receipt (validate-receipt (hjson/read-json (plat/read-text oci-path)))
          actual-cl (d/file-sha256 cl-path)
          actual-sc (d/file-sha256 sc-path)]
      (when-not (= cycle (str-val receipt "cycle"))
        (throw (ex-info "oci.json cycle differs from directory" {:expected cycle :actual (str-val receipt "cycle")})))
      (when-not (= actual-cl (str-val receipt "checklist_sha256"))
        (throw (ex-info "oci.json checklist_sha256 differs from filed checklist.json" {})))
      (when-not (= actual-sc (str-val receipt "scores_sha256"))
        (throw (ex-info "oci.json scores_sha256 differs from filed scores.json" {})))
      receipt)))
