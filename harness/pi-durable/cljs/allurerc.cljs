(ns allurerc
  "Official Allure 3 configuration for Löyly cycles, panels, and lifecycle measurements.
   Allure-first confidence & gap reporting: reuses native Allure 3 awesome (split),
   @allurereport/charts-api (5-layer pyramid, fixed/regressed transitions, pillar
   blocker heatmap, slice stability, coverage diff), 5 pillar environments,
   blocker categories, history.jsonl, globalAttachments, and QualityGate, extended
   thinly by LoylyReceiptPlugin + LoylyGapPlugin.
   Authored in Clojure and compiled with squint-cljs to allurerc.mjs."
  (:require ["node:fs" :refer [existsSync]]
            ["node:path" :as path]
            ["node:url" :refer [fileURLToPath]]))

(defn- non-empty? [v]
  (and (string? v) (pos? (.-length v))))

(defn- env-str [k fallback]
  (let [v (aget (.-env js/process) k)]
    (if (non-empty? v) v fallback)))

(def ^:private here (path/dirname (fileURLToPath js/import.meta.url)))
(def ^:private report-name (env-str "LOYLY_ALLURE_REPORT_NAME" "Löyly booking core"))
(def ^:private receipt-dir (env-str "LOYLY_RECEIPT_DIR" ""))
(def ^:private agent-out (env-str "LOYLY_ALLURE_AGENT_OUT" ""))
(def ^:private history-path (env-str "LOYLY_ALLURE_HISTORY_PATH" ""))
(def ^:private cycle-ledger (env-str "LOYLY_CYCLE_LEDGER" ""))
(def ^:private enable-quality-gate? (= "1" (aget (.-env js/process) "LOYLY_ALLURE_QUALITY_GATE")))

(defn- label-val [labels name]
  (when (js/Array.isArray labels)
    (when-let [found (.find labels (fn [l] (and l (= (.-name l) name))))]
      (.-value found))))

(defn- explicit-global-attachments []
  (let [raw (-> (env-str "LOYLY_GLOBAL_ATTACHMENTS" "")
                (.split ",")
                (.map (fn [s] (.trim s)))
                (.filter non-empty?))]
    (.map (.filter raw existsSync) path/resolve)))

(defn- receipt-global-attachments [seen]
  (if-not (non-empty? receipt-dir)
    []
    (let [files ["score-input.json" "scores.json" "oci.json" "blind-agent-review.json" "panel-assessment.json" "code-health.json"]]
      (-> files
          (.map (fn [rel] (path/resolve receipt-dir rel)))
          (.filter (fn [full] (and (existsSync full) (not (.includes seen full)))))))))

(defn- discover-global-attachments []
  (let [explicit (explicit-global-attachments)]
    (.concat explicit (receipt-global-attachments explicit))))

(def ^:private confidence-charts
  [{:type "currentStatus" :title "Current Cycle Readiness"}
   {:type "statusDynamics" :title "Multi-Cycle Status Dynamics" :limit 15}
   {:type "statusTransitions" :title "Confidence Gained vs Regressions" :limit 15}
   {:type "testingPyramid" :title "Löyly 5-Layer Verification Pyramid"
    :layers ["spec" "blind-review" "panel" "code-health" "design"]}
   {:type "problemsDistribution" :by "environment" :title "Blocker & Failure Heatmap by Verification Pillar"}
   {:type "stabilityDistribution" :title "Stability by Feature" :groupBy "feature" :limit 15}
   {:type "testBaseGrowthDynamics" :title "Spec & Probe Coverage Growth" :limit 15}
   {:type "coverageDiff" :title "Coverage Diff vs Prior Cycle"}
   {:type "statusAgePyramid" :title "Consecutive Cycles Passing or Failing" :limit 15}
   {:type "durationDynamics" :title "Execution Duration Across Cycles" :limit 15}])

(def ^:private receipt-options
  (let [o {:name "Löyly cycle receipt"}]
    (when (non-empty? receipt-dir) (aset o "receiptDir" receipt-dir))
    o))

(def ^:private gap-options
  (let [o {:name "Löyly Gaps & Cycle Diff"}]
    (when (non-empty? cycle-ledger) (aset o "cycleLedgerPath" cycle-ledger))
    o))

(def ^:private plugins
  (let [p {:awesome {:options {:reportName report-name
                               :singleFile true
                               :layout "split"
                               :groupBy ["feature" "story"]
                               :sections ["charts" "timeline"]
                               :charts confidence-charts}}
           :dashboard {:options {:reportName (str report-name " — Confidence & Gaps Dashboard")
                                 :singleFile true
                                 :layout confidence-charts}}
           :log {:options {:groupBy "none"}}
           :loylyReceipt {:import (path/join here "loyly-allure-plugin.mjs")
                          :options receipt-options}
           :loylyGaps {:import (path/join here "loyly-gap-plugin.mjs")
                       :options gap-options}}]
    (when (non-empty? agent-out)
      (aset p "agent"
            {:options {:outputDir (path/resolve agent-out)
                       :agentName (env-str "LOYLY_AGENT_NAME" "loyly-harness")
                       :expectations {:goal "Verify Löyly clean-room candidate, blind review, panel probes, and lifecycle measurements"
                                      :evidence {:required true :min_steps 1 :min_attachments 1}}}}))
    p))

(def ^:private global-attachments (discover-global-attachments))
(def ^:private panel-tools ["OpenTelemetry" "Playwright" "Node.js"])

(def ^:private report-categories
  [{:id "blocker-panel-ui"
    :name "Release Blocker — Specialist Panel"
    :matchers {:statuses ["failed" "broken"] :labels {:layer "panel"}}}
   {:id "blocker-codescene"
    :name "Release Blocker — CodeScene Floor"
    :matchers {:statuses ["failed" "broken"] :labels {:layer "code-health"}}}
   {:id "blocker-spec"
    :name "Release Blocker — Spec Conformance"
    :matchers {:statuses ["failed" "broken"] :labels {:layer "spec"}}}
   {:id "pending-blind-review"
    :name "Pending blind review"
    :matchers {:statuses ["skipped"]
               :message (js/RegExp. "not reached: blind (subagent|human) review required" "i")}}
   {:id "not-reached"
    :name "Not reached or blocked"
    :matchers {:statuses ["failed" "skipped" "broken"]
               :message (js/RegExp. "^not reached:" "i")}}
   {:id "vv-minimal-failure"
    :name "VV-minimal gate failure"
    :matchers {:statuses ["failed" "broken"]
               :labels {:technique (js/RegExp. "^(unit|smoke|audit-trail)$")}}}
   {:id "panel-probe-failure"
    :name "Specialist panel failure"
    :matchers {:statuses ["failed" "broken"]
               :labels {:technique (js/RegExp. "^(tracing|ui-ux|profiling|acceptance)$")}}}
   {:id "infra-runtime-failure"
    :name "Infrastructure or runtime failure"
    :matchers {:statuses ["broken"]}}])

(defn- env-layer [ctx] (label-val (.-labels ctx) "layer"))

(def ^:private report-environments
  {"spec-conformance"
   {:name "1. Spec Conformance (Gherkin)"
    :matcher (fn [ctx]
               (let [l (env-layer ctx) labels (.-labels ctx)]
                 (or (= "spec" l)
                     (and (nil? l)
                          (not= "loyly-measurements" (label-val labels "suite"))
                          (not= "fresh blind subagent" (label-val labels "tool"))
                          (not (.includes panel-tools (or (label-val labels "tool") "")))))))}
   "blind-review"
   {:name "2. Independent Blind Review"
    :matcher (fn [ctx]
               (or (= "blind-review" (env-layer ctx))
                   (= "fresh blind subagent" (label-val (.-labels ctx) "tool"))))}
   "specialist-panel"
   {:name "3. Specialist Panel (UI, Races, DB, OTel)"
    :matcher (fn [ctx]
               (let [labels (.-labels ctx)]
                 (or (= "panel" (env-layer ctx))
                     (and (.includes panel-tools (or (label-val labels "tool") ""))
                          (not= "loyly-measurements" (label-val labels "suite"))))))}
   "code-health"
   {:name "4. Code Health & Supply Chain"
    :matcher (fn [ctx]
               (or (= "code-health" (env-layer ctx))
                   (= "loyly-measurements" (label-val (.-labels ctx) "suite"))))}
   "design-system"
   {:name "5. Design System & Compiler (L1 & L2)"
    :matcher (fn [ctx] (= "design" (env-layer ctx)))}})

(defn- quality-gate-config []
  {:enabled true
   :rules [{:maxFailures (js/Number (env-str "LOYLY_ALLURE_MAX_FAILURES" "0"))
            :minTestsCount (js/Number (env-str "LOYLY_ALLURE_MIN_TESTS" "1"))
            :successRate (js/Number (env-str "LOYLY_ALLURE_MIN_SUCCESS_RATE" "1"))}]})

(def ^:private config
  (let [cfg {:name report-name
             :categories report-categories
             :environments report-environments
             :plugins plugins}]
    (when (non-empty? history-path)
      (aset cfg "historyPath" (path/resolve history-path))
      (aset cfg "appendHistory" true))
    (when (pos? (.-length global-attachments))
      (aset cfg "globalAttachments" global-attachments))
    (when enable-quality-gate?
      (aset cfg "qualityGate" (quality-gate-config)))
    cfg))

(def default config)
