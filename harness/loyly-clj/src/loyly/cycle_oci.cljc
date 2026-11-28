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
      (throw (ex-info "receipt image_digest must be sha256:<64-hex>" {:image-digest img-digest}))))
  receipt)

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
