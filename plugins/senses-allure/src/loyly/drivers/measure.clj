(ns loyly.drivers.measure
  "Allure lifecycle measurement CLI handlers for loyly.drivers."
  (:require [babashka.cli :as cli]
            [babashka.fs :as fs]
            [clojure.string :as str]
            [loyly.allure :as allure]
            [loyly.drivers.cli-util :as u]
            [loyly.hjson :as hjson]
            [loyly.measure-allure :as measure]
            [loyly.measure-history :as history]))

(def ACTIONS ["list" "run" "summary" "diff" "pack" "unpack" "gate" "render" "history-replay"])

(defn- handle-list [_ _]
  (u/emit-json! {"schema" measure/SCHEMA "default_profile" measure/DEFAULT-PROFILE
                 "lifecycles" (vec (sort measure/LIFECYCLES)) "profiles" measure/PROFILES
                 "by_lifecycle" measure/BY-LIFECYCLE "pre_build" measure/PRE-BUILD-CHECKS
                 "post_build" measure/POST-BUILD-CHECKS "all" measure/ALL-CHECKS}))

(defn- handle-run [repo [spec-file]]
  (let [raw (u/snake->kebab-map (u/read-json-file spec-file "usage: loyly-clj measure run <spec.json>"))
        summary (measure/run-suite! (assoc raw
                                           :repo (or (:repo raw) repo)
                                           :target-image (boolean (:target-image raw))))]
    (println (hjson/compact-json summary))
    (if (zero? (get summary "failed")) 0 1)))

(defn- handle-summary [_ args]
  (when (empty? args) (u/die! "usage: loyly-clj measure summary <allure-results-dir> [<dir2> ...]"))
  (let [sum (measure/summarize-dirs args)]
    (println (hjson/compact-json sum))
    (if (and (= (get sum "total") (get sum "schema_valid"))
             (zero? (get sum "missing_attachments")))
      0 1)))

(defn- handle-diff [_ [base-dir curr-dir]]
  (when-not (and base-dir curr-dir)
    (u/die! "usage: loyly-clj measure diff <baseline-allure-dir> <current-allure-dir>"))
  (u/emit-json! (measure/diff-summaries (measure/summarize-dirs [base-dir])
                                        (measure/summarize-dirs [curr-dir]))))

(defn- allure-plugin-dir [repo]
  (str (fs/path repo "plugins" "senses-allure")))

(defn- handle-pack [repo [results-dir out-zip]]
  (when-not (and results-dir out-zip)
    (u/die! "usage: loyly-measure pack <allure-results-dir> <out.zip>"))
  (u/emit-json! (allure/pack-results! {:pi-durable (allure-plugin-dir repo)
                                       :results-dir results-dir
                                       :out-zip out-zip})))

(defn- handle-unpack [repo [out-dir & archives]]
  (when-not (and out-dir (seq archives))
    (u/die! "usage: loyly-measure unpack <out-dir> <archive.zip> [<archive2.zip> ...]"))
  (u/emit-json! (allure/unpack-results! {:pi-durable (allure-plugin-dir repo)
                                         :archives archives
                                         :out-dir out-dir})))

(defn- handle-gate [repo args]
  (let [{:keys [opts] dirs :args}
        (cli/parse-args args {:coerce {:max-failures :long :min-tests-count :long :success-rate :double}})]
    (when (empty? dirs)
      (u/die! "usage: loyly-measure gate [--max-failures N] [--min-tests-count N] [--success-rate R] <dir1> [<dir2> ...]"))
    (let [res (allure/run-quality-gate!
               (merge {:pi-durable (allure-plugin-dir repo)
                       :result-dirs dirs}
                      opts))]
      (println (hjson/compact-json res))
      (if (get res "passed") 0 1))))

(defn- handle-render [repo args]
  (let [{:keys [opts] dirs :args} (cli/parse-args args {:coerce {:quality-gate :boolean}})]
    (when (or (empty? dirs) (nil? (:out opts)))
      (u/die! "usage: loyly-measure render --out <report-dir> [--receipt-dir <dir>] [--oci-receipt <file>] [--scores-file <file>] [--history-path <file>] [--name <title>] [--quality-gate] <dir1> [<dir2> ...]"))
    (let [res (allure/generate-report!
               {:pi-durable (allure-plugin-dir repo)
                :result-dirs dirs :out (:out opts)
                :receipt-dir (:receipt-dir opts) :oci-receipt (:oci-receipt opts)
                :scores-file (:scores-file opts) :history-path (:history-path opts)
                :report-name (:name opts) :quality-gate? (boolean (:quality-gate opts))})]
      (u/emit-json! {"schema" "loyly.allure-render.v1"
                     "out" (:out res) "summary_file" (:summary-file res)
                     "agent_dir" (:agent-dir res) "receipt_file" (:receipt-file res)
                     "stats" (:stats res)}))))

(defn- discover-live-dirs [cycles live-prefix]
  (if-not live-prefix
    {}
    (into {} (for [c cycles
                   :let [p (str live-prefix c)]
                   :when (fs/directory? p)]
               [c p]))))

(defn- handle-history-replay [repo args]
  (let [{:keys [opts]} (cli/parse-args args {:coerce {:quality-gate :boolean}})]
    (when (nil? (:out opts))
      (u/die! "usage: loyly-clj measure history-replay --out <report-dir> [--cycles 02,03,...] [--live-prefix <dir-prefix>] [--design-dir <dir>] [--quality-gate]"))
    (let [cycles-dir (or (:cycles-dir opts) (str (fs/path repo "harness" "cycles")))
          cycles (if-let [cs (:cycles opts)]
                   (vec (remove str/blank? (str/split (str cs) #",")))
                   (->> (fs/list-dir cycles-dir)
                        (filter #(and (fs/directory? %) (re-matches #"\d{2}" (fs/file-name %))
                                      (fs/regular-file? (fs/path % "scores.json"))))
                        (map fs/file-name) sort vec))
          aff-files (mapv #(str (fs/path repo "docs" "plan" % "affordances.yaml"))
                          ["01-booking-core" "02-slot-lifecycle" "03-exceptional-bookings" "04-authority-and-disputes"])]
      (u/emit-json!
       (history/replay-cycles!
        {:pi-durable (allure-plugin-dir repo)
         :cycles cycles
         :cycles-dir cycles-dir
         :live-dirs (discover-live-dirs cycles (:live-prefix opts))
         :tokens-file (str (fs/path repo "docs" "plan" "tokens.json"))
         :affordance-files aff-files
         :design-dir (:design-dir opts)
         :public-base-url (:public-base-url opts)
         :out (:out opts)
         :history-path (:history-path opts)
         :quality-gate? (boolean (:quality-gate opts))})))))

(def ^:private HANDLERS
  {"list" handle-list
   "run" handle-run
   "summary" handle-summary
   "diff" handle-diff
   "pack" handle-pack
   "unpack" handle-unpack
   "gate" handle-gate
   "render" handle-render
   "history-replay" handle-history-replay})

(defn invoke! [{:keys [repo action args]}]
  (u/with-cli-errors
    #(if-let [handler (get HANDLERS action)]
       (handler repo args)
       (u/die! (str "measure actions: " (str/join "|" ACTIONS))))))

(defn- parse-root-args [argv]
  (if (= "--root" (first argv))
    {:root (second argv) :args (vec (nnext argv))}
    {:root (str (fs/absolutize ".")) :args (vec argv)}))

(defn -main [& argv]
  (let [{:keys [root args]} (parse-root-args argv)
        [action & action-args] args]
    (System/exit (invoke! {:repo root :action action :args (vec action-args)}))))
