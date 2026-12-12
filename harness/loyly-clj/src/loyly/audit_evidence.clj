(ns loyly.audit-evidence
  "CLI entrypoint for `bin/loyly-clj audit-evidence`."
  (:require [babashka.cli :as cli]
            [babashka.fs :as fs]
            [loyly.evidence.audit :as audit]
            [loyly.hjson :as hjson]))

(defn- resolve-path [root p]
  (when p
    (if (or (fs/absolute? p) (nil? root))
      p
      (str (fs/path root p)))))

(defn- read-json-opt [root path]
  (when-let [resolved (resolve-path root path)]
    (when-not (fs/regular-file? resolved)
      (throw (ex-info (str "file not found: " resolved) {:path resolved})))
    (hjson/read-json (slurp resolved :encoding "UTF-8"))))

(defn- read-verdicts-payload [root path]
  (let [raw (read-json-opt root path)]
    (if (map? raw) (get raw "items") raw)))

(defn run-audit!
  "Execute an independent evidence audit from CLI options and optionally write JSON/Markdown outputs."
  [opts]
  (let [{:keys [root cycle checklist verdicts surprises blind code-health candidate-sha256 min-evidence-chars out-json out-md]} opts
        checklist-data (read-json-opt root checklist)
        verdicts-data (read-verdicts-payload root verdicts)
        surprises-data (or (read-json-opt root surprises) [])
        blind-data (or (read-json-opt root blind) [])
        ch-data (read-json-opt root code-health)
        receipt (audit/audit-cycle-evidence
                 (cond-> {:cycle (str cycle)
                          :checklist checklist-data
                          :verdicts verdicts-data
                          :surprises surprises-data
                          :blind-results blind-data}
                   ch-data (assoc :code-health ch-data)
                   candidate-sha256 (assoc :candidate-sha256 candidate-sha256)
                   min-evidence-chars (assoc :min-evidence-chars (parse-long (str min-evidence-chars)))))
        json-text (str (hjson/compact-json receipt) "\n")
        json-out (resolve-path root out-json)
        md-out (resolve-path root out-md)]
    (when json-out
      (fs/create-dirs (fs/parent json-out))
      (hjson/spit-utf8 json-out json-text))
    (when md-out
      (fs/create-dirs (fs/parent md-out))
      (hjson/spit-utf8 md-out (audit/render-audit-markdown receipt)))
    receipt))

(defn -main [& args]
  (let [opts (cli/parse-opts args {:coerce {:cycle :string}})]
    (when-not (and (:cycle opts) (:checklist opts) (:verdicts opts))
      (binding [*out* *err*]
        (println "usage: bin/loyly-clj audit-evidence --cycle <CC> --checklist <file> --verdicts <file> [--surprises <file>] [--blind <file>] [--code-health <file>] [--out-json <file>] [--out-md <file>]"))
      (System/exit 2))
    (let [receipt (run-audit! opts)]
      (println (hjson/compact-json receipt))
      (when-not (= "ACCEPTABLE" (get receipt "outcome"))
        (System/exit 1)))))
