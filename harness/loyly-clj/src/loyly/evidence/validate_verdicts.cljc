(ns loyly.evidence.validate-verdicts
  "PoC port of harness/evidence-core/validate-verdicts.ts"
  (:require [clojure.string :as str]))

(defn selected-checklist? [value]
  (and (map? value)
       (vector? (get value "items"))
       (every? (fn [item]
                 (and (map? item) (string? (get item "id"))))
               (get value "items"))))

(defn- verdict? [value]
  (and (map? value)
       (string? (get value "id"))
       (#{"pass" "fail"} (get value "verdict"))
       (string? (get value "evidence"))))

(defn- surprise? [value]
  (and (map? value)
       (string? (get value "item"))
       (string? (get value "observation"))
       (string? (get value "evidence_file"))))

(defn- check!
  ([ok? msg] (check! ok? msg {}))
  ([ok? msg data] (when-not ok? (throw (ex-info msg data)))))

(defn- validate-verdict-entries! [ids raw-verdicts]
  (check! (and (vector? raw-verdicts) (= (count raw-verdicts) (count ids)))
          "grader did not return one verdict per selected item")
  (check! (every? verdict? raw-verdicts) "invalid grader verdict shape")
  (doseq [[expected-id v] (map vector ids raw-verdicts)]
    (check! (and (= (get v "id") expected-id)
                 (not (str/blank? (str/trim (get v "evidence")))))
            (str "invalid verdict for " expected-id) {:id expected-id})))

(defn- valid-surprise-entry? [id-set surprise]
  (let [file (get surprise "evidence_file")]
    (and (contains? id-set (get surprise "item"))
         (some? (re-matches #"work/[A-Za-z0-9._/-]+" file))
         (not (str/includes? file "..")))))

(defn- validate-surprises! [ids raw-surprises]
  (check! (vector? raw-surprises) "surprises must be a JSON array")
  (check! (every? surprise? raw-surprises) "invalid surprise evidence")
  (let [id-set (set ids)]
    (check! (every? #(valid-surprise-entry? id-set %) raw-surprises)
            "invalid surprise evidence")))

(defn validate-verdict-data
  "Return {:verdicts :surprises :pass} or throw."
  [checklist raw-verdicts raw-surprises]
  (check! (selected-checklist? checklist) "invalid grading checklist")
  (let [ids (mapv #(get % "id") (get checklist "items"))]
    (check! (and (seq ids) (= (count ids) (count (set ids)))) "invalid grading checklist")
    (validate-verdict-entries! ids raw-verdicts)
    (validate-surprises! ids raw-surprises)
    {:verdicts raw-verdicts
     :surprises raw-surprises
     :pass (count (filter #(= "pass" (get % "verdict")) raw-verdicts))}))
