(ns loyly.evidence.panel-selection
  "PoC port of harness/evidence-core/panel-selection.ts")

(defn- check!
  ([ok? msg] (check! ok? msg {}))
  ([ok? msg data] (when-not ok? (throw (ex-info msg data)))))

(defn- raw-grader-roles-ok? [raw handoff-item]
  (every? (fn [check]
            (every? (fn [id]
                      (= (get check "role")
                         (if (and handoff-item (= id handoff-item)) "handoff" "scored")))
                    (get check "items")))
          raw))

(defn- validate-raw-grader-checks! [checks ids selected handoff-item]
  (let [raw (filterv #(= "raw-grader" (get % "source")) checks)
        raw-ids (mapcat #(get % "items") raw)]
    (check! (and (= (count raw-ids) (count ids))
                 (= (count (set raw-ids)) (count ids))
                 (every? #(contains? selected %) raw-ids))
            "raw grader checks must exactly cover selected checklist items")
    (check! (raw-grader-roles-ok? raw handoff-item)
            "raw grader roles differ from the selected blind handoff")))

(defn- blind-checks-valid? [blind handoff-item]
  (if handoff-item
    (and (= 1 (count blind))
         (= "scored" (get (first blind) "role"))
         (= 1 (count (get (first blind) "items")))
         (= handoff-item (first (get (first blind) "items"))))
    (zero? (count blind))))

(defn- validate-specialist-checks! [checks selected]
  (let [specialists (filterv #(= "specialist" (get % "source")) checks)]
    (check! (every? #(#{"corroborating" "diagnostic"} (get % "role")) specialists)
            "specialist checks may corroborate or diagnose, not file a score")
    (check! (every? (fn [check] (every? #(contains? selected %) (get check "items"))) specialists)
            "specialist check names an unselected item")
    (mapv #(get % "id") specialists)))

(defn validate-panel-coverage
  "Return {:selected :specialist-ids}."
  [plan checklist & {:keys [handoff-item]}]
  (let [ids (mapv #(get % "id") (get checklist "items"))
        selected (set ids)
        checks (get plan "checks")
        check-ids (mapv #(get % "id") checks)
        blind (filterv #(= "blind-review" (get % "source")) checks)]
    (check! (and (vector? ids) (seq ids) (= (count ids) (count selected)))
            "panel selection needs a unique scored checklist")
    (check! (or (nil? handoff-item) (contains? selected handoff-item))
            (str "blind handoff requires selected item " handoff-item)
            {:handoff-item handoff-item})
    (check! (= (count check-ids) (count (set check-ids))) "panel check IDs must be unique")
    (validate-raw-grader-checks! checks ids selected handoff-item)
    (check! (blind-checks-valid? blind handoff-item)
            (str "panel needs one scored blind review for " (or handoff-item "selected item")))
    {:selected ids
     :specialist-ids (validate-specialist-checks! checks selected)}))
