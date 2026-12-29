(ns loyly.oci.scanner-rules
  "Pure secret/sensitive-data detection rules, masking, and SARIF/table report formatting for OCI artifacts (.cljc)."
  (:require [clojure.string :as str]
            [loyly.hjson :as hjson]
            [loyly.oci.secrets :as sec]))

(def SCHEMA "loyly.oci-secret-scan.v1")
(def SARIF-SCHEMA "https://json.schemastore.org/sarif-2.1.0.json")

(def SEVERITY-RANK
  {"CRITICAL" 4 "HIGH" 3 "MEDIUM" 2 "LOW" 1})

(def ^:private extra-credential-patterns
  [{:id "github-oauth-token" :severity "CRITICAL" :re #"gho_[A-Za-z0-9]{20,}"}
   {:id "github-server-token" :severity "CRITICAL" :re #"ghs_[A-Za-z0-9]{20,}"}
   {:id "slack-token" :severity "CRITICAL" :re #"xox[baprs]-[A-Za-z0-9-]{16,}"}
   {:id "google-api-key" :severity "CRITICAL" :re #"AIza[0-9A-Za-z_-]{35}"}
   {:id "npm-access-token" :severity "CRITICAL" :re #"npm_[A-Za-z0-9]{20,}"}
   {:id "bearer-token" :severity "HIGH" :re #"Bearer\s+[A-Za-z0-9._-]{24,}"}
   {:id "db-uri-credentials" :severity "CRITICAL"
    :re #"(?i)(?:postgres(?:ql)?|mysql|mongodb(?:\+srv)?|redis)://[^/\s:@]+:[^/\s@]{6,}@[^\s\"']+"}])

(def ^:private suspicious-filename-re
  #"(?i)(^|/)(\.env(?:\.[^/]+)?|id_rsa|id_ed25519|id_ecdsa|id_dsa|\.netrc|\.pypirc|credentials\.json|service[-_]account[^/]*\.json|[^/]+\.(?:pem|key|p12|pfx))$")

(def ^:private sensitive-json-key-re
  #"(?i)(^|[_-])(secret|ciphertext|password|passwd|token|private[_-]?key|access[_-]?key|api[_-]?key|client[_-]?secret|auth[_-]?token|encryption[_-]?key)($|[_-])")

(def ^:private host-path-re
  #"/(?:home|Users)/([A-Za-z0-9._-]+)/")

(def ^:private safe-home-users #{"node" "app" "kipina" "loyly" "runner" "nonroot" "ubuntu"})

(def ^:private placeholder-prefixes
  ["[REDACTED" "<" "${" "$(" "REDACTED" "CHANGEME" "EXAMPLE" "DUMMY" "TEST_"])

(defn- redacted-or-placeholder? [s]
  (let [t (str/trim (str s))]
    (or (str/blank? t)
        (< (count t) 8)
        (some #(str/starts-with? (str/upper-case t) (str/upper-case %)) placeholder-prefixes))))

(defn make-finding
  "Construct a masked finding record (never includes raw secret bytes)."
  [{:keys [severity rule location layer-digest media-type artifact-type message scanner]}]
  (cond-> (array-map
           "severity" (or severity "HIGH")
           "rule" (str rule)
           "location" (str location)
           "message" (str message)
           "scanner" (or scanner "loyly-oci-rules"))
    layer-digest (assoc "layer_digest" layer-digest)
    media-type (assoc "media_type" media-type)
    artifact-type (assoc "artifact_type" artifact-type)))

(def ^:private public-ca-cert-re
  #"(?i)^/?(?:etc/ssl(?:1\.1)?/(?:cert\.pem|certs/)|etc/ca-certificates/|usr/share/ca-certificates/|etc/pki/tls/certs/)")

(defn suspicious-file-finding
  "Return a finding if `path` matches a known sensitive credential filename, else nil."
  [path ctx]
  (let [p (str path)]
    (when (and (re-find suspicious-filename-re p)
               (not (re-find public-ca-cert-re p)))
      (make-finding
       (assoc ctx
              :severity "HIGH"
              :rule "suspicious-secret-filename"
              :location p
              :message (str "Sensitive credential/key filename packaged in artifact: " p))))))

(defn scan-host-path-leaks
  "Return MEDIUM findings for unredacted host user home paths in text."
  [text ctx]
  (let [users (->> (re-seq host-path-re (str text))
                   (map second)
                   (remove #(contains? safe-home-users %))
                   distinct
                   sort)]
    (mapv (fn [u]
            (make-finding
             (assoc ctx
                    :severity "MEDIUM"
                    :rule "host-home-path-leak"
                    :message (str "Unredacted host user path detected (/home/" u "/ or /Users/" u "/)"))))
          users)))

(defn- scan-extra-patterns [text ctx]
  (vec (keep (fn [{:keys [id severity re]}]
               (when (re-find re text)
                 (make-finding
                  (assoc ctx
                         :severity severity
                         :rule id
                         :message (str "Matched credential pattern '" id "' (value masked)")))))
             extra-credential-patterns)))

(defn dedupe-findings
  "Deduplicate findings by [rule location] preserving order."
  [findings]
  (let [seen (atom #{})]
    (vec (filter (fn [f]
                   (let [k [(get f "rule") (get f "location")]]
                     (when-not (contains? @seen k)
                       (swap! seen conj k)
                       true)))
                 findings))))

(defn scan-text-regex-only
  "Fast pure-Clojure regex scan (built-in secrets + extra credential patterns). Never returns raw secrets."
  [text ctx]
  (let [s (str text)
        base-hits (mapv (fn [rule]
                          (make-finding
                           (assoc ctx
                                  :severity "CRITICAL"
                                  :rule rule
                                  :scanner "loyly-oci-rules"
                                  :message (str "Secret pattern '" rule "' matched (value masked)"))))
                        (sec/scan-secret-patterns s))]
    (dedupe-findings (concat base-hits (scan-extra-patterns s ctx)))))

(defn scan-text-findings
  "Scan `text` via gitleaks (when installed) + built-in credential regexes. Never returns raw secrets."
  [text ctx]
  (let [s (str text)
        gl (sec/gitleaks-scan-text s)
        scanner (get gl "scanner")
        gl-hits (mapv (fn [rule]
                        (make-finding
                         (assoc ctx
                                :severity "CRITICAL"
                                :rule rule
                                :scanner scanner
                                :message (str "Secret rule '" rule "' triggered via " scanner " (value masked)"))))
                      (distinct (concat (get gl "gitleaks_rules") (get gl "regex_rules"))))]
    (dedupe-findings (concat gl-hits (scan-extra-patterns s ctx)))))

(defn scan-env-vars
  "Inspect container image config Env (`KEY=VAL`) entries for sensitive names or credential patterns."
  [env-entries ctx]
  (dedupe-findings
   (mapcat (fn [entry]
             (let [s (str entry)
                   idx (str/index-of s "=")
                   k (when idx (subs s 0 idx))
                   v (when idx (subs s (inc idx)))
                   ectx (assoc ctx :location (str (:location ctx) " [ENV " (or k "?") "]"))
                   key-hit (when (and k v
                                      (re-find sensitive-json-key-re k)
                                      (not (redacted-or-placeholder? v)))
                             [(make-finding
                               (assoc ectx
                                      :severity "HIGH"
                                      :rule "unredacted-sensitive-env-var"
                                      :message (str "Unredacted value in sensitive container ENV '" k "' (value masked)")))])]
               (concat key-hit (scan-text-regex-only s ectx) (scan-host-path-leaks s ectx))))
           env-entries)))

(defn scan-json-sensitive-keys
  "Recursively detect unredacted string values under sensitive JSON key names."
  ([v ctx] (scan-json-sensitive-keys v ctx "$"))
  ([v ctx json-path]
   (cond
     (map? v)
     (vec (mapcat (fn [[k val]]
                    (let [ks (str k)
                          next-path (str json-path "." ks)]
                      (if (and (string? val)
                               (re-find sensitive-json-key-re ks)
                               (not (redacted-or-placeholder? val)))
                        [(make-finding
                          (assoc ctx
                                 :severity "HIGH"
                                 :rule "unredacted-sensitive-json-key"
                                 :location (str (:location ctx) " (" next-path ")")
                                 :message (str "Unredacted value under sensitive JSON key '" ks "' (value masked)")))]
                        (scan-json-sensitive-keys val ctx next-path))))
                  v))
     (vector? v)
     (vec (mapcat (fn [idx item]
                    (scan-json-sensitive-keys item ctx (str json-path "[" idx "]")))
                  (range) v))
     :else [])))

(defn severity-meets-threshold?
  "Return true if `finding` severity >= `fail-on` threshold (case-insensitive)."
  [finding fail-on]
  (let [rank (get SEVERITY-RANK (str/upper-case (str (get finding "severity"))) 0)
        min-rank (get SEVERITY-RANK (str/upper-case (str (or fail-on "MEDIUM"))) 2)]
    (>= rank min-rank)))

(defn build-scan-report
  "Assemble a canonical loyly.oci-secret-scan.v1 report map."
  [{:keys [target manifests-scanned layers-scanned files-scanned findings fail-on]
    :or {fail-on "MEDIUM"}}]
  (let [counts (reduce (fn [acc f] (update acc (get f "severity" "HIGH") (fnil inc 0)))
                       (array-map "CRITICAL" 0 "HIGH" 0 "MEDIUM" 0 "LOW" 0)
                       findings)
        blocking (vec (filter #(severity-meets-threshold? % fail-on) findings))]
    (array-map
     "schema" SCHEMA
     "target" (str target)
     "clean" (empty? blocking)
     "fail_on" (str/upper-case (str fail-on))
     "manifests_scanned" manifests-scanned
     "layers_scanned" layers-scanned
     "files_scanned" files-scanned
     "finding_count" (count findings)
     "blocking_count" (count blocking)
     "severity_counts" counts
     "findings" (vec findings))))

(defn render-table
  "Render a Grype-style concise human table for a loyly.oci-secret-scan.v1 report."
  [report]
  (let [header (str "OCI Secret Scan: " (get report "target") "\n"
                    "Status: " (if (get report "clean") "CLEAN" "FINDINGS DETECTED")
                    " | Manifests: " (get report "manifests_scanned")
                    " | Layers: " (get report "layers_scanned")
                    " | Files: " (get report "files_scanned")
                    " | Findings: " (get report "finding_count")
                    " (blocking >= " (get report "fail_on") ": " (get report "blocking_count") ")\n")
        rows (get report "findings")]
    (if (empty? rows)
      (str header "\nNo sensitive findings detected.\n")
      (str header "\n"
           "SEVERITY | RULE | LOCATION | MESSAGE\n"
           "---|---|---|---\n"
           (str/join "\n"
                     (map #(str (get % "severity") " | " (get % "rule") " | "
                                (get % "location") " | " (get % "message"))
                          rows))
           "\n"))))

(defn- sarif-level [sev]
  (case (str/upper-case (str sev))
    ("CRITICAL" "HIGH") "error"
    "MEDIUM" "warning"
    "note"))

(defn render-sarif
  "Render a SARIF 2.1.0 JSON string for GitHub Code Scanning / security pipelines."
  [report]
  (let [results (mapv (fn [f]
                        (array-map
                         "ruleId" (get f "rule")
                         "level" (sarif-level (get f "severity"))
                         "message" (array-map "text" (get f "message"))
                         "locations" [(array-map
                                       "physicalLocation"
                                       (array-map "artifactLocation" (array-map "uri" (get f "location"))))]))
                      (get report "findings"))
        doc (array-map
             "$schema" SARIF-SCHEMA
             "version" "2.1.0"
             "runs" [(array-map
                      "tool" (array-map
                              "driver" (array-map
                                        "name" "loyly-oci-scan"
                                        "informationUri" "https://github.com/ragavsathish/loyly"))
                      "results" results)])]
    (str (hjson/compact-json doc) "\n")))
