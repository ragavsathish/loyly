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
(def ACTIVE-CYCLE-FILE ".loyly-active-cycle.json")

(def INFRA-STATE-SCHEMA "loyly.infra-state.v1")
(def OCI-INFRA-STATE-ARTIFACT-TYPE "application/vnd.loyly.infra-state.v1")
(def MEDIA-TYPE-INFRA-STATE-META-JSON "application/vnd.loyly.infra-state-meta.v1+json")

(def INFRA-STATE-ENGINES
  "Supported IaC / orchestrator state engines packaged as OCI 1.1 referrer layers."
  {"pulumi"            {:media-type "application/vnd.loyly.infra-state.pulumi.v1+json"
                        :title "pulumi-state.json" :format :json :tool "Pulumi"}
   "terraform"         {:media-type "application/vnd.loyly.infra-state.terraform.v1+json"
                        :title "terraform.tfstate" :format :json :tool "Terraform"}
   "kubernetes-sqlite" {:media-type "application/vnd.loyly.infra-state.k8s-sqlite.v1+sqlite3"
                        :title "k8s-state.sqlite" :format :sqlite :tool "Kubernetes"}
   "kubernetes-etcd"   {:media-type "application/vnd.loyly.infra-state.k8s-etcd.v1+octet-stream"
                        :title "etcd-snapshot.db" :format :binary :tool "etcd"}
   "aws-cdk"           {:media-type "application/vnd.loyly.infra-state.aws-cdk.v1+json"
                        :title "cdk-state.json" :format :json :tool "AWS-CDK"}})

(def ^:private sha256-re #"^[0-9a-f]{64}$")
(def ^:private sha256-prefixed-re #"^sha256:[0-9a-f]{64}$")
(def ^:private commit40-re #"^[0-9a-f]{40}$")
(def ^:private cycle-re #"^[0-9]{2}$")
(def ^:private score-re #"^[0-9]+/[0-9]+$")
(def ^:private pinned-base-re #"^[^\s]+@sha256:[0-9a-f]{64}$")
(def ^:private sqlite-magic-prefix "SQLite format 3\u0000")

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

;; ---- Validation primitives -------------------------------------------------

(defn- check!
  ([ok? msg] (check! ok? msg {}))
  ([ok? msg data] (when-not ok? (throw (ex-info msg data)))))

(defn- non-blank [v]
  (when (and (string? v) (not (str/blank? v))) (str/trim v)))

(defn- str-val [m k]
  (let [v (or (get m k) (get m (keyword (str/replace k "_" "-"))))]
    (when (string? v) (str/trim v))))

(defn- assert-match! [v re msg]
  (check! (and (string? v) (re-matches re v)) msg {:value v})
  v)

(defn- validate-core-cycle-fields!
  "Validate the 8 canonical cycle attestation fields across labels, receipts, and provenance."
  [m prefix]
  (doseq [[k rule msg] [["cycle" cycle-re (str prefix " cycle must be two digits")]
                        ["slice" :non-blank (str prefix " requires a non-blank slice")]
                        ["source_commit" commit40-re (str prefix " source_commit must be 40 hex")]
                        ["candidate_sha256" sha256-re (str prefix " candidate_sha256 must be 64 hex")]
                        ["checklist_sha256" sha256-re (str prefix " checklist_sha256 must be 64 hex")]
                        ["scores_sha256" sha256-re (str prefix " scores_sha256 must be 64 hex")]
                        ["score" score-re (str prefix " score must be <passed>/<total>")]
                        ["panel_outcome" PANEL-OUTCOMES (str "invalid " prefix " panel_outcome")]]]
    (let [v (str-val m k)]
      (cond
        (= rule :non-blank) (check! (some? (non-blank v)) msg {:field k :value v})
        (set? rule) (check! (contains? rule v) (str msg ": " v) {:field k :value v})
        :else (assert-match! v rule msg)))))

;; ---- OCI Dockerfile & receipt contract -------------------------------------

(defn validate-base-image
  "Require a digest-pinned OCI base image (<ref>@sha256:<64-hex>)."
  [base-image]
  (assert-match! base-image pinned-base-re
                 (str "cycle OCI base_image must be digest-pinned (<ref>@sha256:<64-hex>): " base-image)))

(defn validate-user
  "Require an explicit non-root container USER."
  [user]
  (let [u (non-blank user)]
    (check! (and u (not (#{"root" "0"} u)) (not (str/starts-with? u "0:")))
            (str "cycle OCI user must be non-root: " user) {:user user})
    u))

(defn build-labels
  "Build canonical OCI + io.loyly.* labels for a scored cycle image."
  [{:keys [source-url source-commit cycle slice score panel-outcome
           candidate-sha256 checklist-sha256 scores-sha256] :as spec}]
  (check! (some? (non-blank source-url)) "cycle OCI requires a non-blank source-url")
  (validate-core-cycle-fields! spec "cycle OCI")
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
        _ (check! (and (integer? port) (pos? port) (<= port 65535))
                  "cycle OCI port must be 1..65535" {:port port})
        label-lines (map (fn [[k v]] (str "      " k "=\"" (str/replace v "\"" "\\\"") "\"")) labels)]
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
  (check! (map? receipt) "cycle OCI receipt must be a map")
  (check! (= SCHEMA (str-val receipt "schema"))
          (str "cycle OCI receipt schema must be " SCHEMA) {:schema (str-val receipt "schema")})
  (validate-core-cycle-fields! receipt "receipt")
  (check! (some? (non-blank (str-val receipt "image"))) "receipt requires a non-blank image reference")
  (assert-match! (str-val receipt "image_id") sha256-prefixed-re "receipt image_id must be sha256:<64-hex>")
  (let [pushed? (if (contains? receipt "pushed") (get receipt "pushed") (:pushed receipt))
        img-digest (str-val receipt "image_digest")]
    (check! (boolean? pushed?) "receipt pushed must be boolean")
    (check! (or (not pushed?) (and img-digest (re-matches sha256-prefixed-re img-digest)))
            "receipt claiming pushed: true requires a registry image_digest (sha256:<64-hex>)")
    (when img-digest
      (assert-match! img-digest sha256-prefixed-re "receipt image_digest must be sha256:<64-hex>"))
    (doseq [k ["provenance_manifest_digest" "infra_state_manifest_digest"]]
      (when-let [v (str-val receipt k)]
        (assert-match! v sha256-prefixed-re (str "receipt " k " must be sha256:<64-hex>"))))
    (doseq [k ["pi_audit_sqlite_sha256" "pi_session_sqlite_sha256" "provenance_layout_sha256" "infra_state_sha256"]]
      (when-let [v (str-val receipt k)]
        (assert-match! v sha256-re (str "receipt " k " must be 64 hex")))))
  receipt)

;; ---- Secret scanning, redaction & transcript hook normalization ------------

(defn scan-secret-patterns
  "Return vector of matched credential pattern IDs found in `text`, or empty vector when clean."
  [text]
  (let [s (str text)]
    (vec (keep (fn [{:keys [id re]}] (when (re-find re s) id)) secret-patterns))))

(defn redact-transcript-text
  "Scrub raw credential patterns and optional host path prefixes from a transcript string."
  ([text] (redact-transcript-text text nil))
  ([text {:keys [home-dir repo-dir scratch-dir]}]
   (let [all-res (concat (map :re secret-patterns) redact-extra-patterns)
         s1 (reduce #(str/replace %1 %2 "[REDACTED_SECRET]") (str text) all-res)
         paths (remove (fn [[p _]] (str/blank? (str p)))
                       [[scratch-dir "<scratch>"] [repo-dir "<repo>"] [home-dir "$HOME"]])]
     (reduce (fn [acc [prefix tag]] (str/replace acc (str prefix) tag)) s1 paths))))

(defn- safe-id [s]
  (let [cleaned (str/replace (str/trim (str s)) #"[^A-Za-z0-9._-]+" "-")]
    (if (str/blank? cleaned) "session" (subs cleaned 0 (min 64 (count cleaned))))))

(defn normalize-hook-payload
  "Normalize stdin JSON hook payloads from Claude Code, OpenAI Codex CLI, and Google Antigravity
   into a canonical {:transcript-path :session-id :harness :role :event :cwd} map."
  [payload]
  (let [m (if (map? payload) payload {})
        pick (fn [& vals] (some non-blank vals))
        tpath (pick (get m "agent_transcript_path") (get m "transcript_path") (get m "transcriptPath"))
        sid (pick (get m "agent_id") (get m "session_id") (get m "conversationId") (get m "thread_id"))
        ws (get m "workspacePaths")
        cwd (pick (get m "cwd") (when (sequential? ws) (first ws)))
        event (or (pick (get m "hook_event_name") (get m "event")) "manual")
        harness (or (pick (get m "harness"))
                    (cond
                      (or (contains? m "transcriptPath") (contains? m "conversationId")) "antigravity"
                      (or (contains? m "agent_type") (contains? m "permission_mode")
                          (and tpath (str/includes? tpath "/.claude/"))) "claude-code"
                      (or (contains? m "thread_id") (and tpath (str/includes? tpath "/.codex/"))) "codex"
                      :else "generic"))
        role (or (pick (get m "agent_type") (get m "role"))
                 (if (or (contains? m "agent_id")
                         (str/starts-with? (str/lower-case event) "subagent"))
                   "subagent" "main"))]
    {:transcript-path tpath :session-id (safe-id (or sid "unknown"))
     :harness harness :role (safe-id role) :event event :cwd cwd}))

(defn resolve-active-cycle-scratch
  "Resolve active cycle scratch directory from explicit `scratch`, `LOYLY_CYCLE_SCRATCH` env,
   or `<cwd>/.loyly-active-cycle.json`. Returns nil when no cycle is active."
  [{:keys [scratch cwd env-map]}]
  (or (non-blank scratch)
      (non-blank (get env-map "LOYLY_CYCLE_SCRATCH"))
      (when-let [c (non-blank cwd)]
        (let [marker (plat/path c ACTIVE-CYCLE-FILE)]
          (when (plat/regular-file? marker)
            (non-blank (get (hjson/read-json (plat/read-text marker)) "scratch")))))))

;; ---- OCI 1.1 provenance referrer layout ------------------------------------

(defn assert-sqlite-header!
  "Verify that `file-path` begins with the canonical 16-byte SQLite3 magic header."
  [file-path]
  (check! (plat/regular-file? file-path) (str "SQLite artifact does not exist: " file-path) {:path file-path})
  (let [bs (plat/read-bytes file-path)
        n (plat/byte-length bs)]
    (check! (>= n 16) (str "SQLite artifact is too small (< 16 bytes): " file-path) {:path file-path :size n})
    (check! (str/starts-with? (plat/bytes->utf8 bs) sqlite-magic-prefix)
            (str "file does not have a valid SQLite format 3 header: " file-path) {:path file-path}))
  file-path)

(defn- find-tool [name]
  (let [env (plat/getenv)
        home (or (get env "HOME") "")
        local-bin (when-not (str/blank? home) (plat/path home ".local" "bin" name))
        path-dirs (remove str/blank? (str/split (or (get env "PATH") "") #":"))]
    (or (when (and local-bin (plat/regular-file? local-bin)) local-bin)
        (first (keep (fn [d]
                       (let [p (plat/path d name)]
                         (when (plat/regular-file? p) p)))
                     path-dirs)))))

(defn gitleaks-scan-text
  "Scan `text` using `gitleaks detect --no-git` (150+ provider secret signatures)
   when installed, falling back to built-in regex patterns otherwise."
  [text]
  (let [s (str text)
        regex-hits (scan-secret-patterns s)]
    (if-let [gl (find-tool "gitleaks")]
      (let [tmp (plat/path (plat/temp-dir) (str "loyly-gl-" (plat/random-uuid-str)))
            src-file (plat/path tmp "scan.txt")
            rep-file (plat/path tmp "report.json")]
        (plat/create-dirs tmp)
        (try
          (plat/write-text src-file s)
          (let [res (plat/exec-sync [gl "detect" "--no-git" "--source" src-file
                                     "--report-format" "json" "--report-path" rep-file
                                     "--exit-code" "0" "--no-banner"])]
            (when-not (zero? (:exit res))
              (throw (ex-info (str "gitleaks failed: " (str/trim (str (:err res) " " (:out res)))) res)))
            (let [raw (when (plat/regular-file? rep-file)
                        (let [txt (str/trim (plat/read-text rep-file))]
                          (when-not (or (str/blank? txt) (= "null" txt))
                            (hjson/read-json txt))))
                  gl-findings (if (vector? raw) raw [])
                  gl-rules (vec (distinct (keep #(get % "RuleID") gl-findings)))]
              {"schema" "loyly.secret-scan.v1"
               "scanner" "gitleaks"
               "clean" (and (empty? gl-findings) (empty? regex-hits))
               "gitleaks_count" (count gl-findings)
               "gitleaks_rules" gl-rules
               "regex_rules" regex-hits
               "findings" (mapv (fn [f]
                                  {"rule" (get f "RuleID")
                                   "description" (get f "Description")
                                   "line" (get f "StartLine")
                                   "secret" (get f "Secret")})
                                gl-findings)}))
          (finally
            (plat/delete-tree tmp))))
      {"schema" "loyly.secret-scan.v1"
       "scanner" "regex-fallback"
       "clean" (empty? regex-hits)
       "gitleaks_count" 0
       "gitleaks_rules" []
       "regex_rules" regex-hits
       "findings" []})))

(defn gitleaks-redact-text
  "Redact secrets using gitleaks findings (when installed) plus built-in regex and path scrubbing."
  ([text] (gitleaks-redact-text text nil))
  ([text opts]
   (let [scan (gitleaks-scan-text text)
         gl-redacted (reduce (fn [acc f]
                               (let [sec (get f "secret")
                                     rule (or (get f "rule") "secret")]
                                 (if (and (string? sec) (not (str/blank? sec)))
                                   (str/replace acc sec (str "[REDACTED_SECRET:" rule "]"))
                                   acc)))
                             (str text)
                             (get scan "findings"))]
     {:text (redact-transcript-text gl-redacted opts)
      :scanner (get scan "scanner")
      :gitleaks-redactions (get scan "gitleaks_count")})))

(defn- assert-no-secrets-in-file! [file-path role]
  (let [scan (gitleaks-scan-text (plat/bytes->utf8 (plat/read-bytes file-path)))
        hits (vec (distinct (concat (get scan "gitleaks_rules") (get scan "regex_rules"))))]
    (check! (empty? hits)
            (str "refusing to package " role " into OCI layout: secret pattern(s) detected ("
                 (get scan "scanner") "): " (str/join ", " hits))
            {:role role :scanner (get scan "scanner") :patterns hits}))
  file-path)

(defn- write-blob! [layout-dir hex write-fn]
  (let [blob-dir (plat/path layout-dir "blobs" "sha256")
        dst (plat/path blob-dir hex)]
    (plat/create-dirs blob-dir)
    (write-fn dst)
    {:digest (str "sha256:" hex) :hex hex :size (plat/size dst) :path dst}))

(defn- write-blob-text! [layout-dir text]
  (write-blob! layout-dir (d/sha256-string text) #(plat/write-text % text)))

(defn- write-blob-file! [layout-dir src-path]
  (write-blob! layout-dir (d/file-sha256 src-path) #(when-not (plat/exists? %) (plat/copy src-path %))))

(defn- oci-layer [media-type blob title]
  (array-map "mediaType" media-type "digest" (:digest blob) "size" (:size blob)
             "annotations" (array-map "org.opencontainers.image.title" title)))

(defn- sqlite-meta [role title media-type blob snapshot-method]
  (array-map "role" role "title" title "mediaType" media-type
             "digest" (:digest blob) "size" (:size blob) "snapshot_method" snapshot-method))

(defn write-provenance-layout!
  "Write an OCI 1.1 Image Layout referrer artifact binding Pi durable SQLite provenance
   (`cycle-sqlite`, optional `session-sqlite`) and `provenance.json` to a cycle image `subject`.
   Merges non-destructively into an existing `index.json` when present."
  [{:keys [layout-dir cycle slice source-commit candidate-sha256 checklist-sha256 scores-sha256
           score panel-outcome subject-digest subject-size subject-media-type
           cycle-sqlite session-sqlite models snapshot-method]
    :or {subject-media-type OCI-IMAGE-MANIFEST-MEDIA-TYPE
         snapshot-method "VACUUM INTO"}
    :as spec}]
  (check! (some? (non-blank (str layout-dir))) "provenance layout requires layout-dir")
  (validate-core-cycle-fields! spec "provenance")
  (assert-match! subject-digest sha256-prefixed-re "provenance subject_digest must be sha256:<64-hex>")
  (check! (and (integer? subject-size) (pos? subject-size))
          "provenance subject_size must be a positive integer" {:subject-size subject-size})
  (doseq [[p role] (keep (fn [[p r]] (when p [p r]))
                         [[cycle-sqlite "cycle-audit.sqlite"] [session-sqlite "session-lineage.sqlite"]])]
    (assert-sqlite-header! p)
    (assert-no-secrets-in-file! p role))
  (plat/create-dirs layout-dir)
  (plat/write-text (plat/path layout-dir "oci-layout")
                   (str (hjson/compact-json (array-map "imageLayoutVersion" "1.0.0")) "\n"))
  (let [empty-cfg (write-blob-text! layout-dir OCI-EMPTY-CONFIG-BYTES)
        audit-blob (write-blob-file! layout-dir cycle-sqlite)
        session-blob (when session-sqlite (write-blob-file! layout-dir session-sqlite))
        sqlite-entries (cond-> [(sqlite-meta "cycle-audit" "cycle-audit.sqlite" MEDIA-TYPE-CYCLE-AUDIT-SQLITE audit-blob snapshot-method)]
                         session-blob
                         (conj (sqlite-meta "session-lineage" "session-lineage.sqlite" MEDIA-TYPE-SESSION-LINEAGE-SQLITE session-blob snapshot-method)))
        subject-desc (array-map "mediaType" subject-media-type "digest" subject-digest "size" subject-size)
        prov-doc (cond-> (array-map "schema" PROVENANCE-SCHEMA "cycle" cycle "slice" slice
                                    "subject" subject-desc "source_commit" source-commit
                                    "candidate_sha256" candidate-sha256 "checklist_sha256" checklist-sha256
                                    "scores_sha256" scores-sha256 "score" score
                                    "panel_outcome" panel-outcome "sqlite_artifacts" sqlite-entries)
                   (seq models) (assoc "models" models))
        prov-blob (write-blob-text! layout-dir (str (hjson/compact-json prov-doc) "\n"))
        layers (cond-> [(oci-layer MEDIA-TYPE-PROVENANCE-JSON prov-blob "provenance.json")
                        (oci-layer MEDIA-TYPE-CYCLE-AUDIT-SQLITE audit-blob "cycle-audit.sqlite")]
                 session-blob
                 (conj (oci-layer MEDIA-TYPE-SESSION-LINEAGE-SQLITE session-blob "session-lineage.sqlite")))
        annotations (cond-> (array-map "io.loyly.cycle" cycle "io.loyly.slice" slice
                                       "io.loyly.source-commit" source-commit
                                       "io.loyly.candidate-sha256" candidate-sha256
                                       "io.loyly.checklist-sha256" checklist-sha256
                                       "io.loyly.scores-sha256" scores-sha256
                                       "io.loyly.pi-audit-sqlite-sha256" (:hex audit-blob))
                      session-blob (assoc "io.loyly.pi-session-sqlite-sha256" (:hex session-blob)))
        manifest (array-map "schemaVersion" 2 "mediaType" OCI-IMAGE-MANIFEST-MEDIA-TYPE
                            "artifactType" OCI-PROVENANCE-ARTIFACT-TYPE
                            "config" (array-map "mediaType" OCI-EMPTY-CONFIG-MEDIA-TYPE
                                                "digest" (:digest empty-cfg) "size" (:size empty-cfg))
                            "layers" layers "subject" subject-desc "annotations" annotations)
        manifest-blob (write-blob-text! layout-dir (str (hjson/compact-json manifest) "\n"))
        manifest-desc (array-map "mediaType" OCI-IMAGE-MANIFEST-MEDIA-TYPE
                                 "artifactType" OCI-PROVENANCE-ARTIFACT-TYPE
                                 "digest" (:digest manifest-blob) "size" (:size manifest-blob)
                                 "annotations" (array-map "io.loyly.cycle" cycle "io.loyly.subject-digest" subject-digest))
        index-path (plat/path layout-dir "index.json")
        existing (if (plat/regular-file? index-path)
                   (vec (remove #(= (get % "digest") (:digest manifest-blob))
                                (get (hjson/read-json (plat/read-text index-path)) "manifests" [])))
                   [])]
    (plat/write-text index-path
                     (str (hjson/compact-json (array-map "schemaVersion" 2
                                                         "mediaType" OCI-IMAGE-INDEX-MEDIA-TYPE
                                                         "manifests" (conj existing manifest-desc))) "\n"))
    (cond-> (array-map "schema" PROVENANCE-SCHEMA "layout_dir" (plat/absolutize layout-dir)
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
      (check! (plat/regular-file? p) (str "missing OCI blob for " label ": " digest) {:digest digest :path p})
      (let [actual-hex (d/file-sha256 p)
            actual-size (plat/size p)]
        (check! (= actual-hex hex) (str "OCI blob digest mismatch for " label ": expected " hex " got " actual-hex)
                {:expected hex :actual actual-hex :path p})
        (check! (or (not (integer? expected-size)) (= actual-size expected-size))
                (str "OCI blob size mismatch for " label ": expected " expected-size " got " actual-size)
                {:expected expected-size :actual actual-size :path p})
        {:path p :hex hex :digest digest :size actual-size}))))

(defn verify-provenance-layout
  "Verify an OCI 1.1 provenance referrer layout: oci-layout, index.json, manifest,
   empty config, provenance.json, SQLite magic headers, and all blob SHA-256 digests.
   Pass `{:require-sessions? true}` to fail when `session-lineage.sqlite` is absent."
  ([layout-dir] (verify-provenance-layout layout-dir {}))
  ([layout-dir {:keys [require-sessions?]}]
   (let [oci-layout-path (plat/path layout-dir "oci-layout")
         index-path (plat/path layout-dir "index.json")]
     (check! (and (plat/regular-file? oci-layout-path) (plat/regular-file? index-path))
             (str "invalid OCI layout (missing oci-layout or index.json): " layout-dir) {:layout-dir layout-dir})
     (let [layout-meta (hjson/read-json (plat/read-text oci-layout-path))
           _ (check! (= "1.0.0" (get layout-meta "imageLayoutVersion")) "unsupported oci-layout imageLayoutVersion" {:meta layout-meta})
           prov-descs (filter #(= OCI-PROVENANCE-ARTIFACT-TYPE (get % "artifactType"))
                              (get (hjson/read-json (plat/read-text index-path)) "manifests" []))]
       (check! (seq prov-descs) "OCI layout index.json has no loyly pi-provenance referrer manifest" {:layout-dir layout-dir})
       (let [mblob (verify-blob! layout-dir (last prov-descs) "provenance manifest")
             manifest (hjson/read-json (plat/read-text (:path mblob)))
             _ (check! (= OCI-PROVENANCE-ARTIFACT-TYPE (get manifest "artifactType")) "manifest artifactType mismatch")
             cfg-blob (verify-blob! layout-dir (get manifest "config") "empty config")
             _ (check! (= OCI-EMPTY-CONFIG-DIGEST (:digest cfg-blob)) "provenance manifest empty config digest mismatch"
                       {:expected OCI-EMPTY-CONFIG-DIGEST :actual (:digest cfg-blob)})
             subject (get manifest "subject")
             _ (assert-match! (get subject "digest") sha256-prefixed-re "provenance manifest subject.digest must be sha256:<64-hex>")
             verified-layers (mapv (fn [l]
                                     (let [mt (get l "mediaType")
                                           vb (verify-blob! layout-dir l (or (get-in l ["annotations" "org.opencontainers.image.title"]) mt))]
                                       (when (#{MEDIA-TYPE-CYCLE-AUDIT-SQLITE MEDIA-TYPE-SESSION-LINEAGE-SQLITE} mt)
                                         (assert-sqlite-header! (:path vb))
                                         (assert-no-secrets-in-file! (:path vb) mt))
                                       (assoc vb :media-type mt)))
                                   (get manifest "layers" []))
             by-mt (into {} (map (juxt :media-type identity)) verified-layers)
             prov-layer (get by-mt MEDIA-TYPE-PROVENANCE-JSON)
             audit-layer (get by-mt MEDIA-TYPE-CYCLE-AUDIT-SQLITE)
             session-layer (get by-mt MEDIA-TYPE-SESSION-LINEAGE-SQLITE)]
         (check! (and prov-layer audit-layer) "provenance manifest must include provenance.json and cycle-audit.sqlite layers")
         (when require-sessions?
           (check! (some? session-layer)
                   "provenance manifest is missing required session-lineage.sqlite layer (--require-sessions)"
                   {:layout-dir layout-dir}))
         (let [prov-doc (hjson/read-json (plat/read-text (:path prov-layer)))]
           (check! (= PROVENANCE-SCHEMA (get prov-doc "schema")) "provenance.json schema mismatch")
           (check! (= (get-in prov-doc ["subject" "digest"]) (get subject "digest"))
                   "provenance.json subject.digest differs from manifest subject.digest")
           (check! (= (:hex audit-layer) (get-in manifest ["annotations" "io.loyly.pi-audit-sqlite-sha256"]))
                   "manifest annotation io.loyly.pi-audit-sqlite-sha256 differs from blob")
           (cond-> (array-map "ok" true "schema" PROVENANCE-SCHEMA
                              "cycle" (get prov-doc "cycle") "slice" (get prov-doc "slice")
                              "provenance_manifest_digest" (:digest mblob)
                              "subject_digest" (get subject "digest")
                              "pi_audit_sqlite_sha256" (:hex audit-layer)
                              "has_session_lineage" (boolean session-layer)
                              "layer_count" (count verified-layers))
             session-layer (assoc "pi_session_sqlite_sha256" (:hex session-layer)))))))))

;; ---- Infra state OCI 1.1 referrer layers (Terraform, Pulumi, K8s, CDK) -----

(def ^:private sensitive-state-key-re
  #"(?i)(^|[_-])(secret|ciphertext|password|passwd|token|private[_-]?key|access[_-]?key|api[_-]?key|client[_-]?secret|auth[_-]?token|encryption[_-]?key)($|[_-])")

(defn redact-infra-state-json
  "Recursively scrub sensitive key values and credential patterns from parsed JSON infra state."
  ([v] (redact-infra-state-json v nil))
  ([v path-opts]
   (cond
     (map? v)
     (apply array-map
            (mapcat (fn [[k val]]
                      [k (if (and (string? k) (re-find sensitive-state-key-re k))
                           "[REDACTED_SECRET]"
                           (redact-infra-state-json val path-opts))])
                    v))
     (vector? v) (mapv #(redact-infra-state-json % path-opts) v)
     (string? v) (redact-transcript-text v path-opts)
     :else v)))

(defn- engine-spec! [engine]
  (let [e (some-> engine non-blank str/lower-case)
        spec (get INFRA-STATE-ENGINES e)]
    (check! (some? spec)
            (str "unsupported infra_engine: " engine " (expected "
                 (str/join "|" (sort (keys INFRA-STATE-ENGINES))) ")")
            {:engine engine})
    (assoc spec :engine e)))

(defn- validate-infra-state-file! [state-file {:keys [engine format title]}]
  (check! (plat/regular-file? state-file) (str "infra state file does not exist: " state-file) {:path state-file})
  (check! (pos? (plat/size state-file)) (str "infra state file is empty: " state-file) {:path state-file})
  (case format
    :sqlite (assert-sqlite-header! state-file)
    :json (let [parsed (hjson/read-json (plat/read-text state-file))]
            (check! (map? parsed) (str engine " state file must contain a JSON object") {:engine engine}))
    :binary nil)
  (assert-no-secrets-in-file! state-file title))

(defn- upsert-oci-index! [layout-dir manifest-desc]
  (plat/create-dirs layout-dir)
  (plat/write-text (plat/path layout-dir "oci-layout")
                   (str (hjson/compact-json (array-map "imageLayoutVersion" "1.0.0")) "\n"))
  (let [index-path (plat/path layout-dir "index.json")
        existing (if (plat/regular-file? index-path)
                   (vec (remove #(= (get % "digest") (get manifest-desc "digest"))
                                (get (hjson/read-json (plat/read-text index-path)) "manifests" [])))
                   [])]
    (plat/write-text index-path
                     (str (hjson/compact-json (array-map "schemaVersion" 2
                                                         "mediaType" OCI-IMAGE-INDEX-MEDIA-TYPE
                                                         "manifests" (conj existing manifest-desc))) "\n"))))

(defn write-infra-state-layout!
  "Write an OCI 1.1 referrer artifact storing an infrastructure state snapshot
   (pulumi | terraform | kubernetes-sqlite | kubernetes-etcd | aws-cdk) bound to
   a cycle image `subject`. Refuses unredacted secrets and merges cleanly into
   `index.json` alongside provenance referrers."
  [{:keys [layout-dir engine stack cycle slice subject-digest subject-size subject-media-type
           state-file redacted snapshot-method summary]
    :or {subject-media-type OCI-IMAGE-MANIFEST-MEDIA-TYPE
         redacted false
         snapshot-method "direct"}}]
  (check! (some? (non-blank (str layout-dir))) "infra state layout requires layout-dir")
  (let [{:keys [media-type title] eng :engine :as espec} (engine-spec! engine)
        stack-name (or (non-blank stack) "default")]
    (when cycle (assert-match! cycle cycle-re "infra state cycle must be two digits"))
    (assert-match! subject-digest sha256-prefixed-re "infra state subject_digest must be sha256:<64-hex>")
    (check! (and (integer? subject-size) (pos? subject-size))
            "infra state subject_size must be a positive integer" {:subject-size subject-size})
    (validate-infra-state-file! state-file espec)
    (let [empty-cfg (write-blob-text! layout-dir OCI-EMPTY-CONFIG-BYTES)
          state-blob (write-blob-file! layout-dir state-file)
          subject-desc (array-map "mediaType" subject-media-type "digest" subject-digest "size" subject-size)
          state-layer (array-map "mediaType" media-type "digest" (:digest state-blob) "size" (:size state-blob)
                                 "annotations" (array-map "org.opencontainers.image.title" title
                                                          "io.loyly.infra-engine" eng
                                                          "io.loyly.infra-stack" stack-name))
          meta-doc (cond-> (array-map "schema" INFRA-STATE-SCHEMA
                                      "engine" eng
                                      "tool" (:tool espec)
                                      "stack" stack-name
                                      "subject" subject-desc
                                      "redacted" (boolean redacted)
                                      "snapshot_method" snapshot-method
                                      "state_layer" (array-map "mediaType" media-type "title" title
                                                               "digest" (:digest state-blob) "size" (:size state-blob)))
                     cycle (assoc "cycle" cycle)
                     (non-blank slice) (assoc "slice" (non-blank slice))
                     (map? summary) (assoc "summary" summary))
          meta-blob (write-blob-text! layout-dir (str (hjson/compact-json meta-doc) "\n"))
          layers [(oci-layer MEDIA-TYPE-INFRA-STATE-META-JSON meta-blob "infra-state-meta.json")
                  state-layer]
          annotations (cond-> (array-map "io.loyly.infra-engine" eng
                                         "io.loyly.infra-stack" stack-name
                                         "io.loyly.infra-state-media-type" media-type
                                         "io.loyly.infra-state-sha256" (:hex state-blob))
                        cycle (assoc "io.loyly.cycle" cycle)
                        (non-blank slice) (assoc "io.loyly.slice" (non-blank slice)))
          manifest (array-map "schemaVersion" 2 "mediaType" OCI-IMAGE-MANIFEST-MEDIA-TYPE
                              "artifactType" OCI-INFRA-STATE-ARTIFACT-TYPE
                              "config" (array-map "mediaType" OCI-EMPTY-CONFIG-MEDIA-TYPE
                                                  "digest" (:digest empty-cfg) "size" (:size empty-cfg))
                              "layers" layers "subject" subject-desc "annotations" annotations)
          manifest-blob (write-blob-text! layout-dir (str (hjson/compact-json manifest) "\n"))
          manifest-desc (array-map "mediaType" OCI-IMAGE-MANIFEST-MEDIA-TYPE
                                   "artifactType" OCI-INFRA-STATE-ARTIFACT-TYPE
                                   "digest" (:digest manifest-blob) "size" (:size manifest-blob)
                                   "annotations" (cond-> (array-map "io.loyly.infra-engine" eng
                                                                    "io.loyly.infra-stack" stack-name
                                                                    "io.loyly.subject-digest" subject-digest)
                                                   cycle (assoc "io.loyly.cycle" cycle)))]
      (upsert-oci-index! layout-dir manifest-desc)
      (array-map "schema" INFRA-STATE-SCHEMA
                 "layout_dir" (plat/absolutize layout-dir)
                 "engine" eng
                 "tool" (:tool espec)
                 "stack" stack-name
                 "redacted" (boolean redacted)
                 "infra_state_manifest_digest" (:digest manifest-blob)
                 "subject_digest" subject-digest
                 "infra_state_media_type" media-type
                 "infra_state_digest" (:digest state-blob)
                 "infra_state_sha256" (:hex state-blob)
                 "infra_state_size_bytes" (:size state-blob)
                 "infra_state_title" title
                 "layer_count" (count layers)))))

(defn verify-infra-state-layout
  "Verify an OCI 1.1 infra-state referrer layout: index, manifest, empty config,
   metadata layer, engine-typed state blob digest/size/format, and secret hygiene."
  [layout-dir]
  (let [oci-layout-path (plat/path layout-dir "oci-layout")
        index-path (plat/path layout-dir "index.json")]
    (check! (and (plat/regular-file? oci-layout-path) (plat/regular-file? index-path))
            (str "invalid OCI layout (missing oci-layout or index.json): " layout-dir) {:layout-dir layout-dir})
    (let [layout-meta (hjson/read-json (plat/read-text oci-layout-path))
          _ (check! (= "1.0.0" (get layout-meta "imageLayoutVersion")) "unsupported oci-layout imageLayoutVersion")
          descs (filter #(= OCI-INFRA-STATE-ARTIFACT-TYPE (get % "artifactType"))
                        (get (hjson/read-json (plat/read-text index-path)) "manifests" []))]
      (check! (seq descs) "OCI layout index.json has no loyly infra-state referrer manifest" {:layout-dir layout-dir})
      (let [mblob (verify-blob! layout-dir (last descs) "infra-state manifest")
            manifest (hjson/read-json (plat/read-text (:path mblob)))
            _ (check! (= OCI-INFRA-STATE-ARTIFACT-TYPE (get manifest "artifactType")) "manifest artifactType mismatch")
            cfg-blob (verify-blob! layout-dir (get manifest "config") "empty config")
            _ (check! (= OCI-EMPTY-CONFIG-DIGEST (:digest cfg-blob)) "infra-state empty config digest mismatch")
            subject (get manifest "subject")
            _ (assert-match! (get subject "digest") sha256-prefixed-re "infra-state subject.digest must be sha256:<64-hex>")
            ann (get manifest "annotations")
            espec (engine-spec! (get ann "io.loyly.infra-engine"))
            verified-layers (mapv (fn [l]
                                    (let [mt (get l "mediaType")
                                          vb (verify-blob! layout-dir l (or (get-in l ["annotations" "org.opencontainers.image.title"]) mt))]
                                      (when (= mt (:media-type espec))
                                        (validate-infra-state-file! (:path vb) espec))
                                      (assoc vb :media-type mt)))
                                  (get manifest "layers" []))
            by-mt (into {} (map (juxt :media-type identity)) verified-layers)
            meta-layer (get by-mt MEDIA-TYPE-INFRA-STATE-META-JSON)
            state-layer (get by-mt (:media-type espec))]
        (check! (and meta-layer state-layer)
                (str "infra-state manifest must include meta and " (:media-type espec) " layers"))
        (let [meta-doc (hjson/read-json (plat/read-text (:path meta-layer)))]
          (check! (= INFRA-STATE-SCHEMA (get meta-doc "schema")) "infra-state-meta.json schema mismatch")
          (check! (= (:engine espec) (get meta-doc "engine")) "infra-state-meta.json engine mismatch")
          (check! (= (:digest state-layer) (get-in meta-doc ["state_layer" "digest"]))
                  "infra-state-meta.json state_layer.digest differs from blob")
          (check! (= (:hex state-layer) (get ann "io.loyly.infra-state-sha256"))
                  "manifest annotation io.loyly.infra-state-sha256 differs from blob")
          (array-map "ok" true
                     "schema" INFRA-STATE-SCHEMA
                     "engine" (:engine espec)
                     "tool" (:tool espec)
                     "stack" (get meta-doc "stack")
                     "redacted" (boolean (get meta-doc "redacted"))
                     "infra_state_manifest_digest" (:digest mblob)
                     "subject_digest" (get subject "digest")
                     "infra_state_media_type" (:media-type espec)
                     "infra_state_digest" (:digest state-layer)
                     "infra_state_sha256" (:hex state-layer)
                     "infra_state_size_bytes" (:size state-layer)
                     "layer_count" (count verified-layers)))))))

;; ---- Staged /cycle & filed receipt verification ----------------------------

(defn validate-cycle-dir
  "Validate a staged /cycle directory: require checklist.json, scores.json, and raw allure-results/,
   and refuse derived allure-report/ bundles."
  [cycle-dir]
  (check! (plat/directory? cycle-dir) (str "staged cycle directory does not exist: " cycle-dir) {:cycle-dir cycle-dir})
  (check! (not (plat/exists? (plat/path cycle-dir "allure-report")))
          "derived 'allure-report/' must not be packaged in /cycle; store raw allure-results/ only" {:cycle-dir cycle-dir})
  (doseq [f ["checklist.json" "scores.json"]]
    (check! (plat/regular-file? (plat/path cycle-dir f)) (str "staged /cycle missing required file: " f) {:file f}))
  (check! (plat/directory? (plat/path cycle-dir "allure-results"))
          "staged /cycle missing required directory: allure-results" {:cycle-dir cycle-dir})
  {:cycle-dir (plat/absolutize cycle-dir)
   :checklist-sha256 (d/file-sha256 (plat/path cycle-dir "checklist.json"))
   :scores-sha256 (d/file-sha256 (plat/path cycle-dir "scores.json"))})

(defn verify-filed-receipt
  "Verify harness/cycles/<CC>/oci.json against the filed checklist.json and scores.json on disk."
  [repo cycle]
  (assert-match! cycle cycle-re "cycle must be two digits")
  (let [dir (plat/path repo "harness" "cycles" cycle)
        [cl-path sc-path oci-path] (mapv #(plat/path dir %) ["checklist.json" "scores.json" "oci.json"])]
    (doseq [p [cl-path sc-path oci-path]]
      (check! (plat/regular-file? p) (str "missing cycle filing file: " p) {:path p}))
    (let [receipt (validate-receipt (hjson/read-json (plat/read-text oci-path)))]
      (check! (= cycle (str-val receipt "cycle")) "oci.json cycle differs from directory"
              {:expected cycle :actual (str-val receipt "cycle")})
      (check! (= (d/file-sha256 cl-path) (str-val receipt "checklist_sha256"))
              "oci.json checklist_sha256 differs from filed checklist.json")
      (check! (= (d/file-sha256 sc-path) (str-val receipt "scores_sha256"))
              "oci.json scores_sha256 differs from filed scores.json")
      receipt)))

;; ---- ORAS CLI OCI 1.1 referrer operations ----------------------------------

(defn- require-oras! []
  (or (find-tool "oras")
      (throw (ex-info "oras CLI not found in PATH or ~/.local/bin; install oras v1.2+" {}))))

(defn oras-discover
  "Discover OCI 1.1 referrers on a registry ref or local OCI layout (`:oci-layout? true`) via `oras discover`."
  [{:keys [target oci-layout? artifact-type]}]
  (let [oras (require-oras!)
        _ (check! (some? (non-blank target)) "oras-discover requires a target reference")
        cmd (cond-> [oras "discover" "--format" "json"]
              oci-layout? (conj "--oci-layout")
              (non-blank artifact-type) (into ["--artifact-type" artifact-type])
              true (conj (str target)))
        res (plat/exec-sync cmd)]
    (when-not (zero? (:exit res))
      (throw (ex-info (str "oras discover failed: " (str/trim (str (:err res) " " (:out res)))) res)))
    (let [parsed (hjson/read-json (:out res))]
      {"schema" "loyly.oras-discover.v1"
       "target" target
       "oci_layout" (boolean oci-layout?)
       "referrers" (or (get parsed "referrers") (get parsed "manifests") [])
       "raw" parsed})))

(defn oras-attach-layout!
  "Attach one or more files as an OCI 1.1 referrer inside a local OCI layout via `oras attach --oci-layout`."
  [{:keys [layout-dir subject artifact-type annotations files]}]
  (let [oras (require-oras!)
        layout-abs (plat/absolutize layout-dir)
        _ (check! (plat/directory? layout-abs) (str "OCI layout directory not found: " layout-abs))
        _ (check! (some? (non-blank subject)) "oras-attach requires a subject tag or @sha256:... digest")
        _ (check! (some? (non-blank artifact-type)) "oras-attach requires artifact_type")
        _ (check! (seq files) "oras-attach requires at least one file entry {:path :media_type}")
        target (if (str/starts-with? subject "@")
                 (str layout-abs subject)
                 (str layout-abs ":" subject))
        file-args (mapv (fn [f]
                          (let [p (plat/absolutize (or (get f "path") (:path f)))
                                mt (or (get f "media_type") (:media-type f))]
                            (check! (plat/regular-file? p) (str "attach file not found: " p))
                            (assert-no-secrets-in-file! p (plat/file-name p))
                            (if (non-blank mt) (str (plat/file-name p) ":" mt) (plat/file-name p))))
                        files)
        work-dir (plat/parent (plat/absolutize (or (get (first files) "path") (:path (first files)))))
        cmd (cond-> [oras "attach" "--oci-layout" "--artifact-type" artifact-type]
              (seq annotations) (into (mapcat (fn [[k v]] ["--annotation" (str (name k) "=" v)]) annotations))
              true (conj target)
              true (into file-args))
        res (plat/exec-sync cmd {:dir work-dir})
        digest (second (re-find #"Digest:\s*(sha256:[0-9a-f]{64})" (str (:out res) "\n" (:err res))))]
    (when-not (zero? (:exit res))
      (throw (ex-info (str "oras attach failed: " (str/trim (str (:err res) " " (:out res)))) res)))
    {"schema" "loyly.oras-attach.v1"
     "layout_dir" layout-abs
     "subject" subject
     "artifact_type" artifact-type
     "manifest_digest" digest
     "output" (str/trim (:out res))}))

(defn oras-push-referrers!
  "Copy an OCI image and its OCI 1.1 referrers from a local OCI layout to a remote registry via `oras cp -r`."
  [{:keys [layout-ref target-ref]}]
  (let [oras (require-oras!)
        _ (check! (and (non-blank layout-ref) (non-blank target-ref))
                  "oras-push-referrers! requires layout_ref (<layout-dir>:<ref>) and target_ref")
        res (plat/exec-sync [oras "cp" "-r" "--from-oci-layout" layout-ref target-ref])]
    (when-not (zero? (:exit res))
      (throw (ex-info (str "oras cp failed: " (str/trim (str (:err res) " " (:out res)))) res)))
    {"schema" "loyly.oras-push.v1"
     "from_oci_layout" layout-ref
     "target" target-ref
     "output" (str/trim (:out res))}))
