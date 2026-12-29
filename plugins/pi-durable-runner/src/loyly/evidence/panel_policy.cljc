(ns loyly.evidence.panel-policy
  "PoC port of harness/evidence-core/panel-policy.ts"
  (:require [clojure.string :as str]))

(defn- check!
  ([ok? msg] (check! ok? msg {}))
  ([ok? msg data] (when-not ok? (throw (ex-info msg data)))))

(defn- index-check-item [item-ids check [exp ord] item]
  (let [id (get check "id")
        key (str id "/" item)]
    (check! (contains? item-ids item) (str id " names an unscored item " item) {:check id :item item})
    (check! (not (contains? exp key)) (str "duplicate panel assignment " key) {:key key})
    [(assoc exp key check) (conj ord key)]))

(defn- index-single-check [item-ids {:keys [check-ids expected order]} check]
  (let [id (get check "id")]
    (check! (not (contains? check-ids id)) (str "duplicate panel check " id) {:id id})
    (let [[next-exp next-ord] (reduce #(index-check-item item-ids check %1 %2)
                                      [expected order]
                                      (get check "items"))]
      {:check-ids (conj check-ids id) :expected next-exp :order next-ord})))

(defn- index-panel-expectations [plan scored-items]
  (let [checks (get plan "checks")]
    (check! (and (vector? checks) (vector? scored-items) (seq scored-items))
            "panel needs a plan and scored items")
    (let [item-ids (set (map #(get % "id") scored-items))]
      (check! (= (count item-ids) (count scored-items)) "duplicate scored item")
      (select-keys
       (reduce #(index-single-check item-ids %1 %2)
               {:check-ids #{} :expected {} :order []}
               checks)
       [:expected :order]))))

(defn- validate-observed-row! [key check row]
  (check! (and (= (get row "tool") (get check "tool"))
               (= (get row "technique") (get check "technique")))
          (str key " tool or technique differs from panel plan") {:key key})
  (check! (and (not (str/blank? (str (get row "message"))))
               (some? (re-matches #"[0-9a-f]{64}" (str (get row "result_sha256")))))
          (str key " has no bound observation") {:key key})
  (check! (or (not= "handoff" (get check "role")) (= "skipped" (get row "status")))
          (str key " must leave the independent review pending") {:key key})
  (check! (or (not= "scored" (get check "role")) (contains? #{"passed" "failed"} (get row "status")))
          (str key " cannot decide a score with " (get row "status")) {:key key}))

(defn- observed-row->entry [check row]
  (array-map
   "id" (get check "id")
   "item" (get row "item")
   "role" (get check "role")
   "tool" (get check "tool")
   "technique" (get check "technique")
   "status" (get row "status")
   "runtime" (get row "runtime")
   "target_runtime" (get check "target_runtime")
   "result_sha256" (get row "result_sha256")
   "criterion" (get check "criterion")
   "failure" (get check "failure")
   "message" (get row "message")))

(defn- record-observed-row [expected obs row]
  (let [key (str (get row "id") "/" (get row "item"))]
    (check! (and (contains? expected key) (not (contains? obs key)))
            (str "extra or duplicate panel result " key) {:key key})
    (let [check (get expected key)]
      (validate-observed-row! key check row)
      (assoc obs key (observed-row->entry check row)))))

(defn- collect-observed-checks [{:keys [expected order]} observations]
  (let [observed (reduce #(record-observed-row expected %1 %2) {} observations)]
    (mapv (fn [key]
            (or (get observed key)
                (throw (ex-info (str "missing panel result " key) {:key key}))))
          order)))

(defn- evaluate-panel-item [checks item]
  (let [item-id (get item "id")
        selected (filterv #(= (get % "item") item-id) checks)
        decisive (filterv #(= "scored" (get % "role")) selected)]
    (check! (= 1 (count decisive)) (str item-id " needs exactly one scored panel check") {:id item-id})
    (let [expected-verdict (if (= "passed" (get (first decisive) "status")) "pass" "fail")
          contradiction (some #(and (= "corroborating" (get % "role"))
                                    (not= "passed" (get % "status")))
                              selected)
          panel-status (cond
                         contradiction "conflicted"
                         (= "pass" (get item "verdict")) "supported"
                         :else "failed")]
      (check! (= (get item "verdict") expected-verdict)
              (str item-id " panel result disagrees with the filed score") {:id item-id})
      (array-map
       "id" item-id
       "rule" (get item "rule")
       "filed_verdict" (get item "verdict")
       "check_ids" (mapv #(get % "id") selected)
       "panel_status" panel-status))))

(defn- evaluate-panel-items [scored-items checks]
  (mapv #(evaluate-panel-item checks %) scored-items))

(defn- collect-panel-gaps [checks items]
  (vec
   (concat
    (mapcat
     (fn [check]
       (cond-> []
         (not= (get check "runtime") (get check "target_runtime"))
         (conj (str (get check "id") "/" (get check "item")
                    ": observed " (get check "runtime")
                    "; target " (get check "target_runtime")))
         (and (= "diagnostic" (get check "role"))
              (not= "passed" (get check "status")))
         (conj (str (get check "id") "/" (get check "item")
                    ": diagnostic " (get check "status")))))
     checks)
    (map (fn [item]
           (str (get item "id") ": filed " (get item "filed_verdict")
                "; panel " (get item "panel_status")))
         (filter #(not= "supported" (get % "panel_status")) items)))))

(defn evaluate-panel
  [plan scored-items observations]
  (let [indexed (index-panel-expectations plan scored-items)
        checks (collect-observed-checks indexed observations)
        items (evaluate-panel-items scored-items checks)
        gaps (collect-panel-gaps checks items)]
    {:checks checks
     :items items
     :gaps gaps
     :panel-outcome (if (seq gaps) "not-ready" "ready-for-review")}))
