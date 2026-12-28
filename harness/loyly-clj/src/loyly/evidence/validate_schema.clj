(ns loyly.evidence.validate-schema
  "Pure Babashka schema validators for core harness contracts (zero Node/Ajv shims)."
  (:require [loyly.formal.models :as models]))

(defn- fail! [msg explain]
  (throw (ex-info msg {:explain explain})))

(defn- check-model! [model-key label value]
  (when-not (models/valid? model-key value)
    (fail! (str label " failed formal model check") (models/explain model-key value)))
  value)

(defn validate-allure-lifecycle [result]
  (check-model! :allure-lifecycle "Allure lifecycle result" result))

(defn validate-panel-plan [plan]
  (check-model! :panel-plan "panel plan" plan))

(defn validate-panel-summary [summary]
  (check-model! :panel-summary "panel summary" summary))

(defn validate-live-run [config]
  (check-model! :live-run "live-run config" config))

(defn compile-allure-schema [_schema & {:keys [validate]}]
  (or validate (fn [result & _] (validate-allure-lifecycle result) true)))

(defn compile-schema [kind _schema & {:keys [validate]}]
  (or validate
      (case kind
        :allure (compile-allure-schema nil)
        :panel-plan (fn [plan & _] (validate-panel-plan plan) true)
        :panel-summary (fn [s & _] (validate-panel-summary s) true)
        :live-run (fn [c & _] (validate-live-run c) true)
        (fn [value & _]
          (when-not (map? value) (fail! (str "unknown schema kind " kind) nil))
          true))))
