(ns loyly.allure-results
  "Port of harness/pi-durable/allure-results.ts (.cljc; Ajv injectable)."
  (:require [clojure.string :as str]
            [loyly.digest :as d]
            [loyly.evidence.validate-identity :as ident]
            [loyly.evidence.validate-result :as evid]
            [loyly.evidence.validate-schema :as schema]
            [loyly.hjson :as hjson]
            [loyly.platform :as plat]))

(def ^:private RESULT-FILE-RE #"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}-result\.json$")

(defn- check!
  ([ok? msg] (check! ok? msg {}))
  ([ok? msg data] (when-not ok? (throw (ex-info msg data)))))

(defn- identity-for [room item project]
  (let [{:keys [plan-dir slice-key]} (ident/parse-plan-source (or (get item "source") ""))]
    (check! (= (subs plan-dir 0 2) (subs (get item "id") 0 2))
            (str "Allure item has no matching numbered plan source: " (or (get item "id") "unknown")))
    (let [feature (ident/feature-title-from-spec
                   (plat/read-text (plat/path room "plan" plan-dir "spec.feature")))]
      {:full-name (ident/allure-full-name
                   {:project project :slice-key slice-key :item-id (get item "id")})
       :feature feature})))

(defn- load-allure-room [room]
  (let [checklist (hjson/read-json (plat/read-text (plat/path room "checklist.json")))
        items (get checklist "items")
        receipt (hjson/read-json (plat/read-text (plat/path room ".grading-room.json")))
        project (or (get receipt "project") "generic")
        blind-review (if (contains? receipt "blindReview") (get receipt "blindReview") false)]
    (check! (some? (re-matches #"[a-z][a-z0-9-]*" project)) "invalid grading project" {:project project})
    (check! (and (vector? items) (seq items) (= (count items) (count (set (map #(get % "id") items)))))
            "invalid grading checklist")
    {:items items :project project :blind-review blind-review}))

(defn- digest-allure-dir [dir expected-files]
  (d/digest-files dir expected-files))

(defn- valid-surprise-file? [room evidence-file]
  (and (string? evidence-file)
       (some? (re-matches #"work/[A-Za-z0-9._/-]+" evidence-file))
       (not (str/includes? evidence-file ".."))
       (not (re-find #"^work/runtime-[^/]+/" evidence-file))
       (plat/regular-file? (plat/path room evidence-file))))

(defn- expand-surprise [room by-id surprise]
  (let [ids (if (string? (get surprise "item")) (str/split (get surprise "item") #",\s*") [])
        raw-path (get surprise "evidence_file")
        evidence-file (if (and (string? raw-path) (not (str/starts-with? raw-path "work/")))
                        (str "work/" raw-path)
                        raw-path)]
    (check! (and (seq ids)
                 (every? #(contains? by-id %) ids)
                 (string? (get surprise "observation"))
                 (valid-surprise-file? room evidence-file))
            "invalid surprise evidence")
    (map (fn [id]
           (array-map "item" id
                      "observation" (get surprise "observation")
                      "evidence_file" evidence-file))
         ids)))

(defn- read-surprises [room by-id]
  (let [raw (hjson/read-json (plat/read-text (plat/path room "work" "surprises.json")))]
    (check! (vector? raw) "surprises must be a JSON array")
    (vec (mapcat #(expand-surprise room by-id %) raw))))

(defn- collect-result-attachments! [dir item-id result expected-files]
  (doseq [attachment (get result "attachments")
          :let [src (get attachment "source")
                path (plat/path dir src)]]
    (check! (plat/regular-file? path)
            (str "Allure attachment bytes missing for " item-id ": " src))
    (swap! expected-files conj src)))

(defn- read-single-result [{:keys [dir items identities expected-files blind-check-fn]} by-id file]
  (let [result (hjson/read-json (plat/read-text (plat/path dir file)))]
    (schema/validate-allure-lifecycle result)
    (check! (= file (str (get result "uuid") "-result.json"))
            (str "Allure UUID differs from filename: " file))
    (let [item-id (ident/stamped-item-id result)
          item (first (filter #(= (get % "id") item-id) items))
          expected (get identities item-id)]
      (check! (and (some? item) (not (contains? by-id item-id)))
              (str "unknown or duplicate Allure item " item-id))
      (check! (some? expected) (str "Allure identity missing for " item-id))
      (evid/assert-allure-result
       result
       {:identity {"itemId" item-id "name" (get item "name") "rule" (get item "rule")
                   "feature" (:feature expected) "fullName" (:full-name expected)}})
      (collect-result-attachments! dir item-id result expected-files)
      (when blind-check-fn
        (blind-check-fn item-id result))
      (assoc by-id item-id result))))

(defn- item->verdict [by-id item]
  (let [item-id (get item "id")
        result (get by-id item-id)]
    (check! (some? result) (str "Allure result missing for " item-id))
    (array-map
     "id" item-id
     "verdict" (if (= "passed" (get result "status")) "pass" "fail")
     "evidence" (get-in result ["statusDetails" "message"]))))

(defn read-allure-results
  "Read and judge Allure lifecycle results in a grading room."
  ([room] (read-allure-results room nil))
  ([room {:keys [blind-check-fn]}]
   (let [{:keys [items project]} (load-allure-room room)
         identities (into {} (map (fn [item] [(get item "id") (identity-for room item project)]) items))
         dir (plat/path room "work" "allure-results")
         files (filterv #(re-matches RESULT-FILE-RE %) (map plat/file-name (plat/list-dir dir)))]
     (check! (= (count files) (count items))
             "grader did not return one Allure result per selected item")
     (let [expected-files (atom (set files))
           ctx {:dir dir :items items :identities identities :expected-files expected-files
                :blind-check-fn blind-check-fn}
           by-id (reduce #(read-single-result ctx %1 %2) {} files)
           verdicts (mapv #(item->verdict by-id %) items)]
       {:verdicts verdicts
        :surprises (read-surprises room by-id)
        :results (vec (vals by-id))
        :pass (count (filter #(= "pass" (get % "verdict")) verdicts))
        :allure-sha256 (digest-allure-dir dir @expected-files)}))))
