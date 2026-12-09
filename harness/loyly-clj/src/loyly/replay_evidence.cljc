(ns loyly.replay-evidence
  "Port of summary projection from harness/pi-durable/replay-evidence.ts (.cljc)."
  (:require [clojure.string :as str]
            [loyly.allure-results :as allure]
            [loyly.blind-review :as blind]
            [loyly.digest :as d]
            [loyly.grading-room :as room]
            [loyly.hjson :as hjson]
            [loyly.panel-vm :as panel-vm]
            [loyly.platform :as plat]
            [loyly.project.loyly :as loyly]))

(defn- check!
  ([ok? msg] (check! ok? msg {}))
  ([ok? msg data] (when-not ok? (throw (ex-info msg data)))))

(defn panel-plan-for-manifest
  "Find the unique local *.panel.json matching manifest plan_sha256 under `here`."
  [here manifest]
  (let [plan-sha (get manifest "plan_sha256")]
    (check! (some? (re-matches #"[0-9a-f]{64}" (str plan-sha)))
            "panel manifest has no plan digest")
    (let [matches (->> (plat/list-dir here)
                       (map plat/file-name)
                       (filter #(and (str/ends-with? % ".panel.json")
                                     (= (d/file-sha256 (plat/path here %)) plan-sha))))]
      (check! (= 1 (count matches))
              "panel replay needs exactly one local plan matching the committed digest")
      (str (plat/path here (first matches))))))

(defn summary
  "Build a loyly.replay-evidence.v1 projection from one Allure-like result."
  [{:keys [result item after-seq kind source-digest dir]}]
  (array-map
   "schema" "loyly.replay-evidence.v1"
   "source" "Allure evidence projection"
   "kind" kind
   "after_seq" after-seq
   "item" item
   "name" (or (get result "name") "")
   "status" (get result "status")
   "stage" (get result "stage")
   "observation" (get-in result ["statusDetails" "message"])
   "steps" (mapv (fn [step]
                   (array-map "name" (get step "name")
                              "status" (get step "status")
                              "stage" (get step "stage")))
                 (or (get result "steps") []))
   "attachments" (mapv (fn [attachment]
                         (array-map
                          "name" (get attachment "name")
                          "type" (get attachment "type")
                          "sha256" (d/file-sha256 (plat/path dir (get attachment "source")))))
                       (or (get result "attachments") []))
   "source_digest" source-digest))

(defn find-last-audit
  "Last audit row matching pred (reverse scan like Array.findLast)."
  [rows pred]
  (first (filter pred (reverse rows))))

(defn project-grade-row
  "Extract the completed grade audit row, or nil."
  [rows]
  (find-last-audit
   rows
   (fn [row]
     (and (= (get row "stage") "grade")
          (= (get row "outcome") "completed")
          (string? (get row "allure_results_sha256"))))))

(defn- verify-and-read-grade [dir rows grade]
  (let [grading-room (str (plat/path dir "grading-room"))
        prepared (find-last-audit rows #(and (= (get % "stage") "grading-room")
                                             (= (get % "outcome") "prepared")
                                             (string? (get % "candidate_sha256"))))]
    (check! (and (some? prepared) (plat/exists? grading-room))
            "committed grade has no bound grading room")
    (let [room-receipt (hjson/read-json (plat/read-text (plat/path grading-room ".grading-room.json")))]
      (room/verify-grading-room
       (array-map :out grading-room
                  :candidate-sha256 (get prepared "candidate_sha256")
                  :checklist-sha256 (get prepared "checklist_sha256")
                  :schema-sha256 (get room-receipt "schemaSha256")
                  :project (or (get room-receipt "project") "loyly")
                  :blind-review (if (contains? room-receipt "blindReview")
                                  (get room-receipt "blindReview")
                                  true)))
      (let [judged (allure/read-allure-results grading-room)]
        (check! (= (:allure-sha256 judged) (get grade "allure_results_sha256"))
                "Allure evidence differs from the committed grade digest")
        {:grading-room grading-room :room-receipt room-receipt :judged judged}))))

(defn- find-result-for-item [results item-id]
  (some (fn [value]
          (when (some #(and (= "tag" (get % "name"))
                            (= (str "@item-" item-id) (get % "value")))
                      (get value "labels"))
            value))
        results))

(defn- project-grader-items [grading-room grade judged]
  (let [checklist (hjson/read-json (plat/read-text (plat/path grading-room "checklist.json")))
        allure-dir (str (plat/path grading-room "work" "allure-results"))]
    (mapv (fn [item]
            (let [item-id (get item "id")
                  result (find-result-for-item (:results judged) item-id)]
              (check! (some? result) (str "Allure result missing for " item-id))
              (summary {:result result :item item-id :after-seq (get grade "seq")
                        :kind "grader-item" :source-digest (:allure-sha256 judged)
                        :dir allure-dir})))
          (get checklist "items"))))

(defn- project-blind-entry [dir grading-room blind judged]
  (check! (= (get blind "raw_allure_sha256") (:allure-sha256 judged))
          "blind review audit differs from committed grade evidence")
  (let [review-file (str (plat/path dir "blind-agent-review.json"))
        review (hjson/read-json (plat/read-text review-file))
        out-dir (str (plat/path dir "blind-agent-allure"))
        supplemental (blind/read-blind-agent-allure
                      {:packet-dir (str (plat/path dir "blind-agent-packet"))
                       :review-file review-file
                       :grading-room grading-room
                       :verification-dir (when (= "pass" (get review "verdict"))
                                           (str (plat/path dir "blind-agent-verification")))
                       :out out-dir})]
    (check! (= (:review-sha256 supplemental) (get blind "review_sha256"))
            "blind Allure evidence differs from the committed review digest")
    (summary {:result (:result supplemental) :item loyly/BLIND_ITEM_ID
              :after-seq (get blind "seq") :kind "blind-review"
              :source-digest (:review-sha256 supplemental) :dir out-dir})))

(defn- project-panel-entries [dir panel]
  (let [selected (hjson/read-json (plat/read-text (plat/path dir "panel-vm" "selected.json")))
        out (str (plat/path dir "panel-vm" (str "attempt-" (plat/pad-left-zero (get selected "attempt") 2))))
        manifest (hjson/read-json (plat/read-text (plat/path out "manifest.json")))
        verified (panel-vm/verify-panel-vm-run
                  {:original (str (plat/absolutize dir)) :out out
                   :plan-file (panel-plan-for-manifest (str (plat/path dir "panel-plans")) manifest)})
        panel-sha (get panel "manifest_sha256")]
    (check! (and (some? panel-sha)
                 (= (get selected "manifest_sha256") panel-sha)
                 (= (d/file-sha256 (plat/path out "manifest.json")) panel-sha))
            "panel Allure evidence differs from committed Pi audit")
    (mapv (fn [worker]
            (let [evidence-dir (str (plat/path out (get worker "id")))
                  result (hjson/read-json (plat/read-text (plat/path evidence-dir (get worker "result"))))]
              (summary {:result result :item (subs (get worker "item") 6)
                        :after-seq (get panel "seq") :kind "panel-specialist"
                        :source-digest panel-sha :dir evidence-dir})))
          (get-in verified [:manifest "producers"]))))

(defn- find-completed-stage [rows stage]
  (find-last-audit rows #(and (= (get % "stage") stage)
                              (= (get % "outcome") "completed"))))

(defn- find-eligible-panel-audit [rows blind room-receipt]
  (let [blind-required? (if (contains? room-receipt "blindReview") (get room-receipt "blindReview") true)]
    (when (or blind (not blind-required?))
      (find-completed-stage rows "panel"))))

(defn project-replay-evidence
  "Project committed grade/blind/panel rows into replay evidence records."
  [dir rows]
  (let [grade (project-grade-row rows)
        blind (find-completed-stage rows "blind-review")]
    (check! (not (and blind (not grade))) "completed blind review has no committed Allure grade")
    (if-not grade
      []
      (let [{:keys [grading-room room-receipt judged]} (verify-and-read-grade dir rows grade)
            projected (cond-> (project-grader-items grading-room grade judged)
                        blind (conj (project-blind-entry dir grading-room blind judged)))
            panel (find-eligible-panel-audit rows blind room-receipt)]
        (cond-> projected
          panel (into (project-panel-entries dir panel)))))))
