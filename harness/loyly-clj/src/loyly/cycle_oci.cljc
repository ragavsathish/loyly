(ns loyly.cycle-oci
  "Pure Cycle-as-OCI-Image contract, Dockerfile planner, and receipt validator (.cljc).

   Public facade over loyly.oci.{secrets,layout,infra-state}."
  (:require [clojure.string :as str]
            [loyly.digest :as d]
            [loyly.hjson :as hjson]
            [loyly.oci.infra-state :as infra]
            [loyly.oci.layout :as lay]
            [loyly.oci.secrets :as sec]
            [loyly.oci.study :as study]
            [loyly.platform :as plat]))

(def SCHEMA "loyly.cycle-oci.v1")
(def ACTIVE-CYCLE-FILE sec/ACTIVE-CYCLE-FILE)
(def INFRA-STATE-ENGINES infra/INFRA-STATE-ENGINES)

(def ^:private pinned-base-re #"^[^\s]+@sha256:[0-9a-f]{64}$")

;; ---- Public delegates ------------------------------------------------------

(def scan-secret-patterns sec/scan-secret-patterns)
(def redact-transcript-text sec/redact-transcript-text)
(def normalize-hook-payload sec/normalize-hook-payload)
(def resolve-active-cycle-scratch sec/resolve-active-cycle-scratch)
(def gitleaks-scan-text sec/gitleaks-scan-text)
(def gitleaks-redact-text sec/gitleaks-redact-text)
(def redact-infra-state-json sec/redact-infra-state-json)
(def write-provenance-layout! lay/write-provenance-layout!)
(def verify-provenance-layout lay/verify-provenance-layout)
(def write-infra-state-layout! infra/write-infra-state-layout!)
(def verify-infra-state-layout infra/verify-infra-state-layout)
(def write-study-layout! study/write-study-layout!)
(def verify-study-layout study/verify-study-layout)
(def oras-discover infra/oras-discover)
(def oras-attach-layout! infra/oras-attach-layout!)
(def oras-push-referrers! infra/oras-push-referrers!)

;; ---- OCI Dockerfile & receipt contract -------------------------------------

(defn validate-base-image
  "Require a digest-pinned OCI base image (<ref>@sha256:<64-hex>)."
  [base-image]
  (lay/assert-match! base-image pinned-base-re
                     (str "cycle OCI base_image must be digest-pinned (<ref>@sha256:<64-hex>): " base-image)))

(defn validate-user
  "Require an explicit non-root container USER."
  [user]
  (let [u (sec/non-blank user)]
    (sec/check! (and u (not (#{"root" "0"} u)) (not (str/starts-with? u "0:")))
                (str "cycle OCI user must be non-root: " user) {:user user})
    u))

(defn build-labels
  "Build canonical OCI + io.loyly.* labels for a scored cycle image."
  [{:keys [source-url source-commit cycle slice score panel-outcome
           candidate-sha256 checklist-sha256 scores-sha256] :as spec}]
  (sec/check! (some? (sec/non-blank source-url)) "cycle OCI requires a non-blank source-url")
  (lay/validate-core-cycle-fields! spec "cycle OCI")
  (array-map
   "org.opencontainers.image.title" (str "Löyly Cycle " cycle " (" slice ")")
   "org.opencontainers.image.source" source-url
   "org.opencontainers.image.revision" source-commit
   "io.loyly.cycle" cycle "io.loyly.slice" slice
   "io.loyly.score" score "io.loyly.panel-outcome" panel-outcome
   "io.loyly.candidate-sha256" candidate-sha256
   "io.loyly.checklist-sha256" checklist-sha256
   "io.loyly.scores-sha256" scores-sha256))

(defn render-dockerfile
  "Purely render the canonical Dockerfile packing /app (sealed impl) and /cycle (audit bundle)."
  [{:keys [base-image user port] :or {user "node" port 8901} :as spec}]
  (let [base (validate-base-image base-image)
        run-user (validate-user user)
        labels (build-labels spec)
        _ (sec/check! (and (integer? port) (pos? port) (<= port 65535))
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

(defn- assert-optional-fields! [receipt ks re suffix]
  (doseq [k ks]
    (when-let [v (lay/str-val receipt k)]
      (lay/assert-match! v re (str "receipt " k " must be " suffix)))))

(defn- validate-receipt-push! [receipt]
  (let [pushed? (if (contains? receipt "pushed") (get receipt "pushed") (:pushed receipt))
        img-digest (lay/str-val receipt "image_digest")]
    (sec/check! (boolean? pushed?) "receipt pushed must be boolean")
    (sec/check! (or (not pushed?) (and img-digest (re-matches lay/sha256-prefixed-re img-digest)))
                "receipt claiming pushed: true requires a registry image_digest (sha256:<64-hex>)")
    (when img-digest
      (lay/assert-match! img-digest lay/sha256-prefixed-re "receipt image_digest must be sha256:<64-hex>"))))

(defn validate-receipt
  "Validate a loyly.cycle-oci.v1 receipt map, enforcing digest format and honest push attestation."
  [receipt]
  (sec/check! (map? receipt) "cycle OCI receipt must be a map")
  (sec/check! (= SCHEMA (lay/str-val receipt "schema"))
              (str "cycle OCI receipt schema must be " SCHEMA) {:schema (lay/str-val receipt "schema")})
  (lay/validate-core-cycle-fields! receipt "receipt")
  (sec/check! (some? (sec/non-blank (lay/str-val receipt "image"))) "receipt requires a non-blank image reference")
  (lay/assert-match! (lay/str-val receipt "image_id") lay/sha256-prefixed-re "receipt image_id must be sha256:<64-hex>")
  (validate-receipt-push! receipt)
  (assert-optional-fields! receipt ["provenance_manifest_digest" "infra_state_manifest_digest"]
                           lay/sha256-prefixed-re "sha256:<64-hex>")
  (assert-optional-fields! receipt ["pi_audit_sqlite_sha256" "pi_session_sqlite_sha256"
                                    "provenance_layout_sha256" "infra_state_sha256"]
                           lay/sha256-re "64 hex")
  receipt)

;; ---- Staged /cycle & filed receipt verification ----------------------------

(defn validate-cycle-dir
  "Validate a staged /cycle directory: require checklist.json, scores.json, and raw allure-results/,
   and refuse derived allure-report/ bundles."
  [cycle-dir]
  (sec/check! (plat/directory? cycle-dir) (str "staged cycle directory does not exist: " cycle-dir) {:cycle-dir cycle-dir})
  (sec/check! (not (plat/exists? (plat/path cycle-dir "allure-report")))
              "derived 'allure-report/' must not be packaged in /cycle; store raw allure-results/ only" {:cycle-dir cycle-dir})
  (doseq [f ["checklist.json" "scores.json"]]
    (sec/check! (plat/regular-file? (plat/path cycle-dir f)) (str "staged /cycle missing required file: " f) {:file f}))
  (sec/check! (plat/directory? (plat/path cycle-dir "allure-results"))
              "staged /cycle missing required directory: allure-results" {:cycle-dir cycle-dir})
  {:cycle-dir (plat/absolutize cycle-dir)
   :checklist-sha256 (d/file-sha256 (plat/path cycle-dir "checklist.json"))
   :scores-sha256 (d/file-sha256 (plat/path cycle-dir "scores.json"))})

(defn verify-filed-receipt
  "Verify harness/cycles/<CC>/oci.json against the filed checklist.json and scores.json on disk."
  [repo cycle]
  (lay/assert-match! cycle lay/cycle-re "cycle must be two digits")
  (let [dir (plat/path repo "harness" "cycles" cycle)
        [cl-path sc-path oci-path] (mapv #(plat/path dir %) ["checklist.json" "scores.json" "oci.json"])]
    (doseq [p [cl-path sc-path oci-path]]
      (sec/check! (plat/regular-file? p) (str "missing cycle filing file: " p) {:path p}))
    (let [receipt (validate-receipt (hjson/read-json (plat/read-text oci-path)))]
      (sec/check! (= cycle (lay/str-val receipt "cycle")) "oci.json cycle differs from directory"
                  {:expected cycle :actual (lay/str-val receipt "cycle")})
      (sec/check! (= (d/file-sha256 cl-path) (lay/str-val receipt "checklist_sha256"))
                  "oci.json checklist_sha256 differs from filed checklist.json")
      (sec/check! (= (d/file-sha256 sc-path) (lay/str-val receipt "scores_sha256"))
                  "oci.json scores_sha256 differs from filed scores.json")
      receipt)))
