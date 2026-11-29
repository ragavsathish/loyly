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

(defn- read-oci-layout-summary [layout-dir]
  (when (non-empty? layout-dir)
    (when-let [idx (read-json-with-digest (path/join layout-dir "index.json"))]
      (let [raw-manifests (.-manifests (.-data idx))
            manifests (if (js/Array.isArray raw-manifests) raw-manifests [])]
        {:layout_dir (path/resolve layout-dir)
         :index_sha256 (.-sha256 idx)
         :manifests (.map manifests
                          (fn [m]
                            {:digest (or (.-digest m) nil)
                             :mediaType (or (.-mediaType m) nil)
                             :artifactType (or (.-artifactType m) nil)
                             :size (if (some? (.-size m)) (.-size m) nil)
                             :annotations (or (.-annotations m) {})}))}))))

(defn- collect-receipt [options]
  (let [opts (or options {})
        env (.-env js/process)
        receipt-dir (or (first-non-empty (.-receiptDir opts) (.-LOYLY_RECEIPT_DIR env)) "")
        oci-file (pick-first-existing
                  [(.-ociReceipt opts)
                   (.-LOYLY_OCI_RECEIPT env)
                   (when (non-empty? receipt-dir) (path/join receipt-dir "oci.json"))])
        scores-file (pick-first-existing
                     [(.-scoresFile opts)
                      (.-LOYLY_SCORES_FILE env)
                      (when (non-empty? receipt-dir) (path/join receipt-dir "scores.json"))])
        score-input-file (pick-first-existing
                          [(when (non-empty? receipt-dir) (path/join receipt-dir "score-input.json"))])
        blind-review-file (pick-first-existing
                           [(when (non-empty? receipt-dir) (path/join receipt-dir "blind-agent-review.json"))
                            (when (non-empty? receipt-dir) (path/join receipt-dir "blind-review.json"))])
        oci (read-json-with-digest oci-file)
        scores (read-json-with-digest scores-file)
        score-input (read-json-with-digest score-input-file)
        blind-review (read-json-with-digest blind-review-file)
        provenance-layout (read-oci-layout-summary
                           (first-non-empty (.-provenanceLayout opts) (.-LOYLY_PROVENANCE_LAYOUT env)))
        infra-state-layout (read-oci-layout-summary
                            (first-non-empty (.-infraStateLayout opts) (.-LOYLY_INFRA_STATE_LAYOUT env)))
        oci-data (when oci (.-data oci))
        scores-data (when scores (.-data scores))
        score-in-data (when score-input (.-data score-input))
        blind-data (when blind-review (.-data blind-review))
        bound? (boolean (or oci scores score-input blind-review provenance-layout infra-state-layout))]
    {:schema "loyly.allure-receipt-plugin.v1"
     :receipt_bound bound?
     :source_commit (or (when oci-data (.-source_commit oci-data))
                        (when score-in-data (.-source_commit score-in-data))
                        nil)
     :cycle (or (when oci-data (.-cycle oci-data))
                (when scores-data (.-cycle scores-data))
                nil)
     :slice (or (when oci-data (.-slice oci-data)) nil)
     :candidate_sha256 (or (when oci-data (.-candidate_sha256 oci-data))
                           (when score-in-data (.-candidate_sha256 score-in-data))
                           nil)
     :checklist_sha256 (or (when oci-data (.-checklist_sha256 oci-data))
                           (when score-in-data (.-checklist_sha256 score-in-data))
                           nil)
     :scores_sha256 (or (when scores (.-sha256 scores))
                        (when oci-data (.-scores_sha256 oci-data))
                        nil)
     :score (or (when oci-data (.-score oci-data)) nil)
     :panel_outcome (or (when oci-data (.-panel_outcome oci-data)) nil)
     :oci (when oci
            {:sha256 (.-sha256 oci)
             :image (or (.-image oci-data) nil)
             :image_id (or (.-image_id oci-data) nil)
             :image_digest (or (.-image_digest oci-data) nil)
             :pushed (boolean (.-pushed oci-data))
             :provenance_manifest_digest (or (.-provenance_manifest_digest oci-data) nil)
             :pi_audit_sqlite_sha256 (or (.-pi_audit_sqlite_sha256 oci-data) nil)
             :infra_state_manifest_digest (or (.-infra_state_manifest_digest oci-data) nil)
             :infra_state_sha256 (or (.-infra_state_sha256 oci-data) nil)})
     :blind_review (when blind-review
                     {:sha256 (.-sha256 blind-review)
                      :verdict (or (.-verdict blind-data) nil)
                      :reviewer (or (.-reviewer blind-data) nil)})
     :referrers {:provenance (or provenance-layout nil)
                 :infra_state (or infra-state-layout nil)}
     :files {:score_input_sha256 (or (when score-input (.-sha256 score-input)) nil)
             :scores_sha256 (or (when scores (.-sha256 scores)) nil)
             :oci_receipt_sha256 (or (when oci (.-sha256 oci)) nil)
             :blind_review_sha256 (or (when blind-review (.-sha256 blind-review)) nil)}}))

(defn- ^:async summarize-tests [store]
  (let [results (await (.allTestResults store))
        stats {:total (.-length results)}]
    (let [duration (atom 0)]
      (doseq [tr results]
        (let [st (or (first-non-empty (.-status tr)) "unknown")]
          (aset stats st (+ (or (aget stats st) 0) 1))
          (swap! duration + (js/Number (or (.-duration tr) 0)))))
      (let [status (cond
                     (pos? (or (aget stats "failed") 0)) "failed"
                     (pos? (or (aget stats "broken") 0)) "broken"
                     (pos? (or (aget stats "passed") 0)) "passed"
                     :else "skipped")]
        {:stats stats :status status :duration @duration}))))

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
          receipt (or (.-receipt this) (collect-receipt (.-options this)))
          checks []]
      (when (non-empty? (.-candidate_sha256 receipt))
        (.push checks {:id "loyly.candidate"
                       :name (str "Candidate " (.slice (.-candidate_sha256 receipt) 0 12))
                       :status "passed"}))
      (when (non-empty? (.-scores_sha256 receipt))
        (.push checks {:id "loyly.scores"
                       :name (str "Scores " (.slice (.-scores_sha256 receipt) 0 12))
                       :status "passed"}))
      (when (or (and (.-oci receipt) (non-empty? (.-provenance_manifest_digest (.-oci receipt))))
                (and (.-referrers receipt) (.-provenance (.-referrers receipt))))
        (.push checks {:id "loyly.provenance"
                       :name "OCI 1.1 provenance referrer bound"
                       :status "passed"}))
      (when (or (and (.-oci receipt) (non-empty? (.-infra_state_manifest_digest (.-oci receipt))))
                (and (.-referrers receipt) (.-infra_state (.-referrers receipt))))
        (.push checks {:id "loyly.infra-state"
                       :name "OCI 1.1 infra-state referrer bound"
                       :status "passed"}))
      {:name (or (first-non-empty (.-name (.-options this))) "Löyly cycle receipt")
       :stats (.-stats summary)
       :status (.-status summary)
       :duration (.-duration summary)
       :checks checks
       :meta receipt})))

(def default LoylyReceiptPlugin)
