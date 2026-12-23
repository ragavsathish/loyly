(ns loyly.spec-check
  "Executable Gherkin spec runner for harness/specs/cycle.spec.feature and
   harness/project/loyly/cycle.spec.feature.

   Enforces strict 1-to-1 bidirectional tag coverage and executes every
   @cycle-*, @formal-*, @loyly-cycle-*, and @loyly-formal-* scenario against
   the real loyly.* and loyly.formal.* modules."
  (:require [babashka.cli :as cli]
            [babashka.fs :as fs]
            [clojure.set :as set]
            [clojure.string :as str]
            [loyly.project.loyly :as loyly]
            [loyly.spec-check.cycle-allure :as c-allure]
            [loyly.spec-check.cycle-core :as c-core]
            [loyly.spec-check.cycle-model :as c-model]
            [loyly.spec-check.cycle-ops :as c-ops]
            [loyly.spec-check.cycle-quality :as c-qual]
            [loyly.spec-check.formal-loyly :as f-loyly]))

(def ^:private TAG-RE #"^@(cycle-\d+|formal-\d+|loyly-cycle-\d+|loyly-formal-\d+)$")
(def ^:private SCENARIO-RE #"^\s*Scenario(?: Outline)?:\s*(.+?)\s*$")

(defn- default-repo []
  (let [cwd (str (fs/cwd))
        candidate (fs/path cwd ".." "..")]
    (str (fs/absolutize (if (fs/directory? (fs/path candidate "harness"))
                          candidate
                          (fs/path cwd ".." ".." ".."))))))

(defn- step-feature-line [rel-path {:keys [pending acc]} [idx line]]
  (let [trimmed (str/trim line)
        scen (re-matches SCENARIO-RE line)]
    (cond
      (str/starts-with? trimmed "@")
      {:pending (into pending (filter #(re-matches TAG-RE %) (str/split trimmed #"\s+"))) :acc acc}

      scen
      (do
        (when (empty? pending)
          (throw (ex-info (str "unstamped scenario in " rel-path ":" (inc idx) ": " (second scen))
                          {:file rel-path :line (inc idx)})))
        {:pending []
         :acc (into acc (map #(hash-map :tag % :scenario (second scen) :file rel-path :line (inc idx)) pending))})

      (or (str/blank? trimmed) (str/starts-with? trimmed "#"))
      {:pending pending :acc acc}

      :else {:pending [] :acc acc})))

(defn- parse-feature-scenarios
  "Extract tagged scenarios from a Gherkin .feature file."
  [repo rel-path]
  (let [full (fs/path repo rel-path)]
    (when-not (fs/regular-file? full)
      (throw (ex-info (str "missing feature file: " rel-path) {:path (str full)})))
    (let [lines (str/split-lines (slurp (str full) :encoding "UTF-8"))]
      (:acc (reduce #(step-feature-line rel-path %1 %2)
                    {:pending [] :acc []}
                    (map-indexed vector lines))))))

(def ^:private scenario-checks
  {"@cycle-001" c-core/check-cycle-001 "@cycle-002" c-core/check-cycle-002 "@cycle-003" c-core/check-cycle-003
   "@cycle-004" c-core/check-cycle-004 "@cycle-005" c-core/check-cycle-005 "@cycle-006" c-core/check-cycle-006
   "@cycle-007" c-core/check-cycle-007 "@cycle-008" c-core/check-cycle-008 "@cycle-009" c-core/check-cycle-009
   "@cycle-010" c-core/check-cycle-010 "@cycle-011" c-core/check-cycle-011 "@cycle-012" c-core/check-cycle-012
   "@cycle-013" c-core/check-cycle-013 "@cycle-014" c-core/check-cycle-014 "@cycle-015" c-core/check-cycle-015
   "@cycle-016" c-ops/check-cycle-016 "@cycle-017" c-ops/check-cycle-017 "@cycle-018" c-ops/check-cycle-018
   "@cycle-019" c-ops/check-cycle-019 "@cycle-020" c-ops/check-cycle-020 "@cycle-021" c-ops/check-cycle-021
   "@cycle-022" c-ops/check-cycle-022 "@cycle-023" c-model/check-cycle-023 "@cycle-024" c-model/check-cycle-024
   "@cycle-025" c-model/check-cycle-025 "@cycle-026" c-model/check-cycle-026
   "@cycle-027" c-qual/check-cycle-027 "@cycle-028" c-qual/check-cycle-028 "@cycle-029" c-qual/check-cycle-029
   "@cycle-030" c-qual/check-cycle-030 "@cycle-031" c-qual/check-cycle-031 "@cycle-032" c-qual/check-cycle-032
   "@cycle-033" c-qual/check-cycle-033
   "@cycle-034" c-allure/check-cycle-034 "@cycle-035" c-allure/check-cycle-035
   "@cycle-036" c-allure/check-cycle-036 "@cycle-037" c-allure/check-cycle-037
   "@cycle-038" c-allure/check-cycle-038
   "@formal-001" f-loyly/check-formal-001 "@formal-002" f-loyly/check-formal-002 "@formal-003" f-loyly/check-formal-003
   "@formal-004" f-loyly/check-formal-004 "@formal-005" f-loyly/check-formal-005 "@formal-006" f-loyly/check-formal-006
   "@formal-007" f-loyly/check-formal-007 "@formal-008" f-loyly/check-formal-008 "@formal-009" f-loyly/check-formal-009
   "@formal-010" f-loyly/check-formal-010 "@formal-011" f-loyly/check-formal-011 "@formal-012" f-loyly/check-formal-012
   "@formal-013" f-loyly/check-formal-013
   "@loyly-cycle-001" f-loyly/check-loyly-cycle-001 "@loyly-cycle-002" f-loyly/check-loyly-cycle-002
   "@loyly-cycle-003" f-loyly/check-loyly-cycle-003 "@loyly-cycle-004" f-loyly/check-loyly-cycle-004
   "@loyly-cycle-005" f-loyly/check-loyly-cycle-005
   "@loyly-formal-001" f-loyly/check-loyly-formal-001 "@loyly-formal-002" f-loyly/check-loyly-formal-002
   "@loyly-formal-003" f-loyly/check-loyly-formal-003})

(def ^:private feature-files
  ["harness/specs/cycle.spec.feature"
   (str "harness/project/" loyly/PROJECT_ID "/cycle.spec.feature")])

(defn- assert-tag-coverage! [scenarios]
  (let [tags (mapv :tag scenarios)
        tag-set (set tags)
        check-set (set (keys scenario-checks))
        issues [["duplicate Gherkin tags:" (->> (frequencies tags) (filter #(> (val %) 1)) (map key) sort vec)]
                ["Gherkin scenarios missing checks:" (sort (set/difference tag-set check-set))]
                ["orphan checks not in Gherkin:" (sort (set/difference check-set tag-set))]]]
    (when (some (comp seq second) issues)
      (binding [*out* *err*]
        (doseq [[label xs] issues :when (seq xs)]
          (println label (str/join ", " xs))))
      (System/exit 1))))

(defn- run-scenario! [repo {:keys [tag scenario file line]}]
  (try
    ((get scenario-checks tag) repo)
    (println (str "  ok    " tag "  " scenario))
    true
    (catch Exception e
      (binding [*out* *err*]
        (println (str "  FAIL  " tag " (" file ":" line "): " (ex-message e))))
      false)))

(defn -main [& args]
  (let [repo (or (:root (cli/parse-opts args)) (default-repo))
        scenarios (vec (mapcat #(parse-feature-scenarios repo %) feature-files))]
    (assert-tag-coverage! scenarios)
    (let [failures (count (remove #(run-scenario! repo %) scenarios))]
      (if (pos? failures)
        (do (binding [*out* *err*] (println (str failures " / " (count scenarios) " Gherkin scenarios failed.")))
            (System/exit 1))
        (do (println (str "spec OK (" (count scenarios) "/" (count scenarios)
                          " Gherkin scenarios verified across " (count feature-files) " files)"))
            :ok)))))
