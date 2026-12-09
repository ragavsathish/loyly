(ns loyly-allure-plugin
  "Custom Allure 3 Plugin (@allurereport/plugin-api) that binds Löyly cycle
   receipts (OCI image, OCI 1.1 provenance & infra-state referrers, filed
   scores.json, score-input.json, and blind review) into the Allure report.
   Authored in Clojure and compiled with squint-cljs to loyly-allure-plugin.mjs."
  (:require ["node:crypto" :refer [createHash]]
            ["node:fs" :refer [existsSync readFileSync]]
            ["node:path" :as path]))

(defn- non-empty? [v]
  (and (string? v) (pos? (.-length v))))

(defn- first-non-empty [& xs]
  (some #(when (non-empty? %) %) xs))

(defn- sha256-bytes [buf]
  (-> (createHash "sha256") (.update buf) (.digest "hex")))

(defn- read-json-with-digest [file-path]
  (when (and (non-empty? file-path) (existsSync file-path))
    (try
      (let [raw (readFileSync file-path)]
        {:path (path/resolve file-path)
         :sha256 (sha256-bytes raw)
         :size_bytes (.-length raw)
         :data (js/JSON.parse (.toString raw "utf8"))})
      (catch :default _ nil))))

(defn- pick-first-existing [candidates]
  (or (some #(when (and (non-empty? %) (existsSync %)) %) candidates) nil))

(defn- prop [obj k]
  (when obj (aget obj k)))

(defn- format-manifest [m]
  {:digest (or (.-digest m) nil)
   :mediaType (or (.-mediaType m) nil)
   :artifactType (or (.-artifactType m) nil)
   :size (if (some? (.-size m)) (.-size m) nil)
   :annotations (or (.-annotations m) {})})

(defn- read-oci-layout-summary [layout-dir]
  (when (non-empty? layout-dir)
    (when-let [idx (read-json-with-digest (path/join layout-dir "index.json"))]
      (let [raw-manifests (.-manifests (.-data idx))
            manifests (if (js/Array.isArray raw-manifests) raw-manifests [])]
        {:layout_dir (path/resolve layout-dir)
         :index_sha256 (.-sha256 idx)
         :manifests (.map manifests format-manifest)}))))

(defn- receipt-path [receipt-dir name]
  (when (non-empty? receipt-dir) (path/join receipt-dir name)))

(defn- load-receipt-sources [opts env]
  (let [receipt-dir (or (first-non-empty (.-receiptDir opts) (.-LOYLY_RECEIPT_DIR env)) "")
        oci-file (pick-first-existing [(.-ociReceipt opts) (.-LOYLY_OCI_RECEIPT env) (receipt-path receipt-dir "oci.json")])
        scores-file (pick-first-existing [(.-scoresFile opts) (.-LOYLY_SCORES_FILE env) (receipt-path receipt-dir "scores.json")])
        score-input-file (pick-first-existing [(receipt-path receipt-dir "score-input.json")])
        blind-review-file (pick-first-existing [(receipt-path receipt-dir "blind-agent-review.json")
                                                (receipt-path receipt-dir "blind-review.json")])]
    {:oci (read-json-with-digest oci-file)
     :scores (read-json-with-digest scores-file)
     :score-input (read-json-with-digest score-input-file)
     :blind-review (read-json-with-digest blind-review-file)
     :provenance-layout (read-oci-layout-summary (first-non-empty (.-provenanceLayout opts) (.-LOYLY_PROVENANCE_LAYOUT env)))
     :infra-state-layout (read-oci-layout-summary (first-non-empty (.-infraStateLayout opts) (.-LOYLY_INFRA_STATE_LAYOUT env)))}))

(defn- nullable [v]
  (if (some? v) v nil))

(defn- opt-prop [obj k]
  (nullable (prop obj k)))

(defn- format-oci-section [oci]
  (when oci
    (let [d (.-data oci)]
      {:sha256 (.-sha256 oci)
       :image (opt-prop d "image")
       :image_id (opt-prop d "image_id")
       :image_digest (opt-prop d "image_digest")
       :pushed (boolean (.-pushed d))
       :provenance_manifest_digest (opt-prop d "provenance_manifest_digest")
       :pi_audit_sqlite_sha256 (opt-prop d "pi_audit_sqlite_sha256")
       :infra_state_manifest_digest (opt-prop d "infra_state_manifest_digest")
       :infra_state_sha256 (opt-prop d "infra_state_sha256")})))

(defn- format-blind-section [blind-review]
  (when blind-review
    (let [d (.-data blind-review)]
      {:sha256 (.-sha256 blind-review)
       :verdict (opt-prop d "verdict")
       :reviewer (opt-prop d "reviewer")})))

(defn- first-prop [objs k]
  (nullable (some #(prop % k) objs)))

(defn- format-receipt-files [{:keys [score-input scores oci blind-review]}]
  {:score_input_sha256 (opt-prop score-input "sha256")
   :scores_sha256 (opt-prop scores "sha256")
   :oci_receipt_sha256 (opt-prop oci "sha256")
   :blind_review_sha256 (opt-prop blind-review "sha256")})

(defn- collect-receipt [options]
  (let [sources (load-receipt-sources (or options {}) (.-env js/process))
        {:keys [oci scores score-input blind-review provenance-layout infra-state-layout]} sources
        oci-data (prop oci "data")
        scores-data (prop scores "data")
        score-in-data (prop score-input "data")
        bound? (boolean (some some? [oci scores score-input blind-review provenance-layout infra-state-layout]))]
    {:schema "loyly.allure-receipt-plugin.v1"
     :receipt_bound bound?
     :source_commit (first-prop [oci-data score-in-data] "source_commit")
     :cycle (first-prop [oci-data scores-data] "cycle")
     :slice (opt-prop oci-data "slice")
     :candidate_sha256 (first-prop [oci-data score-in-data] "candidate_sha256")
     :checklist_sha256 (first-prop [oci-data score-in-data] "checklist_sha256")
     :scores_sha256 (nullable (or (prop scores "sha256") (prop oci-data "scores_sha256")))
     :score (opt-prop oci-data "score")
     :panel_outcome (opt-prop oci-data "panel_outcome")
     :oci (format-oci-section oci)
     :blind_review (format-blind-section blind-review)
     :referrers {:provenance (nullable provenance-layout)
                 :infra_state (nullable infra-state-layout)}
     :files (format-receipt-files sources)}))

(def ^:private status-priority ["failed" "broken" "passed"])

(defn- overall-status [stats]
  (let [matched (.find status-priority (fn [st] (pos? (aget stats st))))]
    (if (some? matched) matched "skipped")))

(defn- ^:async summarize-tests [store]
  (let [results (await (.allTestResults store))
        stats {:total (.-length results)}
        duration (atom 0)]
    (doseq [tr results
            :let [st (or (first-non-empty (.-status tr)) "unknown")]]
      (aset stats st (+ (or (aget stats st) 0) 1))
      (swap! duration + (js/Number (or (.-duration tr) 0))))
    {:stats stats :status (overall-status stats) :duration @duration}))

(defn- referrer-bound? [receipt oci-key ref-key]
  (boolean (or (non-empty? (prop (.-oci receipt) oci-key))
               (prop (.-referrers receipt) ref-key))))

(defn- build-receipt-checks [receipt]
  (let [checks []]
    (when (non-empty? (.-candidate_sha256 receipt))
      (.push checks {:id "loyly.candidate"
                     :name (str "Candidate " (.slice (.-candidate_sha256 receipt) 0 12))
                     :status "passed"}))
    (when (non-empty? (.-scores_sha256 receipt))
      (.push checks {:id "loyly.scores"
                     :name (str "Scores " (.slice (.-scores_sha256 receipt) 0 12))
                     :status "passed"}))
    (when (referrer-bound? receipt "provenance_manifest_digest" "provenance")
      (.push checks {:id "loyly.provenance"
                     :name "OCI 1.1 provenance referrer bound"
                     :status "passed"}))
    (when (referrer-bound? receipt "infra_state_manifest_digest" "infra_state")
      (.push checks {:id "loyly.infra-state"
                     :name "OCI 1.1 infra-state referrer bound"
                     :status "passed"}))
    checks))

(defclass LoylyReceiptPlugin
  (field options)
  (field receipt)
  (constructor [this options]
    (set! (.-options this) (or options {}))
    (set! (.-receipt this) nil))
  Object
  (^:async done [this context store]
    (let [receipt (collect-receipt (.-options this))
          summary (await (summarize-tests store))
          merged (js/Object.assign
                  {} receipt
                  {:report_uuid (.-reportUuid context)
                   :report_name (.-reportName context)
                   :allure_version (.-allureVersion context)
                   :stats (.-stats summary)
                   :status (.-status summary)
                   :duration (.-duration summary)})]
      (set! (.-receipt this) merged)
      (await (.addFile (.-reportFiles context)
                       "loyly-receipt.json"
                       (js/Buffer.from (str (js/JSON.stringify merged nil 2) "\n") "utf8")))))
  (^:async info [this _context store]
    (let [summary (await (summarize-tests store))
          receipt (or (.-receipt this) (collect-receipt (.-options this)))]
      {:name (or (first-non-empty (.-name (.-options this))) "Löyly cycle receipt")
       :stats (.-stats summary)
       :status (.-status summary)
       :duration (.-duration summary)
       :checks (build-receipt-checks receipt)
       :meta receipt})))

(def default LoylyReceiptPlugin)
