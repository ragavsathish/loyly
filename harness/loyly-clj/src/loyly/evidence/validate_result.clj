(ns loyly.evidence.validate-result
  "PoC port of harness/evidence-core/validate-result.ts"
  (:require [clojure.string :as str]
            [loyly.evidence.validate-identity :as ident]))

(defn- check!
  ([ok? msg] (check! ok? msg {}))
  ([ok? msg data] (when-not ok? (throw (ex-info msg data)))))

(defn- valid-steps? [steps]
  (and (vector? steps)
       (seq steps)
       (every? #(and (some? (get % "status")) (some? (get % "stage"))) steps)))

(defn- valid-observation-and-timing? [result]
  (let [message (get-in result ["statusDetails" "message"])
        start (get result "start")
        stop (get result "stop")]
    (and (string? message)
         (not (str/blank? (str/trim message)))
         (integer? start)
         (integer? stop)
         (>= stop start))))

(defn validate-result-evidence [result item-id]
  (let [attachments (get result "attachments")]
    (check! (and (valid-observation-and-timing? result) (valid-steps? (get result "steps")))
            (str "Allure observation, timing or steps missing for " item-id) {:item item-id})
    (check! (and (vector? attachments) (seq attachments))
            (str "Allure evidence attachment missing for " item-id) {:item item-id})))

(defn- assert-matching-identity! [result item-id identity]
  (when identity
    (let [expected-id (get identity "itemId" (:item-id identity))]
      (check! (= item-id expected-id)
              (str "Allure item tag " item-id " differs from expected " expected-id))
      (ident/assert-allure-identity result identity))))

(defn assert-allure-result
  "Schema hook is optional (`validate-schema` fn); spike may pass identity only."
  [result {:keys [validate-schema file-hint identity]}]
  (when validate-schema (validate-schema result file-hint))
  (check! (vector? (get result "labels")) "Allure labels missing after schema validation")
  (let [item-id (ident/stamped-item-id result)]
    (assert-matching-identity! result item-id identity)
    (validate-result-evidence result item-id)
    {:result result :item-id item-id}))
