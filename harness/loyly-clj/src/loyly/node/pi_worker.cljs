(ns loyly.node.pi-worker
  "ClojureScript Node durable Pi cycle worker (.cljs).

  Executes all cycle domain logic through shared .cljc core modules and
  delegates ONLY the @earendil-works/pi-durable SDK boundary (Harness,
  defineTask, defineEntry, defineExtension, SQLite store) to the minimal
  harness/pi-durable/pi-extension.ts shim."
  (:require [loyly.cycle-core :as life]
            [loyly.cycle-effects :as fx]
            [loyly.digest :as d]
            [loyly.grading-room :as room]
            [loyly.node.pi-worker.builder :as builder-task]
            [loyly.node.pi-worker.cycle :as cycle-task]
            [loyly.node.pi-worker.tasks :as child-tasks]
            [loyly.node.runtime :as rt]
            [loyly.platform :as plat]
            [loyly.worker-config :as wcfg]
            [promesa.core :as p]))

(defn build-cycle-input [cfg run-id score-cycle env-map]
  (let [{:keys [approved-commit approved-checklist-sha256 mode builder grader
                grader-shard-count blind-agent blind-required project panel
                approved-source-repo live]} cfg]
    (cond-> {:runId run-id :approvedCommit approved-commit
             :approvedChecklistSha256 approved-checklist-sha256
             :mode mode :builder builder :grader grader
             :blindAgent blind-agent :panel panel
             :graderShardCount (when live grader-shard-count)}
      (get env-map "LOYLY_SOURCE_REPO") (assoc :approvedSourceRepo approved-source-repo)
      (not= score-cycle "02") (assoc :scoreCycle score-cycle)
      (get env-map "HARNESS_PROJECT_ID") (assoc :project project)
      (and live (not blind-required)) (assoc :blindRequired false))))

(defn- validate-run-ids! [run-id score-cycle]
  (when-not (re-matches #"[A-Za-z0-9._-]+" run-id)
    (rt/die! "LOYLY_RUN_ID contains unsafe characters"))
  (when-not (re-matches #"\d\d" score-cycle)
    (rt/die! "LOYLY_SCORE_CYCLE must be two digits")))

(defn- build-tasks-map [base-shared helpers]
  (let [shared (assoc base-shared :audit (.-audit helpers))]
    #js {:builder (builder-task/build-builder-task shared)
         :gate (child-tasks/build-gate-task shared)
         :grade (child-tasks/build-grade-task shared)
         :panel (child-tasks/build-panel-task shared)
         :cycle (fn [refs]
                  (cycle-task/build-cycle-task
                   shared
                   {:Builder (.-Builder refs) :Gate (.-Gate refs)
                    :Grade (.-Grade refs) :Panel (.-Panel refs)}))}))

(defn- worker-exit-code [live? outcome]
  (let [completed? (= "completed" (get outcome "status"))
        passed? (or (not live?) (= true (get-in outcome ["result" "passed"])))]
    (if (and completed? passed?) 0 1)))

(defn- build-cycle-env [repo scratch mode env-map]
  (let [pi-dir (plat/path repo "harness" "pi-durable")
        run-id (or (get env-map "LOYLY_RUN_ID") "prototype-cycle-1")
        score-cycle (or (get env-map "LOYLY_SCORE_CYCLE") "02")
        _ (validate-run-ids! run-id score-cycle)
        cfg (wcfg/parse-worker-config repo scratch mode env-map)
        room-dir (plat/path scratch "fenced-room")
        schema-file (plat/path pi-dir "allure-lifecycle-result.schema.json")]
    (plat/create-dirs scratch)
    {:cfg cfg :pi-dir pi-dir :run-id run-id :score-cycle score-cycle
     :room-dir room-dir :schema-file schema-file
     :lifecycle (life/create-lifecycle
                 :blind-review? (boolean (and (:live cfg) (:blind-required cfg)))
                 :panel? (boolean (and (:live cfg) (:panel cfg))))
     :effects (fx/create-cycle-effects
               {:root repo :scratch scratch :room room-dir :cut (:cut cfg)
                :source-root (:source-root cfg)
                :approved-source-repo (:approved-source-repo cfg)
                :approved-commit (:approved-commit cfg)
                :digest-candidate room/candidate-digest :environment env-map})}))

(defn run-worker!
  "Execute the Pi durable cycle worker via .cljc core + minimal pi-extension.ts."
  [{:keys [repo scratch mode env gondolin-fn allure-cli-fn]}]
  (let [repo (rt/resolve-repo repo)
        env-map (or env (plat/getenv))
        scratch (plat/absolutize (or scratch (plat/path repo "harness" "pi-durable" "scratch")))
        {:keys [cfg pi-dir run-id score-cycle room-dir schema-file lifecycle effects]}
        (build-cycle-env repo scratch mode env-map)]
    (p/let [ext (rt/import-esm (plat/path pi-dir "pi-extension.ts"))
            read-audit-rows-fn (fn [dir]
                                 (p/let [rows ((.-readAuditRows ext) (plat/absolutize dir))]
                                   (js->clj rows)))
            base-shared {:cfg cfg :lifecycle lifecycle :scratch scratch :room-dir room-dir
                         :grading-room (plat/path scratch "grading-room")
                         :instrument (plat/path scratch "instrument")
                         :pi-dir pi-dir :repo repo :run-id run-id :score-cycle score-cycle
                         :builder-store (plat/path scratch "builder-lineage" "session.sqlite")
                         :schema-file schema-file
                         :attached-schema-sha256 (d/file-sha256 schema-file)
                         :effects effects :gondolin-fn gondolin-fn
                         :allure-cli-fn allure-cli-fn :read-audit-rows-fn read-audit-rows-fn}
            res ((.-runDurableCycle ext)
                 #js {:storePath (plat/path scratch "cycle.PROTOTYPE.sqlite")
                      :scratch scratch :runId run-id :mode (:mode cfg)
                      :cycleInput (clj->js (build-cycle-input cfg run-id score-cycle env-map))
                      :buildTasks #(build-tasks-map base-shared %)})]
      (worker-exit-code (:live cfg) (get-in (js->clj (.-final res)) ["state" "outcome"])))))
