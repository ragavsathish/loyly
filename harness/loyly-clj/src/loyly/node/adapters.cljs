(ns loyly.node.adapters
  "Thin ClojureScript Node adapter dispatcher and async hook factories (.cljs).

  Routes minimal skill-adapter actions (candidate, decide, evidence, panel)
  through shared .cljc loyly.adapters, and Pi durable actions through
  loyly.node.pi-backend."
  (:require [loyly.adapters :as adapters]
            [loyly.hjson :as hjson]
            [loyly.node.pi-backend :as pi]
            [loyly.node.runtime :as rt]
            [loyly.platform :as plat]
            [promesa.core :as p]))

(defn catalog
  "Closed description of the cycle driver and minimal skill-adapter surface."
  []
  {:schema "loyly.cycle-drivers.v1"
   :backend "loyly-clj"
   :runtime "cljc+cljs-node"
   :drivers
   [{:id "pi"
     :kind "durable-live"
     :backend "loyly-clj"
     :extension "harness/pi-durable/pi-extension.ts"
     :cljc-actions ["--check"]
     :cljs-node-actions ["--run" "panel-reassess" "worker" "builder-host" "export-replay" "render-allure" "blind-review"]
     :actions pi/PI-ACTIONS
     :usage "loyly-clj cycle pi --check <live-run.json>
  loyly-clj cycle pi --run <live-run.json>
  loyly-clj panel-reassess --check|--run <reassess.json>"}
    {:id "adapter"
     :kind "skill-adapter"
     :skill "skills/loyly-cycle/SKILL.md"
     :backend "loyly-clj"
     :cljc-actions adapters/ACTIONS
     :cljs-node-actions []
     :actions adapters/ACTIONS
     :usage "loyly-clj adapter candidate|decide|evidence|panel <input.json>"}]})

(defn invoke-adapter-cljc!
  "Run a minimal skill-adapter action directly in Node via shared .cljc loyly.adapters."
  [{:keys [action input]}]
  (when-not (plat/regular-file? input)
    (rt/die! (str "missing input JSON: " input)))
  (p/resolved
   (try
     (let [report (adapters/dispatch action (plat/absolutize input))]
       (println (hjson/compact-json report))
       0)
     (catch :default e
       (plat/err (str (or (ex-message e) (str e)) "\n"))
       1))))

(defn invoke-driver!
  "Dispatch to pi|adapter asynchronously. Returns a Promise of exit code."
  [{:keys [driver action args root]}]
  (let [repo (rt/resolve-repo root)]
    (case (keyword driver)
      :pi
      (let [[contract] args]
        (when-not contract
          (rt/die! "usage: cycle pi --check|--run <live-run.json>"))
        (pi/invoke-pi! {:repo repo :action action :contract contract}))

      :adapter
      (let [[input] args]
        (when-not input
          (rt/die! "usage: adapter candidate|decide|evidence|panel <input.json>"))
        (invoke-adapter-cljc! {:action action :input input}))

      (rt/die! (str "unknown driver: " driver " (expected pi|adapter)")))))

;; ---------------------------------------------------------------- async Node hook factories

(defn make-http-fetch-fn
  "Async HTTP hook for blind-probe / network steps using Node 22 fetch."
  []
  (fn [req]
    (rt/fetch-json req)))

(defn make-allure-cli-fn
  "Async Allure CLI hook for loyly.panel-compile."
  [repo]
  (let [pi-durable (plat/path repo "harness" "pi-durable")
        allure-bin (plat/path pi-durable "node_modules" ".bin" "allure")
        config (plat/path pi-durable "allurerc.mjs")]
    (fn [{:keys [results-dir report-dir cwd]}]
      (rt/spawn-async [allure-bin "generate" results-dir "--config" config "-o" report-dir "--clean"]
                      {:cwd (or cwd pi-durable)}))))

(defn make-spawn-hook
  "Async subprocess hook for gate-adapter / builder-adapter / panel-vm."
  []
  (fn [{:keys [cmd cwd env stdio]}]
    (rt/spawn-async cmd {:cwd cwd :env env :stdio (or stdio :pipe)})))
