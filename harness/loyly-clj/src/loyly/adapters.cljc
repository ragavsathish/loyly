(ns loyly.adapters
  "Minimal driver-agnostic adapter primitives (.cljc).

   Provides the 4 stateless JSON-in/JSON-out checks used by any skill-driven
   agent (see skills/loyly-cycle/SKILL.md):
     - candidate : candidate room cache hygiene (loyly.candidate-caches)
     - decide    : build/gate retry vs advance (loyly.cycle-core)
     - evidence  : grading-room verdicts/surprises/Allure verification
     - panel     : specialist panel Allure evaluation"
  (:require [loyly.candidate-caches :as caches]
            [loyly.cycle-core :as life]
            [loyly.evidence.assess-room-panel :as panel]
            [loyly.evidence.check-room :as room]
            [loyly.hjson :as hjson]
            [loyly.platform :as plat]
            [loyly.project.loyly :as loyly]))

(def ACTIONS
  ["candidate" "decide" "evidence" "panel"])

(def DEFAULT-SEALS
  {"graderTool" "independent black-box grader"
   "blindTool" "fresh blind subagent"
   "handoffItem" loyly/BLIND_ITEM_ID
   "project" loyly/PROJECT_ID})

(defn- read-json [path]
  (hjson/read-json (plat/read-text path)))

(defn candidate
  [input-path]
  (let [input (read-json input-path)]
    (caches/check-candidate-caches
     (get input "room")
     :mode (or (get input "mode") "sealed"))))

(defn decide
  [input-path]
  (let [input (read-json input-path)]
    (life/decide-attempt
     (get input "attempt")
     (get input "build")
     (get input "gate"))))

(defn evidence
  [input-path]
  (let [files (read-json input-path)
        seals (merge DEFAULT-SEALS (when (map? (get files "seals")) (get files "seals")))
        report (room/check-room-evidence files seals)
        life (life/create-lifecycle
              :blind-review? (boolean (seq (get report "assessments"))))]
    (assoc report "nextPhase" ((:after-grade life) {"status" "completed"}))))

(defn panel
  [input-path]
  (let [files (read-json input-path)
        assessed (panel/assess-room-panel files)
        life (life/create-lifecycle :panel? true)]
    (assoc assessed
           "nextPhase"
           ((:after-panel life)
            (= "ready-for-review" (get assessed "panel_outcome"))))))

(defn dispatch
  "Run one driver-agnostic adapter action; return report map."
  [action input-path]
  (case action
    "candidate" (candidate input-path)
    "decide" (decide input-path)
    "evidence" (evidence input-path)
    "panel" (panel input-path)
    (throw (ex-info (str "unknown adapter action: " action) {:action action}))))
