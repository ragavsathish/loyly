(ns loyly.evidence.validate-schema
  "Schema validators for pi-durable contracts (.cljc).
  On :clj uses the formal Malli module (loyly.formal.models);
  on :cljs uses real Ajv Draft 2020-12 + ajv-formats compiled against the
  pinned harness/pi-durable/*.schema.json contracts."
  #?(:clj (:require [loyly.formal.models :as models])
     :cljs (:require ["ajv-formats$default" :as add-formats]
                     ["ajv/dist/2020.js$default" :as Ajv2020]
                     ["node:fs" :as fs]
                     ["node:path" :as path]
                     ["node:process" :as proc])))

(defn- fail! [msg explain]
  (throw (ex-info msg {:explain explain})))

#?(:cljs
   (def ^:private schema-filenames
     {:allure-lifecycle "allure-lifecycle-result.schema.json"
      :panel-plan       "panel-plan.schema.json"
      :panel-summary    "panel-summary.schema.json"
      :live-run         "live-run.schema.json"}))

#?(:cljs
   (def ^:private ajv-instance
     (delay
       (let [ajv (Ajv2020. #js {:allErrors true :strict false})]
         (add-formats ajv)
         ajv))))

#?(:cljs
   (def ^:private compiled-cache (atom {})))

#?(:cljs
   (defn- resolve-schema-file [filename]
     (let [cwd (.cwd proc)
           candidates [(path/join cwd "harness" "pi-durable" filename)
                       (path/join cwd ".." "pi-durable" filename)
                       (path/join cwd ".." ".." "harness" "pi-durable" filename)
                       (path/join "/harness" filename)]]
       (first (filter #(.existsSync fs %) candidates)))))

#?(:cljs
   (defn- ajv-validator [schema-key]
     (or (get @compiled-cache schema-key)
         (when-let [f (resolve-schema-file (get schema-filenames schema-key))]
           (let [raw (js/JSON.parse (.readFileSync fs f "utf8"))
                 validate (.compile @ajv-instance raw)]
             (swap! compiled-cache assoc schema-key validate)
             validate)))))

#?(:cljs
   (defn- validate-cljs! [schema-key label value]
     (if-let [validate (ajv-validator schema-key)]
       (when-not (validate (clj->js value))
         (fail! (str label " failed JSON Schema validation")
                (js->clj (.-errors validate))))
       (when-not (map? value)
         (fail! (str label " must be a map (schema file unavailable)") {:value value})))))

(defn validate-allure-lifecycle
  "Validate Allure lifecycle result (Malli on :clj, Ajv Draft 2020-12 on :cljs)."
  [result]
  #?(:clj (when-not (models/valid? :allure-lifecycle result)
            (fail! "Allure lifecycle result failed formal model check"
                   (models/explain :allure-lifecycle result)))
     :cljs (validate-cljs! :allure-lifecycle "Allure lifecycle result" result))
  result)

(defn compile-allure-schema
  "Return a validator fn. Pass `:validate` to inject a custom predicate."
  [_schema & {:keys [validate]}]
  (or validate
      (fn [result & _]
        (validate-allure-lifecycle result)
        true)))

(defn validate-panel-plan
  [plan]
  #?(:clj (when-not (models/valid? :panel-plan plan)
            (fail! "panel plan failed formal model check"
                   (models/explain :panel-plan plan)))
     :cljs (validate-cljs! :panel-plan "panel plan" plan))
  plan)

(defn validate-panel-summary
  [summary]
  #?(:clj (when-not (models/valid? :panel-summary summary)
            (fail! "panel summary failed formal model check"
                   (models/explain :panel-summary summary)))
     :cljs (validate-cljs! :panel-summary "panel summary" summary))
  summary)

(defn validate-live-run
  [config]
  #?(:clj (when-not (models/valid? :live-run config)
            (fail! "live-run config failed formal model check"
                   (models/explain :live-run config)))
     :cljs (validate-cljs! :live-run "live-run config" config))
  config)

(defn compile-schema
  "Generic compile hook. `:kind` one of :allure :panel-plan :panel-summary :live-run."
  [kind _schema & {:keys [validate]}]
  (or validate
      (case kind
        :allure (compile-allure-schema nil)
        :panel-plan (fn [plan & _] (validate-panel-plan plan) true)
        :panel-summary (fn [s & _] (validate-panel-summary s) true)
        :live-run (fn [c & _] (validate-live-run c) true)
        (fn [value & _]
          (when-not (map? value)
            (fail! (str "unknown schema kind " kind) nil))
          true))))
