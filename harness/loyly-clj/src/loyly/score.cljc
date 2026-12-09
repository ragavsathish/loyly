(ns loyly.score
  "Port of harness/pi-durable/measure/score.ts (.cljc)."
  (:require [clojure.string :as str]
            [loyly.hjson :as hjson]
            [loyly.platform :as plat]))

(def unreached-evidence "not scored: the grader never reached this item")

(defn- parse-args [args]
  (let [{:keys [opts] pos :args}
        (plat/parse-cli-args args {:root {:type :string} :verdicts {:type :string}})]
    {:root (plat/real-path (plat/absolutize (or (:root opts) ".")))
     :cycle (first pos)
     :verdicts-path (:verdicts opts)}))

(defn- refuse-if! [bad? msg]
  (when bad? (hjson/refuse msg)))

(defn- read-verdicts-json! [verdicts-path]
  (refuse-if! (not (plat/regular-file? verdicts-path))
              (str "score: no verdicts at " verdicts-path
                   ". A measurement that is not there is not a measurement: nothing was written."))
  (let [raw (plat/read-text verdicts-path)]
    (refuse-if! (str/blank? raw)
                "score: 0 items scored. A run that graded nothing tells you the grading did not happen, not that every item failed. Nothing recorded.")
    (try
      (hjson/read-json raw)
      (catch #?(:clj Exception :cljs :default) e
        (hjson/refuse (str "score: " verdicts-path " is not valid JSON ("
                           (hjson/detail e) "). A measurement that cannot be"
                           " read is not a measurement: nothing was written."))))))

(defn- validate-verdicts! [verdicts-path items verdicts]
  (refuse-if! (not (vector? verdicts))
              (str "score: " verdicts-path " should hold a list of verdicts, found "
                   (hjson/type-name verdicts) ". Nothing was written."))
  (refuse-if! (empty? verdicts)
              "score: 0 items scored. A run that graded nothing tells you the grading did not happen, not that every item failed. Nothing recorded.")
  (let [known (set (map #(get % "id") items))
        unknown (remove known (map #(get % "id") verdicts))
        bad (->> verdicts (remove #(#{"pass" "fail"} (get % "verdict"))) (map #(get % "id")))]
    (refuse-if! (seq unknown)
                (str "score: verdicts for items not on the checklist"
                     " (the spec is the only author of the item list): "
                     (str/join ", " unknown)))
    (refuse-if! (seq bad)
                (str "score: verdict must be 'pass' or 'fail' for: " (str/join ", " bad)))))

(defn- score-item [by-id item]
  (let [v (by-id (get item "id"))]
    (apply array-map
           (concat (mapcat identity item)
                   ["verdict" (if v (get v "verdict") "fail")
                    "evidence" (if v (get v "evidence" "") unreached-evidence)]))))

(defn score-cycle
  "Library entry matching TS scoreCycle({ root, cycle, verdictsPath })."
  [{:keys [root cycle verdicts-path]}]
  (refuse-if! (not cycle) "score: usage: score --root <repo> <cycle> --verdicts <file>")
  (refuse-if! (not verdicts-path) "score: --verdicts <file> is required")
  (let [root (str root)
        checklist-rel (str "harness/cycles/" cycle "/checklist.json")
        checklist-file (plat/path root checklist-rel)
        scores-rel (str "harness/cycles/" cycle "/scores.json")]
    (refuse-if! (not (plat/regular-file? checklist-file))
                (str "score: no " checklist-rel ": generate it first:\n"
                     "  bin/loyly-clj gen-checklist --root <repo> --out " checklist-rel))
    (let [items (get (hjson/read-json (plat/read-text checklist-file)) "items")
          verdicts (read-verdicts-json! verdicts-path)]
      (validate-verdicts! verdicts-path items verdicts)
      (let [by-id (reduce (fn [m v] (assoc m (get v "id") v)) {} verdicts)
            scored (mapv #(score-item by-id %) items)
            passes (count (filter #(= "pass" (get % "verdict")) scored))
            unreached (- (count items) (count (filter #(by-id (get % "id")) items)))]
        (hjson/spit-utf8 (plat/path root scores-rel)
                         (str (hjson/write (array-map "items" scored)) "\n"))
        (hjson/out (str "scored cycle " cycle ": " passes "/" (count items) " pass"
                        (when (pos? unreached) (str " (" unreached " unreached, recorded as fail)"))
                        "\nfiled: " scores-rel "\n"))
        {:passes passes :total (count items) :unreached unreached :scores-rel scores-rel}))))

(defn -main [& args]
  (score-cycle (parse-args args))
  nil)
