(ns allurerc
  "Official Allure 3 configuration for Löyly cycles, panels, and lifecycle measurements.
   Enables awesome + dashboard + log + custom LoylyReceiptPlugin, plus opt-in
   @allurereport/plugin-agent, cross-cycle history, globalAttachments, and QualityGate.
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
(def ^:private enable-quality-gate? (= "1" (aget (.-env js/process) "LOYLY_ALLURE_QUALITY_GATE")))

(defn- label-val [labels name]
  (when (js/Array.isArray labels)
    (when-let [found (.find labels (fn [l] (and l (= (.-name l) name))))]
      (.-value found))))

(defn- discover-global-attachments []
  (let [out []
        explicit (-> (env-str "LOYLY_GLOBAL_ATTACHMENTS" "")
                     (.split ",")
                     (.map (fn [s] (.trim s)))
                     (.filter non-empty?))]
    (doseq [p explicit]
      (when (existsSync p)
        (.push out (path/resolve p))))
    (when (non-empty? receipt-dir)
      (doseq [rel ["score-input.json" "scores.json" "oci.json" "blind-agent-review.json"]]
        (let [full (path/resolve receipt-dir rel)]
          (when (and (existsSync full) (not (.includes out full)))
            (.push out full)))))
    out))

(def ^:private receipt-options
  (let [o {:name "Löyly cycle receipt"}]
    (when (non-empty? receipt-dir)
      (aset o "receiptDir" receipt-dir))
    o))

(def ^:private plugins
  (let [p {:awesome {:options {:reportName report-name
                               :singleFile true
                               :groupBy ["feature" "story"]}}
           :dashboard {:options {:reportName (str report-name " — Dashboard")
                                 :singleFile true}}
           :log {:options {:groupBy "none"}}
           :loylyReceipt {:import (path/join here "loyly-allure-plugin.mjs")
                          :options receipt-options}}]
    (when (non-empty? agent-out)
      (aset p "agent"
            {:options {:outputDir (path/resolve agent-out)
                       :agentName (env-str "LOYLY_AGENT_NAME" "loyly-harness")
                       :expectations {:goal "Verify Löyly clean-room candidate, blind review, panel probes, and lifecycle measurements"
                                      :evidence {:required true
                                                 :min_steps 1
                                                 :min_attachments 1}}}}))
    p))

(def ^:private global-attachments (discover-global-attachments))

(def ^:private panel-tools ["OpenTelemetry" "Playwright" "Node.js"])

(def ^:private config
  (let [cfg {:name report-name
             :categories
             [{:id "pending-blind-review"
               :name "Pending blind review"
               :matchers {:statuses ["skipped"]
                          :message (js/RegExp. "not reached: blind (subagent|human) review required" "i")}}
              {:id "not-reached"
               :name "Not reached / blocked"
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
               :name "Infrastructure / runtime failure"
               :matchers {:statuses ["broken"]}}]
             :environments
             {"lifecycle-measurements"
              {:name "Lifecycle measurements"
               :matcher (fn [ctx] (= "loyly-measurements" (label-val (.-labels ctx) "suite")))}
              "specialist-panel"
              {:name "Specialist panel"
               :matcher (fn [ctx]
                          (let [labels (.-labels ctx)]
                            (and (.includes panel-tools (or (label-val labels "tool") ""))
                                 (not= "loyly-measurements" (label-val labels "suite")))))}
              "blind-review"
              {:name "Blind review"
               :matcher (fn [ctx] (= "fresh blind subagent" (label-val (.-labels ctx) "tool")))}
              "black-box-grader"
              {:name "Black-box grader"
               :matcher (fn [ctx]
                          (let [labels (.-labels ctx)]
                            (and (not= "loyly-measurements" (label-val labels "suite"))
                                 (not= "fresh blind subagent" (label-val labels "tool")))))}}
             :plugins plugins}]
    (when (non-empty? history-path)
      (aset cfg "historyPath" (path/resolve history-path))
      (aset cfg "appendHistory" true))
    (when (pos? (.-length global-attachments))
      (aset cfg "globalAttachments" global-attachments))
    (when enable-quality-gate?
      (aset cfg "qualityGate"
            {:enabled true
             :rules [{:maxFailures (js/Number (env-str "LOYLY_ALLURE_MAX_FAILURES" "0"))
                      :minTestsCount (js/Number (env-str "LOYLY_ALLURE_MIN_TESTS" "1"))
                      :successRate (js/Number (env-str "LOYLY_ALLURE_MIN_SUCCESS_RATE" "1"))}]}))
    cfg))

(def default config)
