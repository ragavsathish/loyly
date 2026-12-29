(ns loyly.oracle
  "Slim pure-Babashka --root-capable oracle library (gen-checklist, score,
   scoreboard, stamp) complementing untouched 3-repo SHARED harness/*.clj."
  (:require [clojure.string :as str]
            [loyly.hjson :as hjson]
            [loyly.platform :as plat]))

(def ^:private scenario-line #"^\s*Scenario(?: Outline)?:\s*(.+?)\s*$")
(def ^:private rule-line #"^\s*Rule:\s*(.*?)\s*$")
(def ^:private item-tag #"@item-(\d+-\d+)")
(def ^:private item-num-tag #"@item-\d+-(\d+)")
(def ^:private status-line (plat/re-flags "m" "^status:\\s*(\\S+)"))
(def ^:private skipped-statuses #{"planned" "backlog"})
(def unreached-evidence "not scored: the grader never reached this item")

(defn- refuse-if! [bad? msg] (when bad? (hjson/refuse msg)))

(defn- slice-status [dir]
  (let [plan (plat/path dir "plan.md")]
    (when (plat/regular-file? plan) (second (re-find status-line (plat/read-text plan))))))

(defn- scan-spec [root f]
  (let [rel (hjson/rel root f)
        step (fn [{:keys [n rule pending items errors] :as st} line]
               (let [st (assoc st :n (inc n))
                     trimmed (str/trim line)]
                 (cond
                   (str/starts-with? trimmed "@")
                   (assoc st :pending (or (last (map second (re-seq item-tag line))) pending))
                   (re-find rule-line line)
                   (assoc st :rule (second (re-find rule-line line)))
                   (re-find scenario-line line)
                   (let [nm (second (re-find scenario-line line))]
                     (if pending
                       (assoc st :pending nil :items (conj items (array-map "id" pending "name" nm "rule" rule "source" (str rel ":" (inc n)))))
                       (assoc st :pending nil :errors (conj errors (str "  " rel ":" (inc n) ": UNSTAMPED: " nm)))))
                   :else st)))
        final (reduce step {:n 0 :rule nil :pending nil :items [] :errors []}
                      (str/split (plat/read-text f) #"\n" -1))]
    [(:items final) (:errors final)]))

(defn generate-checklist
  "Derive checklist.json from active numbered specs under :root."
  [{:keys [root out]}]
  (let [root (str root)
        files (vec (remove (fn [f]
                             (let [dir (plat/parent f) status (slice-status dir)]
                               (when (skipped-statuses status)
                                 (hjson/err (str "gen_checklist: skipping " (plat/file-name dir) " (status: " status ")\n"))
                                 true)))
                           (hjson/spec-files root)))]
    (refuse-if! (empty? files) (str "gen_checklist: no NN-slug/spec.feature under " (hjson/plan-dir root)))
    (let [items (reduce (fn [acc f]
                          (let [[xs errs] (scan-spec root f)]
                            (refuse-if! (seq errs) (str "gen_checklist: unstamped scenarios:\n" (str/join "\n" errs)))
                            (into acc xs)))
                        [] files)
          text (str (hjson/write (array-map "items" items "counts" (array-map "total" (count items)))) "\n")]
      (if out (hjson/spit-utf8 out text) (hjson/out text))
      (hjson/err (str "checklist: {'total': " (count items) "}\n"))
      {:items items :counts {:total (count items)} :text text})))

(defn- read-verdicts! [verdicts-path]
  (refuse-if! (not (plat/regular-file? verdicts-path)) (str "score: no verdicts at " verdicts-path))
  (let [raw (plat/read-text verdicts-path)]
    (refuse-if! (str/blank? raw) "score: 0 items scored. Nothing recorded.")
    (try (hjson/read-json raw)
         (catch Exception e (hjson/refuse (str "score: " verdicts-path " is not valid JSON (" (hjson/detail e) ")"))))))

(defn score-cycle
  "Score a cycle's checklist against filed verdicts and write scores.json."
  [{:keys [root cycle verdicts-path]}]
  (refuse-if! (not cycle) "score: usage: score --root <repo> <cycle> --verdicts <file>")
  (refuse-if! (not verdicts-path) "score: --verdicts <file> is required")
  (let [root (str root)
        cl-rel (str "harness/cycles/" cycle "/checklist.json")
        cl-file (plat/path root cl-rel)
        sc-rel (str "harness/cycles/" cycle "/scores.json")]
    (refuse-if! (not (plat/regular-file? cl-file)) (str "score: no " cl-rel))
    (let [items (get (hjson/read-json (plat/read-text cl-file)) "items")
          verdicts (read-verdicts! verdicts-path)
          known (set (map #(get % "id") items))]
      (refuse-if! (or (not (vector? verdicts)) (empty? verdicts)) "score: verdicts must be a non-empty list")
      (let [unknown (remove known (map #(get % "id") verdicts))
            bad (->> verdicts (remove #(#{"pass" "fail"} (get % "verdict"))) (map #(get % "id")))]
        (refuse-if! (seq unknown) (str "score: verdicts for items not on the checklist: " (str/join ", " unknown)))
        (refuse-if! (seq bad) (str "score: verdict must be 'pass' or 'fail' for: " (str/join ", " bad))))
      (let [by-id (reduce #(assoc %1 (get %2 "id") %2) {} verdicts)
            scored (mapv (fn [item]
                           (let [v (by-id (get item "id"))]
                             (apply array-map (concat (mapcat identity item)
                                                      ["verdict" (if v (get v "verdict") "fail")
                                                       "evidence" (if v (get v "evidence" "") unreached-evidence)]))))
                         items)
            passes (count (filter #(= "pass" (get % "verdict")) scored))
            unreached (- (count items) (count (filter #(by-id (get % "id")) items)))]
        (hjson/spit-utf8 (plat/path root sc-rel) (str (hjson/write (array-map "items" scored)) "\n"))
        (hjson/out (str "scored cycle " cycle ": " passes "/" (count items) " pass"
                        (when (pos? unreached) (str " (" unreached " unreached, recorded as fail)"))
                        "\nfiled: " sc-rel "\n"))
        {:passes passes :total (count items) :unreached unreached :scores-rel sc-rel}))))

(defn- verdicts-of [f]
  (when (plat/regular-file? f)
    (reduce #(assoc %1 (get %2 "id") (get %2 "verdict")) {} (get (hjson/read-json (plat/read-text f)) "items"))))

(defn- rate [n d]
  (str (hjson/ralign (str n "/" d) 7)
       (if (zero? d) " =   n/a" (str " = " (hjson/ralign (plat/round-half-even-1 n d) 5) "%"))))

(defn scoreboard
  "Print cycle pass rate and fair shared-item diff against previous cycle."
  [{:keys [root cycle]}]
  (refuse-if! (not cycle) "scoreboard: usage: scoreboard --root <repo> <cycle>")
  (let [root (str root)
        this (verdicts-of (plat/path root (str "harness/cycles/" cycle "/scores.json")))]
    (refuse-if! (empty? this) (str "scoreboard: nothing recorded at harness/cycles/" cycle "/scores.json"))
    (let [total (count this)
          passes (count (filter #(= "pass" %) (vals this)))
          prev-c (when (re-matches #"\d+" cycle) (plat/pad-left-zero (dec (plat/parse-long-strict cycle)) (count cycle)))
          prev (when prev-c (verdicts-of (plat/path root (str "harness/cycles/" prev-c "/scores.json"))))
          body (if-not prev
                 ["  no previous cycle to diff against: baseline cycle."]
                 (let [pk (set (keys prev))
                       shared (filter pk (keys this))
                       sn (count shared)
                       pp (count (filter #(= "pass" (prev %)) shared))
                       tp (count (filter #(= "pass" (this %)) shared))]
                   [(str "  against cycle " prev-c ", counting only the " sn " items both cycles carried:")
                    (str "    cycle " prev-c "  " (rate pp sn))
                    (str "    cycle " cycle "  " (rate tp sn) "   <- these two are the fair comparison")]))
          text (str/join "\n" (concat [(str "cycle " cycle ": " passes "/" total " checklist items pass") ""] body [""]))]
      (hjson/out text)
      {:text text})))

(defn- stamp-text [text slice]
  (let [lines (vec (str/split text #"\n" -1))
        next-n (inc (reduce max 0 (map #(plat/parse-long-strict (second %)) (mapcat #(re-seq item-num-tag %) lines))))
        stamped? (fn [i] (boolean (some #(re-find item-num-tag %)
                                        (take-while #(str/starts-with? (str/trim %) "@") (reverse (subvec lines 0 i))))))
        final (reduce (fn [{:keys [out n added]} [i line]]
                        (if (and (re-find scenario-line line) (not (stamped? i)))
                          {:out (conj out (str (re-find #"^\s*" line) "@item-" slice "-" (plat/pad-left-zero n 3)) line)
                           :n (inc n) :added (inc added)}
                          {:out (conj out line) :n n :added added}))
                      {:out [] :n next-n :added 0}
                      (map-indexed vector lines))]
    [(str/join "\n" (:out final)) (:added final)]))

(defn stamp-items
  "Idempotently stamp unstamped scenarios with @item-NN-MMM tags."
  [{:keys [root]}]
  (let [root (str root) files (hjson/spec-files root)]
    (if (empty? files)
      (do (hjson/out (str "stamp: no NN-slug/spec.feature under " (hjson/plan-dir root) "\n")) {:total 0})
      (let [total (reduce (fn [acc f]
                            (let [slice (re-find #"^[^-]*" (plat/file-name (plat/parent f)))
                                  [nt added] (stamp-text (plat/read-text f) slice)]
                              (when (pos? added)
                                (hjson/spit-utf8 f nt)
                                (hjson/out (str "stamped " (hjson/ralign added 3) "  " (hjson/rel root f) "\n")))
                              (+ acc added)))
                          0 files)]
        (hjson/out (str "total stamped: " total "\n"))
        {:total total}))))

(defn -main [cmd & args]
  (let [{:keys [opts] pos :args} (plat/parse-cli-args args {:root {:type :string} :out {:type :string} :verdicts {:type :string}})
        root (plat/real-path (plat/absolutize (or (:root opts) ".")))]
    (case cmd
      "gen-checklist" (generate-checklist {:root root :out (:out opts)})
      "score" (score-cycle {:root root :cycle (first pos) :verdicts-path (:verdicts opts)})
      "scoreboard" (scoreboard {:root root :cycle (first pos)})
      "stamp" (stamp-items {:root root})
      (hjson/refuse (str "oracle: unknown subcommand: " cmd))))
  nil)
