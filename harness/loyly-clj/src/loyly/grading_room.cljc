(ns loyly.grading-room
  "PoC port of harness/pi-durable/grading-room.ts (digests + prepare/verify)."
  (:require [loyly.digest :as d]
            [loyly.hjson :as hjson]
            [loyly.platform :as plat]
            [loyly.project.loyly :as loyly]))

(def ^:private allowed-room-entries
  #{"plan" "impl" "checklist.json" "allure-lifecycle-result.schema.json" "work" ".grading-room.json"})

(defn- check!
  ([ok? msg] (check! ok? msg {}))
  ([ok? msg data] (when-not ok? (throw (ex-info msg data)))))

(defn candidate-digest [room]
  (d/tree-digest (plat/path room "impl") "impl"))

(defn plan-digest [room]
  (d/tree-digest (plat/path room "plan") "plan"))

(defn- item->plan-slug [item]
  (let [id (get item "id")
        match (re-matches #"docs/plan/(\d\d-[a-z][a-z0-9-]*)/spec\.feature:\d+" (or (get item "source") ""))
        plan (when match (second match))]
    (check! (and match (re-matches #"\d\d-\d\d\d" (str id)) (= (subs plan 0 2) (subs id 0 2)))
            (str "grading item has no safe matching plan source: " (or id "unknown"))
            {:id id})
    plan))

(defn selected-plans
  "Insertion-ordered unique plan slugs from checklist item sources (TS Set order)."
  [checklist-file]
  (let [items (get (hjson/read-json (plat/read-text (plat/path checklist-file))) "items")]
    (check! (and (vector? items) (seq items)) "grading checklist has no selected items")
    (vec (distinct (map item->plan-slug items)))))

(defn- absolute? [path]
  (plat/absolute? (plat/path path)))

(defn- digest64? [s]
  (boolean (and (string? s) (re-matches #"[0-9a-f]{64}" s))))

(defn- resolve-blind-review [project blind-review]
  (if (nil? blind-review) (loyly/defaults-blind-review project) blind-review))

(defn- validate-prepare-inputs!
  [{:keys [source-room candidate-room checklist-file schema-file out
           candidate-sha256 checklist-sha256 schema-sha256 project]}]
  (check! (re-matches #"[a-z][a-z0-9-]*" project) "invalid grading project" {:project project})
  (doseq [path [source-room candidate-room checklist-file schema-file out]]
    (check! (absolute? path) (str "grading path must be absolute: " path) {:path path}))
  (check! (every? digest64? [candidate-sha256 checklist-sha256 schema-sha256])
          "grading room needs approved digests")
  (check! (and (= (plat/file-name checklist-file) "checklist.json")
               (= (plat/file-name schema-file) "allure-lifecycle-result.schema.json")
               (= (d/file-sha256 checklist-file) checklist-sha256)
               (= (d/file-sha256 schema-file) schema-sha256)
               (= (candidate-digest candidate-room) candidate-sha256))
          "grading inputs differ from the gated candidate, checklist or schema")
  (check! (not (plat/exists? out))
          "grading room already exists; reconcile its receipt or inspect it"))

(defn- copy-grading-inputs! [{:keys [source-room candidate-room checklist-file schema-file out
                                     candidate-sha256 checklist-sha256 schema-sha256]} plans]
  (plat/create-dirs (plat/path out "plan"))
  (doseq [plan plans
          :let [from (plat/path source-room "docs" "plan" plan)]]
    (check! (plat/regular-file? (plat/path from "spec.feature"))
            (str "selected plan missing: " plan) {:plan plan})
    (plat/copy-tree from (plat/path out "plan" plan)))
  (plat/copy-tree (plat/path candidate-room "impl") (plat/path out "impl"))
  (plat/copy checklist-file (plat/path out "checklist.json"))
  (plat/copy schema-file (plat/path out "allure-lifecycle-result.schema.json"))
  (plat/create-dirs (plat/path out "work"))
  (check! (and (= (candidate-digest out) candidate-sha256)
               (= (d/file-sha256 (plat/path out "checklist.json")) checklist-sha256)
               (= (d/file-sha256 (plat/path out "allure-lifecycle-result.schema.json")) schema-sha256))
          "grading copy differs from the gated candidate, checklist or schema"))

(defn prepare-grading-room
  [{:keys [checklist-file out candidate-sha256 checklist-sha256 schema-sha256
           project blind-review]
    :or {project loyly/PROJECT_ID}
    :as opts}]
  (let [blind-review (resolve-blind-review project blind-review)
        norm-opts (assoc opts :project project)]
    (validate-prepare-inputs! norm-opts)
    (let [plans (selected-plans checklist-file)]
      (copy-grading-inputs! norm-opts plans)
      (let [receipt (cond-> (array-map
                             "schema" loyly/GRADING_ROOM
                             "candidateSha256" candidate-sha256
                             "checklistSha256" checklist-sha256
                             "schemaSha256" schema-sha256
                             "planSha256" (plan-digest out)
                             "sourcePlan" (when (= 1 (count plans)) (str "plan/" (first plans)))
                             "sourcePlans" (mapv #(str "plan/" %) plans))
                      (not (and (= project loyly/PROJECT_ID) blind-review))
                      (assoc "project" project "blindReview" blind-review))]
        (hjson/spit-utf8 (plat/path out ".grading-room.json") (hjson/compact-json receipt))
        receipt))))

(defn- recorded-source-plans [receipt]
  (or (get receipt "sourcePlans")
      (when-let [p (get receipt "sourcePlan")] [p])
      []))

(defn- receipt-matches? [{:keys [receipt out project blind-review candidate-sha256
                                 checklist-sha256 schema-sha256 expected-plans]}]
  (let [rec-blind (if (contains? receipt "blindReview") (get receipt "blindReview") true)]
    (and (= (get receipt "schema") loyly/GRADING_ROOM)
         (= (or (get receipt "project") loyly/PROJECT_ID) project)
         (= rec-blind blind-review)
         (= (get receipt "candidateSha256") candidate-sha256)
         (= (get receipt "checklistSha256") checklist-sha256)
         (= (get receipt "schemaSha256") schema-sha256)
         (= (hjson/compact-json (recorded-source-plans receipt)) (hjson/compact-json expected-plans))
         (= (get receipt "planSha256") (plan-digest out))
         (= (candidate-digest out) candidate-sha256)
         (= (d/file-sha256 (plat/path out "checklist.json")) checklist-sha256)
         (= (d/file-sha256 (plat/path out "allure-lifecycle-result.schema.json")) schema-sha256))))

(defn verify-grading-room
  [{:keys [out candidate-sha256 checklist-sha256 schema-sha256 project blind-review]
    :or {project loyly/PROJECT_ID}}]
  (let [blind-review (resolve-blind-review project blind-review)
        receipt (hjson/read-json (plat/read-text (plat/path out ".grading-room.json")))
        expected-plans (mapv #(str "plan/" %) (selected-plans (plat/path out "checklist.json")))]
    (check! (receipt-matches? {:receipt receipt :out out :project project :blind-review blind-review
                               :candidate-sha256 candidate-sha256 :checklist-sha256 checklist-sha256
                               :schema-sha256 schema-sha256 :expected-plans expected-plans})
            "grading room receipt or inputs changed")
    (doseq [p (plat/list-dir out)
            :let [name (plat/file-name p)]]
      (check! (contains? allowed-room-entries name)
              (str "unexpected grading-room entry: " name) {:name name}))
    receipt))
