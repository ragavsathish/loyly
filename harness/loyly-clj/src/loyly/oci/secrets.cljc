(ns loyly.oci.secrets
  "Secret scanning, gitleaks/regex redaction, transcript hook normalization, and SQLite hygiene (.cljc)."
  (:require [clojure.string :as str]
            [loyly.hjson :as hjson]
            [loyly.platform :as plat]))

(def ACTIVE-CYCLE-FILE ".loyly-active-cycle.json")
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

(def ^:private sensitive-state-key-re
  #"(?i)(^|[_-])(secret|ciphertext|password|passwd|token|private[_-]?key|access[_-]?key|api[_-]?key|client[_-]?secret|auth[_-]?token|encryption[_-]?key)($|[_-])")

(defn check!
  ([ok? msg] (check! ok? msg {}))
  ([ok? msg data] (when-not ok? (throw (ex-info msg data)))))

(defn non-blank [v]
  (when (and (string? v) (not (str/blank? v))) (str/trim v)))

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

(defn- pick-key [m ks]
  (some #(non-blank (get m %)) ks))

(defn- detect-hook-harness [m tpath]
  (or (pick-key m ["harness"])
      (cond
        (some #(contains? m %) ["transcriptPath" "conversationId"]) "antigravity"
        (or (some #(contains? m %) ["agent_type" "permission_mode"])
            (and tpath (str/includes? tpath "/.claude/"))) "claude-code"
        (or (contains? m "thread_id")
            (and tpath (str/includes? tpath "/.codex/"))) "codex"
        :else "generic")))

(defn- detect-hook-role [m event]
  (or (pick-key m ["agent_type" "role"])
      (if (or (contains? m "agent_id")
              (str/starts-with? (str/lower-case event) "subagent"))
        "subagent" "main")))

(defn normalize-hook-payload
  "Normalize stdin JSON hook payloads from Claude Code, OpenAI Codex CLI, and Google Antigravity
   into a canonical {:transcript-path :session-id :harness :role :event :cwd} map."
  [payload]
  (let [m (if (map? payload) payload {})
        tpath (pick-key m ["agent_transcript_path" "transcript_path" "transcriptPath"])
        sid (pick-key m ["agent_id" "session_id" "conversationId" "thread_id"])
        ws (get m "workspacePaths")
        cwd (or (non-blank (get m "cwd")) (when (sequential? ws) (non-blank (first ws))))
        event (or (pick-key m ["hook_event_name" "event"]) "manual")]
    {:transcript-path tpath
     :session-id (safe-id (or sid "unknown"))
     :harness (detect-hook-harness m tpath)
     :role (safe-id (detect-hook-role m event))
     :event event
     :cwd cwd}))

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

(defn find-tool [tool-name]
  (let [env (plat/getenv)
        home (non-blank (get env "HOME"))
        candidates (concat (when home [(plat/path home ".local" "bin" tool-name)])
                           (map #(plat/path % tool-name)
                                (remove str/blank? (str/split (or (get env "PATH") "") #":"))))]
    (first (filter plat/regular-file? candidates))))

(defn- parse-gitleaks-report [rep-file]
  (when (plat/regular-file? rep-file)
    (let [txt (str/trim (plat/read-text rep-file))]
      (when-not (or (str/blank? txt) (= "null" txt))
        (let [raw (hjson/read-json txt)]
          (when (vector? raw) raw))))))

(defn- format-gitleaks-findings [gl-findings]
  (mapv (fn [f]
          {"rule" (get f "RuleID")
           "description" (get f "Description")
           "line" (get f "StartLine")
           "secret" (get f "Secret")})
        gl-findings))

(defn- run-gitleaks-cli [gl text regex-hits]
  (let [tmp (plat/path (plat/temp-dir) (str "loyly-gl-" (plat/random-uuid-str)))
        src-file (plat/path tmp "scan.txt")
        rep-file (plat/path tmp "report.json")]
    (plat/create-dirs tmp)
    (try
      (plat/write-text src-file text)
      (let [res (plat/exec-sync [gl "detect" "--no-git" "--source" src-file
                                 "--report-format" "json" "--report-path" rep-file
                                 "--exit-code" "0" "--no-banner"])]
        (when-not (zero? (:exit res))
          (throw (ex-info (str "gitleaks failed: " (str/trim (str (:err res) " " (:out res)))) res)))
        (let [gl-findings (or (parse-gitleaks-report rep-file) [])]
          {"schema" "loyly.secret-scan.v1" "scanner" "gitleaks"
           "clean" (and (empty? gl-findings) (empty? regex-hits))
           "gitleaks_count" (count gl-findings)
           "gitleaks_rules" (vec (distinct (keep #(get % "RuleID") gl-findings)))
           "regex_rules" regex-hits
           "findings" (format-gitleaks-findings gl-findings)}))
      (finally (plat/delete-tree tmp)))))

(defn gitleaks-scan-text
  "Scan `text` using `gitleaks detect --no-git` when installed, falling back to built-in regex patterns."
  [text]
  (let [s (str text)
        regex-hits (scan-secret-patterns s)]
    (if-let [gl (find-tool "gitleaks")]
      (run-gitleaks-cli gl s regex-hits)
      {"schema" "loyly.secret-scan.v1" "scanner" "regex-fallback"
       "clean" (empty? regex-hits) "gitleaks_count" 0 "gitleaks_rules" []
       "regex_rules" regex-hits "findings" []})))

(defn gitleaks-redact-text
  "Redact secrets using gitleaks findings (when installed) plus built-in regex and path scrubbing."
  ([text] (gitleaks-redact-text text nil))
  ([text opts]
   (let [scan (gitleaks-scan-text text)
         gl-redacted (reduce (fn [acc f]
                               (if-let [sec (non-blank (get f "secret"))]
                                 (str/replace acc sec (str "[REDACTED_SECRET:" (or (get f "rule") "secret") "]"))
                                 acc))
                             (str text) (get scan "findings"))]
     {:text (redact-transcript-text gl-redacted opts)
      :scanner (get scan "scanner")
      :gitleaks-redactions (get scan "gitleaks_count")})))

(defn assert-no-secrets-in-file! [file-path role]
  (let [scan (gitleaks-scan-text (plat/bytes->utf8 (plat/read-bytes file-path)))
        hits (vec (distinct (concat (get scan "gitleaks_rules") (get scan "regex_rules"))))]
    (check! (empty? hits)
            (str "refusing to package " role " into OCI layout: secret pattern(s) detected ("
                 (get scan "scanner") "): " (str/join ", " hits))
            {:role role :scanner (get scan "scanner") :patterns hits}))
  file-path)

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
