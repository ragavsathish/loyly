(ns loyly.measure-allure
  "Live Allure lifecycle measurement emitters covering pre-production, deploy,
   and post-release techniques from allure-lifecycle-result.schema.json (.cljc)."
  (:require [clojure.string :as str]
            [loyly.allure :as allure]
            [loyly.evidence.validate-schema :as schema]
            [loyly.hjson :as hjson]
            [loyly.measure-extended :as ext]
            [loyly.measure.checks :as checks]
            [loyly.measure.exec :as mx]
            [loyly.platform :as plat]))

(def SCHEMA "loyly.measure-allure.v1")
(def LIFECYCLES allure/LIFECYCLES)
(def DEFAULT-PROFILE "vv-minimal")

(def PROFILES
  "Tiered measurement profiles using exact Allure schema technique names."
  (array-map
   "vv-minimal" ["unit" "smoke" "audit-trail"]
   "hardening"  ["coverage" "mutation" "property-based" "fuzz" "api-spec"
                 "http-record-replay" "restore-verification" "recovery-verification"
                 "chaos" "logs"]
   "ops"        ["service-latency" "benchmark" "load" "performance" "profiling"
                 "metrics" "workload-health" "network-connectivity"
                 "network-isolation" "runtime-file-activity"
                 "runtime-process-activity" "configuration"
                 "tap-compare" "promotion-analysis"]
   "instrument" ["formal-verification" "lint" "type-check" "regression"]))

(def PRE-BUILD-CHECKS
  (into ["formal-verification" "lint" "type-check" "regression" "unit" "coverage"
         "network-isolation" "runtime-file-activity" "runtime-process-activity"
         "service-latency" "restore-verification" "fuzz"]
        ext/PRE-BUILD-EXTENDED))

(def POST-BUILD-CHECKS
  (into ["smoke" "configuration" "audit-trail"] ext/POST-BUILD-EXTENDED))

(def BY-LIFECYCLE
  "Measurements grouped by exact Allure schema lifecycle name."
  (array-map
   "pre-production" PRE-BUILD-CHECKS
   "deploy"         ["smoke" "configuration" "workload-health"
                     "recovery-verification" "metrics" "network-connectivity"]
   "release"        ["tap-compare" "promotion-analysis"]
   "post-release"   ["audit-trail"]))

(def ALL-CHECKS (into PRE-BUILD-CHECKS POST-BUILD-CHECKS))

(defn build-result
  "Construct and formally validate a canonical Allure lifecycle result map."
  [spec]
  (allure/build-result (merge {:exclude-params? true} spec)))

(defn write-result!
  "Write attachment payloads and a validated {uuid}-result.json into out-dir."
  [out-dir spec]
  (allure/write-result! out-dir (merge {:exclude-params? true} spec)))

(def ^:private check-runners
  (merge
   (checks/build-core-runners write-result!)
   (ext/build-runners
    {:write-result! write-result!
     :make-probe #(mx/make-probe write-result! %)
     :run-pre-build-probe mx/run-pre-build-probe
     :run-oci-probe mx/run-oci-probe
     :last-json-line mx/last-json-line
     :common-labels mx/common-labels})))

(defn- resolve-profile-checks [profile]
  (or (when (= profile "all") ALL-CHECKS)
      (get PROFILES profile)
      (get BY-LIFECYCLE profile)
      (throw (ex-info (str "unknown measurement profile: " profile
                           " (valid: " (str/join ", " (keys PROFILES)) ", all)")
                      {:profile profile}))))

(defn- resolve-suite-checks [suite]
  (or (get {"pre-build" PRE-BUILD-CHECKS "post-build" POST-BUILD-CHECKS "all" ALL-CHECKS} suite)
      (get PROFILES suite)
      (get BY-LIFECYCLE suite)
      (get PROFILES DEFAULT-PROFILE)))

(defn- select-checks [{:keys [profile lifecycle suite techniques checks]}]
  (let [explicit (or (seq techniques) (seq checks))]
    (cond
      explicit (vec explicit)
      profile (resolve-profile-checks profile)
      lifecycle (or (get BY-LIFECYCLE lifecycle)
                    (throw (ex-info (str "unknown Allure lifecycle: " lifecycle) {:lifecycle lifecycle})))
      :else (resolve-suite-checks suite))))

(defn resolve-checks
  "Expand :techniques/:checks, :profile, :lifecycle, or legacy :suite into validated Allure technique IDs."
  [opts]
  (let [selected (select-checks opts)]
    (when-let [bad (first (remove #(contains? check-runners %) selected))]
      (throw (ex-info (str "unknown measurement check: " bad " (valid: " (str/join ", " ALL-CHECKS) ")")
                      {:check bad})))
    selected))

(defn- result-summary-row [r]
  (array-map
   "uuid" (get r "uuid")
   "name" (get r "name")
   "status" (get r "status")
   "lifecycle" (some #(when (= "lifecycle" (get % "name")) (get % "value")) (get r "labels"))
   "technique" (some #(when (= "technique" (get % "name")) (get % "value")) (get r "labels"))
   "message" (get-in r ["statusDetails" "message"])))

(defn run-suite!
  "Execute selected live Allure measurements and write validated results to :out-dir."
  [{:keys [out-dir] :as ctx}]
  (when (or (not (string? out-dir)) (str/blank? out-dir))
    (throw (ex-info "measure spec requires a non-blank out_dir" {})))
  (let [results (mapv #((get check-runners %) ctx) (resolve-checks ctx))
        passed (count (filter #(= "passed" (get % "status")) results))
        label-vals (fn [k] (vec (distinct (for [r results l (get r "labels") :when (= k (get l "name"))]
                                            (get l "value")))))]
    (array-map
     "schema" SCHEMA
     "out_dir" (plat/absolutize out-dir)
     "total" (count results)
     "passed" passed
     "failed" (- (count results) passed)
     "lifecycles" (label-vals "lifecycle")
     "techniques" (label-vals "technique")
     "results" (mapv result-summary-row results))))

;; ---------------------------------------------------------------- summary / diff

(defn- parse-num-prefix [s]
  (when (string? s)
    (when-let [m (re-find #"^-?\d+(?:\.\d+)?" (str/trim s))]
      (try (plat/parse-double-strict m) (catch #?(:clj Exception :cljs :default) _ nil)))))

(defn- attachment-present? [dir src]
  (and (string? src) (plat/regular-file? (plat/path dir src))))

(defn- missing-attachments [dir name result]
  (for [a (or (get result "attachments") [])
        :let [src (get a "source")]
        :when (not (attachment-present? dir src))]
    {"file" name "source" src}))

(defn- inc-counts [m ks]
  (reduce (fn [acc k] (update acc k (fnil inc 0))) m ks))

(defn- extract-kpis [tech result]
  (when tech
    (keep (fn [p]
            (when-let [pn (get p "name")]
              [(str tech "." pn) (get p "value")]))
          (or (get result "parameters") []))))

(defn- accumulate-summary-entry [st {:keys [dir name result]}]
  (let [err (try (schema/validate-allure-lifecycle result) nil
                 (catch #?(:clj Exception :cljs :default) e (or (ex-message e) (str e))))
        status-k (case (get result "status") "passed" :passed "skipped" :skipped :failed)
        techs (vec (allure/label-values result "technique"))]
    (cond-> (-> st
                (update :missing into (missing-attachments dir name result))
                (update status-k inc)
                (update :lifecycles inc-counts (allure/label-values result "lifecycle"))
                (update :techniques inc-counts techs)
                (update :kpis into (extract-kpis (first techs) result)))
      err (update :invalid conj {"file" name "error" err}))))

(defn- load-result-entries [dirs]
  (vec (mapcat
        (fn [dir]
          (let [abs (plat/absolutize dir)]
            (for [p (allure/result-files-in abs)]
              {:dir abs :name (plat/file-name p) :result (hjson/read-json (plat/read-text p))})))
        dirs)))

(defn summarize-dirs
  "Validate and aggregate raw *-result.json files across one or more Allure directories."
  [dirs]
  (when (empty? dirs)
    (throw (ex-info "summarize-dirs requires at least one Allure results directory" {})))
  (let [entries (load-result-entries dirs)
        init {:invalid [] :missing [] :passed 0 :skipped 0 :failed 0
              :lifecycles (sorted-map) :techniques (sorted-map) :kpis (sorted-map)}
        acc (reduce accumulate-summary-entry init entries)]
    (array-map
     "schema" "loyly.measure-summary.v1"
     "dirs" (mapv plat/absolutize dirs)
     "total" (count entries)
     "schema_valid" (- (count entries) (count (:invalid acc)))
     "invalid_results" (:invalid acc)
     "missing_attachments" (count (:missing acc))
     "passed" (:passed acc) "skipped" (:skipped acc) "failed" (:failed acc)
     "lifecycles_covered" (count (:lifecycles acc)) "lifecycles" (:lifecycles acc)
     "techniques_covered" (count (:techniques acc)) "techniques" (:techniques acc)
     "kpis" (:kpis acc))))

(defn- kpi-diff-entry [b-kpis c-kpis k]
  (let [bv (get b-kpis k) cv (get c-kpis k)]
    (when (not= bv cv)
      (let [bn (parse-num-prefix bv) cn (parse-num-prefix cv)]
        [k (cond-> (array-map "baseline" bv "current" cv)
             (and bn cn)
             (assoc "delta" (/ #?(:clj (Math/round (* (- cn bn) 100.0))
                                  :cljs (js/Math.round (* (- cn bn) 100.0)))
                               100.0)))]))))

(defn diff-summaries
  "Compare a baseline measurement summary against a current summary (techniques, lifecycles, KPI deltas)."
  [baseline current]
  (let [b-techs (set (keys (get baseline "techniques")))
        c-techs (set (keys (get current "techniques")))
        b-lcs (set (keys (get baseline "lifecycles")))
        c-lcs (set (keys (get current "lifecycles")))
        b-kpis (or (get baseline "kpis") {})
        c-kpis (or (get current "kpis") {})
        all-k (sort (distinct (concat (keys b-kpis) (keys c-kpis))))]
    (array-map
     "schema" "loyly.measure-diff.v1"
     "total_delta" (- (get current "total" 0) (get baseline "total" 0))
     "passed_delta" (- (get current "passed" 0) (get baseline "passed" 0))
     "failed_delta" (- (get current "failed" 0) (get baseline "failed" 0))
     "techniques_added" (vec (sort (remove b-techs c-techs)))
     "techniques_removed" (vec (sort (remove c-techs b-techs)))
     "lifecycles_added" (vec (sort (remove b-lcs c-lcs)))
     "lifecycles_removed" (vec (sort (remove c-lcs b-lcs)))
     "kpi_changes" (into (sorted-map) (keep #(kpi-diff-entry b-kpis c-kpis %) all-k)))))

(defn- infra-state-params [{:keys [engine stack manifest-digest media-type layer-digest size-bytes subject-digest redacted]}]
  [{"name" "infraEngine" "value" (str engine)}
   {"name" "infraStack" "value" (str stack)}
   {"name" "ociArtifactType" "value" "application/vnd.loyly.infra-state.v1"}
   {"name" "ociManifestDigest" "value" (str manifest-digest)}
   {"name" "ociLayerMediaType" "value" (str media-type)}
   {"name" "ociLayerDigest" "value" (str layer-digest)}
   {"name" "ociLayerSizeBytes" "value" (str size-bytes)}
   {"name" "subjectDigest" "value" (str subject-digest)}
   {"name" "redacted" "value" (str redacted)}])

(defn- infra-state-body [{:keys [engine tool stack redacted manifest-digest subject-digest media-type layer-digest size-bytes]} attached summary]
  (cond-> {"schema" "loyly.allure-infra-state-binding.v1"
           "engine" engine "tool" tool "stack" stack "redacted" redacted
           "oci_artifact_type" "application/vnd.loyly.infra-state.v1"
           "oci_manifest_digest" manifest-digest "subject_digest" subject-digest
           "layer" {"mediaType" media-type "title" (get attached "infra_state_title")
                    "digest" layer-digest "sha256" (get attached "infra_state_sha256")
                    "size" size-bytes}
           "layout_dir" (get attached "layout_dir")}
    (map? summary) (assoc "summary" summary)))

(defn emit-infra-state-allure!
  "Emit a formal-model-valid Allure deploy/configuration result binding an OCI 1.1
   infra-state referrer layer (pulumi | terraform | kubernetes-sqlite | kubernetes-etcd | aws-cdk)."
  [out-dir {:keys [cycle slice attached summary]}]
  (let [meta {:engine (get attached "engine")
              :tool (or (get attached "tool") (get attached "engine") "infra")
              :stack (or (get attached "stack") "default")
              :media-type (get attached "infra_state_media_type")
              :layer-digest (get attached "infra_state_digest")
              :manifest-digest (get attached "infra_state_manifest_digest")
              :subject-digest (get attached "subject_digest")
              :size-bytes (get attached "infra_state_size_bytes")
              :redacted (boolean (get attached "redacted"))}]
    (write-result!
     out-dir
     {:name (str "Infra state (" (:engine meta) "/" (:stack meta) ") sealed as verified OCI 1.1 referrer layer")
      :lifecycle "deploy" :technique "configuration" :tool (:tool meta) :status "passed"
      :message (str "Verified OCI 1.1 " (:engine meta) " infra-state layer " (:layer-digest meta)
                    " (" (:size-bytes meta) " bytes, redacted=" (:redacted meta) ") bound to " (:subject-digest meta))
      :labels (into (mx/common-labels {:cycle cycle :slice slice})
                    [{"name" "infraEngine" "value" (str (:engine meta))}
                     {"name" "infraStack" "value" (str (:stack meta))}])
      :parameters (infra-state-params meta)
      :attachment-payloads [{:name (str "OCI infra-state layer binding (" (:engine meta) ")")
                             :body (infra-state-body meta attached summary)}]})))
