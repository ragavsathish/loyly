(ns loyly.oracle
  "Thin pure-Babashka --root wrapper delegating directly to the untouched
   3-repo SHARED harness/{gen_checklist,score,scoreboard,stamp_item_ids}.clj
   oracle scripts (zero duplicated oracle logic)."
  (:require [clojure.string :as str]
            [loyly.hjson :as hjson]
            [loyly.platform :as plat]))

(def ^:private controller-harness-dir
  (let [f (plat/absolutize *file*)]
    (plat/parent (plat/parent (plat/parent (plat/parent f))))))

(defn- resolve-harness-dir [root script]
  (let [candidate (plat/path root "harness")]
    (if (plat/regular-file? (plat/path candidate script))
      candidate
      controller-harness-dir)))

(defn- run-shared! [script root cli-args]
  (let [hdir (resolve-harness-dir root script)
        script-path (plat/path hdir script)
        expr (str "(require '[babashka.classpath :as cp] '[clojure.java.io :as io]) "
                  "(cp/add-classpath " (pr-str hdir) ") "
                  "(require '[hjson]) "
                  "(alter-var-root #'hjson/root (constantly (fn [_] (io/file " (pr-str (str root)) ")))) "
                  "(load-file " (pr-str script-path) ")")
        {:keys [exit out err]} (plat/exec-sync (into ["bb" "-e" expr "--"] cli-args))]
    (if (zero? exit)
      (do (when (seq err) (hjson/err err))
          (when (seq out) (hjson/out out))
          {:stdout out :stderr err})
      (hjson/refuse (str/trim (if (seq err) err (str script " failed (exit " exit ")")))))))

(defn generate-checklist
  "Derive checklist.json via SHARED harness/gen_checklist.clj."
  [{:keys [root out]}]
  (let [args (if out ["--out" (str out)] [])
        {:keys [stdout]} (run-shared! "gen_checklist.clj" root args)
        text (if out (plat/read-text out) stdout)
        parsed (hjson/read-json text)]
    {:items (get parsed "items")
     :counts {:total (get-in parsed ["counts" "total"])}
     :text text}))

(defn score-cycle
  "Score a cycle's checklist via SHARED harness/score.clj."
  [{:keys [root cycle verdicts-path]}]
  (let [args (cond-> []
               cycle (conj (str cycle))
               verdicts-path (conj "--verdicts" (str verdicts-path)))]
    (run-shared! "score.clj" root args)
    {:scores-rel (str "harness/cycles/" cycle "/scores.json")}))

(defn scoreboard
  "Print cycle pass rate and fair diff via SHARED harness/scoreboard.clj."
  [{:keys [root cycle]}]
  (let [{:keys [stdout]} (run-shared! "scoreboard.clj" root (if cycle [(str cycle)] []))]
    {:text stdout}))

(defn stamp-items
  "Idempotently stamp unstamped scenarios via SHARED harness/stamp_item_ids.clj."
  [{:keys [root]}]
  (run-shared! "stamp_item_ids.clj" root []))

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
