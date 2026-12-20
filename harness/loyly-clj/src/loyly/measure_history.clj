(ns loyly.measure-history
  "Cross-cycle Allure 3 history replay, parameter drift normalization,
   inline zero-CDN schema previews, and confidence/gap ledger builder."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [loyly.allure :as allure]
            [loyly.hjson :as hjson]
            [loyly.inline-viewers :as viewers]
            [loyly.platform :as plat]))

(def ^:private SLICE-META
  {"01" {:key "booking-core" :feature "Booking core"}
   "02" {:key "slot-lifecycle" :feature "Slot lifecycle"}
   "03" {:key "exceptional-bookings" :feature "Exceptional bookings"}
   "04" {:key "authority-and-disputes" :feature "Authority, governance and disputes"}})

(def ^:private LIVE-SUBDIRS
  [["grading-room/work/allure-results" "spec"]
   ["blind-allure" "blind-review"]
   ["panel-browser" "panel"]
   ["panel-protocol" "panel"]
   ["panel-durability" "panel"]
   ["panel-telemetry" "panel"]])

(defn- read-json-opt [p]
  (when (and p (fs/regular-file? p))
    (try (hjson/read-json (slurp (str p) :encoding "UTF-8"))
         (catch Exception _ nil))))

(defn- parse-jsonl-file [p]
  (if-not (and p (fs/regular-file? p))
    []
    (->> (str/split-lines (slurp (str p) :encoding "UTF-8"))
         (map str/trim)
         (remove str/blank?)
         (keep #(try (hjson/read-json %) (catch Exception _ nil)))
         vec)))

(defn- stack-for-cycle [c]
  (if (>= (parse-long (str c)) 14) "Elixir 1.18 + Ash 3" "Node.js + SQLite"))

(defn- write-attachment! [{:keys [dir name content media-type ext]}]
  (let [src (str (plat/random-uuid-str) "-attachment." ext)]
    (hjson/spit-utf8 (str (fs/path dir src)) content)
    {"name" name "source" src "type" media-type}))

(defn- write-result! [dir result-map]
  (let [rid (or (get result-map "uuid") (plat/random-uuid-str))
        full (assoc result-map "uuid" rid)]
    (hjson/spit-utf8 (str (fs/path dir (str rid "-result.json"))) (hjson/compact-json full))
    full))

(defn- normalize-result-params [result]
  (let [params (get result "parameters")]
    (if-not (vector? params)
      {:result result :drifted? false}
      (let [drifted? (boolean (some #(and (map? %) (not (true? (get % "excluded")))) params))
            fixed (mapv #(if (map? %) (assoc % "excluded" true) %) params)]
        {:result (assoc result "parameters" fixed) :drifted? drifted?}))))

(defn- stamp-layer [result layer-name]
  (if-not layer-name
    result
    (let [cleaned (vec (remove #(= "layer" (get % "name")) (or (get result "labels") [])))]
      (assoc result "labels" (conj cleaned {"name" "layer" "value" layer-name})))))

(defn- copy-single-file! [dst-dir layer-name drifted f]
  (let [fname (fs/file-name f)]
    (cond
      (str/ends-with? fname "-result.json")
      (let [{:keys [result drifted?]} (normalize-result-params (read-json-opt f))]
        (hjson/spit-utf8 (str (fs/path dst-dir fname)) (hjson/compact-json (stamp-layer result layer-name)))
        (if drifted? (inc drifted) drifted))

      (str/includes? fname "-attachment")
      (do (fs/copy f (fs/path dst-dir fname) {:replace-existing true}) drifted)

      :else drifted)))

(defn- copy-allure-dir! [src-dir dst-dir layer-name]
  (if-not (and src-dir (fs/directory? src-dir))
    0
    (reduce #(copy-single-file! dst-dir layer-name %1 %2) 0 (fs/list-dir src-dir))))

(defn- find-jsonl-result [stage-dir]
  (->> (fs/list-dir stage-dir)
       (filter #(str/ends-with? (fs/file-name %) "-result.json"))
       (filter #(some (fn [a] (str/ends-with? (str (get a "source")) ".jsonl"))
                      (get (read-json-opt %) "attachments")))
       first))

(defn- enrich-telemetry-viewers! [live-dir stage-dir cycle-id]
  (let [tel-dir (when live-dir (fs/path live-dir "panel-telemetry"))
        files (when (and tel-dir (fs/directory? tel-dir))
                (filter #(str/ends-with? (fs/file-name %) ".jsonl") (fs/list-dir tel-dir)))
        spans (vec (mapcat parse-jsonl-file files))]
    (when (seq spans)
      (when-let [target (find-jsonl-result stage-dir)]
        (let [att (write-attachment! {:dir stage-dir
                                      :name (str "OTel Span Waterfall Viewer (Cycle " cycle-id ", " (count spans) " spans)")
                                      :content (viewers/render-otel-waterfall-html spans (str "Cycle " cycle-id " OpenTelemetry Waterfall"))
                                      :media-type "text/html" :ext "html"})]
          (hjson/spit-utf8 (str target)
                           (hjson/compact-json (update (read-json-opt target) "attachments" (fnil conj []) att))))))
    spans))

(defn- code-health-labels [cycle-id stack]
  [{"name" "feature" "value" "Code Health & Supply Chain"}
   {"name" "story" "value" "CodeScene 10.00 Gate"}
   {"name" "layer" "value" "code-health"}
   {"name" "technique" "value" "static-analysis"}
   {"name" "cycle" "value" cycle-id}
   {"name" "stack" "value" stack}])

(defn- attach-code-health! [{:keys [stage-dir code-health cycle-id stack ts public-base-url]}]
  (when code-health
    (let [raw-att (write-attachment! {:dir stage-dir :name "code-health.json"
                                      :content (hjson/write code-health) :media-type "application/json" :ext "json"})
          html-att (write-attachment! {:dir stage-dir :name "CodeScene Health Heatmap (Interactive)"
                                       :content (viewers/render-code-health-html code-health {:public-base-url public-base-url})
                                       :media-type "text/html" :ext "html"})
          passed? (boolean (get code-health "passed"))]
      (write-result!
       stage-dir
       {"name" (str "CodeScene Code Health Gate (" (get code-health "passed_count") "/"
                    (get code-health "files_checked") " >= " (get code-health "min_score") ")")
        "fullName" "loyly.quality.codescene-health"
        "historyId" "loyly.quality.codescene-health"
        "testCaseId" "loyly.quality.codescene-health"
        "status" (if passed? "passed" "failed")
        "stage" "finished" "start" (+ ts 500) "stop" (+ ts 900)
        "statusDetails" {"message" (if passed?
                                     (str "All " (get code-health "files_checked") " files scored "
                                          (format "%.2f" (double (or (get code-health "min_observed") 0))) "/10.00")
                                     (str (count (get code-health "below_floor")) " files below floor"))}
        "labels" (code-health-labels cycle-id stack)
        "attachments" [raw-att html-att]}))))

(defn- synthesize-pre-allure! [{:keys [stage-dir scores cycle-id stack ts]}]
  (doseq [[i item] (map-indexed vector (or (get scores "items") []))
          :let [item-id (str (get item "id"))
                meta (get SLICE-META (subs item-id 0 (min 2 (count item-id))) {:key "sauna" :feature "Sauna"})
                fnm (str "loyly." (:key meta) "." item-id)]]
    (write-result!
     stage-dir
     {"name" (or (get item "name") item-id)
      "fullName" fnm "historyId" fnm "testCaseId" fnm
      "status" (if (= "pass" (get item "verdict")) "passed" "failed")
      "stage" "finished" "start" (+ ts (* i 25)) "stop" (+ ts (* i 25) 18)
      "statusDetails" {"message" (str (or (get item "evidence") ""))}
      "labels" [{"name" "feature" "value" (:feature meta)}
                {"name" "story" "value" (or (get item "rule") "Spec scenario")}
                {"name" "layer" "value" "spec"} {"name" "cycle" "value" cycle-id}
                {"name" "stack" "value" stack} {"name" "tag" "value" (str "@item-" item-id)}]})))

(defn- design-labels [story cycle-id stack]
  [{"name" "feature" "value" "Design System & Compiler"}
   {"name" "story" "value" story}
   {"name" "layer" "value" "design"}
   {"name" "cycle" "value" cycle-id}
   {"name" "stack" "value" stack}])

(defn- read-affordance-slice [af]
  (let [txt (slurp (str af) :encoding "UTF-8")]
    {"slice" (fs/file-name (fs/parent af)) "yaml" txt
     "screen_count" (count (re-seq #"(?m)^\s*-\s+id:" txt))
     "action_count" (count (re-seq #"(?m)^\s*-\s+name:" txt))}))

(defn- attach-level1-design! [{:keys [stage-dir tokens-file affordance-files cycle-id stack ts public-base-url]}]
  (when (and tokens-file (fs/regular-file? tokens-file))
    (let [tok (read-json-opt tokens-file)
          affs (mapv read-affordance-slice (filter fs/regular-file? (or affordance-files [])))
          v-opts {:public-base-url public-base-url}
          atts (into [(write-attachment! {:dir stage-dir :name "tokens.json" :content (hjson/write tok) :media-type "application/json" :ext "json"})
                      (write-attachment! {:dir stage-dir :name "W3C DTCG Token Swatches (Interactive)"
                                          :content (viewers/render-tokens-html tok v-opts) :media-type "text/html" :ext "html"})
                      (write-attachment! {:dir stage-dir :name "Affordances Screen & Action Matrix"
                                          :content (viewers/render-affordances-html affs v-opts) :media-type "text/html" :ext "html"})]
                     (map #(write-attachment! {:dir stage-dir :name (str (get % "slice") "/affordances.yaml")
                                               :content (get % "yaml") :media-type "application/yaml" :ext "yaml"})
                          affs))]
      (write-result! stage-dir
                     {"name" "Level 1 Design System — DTCG Tokens & Stack-Free Affordances"
                      "fullName" "loyly.design.level1-tokens-affordances"
                      "historyId" "loyly.design.level1-tokens-affordances"
                      "testCaseId" "loyly.design.level1-tokens-affordances"
                      "status" "passed" "stage" "finished" "start" (+ ts 1000) "stop" (+ ts 1150)
                      "labels" (design-labels "Level 1 Tokens & Affordances" cycle-id stack)
                      "attachments" atts}))))

(defn- attach-level2-openapi! [{:keys [stage-dir design-dir cycle-id stack ts public-base-url]}]
  (when-let [oa (read-json-opt (when design-dir (fs/path design-dir "openapi.json")))]
    (let [ver (or (get oa "openapi") "3.x")]
      (write-result! stage-dir
                     {"name" (str "Level 2 Design Compiler — OpenAPI " ver " Contract")
                      "fullName" "loyly.design.ash-openapi-spec"
                      "historyId" "loyly.design.ash-openapi-spec"
                      "testCaseId" "loyly.design.ash-openapi-spec"
                      "status" "passed" "stage" "finished" "start" (+ ts 1200) "stop" (+ ts 1350)
                      "labels" (design-labels "Level 2 Design Compiler" cycle-id stack)
                      "attachments" [(write-attachment! {:dir stage-dir :name "openapi.json" :content (hjson/write oa) :media-type "application/json" :ext "json"})
                                     (write-attachment! {:dir stage-dir :name (str "OpenAPI " ver " Explorer (Interactive)")
                                                         :content (viewers/render-openapi-html oa {:public-base-url public-base-url})
                                                         :media-type "text/html" :ext "html"})]}))))

(def ^:private ALLURE-MERMAID-MIME "application/vnd.allure.diagrams.mermaid")

(def ^:private C4-META
  {:scope "Löyly Sauna Booking System (Cycle 16 · Elixir 1.18 + Ash 3.4 + SQLite3)"
   :audience "Operators, architects & clean-room graders"
   :assumptions "Derived from Cycle 16 Ash domains, Bandit/Plug router, OTP WriteGate & SQLite store; external invoicing and SFS-EN 60335-2-53 heater controller modeled at system boundary."})

(defn- read-design-diagrams [design-dir]
  (let [mmd-dir (when design-dir (fs/path design-dir "diagrams"))]
    (when (and mmd-dir (fs/directory? mmd-dir))
      (->> (fs/list-dir mmd-dir) (filter #(str/ends-with? (fs/file-name %) ".mmd")) sort
           (mapv #(hash-map "name" (fs/file-name %) "source" (slurp (str %) :encoding "UTF-8")))))))

(defn- native-mermaid-atts [stage-dir diags]
  (mapv #(write-attachment! {:dir stage-dir :name (get % "name") :content (get % "source")
                             :media-type ALLURE-MERMAID-MIME :ext "mmd"})
        diags))

(defn- attach-c4-diagrams! [{:keys [stage-dir cycle-id stack ts public-base-url]} c4-diags]
  (when (seq c4-diags)
    (let [ordered (viewers/sort-diagrams c4-diags)
          idx-att (write-attachment! {:dir stage-dir :name "C4 Scope, Assumptions & Mermaid Live Redirects"
                                      :content (viewers/render-mermaid-html ordered {:public-base-url public-base-url
                                                                                     :title "C4 Architecture Views"
                                                                                     :c4-meta C4-META})
                                      :media-type "text/html" :ext "html"})]
      (write-result! stage-dir
                     {"name" (str "Level 2 C4 Architecture — Context, Containers & Components (" (count ordered) " views)")
                      "fullName" "loyly.design.c4-architecture"
                      "historyId" "loyly.design.c4-architecture"
                      "testCaseId" "loyly.design.c4-architecture"
                      "status" "passed" "stage" "finished" "start" (+ ts 1360) "stop" (+ ts 1390)
                      "labels" (design-labels "Level 2 C4 Architecture" cycle-id stack)
                      "attachments" (conj (native-mermaid-atts stage-dir ordered) idx-att)}))))

(defn- attach-level2-mermaid! [{:keys [stage-dir design-dir cycle-id stack ts public-base-url] :as ctx}]
  (let [all-diags (read-design-diagrams design-dir)
        c4-diags (vec (filter #(str/starts-with? (str/lower-case (get % "name")) "c4_") all-diags))
        ash-diags (viewers/sort-diagrams (remove #(str/starts-with? (str/lower-case (get % "name")) "c4_") all-diags))]
    (attach-c4-diagrams! ctx c4-diags)
    (when (seq ash-diags)
      (let [idx-att (write-attachment! {:dir stage-dir :name "Ash Mermaid Index & Mermaid Live Redirects"
                                        :content (viewers/render-mermaid-html ash-diags {:public-base-url public-base-url})
                                        :media-type "text/html" :ext "html"})]
        (write-result! stage-dir
                       {"name" (str "Level 2 Design Compiler — Ash Mermaid Architecture (" (count ash-diags) " diagrams)")
                        "fullName" "loyly.design.ash-mermaid-diagrams"
                        "historyId" "loyly.design.ash-mermaid-diagrams"
                        "testCaseId" "loyly.design.ash-mermaid-diagrams"
                        "status" "passed" "stage" "finished" "start" (+ ts 1400) "stop" (+ ts 1550)
                        "labels" (design-labels "Level 2 Design Compiler" cycle-id stack)
                        "attachments" (into [idx-att] (native-mermaid-atts stage-dir ash-diags))})))))

(defn- dedupe-staged-items [stage-dir]
  (reduce
   (fn [acc f]
     (let [r (read-json-opt f)
           hid (or (get r "historyId") (get r "fullName") (get r "name"))
           prev (get acc hid)]
       (if (or (nil? prev) (= "skipped" (get prev "status")))
         (assoc acc hid {"historyId" hid "name" (get r "name") "status" (get r "status")
                         "message" (or (get-in r ["statusDetails" "message"]) "")
                         "durationMs" (when (and (get r "start") (get r "stop"))
                                        (max 0 (- (long (get r "stop")) (long (get r "start")))))})
         acc)))
   {}
   (filter #(str/ends-with? (fs/file-name %) "-result.json") (fs/list-dir stage-dir))))

(defn- spec-blocker [spec-passed spec-total scores]
  (when (< spec-passed spec-total)
    [{"pillar" "Spec Conformance"
      "title" (str (- spec-total spec-passed) " Gherkin scenario(s) failed")
      "detail" (str/join " · " (map #(str (get % "id") ": " (get % "name"))
                                    (take 3 (remove #(= "pass" (get % "verdict")) (get scores "items")))))}]))

(defn- panel-blockers [panel-items]
  (for [p panel-items :when (not= "passed" (get p "status"))]
    {"pillar" "Specialist Panel" "title" (get p "name") "historyId" (get p "historyId")
     "detail" (if (str/blank? (get p "message")) (str "Status: " (get p "status")) (get p "message"))}))

(defn- health-blocker [code-health]
  (when (and code-health (not (get code-health "passed")))
    [{"pillar" "Code Health"
      "title" (str "CodeScene below " (get code-health "min_score") " floor ("
                   (count (get code-health "below_floor")) " files)")
      "detail" (str "Min observed " (format "%.2f" (double (or (get code-health "min_observed") 0))))}]))

(defn- compute-coverage-gaps [oci drifted-n]
  (cond-> []
    (and oci (false? (get oci "pushed")))
    (conj {"area" "Supply Chain"
           "title" "Sealed OCI image not yet pushed to GHCR (pushed: false)"
           "detail" (str "Local archive sealed (" (or (get oci "image") "cycle tar") "); registry push pending.")})
    (pos? drifted-n)
    (conj {"area" "Allure Telemetry Hygiene"
           "title" (str drifted-n " raw result(s) had non-excluded run parameters")
           "detail" "Volatile parameters lacked excluded:true in raw probe output (normalized in replay)."})))

(defn- closed-health-gap [prev code-health]
  (let [prev-below (long (or (get prev "codeHealthBelow") 0))]
    (when (and (pos? prev-below) (true? (get code-health "passed")))
      {"area" "Code Health" "title" (str "Closed all " prev-below " CodeScene below-floor files")})))

(defn- closed-surprise-gap [prev surprises]
  (let [prev-surp (long (or (get prev "surprises") 0))
        curr-surp (long (or surprises 1))]
    (when (and (pos? prev-surp) (zero? curr-surp))
      {"area" "Spec Conformance" "title" (str "Surprises reduced to zero (" prev-surp " -> 0)")})))

(defn- closed-coverage-gap [prev spec-total]
  (let [prev-total (long (or (get prev "specTotal") 0))]
    (when (> spec-total prev-total)
      {"area" "Product Coverage" "title" (str "Expanded verified spec coverage (+" (- spec-total prev-total) " scenarios)")})))

(defn- closed-pass-gap [prev spec-passed spec-total]
  (let [prev-passed (long (or (get prev "specPassed") 0))
        prev-total (long (or (get prev "specTotal") 0))]
    (when (and (< prev-passed prev-total) (= spec-passed spec-total))
      {"area" "Spec Conformance" "title" (str "Recovered 100% Gherkin pass rate (" spec-passed "/" spec-total ")")})))

(defn- compute-closed-gaps [{:keys [prev spec-passed spec-total surprises code-health]}]
  (if-not prev
    []
    (vec (keep identity
               [(closed-health-gap prev code-health)
                (closed-surprise-gap prev surprises)
                (closed-coverage-gap prev spec-total)
                (closed-pass-gap prev spec-passed spec-total)]))))

(defn- compute-p95 [spans]
  (let [durs (vec (sort (keep #(when-let [d (or (get % "durationMs") (get % "duration_ms"))] (double d)) spans)))]
    (when (seq durs)
      (nth durs (min (dec (count durs)) (int (Math/floor (* (dec (count durs)) 0.95))))))))

(defn- stage-live-or-synth! [{:keys [live-dir stage-dir] :as ctx}]
  (let [grad (when live-dir (fs/path live-dir "grading-room" "work" "allure-results"))]
    (if (and grad (fs/directory? grad))
      (reduce + 0 (map (fn [[rel layer]] (copy-allure-dir! (fs/path live-dir rel) stage-dir layer)) LIVE-SUBDIRS))
      (do (synthesize-pre-allure! ctx) 0))))

(defn- summarize-code-health [ch]
  (when ch
    (str (get ch "passed_count") "/" (get ch "files_checked")
         " (min " (format "%.2f" (double (or (get ch "min_observed") 0))) ")")))

(defn- spec-counts [scores items]
  (let [spec-items (get scores "items")]
    (if (vector? spec-items)
      {:spec-passed (count (filter #(= "pass" (get % "verdict")) spec-items))
       :spec-total (count spec-items)}
      {:spec-passed (count (filter #(= "passed" (get % "status")) items))
       :spec-total (count items)})))

(defn- code-health-fields [code-health]
  {"codeHealthPassed" (when code-health (boolean (get code-health "passed")))
   "codeHealthBelow" (if code-health (count (or (get code-health "below_floor") [])) 0)
   "codeHealthSummary" (summarize-code-health code-health)
   "codeHealthFiles" (mapv #(select-keys % ["path" "score"]) (or (get code-health "files") []))})

(defn- build-cycle-entry [{:keys [cycle-id stack scores oci code-health spans drifted prev-entry items]}]
  (let [panel-items (filterv #(str/includes? (str (get % "historyId")) ".panel-") items)
        {:keys [spec-passed spec-total]} (spec-counts scores items)
        surprises (when (vector? (get scores "surprises")) (count (get scores "surprises")))
        outcome (or (get oci "panel_outcome") (if (= spec-passed spec-total) "scored-pass" "scored-fail"))]
    (merge
     (code-health-fields code-health)
     {"cycle" cycle-id "stack" stack "specPassed" spec-passed "specTotal" spec-total
      "panelPassed" (count (filter #(= "passed" (get % "status")) panel-items))
      "panelTotal" (count panel-items)
      "passRate" (if (pos? spec-total) (* 100.0 (/ spec-passed spec-total)) 0.0)
      "surprises" surprises "panelOutcome" outcome
      "ociPushed" (when oci (boolean (get oci "pushed"))) "otelP95Ms" (compute-p95 spans)
      "blockers" (vec (concat (spec-blocker spec-passed spec-total scores) (panel-blockers panel-items) (health-blocker code-health)))
      "coverageGaps" (compute-coverage-gaps oci drifted)
      "closedGaps" (compute-closed-gaps {:prev prev-entry :spec-passed spec-passed :spec-total spec-total
                                         :surprises surprises :code-health code-health})
      "items" items})))

(defn- read-cycle-artifact [live-dir repo-dir filename]
  (or (read-json-opt (when live-dir (fs/path live-dir filename)))
      (read-json-opt (when repo-dir (fs/path repo-dir filename)))))

(defn- stage-single-cycle! [opts idx c prev-entry]
  (let [live-dir (get (:live-dirs opts) c)
        repo-dir (when (:cycles-dir opts) (str (fs/path (:cycles-dir opts) c)))
        stage-dir (str (fs/path (:stage-root opts) (str "cycle-" c)))
        ctx (assoc opts :cycle-id c :stack (stack-for-cycle c) :stage-dir stage-dir
                   :live-dir live-dir :ts (+ 1796464800000 (* idx 86400000))
                   :scores (read-cycle-artifact live-dir repo-dir "scores.json")
                   :oci (read-cycle-artifact live-dir repo-dir "oci.json")
                   :code-health (read-cycle-artifact live-dir repo-dir "code-health.json")
                   :prev-entry prev-entry)]
    (fs/create-dirs stage-dir)
    (let [drifted (stage-live-or-synth! ctx)
          spans (enrich-telemetry-viewers! live-dir stage-dir c)]
      (attach-code-health! ctx)
      (when (>= (parse-long (str c)) 14)
        (attach-level1-design! ctx)
        (attach-level2-openapi! ctx)
        (attach-level2-mermaid! ctx))
      {:stage-dir stage-dir
       :receipt-dir (or live-dir repo-dir)
       :entry (build-cycle-entry (assoc ctx :drifted drifted :spans spans
                                        :items (vec (vals (dedupe-staged-items stage-dir)))))})))

(defn stage-cycles!
  "Stage a chronological list of cycles into Allure directories and build cycle-ledger.json."
  [{:keys [cycles stage-root ledger-path] :as opts}]
  (let [root (str (fs/absolutize stage-root))
        ledger-file (or ledger-path (str (fs/path root "cycle-ledger.json")))]
    (fs/create-dirs root)
    (loop [remaining (vec cycles) idx 0 staged [] ledger []]
      (if-let [c (first remaining)]
        (let [{:keys [stage-dir receipt-dir entry]} (stage-single-cycle! (assoc opts :stage-root root) idx c (peek ledger))]
          (recur (rest remaining) (inc idx)
                 (conj staged {"cycle" c "stage_dir" stage-dir "receipt_dir" receipt-dir})
                 (conj ledger entry)))
        (do
          (hjson/spit-utf8 ledger-file (str (hjson/write ledger) "\n"))
          {"schema" "loyly.allure-history-stage.v1" "stage_root" root
           "ledger_path" ledger-file "cycles" (count ledger) "staged" staged "ledger" ledger})))))

(defn- copy-opt-file! [src dst]
  (when (and src (fs/regular-file? src))
    (fs/create-dirs (fs/parent dst))
    (fs/copy src dst {:replace-existing true})))

(defn- export-affordances! [art-dir affordance-files]
  (doseq [af (filter fs/regular-file? (or affordance-files []))]
    (copy-opt-file! af (fs/path art-dir "affordances" (str (fs/file-name (fs/parent af)) "-affordances.yaml")))))

(defn- export-diagrams! [art-dir design-dir]
  (let [mmd-dir (when design-dir (fs/path design-dir "diagrams"))]
    (when (and mmd-dir (fs/directory? mmd-dir))
      (doseq [f (filter #(str/ends-with? (fs/file-name %) ".mmd") (fs/list-dir mmd-dir))]
        (copy-opt-file! f (fs/path art-dir "diagrams" (fs/file-name f)))))))

(defn- export-static-artifacts! [out-abs {:keys [tokens-file affordance-files design-dir]} latest-receipt-dir]
  (let [art-dir (fs/path out-abs "artifacts")]
    (fs/create-dirs art-dir)
    (copy-opt-file! tokens-file (fs/path art-dir "tokens.json"))
    (copy-opt-file! (when latest-receipt-dir (fs/path latest-receipt-dir "code-health.json"))
                    (fs/path art-dir "code-health.json"))
    (copy-opt-file! (when design-dir (fs/path design-dir "openapi.json"))
                    (fs/path art-dir "openapi.json"))
    (export-affordances! art-dir affordance-files)
    (export-diagrams! art-dir design-dir)))

(defn replay-cycles!
  "Stage cycles and run Allure 3 sequentially to hydrate history.jsonl and produce the final report."
  [{:keys [pi-durable out history-path quality-gate?] :as opts}]
  (let [out-abs (str (fs/absolutize out))
        stage-root (or (:stage-root opts) (str out-abs "-staged"))
        hist-file (or history-path (str stage-root "/history.jsonl"))
        staged-res (stage-cycles! (assoc opts :stage-root stage-root))
        staged (get staged-res "staged")
        ledger-path (get staged-res "ledger_path")
        last-idx (dec (count staged))]
    (when (fs/regular-file? hist-file) (fs/delete hist-file))
    (doseq [[idx s] (map-indexed vector staged)
            :let [c (get s "cycle")
                  final? (= idx last-idx)]]
      (allure/generate-report!
       {:pi-durable pi-durable :result-dirs [(get s "stage_dir")]
        :out (if final? out-abs (str (fs/path stage-root (str "out-" c))))
        :receipt-dir (get s "receipt_dir") :history-path hist-file
        :cycle-ledger ledger-path
        :report-name (str "Löyly Sauna — Cycle " c " (" (stack-for-cycle c) ")")
        :quality-gate? (boolean (and final? quality-gate?))
        :allow-qg-failure? true}))
    (export-static-artifacts! out-abs opts (get (peek staged) "receipt_dir"))
    {"schema" "loyly.allure-history-replay.v1" "out" out-abs
     "history_path" hist-file "ledger_path" ledger-path "cycles" (count staged)}))
