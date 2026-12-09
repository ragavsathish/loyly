(ns loyly.gen-checklist
  "Port of harness/pi-durable/measure/gen-checklist.ts (.cljc)."
  (:require [clojure.string :as str]
            [loyly.hjson :as hjson]
            [loyly.platform :as plat]))

(def scenario-line #"^\s*Scenario(?: Outline)?:\s*(.+?)\s*$")
(def rule-line #"^\s*Rule:\s*(.*?)\s*$")
(def item-tag #"@item-(\d+-\d+)")
(def skipped-statuses #{"planned" "backlog"})
(def ^:private status-line (plat/re-flags "m" "^status:\\s*(\\S+)"))

(defn- slice-status [dir]
  (let [plan (plat/path dir "plan.md")]
    (when (plat/regular-file? plan)
      (second (re-find status-line (plat/read-text plan))))))

(defn- record-scenario [{:keys [path n rule pending items errors] :as st} name]
  (if pending
    (assoc st :pending nil
           :items (conj items (array-map "id" pending "name" name "rule" rule "source" (str path ":" n))))
    (assoc st :pending nil
           :errors (conj errors (str "  " path ":" n ": UNSTAMPED: " name)))))

(defn- step-scan-line [{:keys [pending] :as st} line]
  (let [stripped (str/trim line)]
    (cond
      (str/starts-with? stripped "@")
      (assoc st :pending (or (last (map second (re-seq item-tag line))) pending))

      (re-find rule-line line)
      (assoc st :rule (second (re-find rule-line line)))

      (re-find scenario-line line)
      (record-scenario st (second (re-find scenario-line line)))

      :else st)))

(defn- scan [root f]
  (let [lines (str/split (plat/read-text f) #"\n" -1)
        init {:path (hjson/rel root f) :n 0 :rule nil :pending nil :items [] :errors []}
        final (reduce (fn [st line] (step-scan-line (update st :n inc) line)) init lines)]
    [(:items final) (:errors final)]))

(defn- parse-args [args]
  (let [{:keys [opts]} (plat/parse-cli-args args {:root {:type :string} :out {:type :string}})]
    {:root (plat/real-path (plat/absolutize (or (:root opts) ".")))
     :out (:out opts)}))

(defn generate
  "Library entry matching TS genChecklist({ root, out })."
  [{:keys [root out]}]
  (let [root (str root)
        files (vec (remove (fn [f]
                             (let [dir (plat/parent f)
                                   status (slice-status dir)]
                               (when (skipped-statuses status)
                                 (hjson/err (str "gen_checklist: skipping " (plat/file-name dir)
                                                 " (status: " status ")\n"))
                                 true)))
                           (hjson/spec-files root)))]
    (when (empty? files)
      (hjson/refuse (str "gen_checklist: no NN-slug/spec.feature under " (hjson/plan-dir root)
                         ". An empty checklist lets a scoring run report a flawless cycle in"
                         " which nothing was ever checked, so none is written.")))
    (let [items (reduce (fn [acc f]
                          (let [[items errors] (scan root f)]
                            (when (seq errors)
                              (hjson/refuse (str "gen_checklist: some scenarios carry no item id."
                                                 " A checklist built now would quietly score fewer"
                                                 " items than the spec contains, so stamp them first"
                                                 " with stamp:\n"
                                                 (str/join "\n" errors))))
                            (into acc items)))
                        [] files)
          text (str (hjson/write (array-map "items" items
                                            "counts" (array-map "total" (count items))))
                    "\n")]
      (if out
        (hjson/spit-utf8 out text)
        (hjson/out text))
      (hjson/err (str "checklist: {'total': " (count items) "}\n"))
      {:items items :counts {:total (count items)} :text text})))

(defn -main [& args]
  (generate (parse-args args))
  nil)
