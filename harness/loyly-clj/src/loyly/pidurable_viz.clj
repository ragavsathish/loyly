(ns loyly.pidurable-viz
  "Extract sanitized pi-durable cycle orchestration traces (SQLite audit events,
   per-role agent transcripts, and durable checkpoints) and render both native
   Allure 3 Mermaid spines and dark/light zero-CDN HTML timelines."
  (:require [babashka.fs :as fs]
            [babashka.process :as proc]
            [clojure.string :as str]
            [loyly.hjson :as hjson]
            [loyly.inline-viewers :as viewers]
            [loyly.platform :as plat]))

(defn- sqlite-json [db-path sql]
  (when (and db-path (fs/regular-file? db-path))
    (let [res (proc/shell {:out :string :err :string :continue true}
                          "sqlite3" "-json" (str db-path) sql)]
      (when (and (zero? (:exit res)) (not (str/blank? (:out res))))
        (try (hjson/read-json (:out res)) (catch Exception _ nil))))))

(defn- safe-parse-line [line]
  (when-not (str/blank? line)
    (try (hjson/read-json line) (catch Exception _ nil))))

(defn- step-num [step k]
  (long (or (get step k) 0)))

(defn- acc-step [acc step]
  (let [tools (keep #(get % "name") (get step "tool_calls"))]
    {:steps (inc (:steps acc))
     :model (or (:model acc) (get step "model"))
     :first-at (or (:first-at acc) (get step "created_at"))
     :last-at (or (get step "created_at") (:last-at acc))
     :in-tok (+ (:in-tok acc) (step-num step "input_tokens"))
     :cache-tok (+ (:cache-tok acc) (step-num step "cache_read_tokens"))
     :out-tok (+ (:out-tok acc) (step-num step "output_tokens"))
     :tools (into (:tools acc) tools)}))

(defn- top-tools [tools]
  (->> (frequencies tools)
       (sort-by (fn [[k v]] [(- v) k]))
       (take 4)
       (mapv (fn [[k v]] (str k "(" v ")")))))

(defn- summarize-transcript [row]
  (let [lines (str/split-lines (str (or (get row "transcript_jsonl") "")))
        steps (keep safe-parse-line lines)
        s (reduce acc-step {:steps 0 :in-tok 0 :cache-tok 0 :out-tok 0 :tools [] :model nil :first-at nil :last-at nil} steps)]
    {"role" (get row "role")
     "harness" (get row "harness")
     "session_id" (let [id (str (get row "session_id"))] (subs id 0 (min 8 (count id))))
     "model" (or (:model s) "—")
     "lines" (long (or (get row "line_count") (:steps s)))
     "tool_calls" (count (:tools s))
     "top_tools" (top-tools (:tools s))
     "input_tokens" (:in-tok s)
     "cache_read_tokens" (:cache-tok s)
     "output_tokens" (:out-tok s)
     "first_at" (:first-at s)
     "last_at" (:last-at s)}))

(defn- sum-field [rows k]
  (reduce + 0 (map #(long (or (get % k) 0)) rows)))

(defn extract-cycle-trace
  "Extract sanitized phase spine and per-role transcript metrics from a cycle dir."
  [live-dir cycle-id]
  (when (and live-dir (fs/directory? live-dir))
    (let [phases (vec (or (sqlite-json (fs/path live-dir "cycle-audit.sqlite")
                                       "SELECT id, cycle, phase, actor, status, summary FROM cycle_events ORDER BY id")
                          []))
          raw-tx (or (sqlite-json (fs/path live-dir "cycle-transcripts.sqlite")
                                  "SELECT session_id, role, harness, line_count, byte_size, captured_at, transcript_jsonl FROM transcripts ORDER BY captured_at")
                     [])
          roles (mapv summarize-transcript raw-tx)]
      (when (or (seq phases) (seq roles))
        {"schema" "loyly.pidurable-cycle.v1"
         "cycle" (str cycle-id)
         "phases" phases
         "roles" roles
         "totals" {"phases" (count phases)
                   "roles" (count roles)
                   "tool_calls" (sum-field roles "tool_calls")
                   "input_tokens" (sum-field roles "input_tokens")
                   "cache_read_tokens" (sum-field roles "cache_read_tokens")
                   "output_tokens" (sum-field roles "output_tokens")}}))))

(defn- clean-mmd [s n]
  (let [t (-> (str (or s "")) (str/replace #"[\"`<>|]" "") (str/replace #"\s+" " ") str/trim)]
    (if (> (count t) n) (str (subs t 0 (max 0 (- n 3))) "...") t)))

(defn- phase-node-line [idx p]
  (let [nid (str "P" idx)
        cls (if (= "passed" (get p "status")) "ok" "warn")]
    [(str "    " nid "[\"" (clean-mmd (get p "phase") 24) "<br/>"
          (clean-mmd (get p "actor") 26) " · " (clean-mmd (get p "status") 12) "\"]:::" cls)
     nid]))

(defn cycle-spine-mermaid
  "Build a portrait Mermaid flowchart TB for a pi-durable cycle phase spine."
  [trace]
  (let [phases (or (get trace "phases") [])
        built (map-indexed phase-node-line phases)
        node-lines (map first built)
        ids (map second built)
        edges (map (fn [[a b]] (str "    " a " --> " b)) (partition 2 1 ids))]
    (str "%%{init: {'theme': 'base', 'flowchart': {'curve': 'basis', 'nodeSpacing': 22, 'rankSpacing': 36}, 'themeVariables': {'fontFamily': 'Archivo,sans-serif', 'fontSize': '11.5px', 'lineColor': '#725e55'}}}%%\n"
         "flowchart TB\n"
         (str/join "\n" node-lines) "\n"
         (str/join "\n" edges) "\n"
         "    classDef ok fill:#1f6b46,stroke:#1f6b46,color:#ffffff,stroke-width:1.5px\n"
         "    classDef warn fill:#c94c18,stroke:#c94c18,color:#ffffff,stroke-width:2px\n")))

(defn- fmt-k [n]
  (let [v (long (or n 0))]
    (cond
      (>= v 1000000) (format "%.1fM" (/ v 1000000.0))
      (>= v 1000) (format "%.1fk" (/ v 1000.0))
      :else (str v))))

(defn- phase-row [p]
  (let [ok? (= "passed" (get p "status"))]
    (str "<tr><td class=\"nw\"><strong>" (viewers/esc (get p "phase")) "</strong></td>"
         "<td class=\"nw\"><code>" (viewers/esc (get p "actor")) "</code></td>"
         "<td class=\"nw\"><span class=\"pill " (if ok? "ok" "ember") "\">" (viewers/esc (get p "status")) "</span></td>"
         "<td>" (viewers/esc (get p "summary")) "</td></tr>")))

(defn- role-row [r]
  (str "<tr><td class=\"nw\"><strong>" (viewers/esc (get r "role")) "</strong> <code>" (viewers/esc (get r "session_id")) "</code></td>"
       "<td class=\"nw\"><code>" (viewers/esc (get r "model")) "</code></td>"
       "<td class=\"nw\">" (viewers/esc (get r "lines")) "</td>"
       "<td class=\"nw\">" (viewers/esc (get r "tool_calls")) "</td>"
       "<td class=\"nw\"><code>" (fmt-k (get r "input_tokens")) " / " (fmt-k (get r "cache_read_tokens")) " / " (fmt-k (get r "output_tokens")) "</code></td>"
       "<td><code>" (viewers/esc (str/join ", " (or (get r "top_tools") []))) "</code></td></tr>"))

(defn- kpi [label val]
  (str "<div class=\"kpi\"><div class=\"l\">" (viewers/esc label) "</div><div class=\"v\">" (viewers/esc val) "</div></div>"))

(defn- redirect-bar [public-base-url spine-mmd]
  (let [base (when (and (string? public-base-url) (not (str/blank? public-base-url)))
               (str/replace public-base-url #"/+$" ""))
        raw-json (when base (str base "/artifacts/pidurable-cycle.json"))
        btns (remove nil?
                     [(str "<a class=\"btn pri\" href=\"" (viewers/esc (viewers/mermaid-live-url spine-mmd "edit"))
                           "\" target=\"_blank\" rel=\"noopener noreferrer\">Open Spine in Mermaid Live ↗</a>")
                      (when raw-json
                        (str "<a class=\"btn\" href=\"" (viewers/esc (viewers/jsoncrack-url raw-json))
                             "\" target=\"_blank\" rel=\"noopener noreferrer\">JSON Crack ↗</a>"))
                      (when raw-json
                        (str "<a class=\"btn\" href=\"" (viewers/esc raw-json)
                             "\" target=\"_blank\" rel=\"noopener noreferrer\">Raw JSON ↗</a>"))])]
    (str "<div class=\"bar\">" (apply str btns) "</div>")))

(defn render-pidurable-html
  "Render a dark/light zero-CDN pi-durable cycle phase & multi-role transcript viewer."
  ([trace] (render-pidurable-html trace nil))
  ([trace {:keys [public-base-url]}]
   (let [tot (or (get trace "totals") {})
         spine (cycle-spine-mermaid trace)
         phases (or (get trace "phases") [])
         roles (or (get trace "roles") [])]
     (viewers/page-html
      (str "Pi Durable Cycle " (get trace "cycle"))
      (str "<h1>Pi Durable Cycle " (viewers/esc (get trace "cycle"))
           " <span class=\"pill ember\">" (count phases) " phases · " (count roles) " roles</span></h1>"
           (redirect-bar public-base-url spine)
           "<div class=\"kpis\">"
           (kpi "Phases" (get tot "phases" 0))
           (kpi "Roles" (get tot "roles" 0))
           (kpi "Tool Calls" (get tot "tool_calls" 0))
           (kpi "Out Tokens" (fmt-k (get tot "output_tokens" 0)))
           "</div><h3>Durable Phase Spine</h3>"
           "<div class=\"tbl-wrap\"><table><thead><tr><th>Phase</th><th>Actor</th><th>Status</th><th>Summary</th></tr></thead><tbody>"
           (apply str (map phase-row phases)) "</tbody></table></div>"
           "<h3>Agent Role Swimlane (In / Cache / Out Tokens)</h3>"
           "<div class=\"tbl-wrap\"><table><thead><tr><th>Role</th><th>Model</th><th>Steps</th><th>Tools</th><th>Tokens</th><th>Top Tools</th></tr></thead><tbody>"
           (apply str (map role-row roles)) "</tbody></table></div>")))))

(defn- write-att! [{:keys [dir name content media-type ext]}]
  (let [src (str (plat/random-uuid-str) "-attachment." ext)]
    (hjson/spit-utf8 (str (fs/path dir src)) content)
    {"name" name "source" src "type" media-type}))

(defn attach-cycle-result!
  "Emit an Allure 3 result with native Mermaid spine, dark/light HTML timeline, and JSON trace."
  [{:keys [live-dir stage-dir cycle-id stack ts public-base-url]}]
  (when-let [trace (extract-cycle-trace live-dir cycle-id)]
    (let [spine (cycle-spine-mermaid trace)
          rid (plat/random-uuid-str)
          tot (get trace "totals")
          atts [(write-att! {:dir stage-dir :name "pi_durable_cycle_spine.mmd" :content spine
                             :media-type "application/vnd.allure.diagrams.mermaid" :ext "mmd"})
                (write-att! {:dir stage-dir :name (str "Pi Durable Cycle " cycle-id " Timeline (Interactive)")
                             :content (render-pidurable-html trace {:public-base-url public-base-url})
                             :media-type "text/html" :ext "html"})
                (write-att! {:dir stage-dir :name "pidurable-cycle.json" :content (str (hjson/write trace) "\n")
                             :media-type "application/json" :ext "json"})]
          res {"uuid" rid
               "name" (str "Pi Durable Cycle " cycle-id " Orchestration (" (get tot "phases") " phases · " (get tot "roles") " roles)")
               "fullName" "loyly.orchestration.pidurable-cycle"
               "historyId" "loyly.orchestration.pidurable-cycle"
               "testCaseId" "loyly.orchestration.pidurable-cycle"
               "status" "passed" "stage" "finished"
               "start" (+ ts 910) "stop" (+ ts 980)
               "statusDetails" {"message" (str (get tot "phases") " durable phases, " (get tot "roles")
                                               " agent roles, " (get tot "tool_calls") " tool calls")}
               "labels" [{"name" "feature" "value" "Code Health & Supply Chain"}
                         {"name" "story" "value" "Pi Durable Cycle Execution"}
                         {"name" "layer" "value" "code-health"}
                         {"name" "technique" "value" "durable-orchestration"}
                         {"name" "cycle" "value" (str cycle-id)}
                         {"name" "stack" "value" stack}]
               "attachments" atts}]
      (hjson/spit-utf8 (str (fs/path stage-dir (str rid "-result.json"))) (hjson/compact-json res))
      trace)))

(defn- copy-opt! [src dst]
  (when (and src (fs/regular-file? src))
    (fs/create-dirs (fs/parent dst))
    (fs/copy src dst {:replace-existing true})))

(defn- export-mmds! [art-dir design-dir]
  (let [mmd-dir (when design-dir (fs/path design-dir "diagrams"))]
    (when (and mmd-dir (fs/directory? mmd-dir))
      (doseq [f (filter #(str/ends-with? (fs/file-name %) ".mmd") (fs/list-dir mmd-dir))]
        (copy-opt! f (fs/path art-dir "diagrams" (fs/file-name f)))))))

(defn export-all-static!
  "Export tokens, code-health, OpenAPI, affordances, diagrams, and pi-durable trace to <out>/artifacts/."
  [out-abs {:keys [tokens-file affordance-files design-dir]} latest-dir]
  (let [art-dir (fs/path out-abs "artifacts")
        cid (when latest-dir (last (re-seq #"\d+" (str latest-dir))))]
    (fs/create-dirs art-dir)
    (copy-opt! tokens-file (fs/path art-dir "tokens.json"))
    (copy-opt! (when latest-dir (fs/path latest-dir "code-health.json")) (fs/path art-dir "code-health.json"))
    (copy-opt! (when design-dir (fs/path design-dir "openapi.json")) (fs/path art-dir "openapi.json"))
    (doseq [af (filter fs/regular-file? (or affordance-files []))]
      (copy-opt! af (fs/path art-dir "affordances" (str (fs/file-name (fs/parent af)) "-affordances.yaml"))))
    (export-mmds! art-dir design-dir)
    (when-let [trace (extract-cycle-trace latest-dir cid)]
      (fs/create-dirs (fs/path art-dir "diagrams"))
      (hjson/spit-utf8 (str (fs/path art-dir "pidurable-cycle.json")) (str (hjson/write trace) "\n"))
      (hjson/spit-utf8 (str (fs/path art-dir "diagrams" "pi_durable_cycle_spine.mmd")) (cycle-spine-mermaid trace)))))
