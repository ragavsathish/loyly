(ns loyly.panel-selection
  "PoC port of harness/pi-durable/panel-selection.ts (coverage; Ajv deferred)."
  (:require [loyly.contracts :as contracts]
            [loyly.evidence.panel-selection :as core]))

(defn- structural-plan? [plan]
  (and (map? plan)
       (string? (get plan "schema"))
       (vector? (get plan "checks"))
       (every? (fn [check]
                 (and (map? check)
                      (string? (get check "id"))
                      (string? (get check "source"))
                      (string? (get check "role"))
                      (vector? (get check "items"))))
               (get plan "checks"))))

(defn- inferred-handoff-item [plan]
  (or (get plan "handoff_item")
      (first (for [c (get plan "checks")
                   :when (or (= "blind-review" (get c "source"))
                             (= "handoff" (get c "role")))
                   item (get c "items")]
               item))))

(defn validate-panel-selection
  "Validate panel coverage for a checklist. Skips Ajv; structural checks only."
  ([plan checklist] (validate-panel-selection plan checklist nil))
  ([plan checklist {:keys [handoff-item]}]
   (when-not (structural-plan? plan)
     (throw (ex-info "panel plan schema: structural validation failed" {})))
   (let [legacy? (= (get plan "schema") contracts/LEGACY_PANEL_PLAN)
         coverage (core/validate-panel-coverage
                   plan checklist
                   :handoff-item (or handoff-item (when legacy? (inferred-handoff-item plan))))
         specialists (->> (get plan "checks")
                          (filter #(= "specialist" (get % "source")))
                          (mapv #(get % "id")))]
     {:selected (:selected coverage)
      :specialists specialists})))
