(ns loyly.node.pi-worker.tasks
  "Durable Pi gate, grade, and panel child task definitions for loyly.node.pi-worker."
  (:require [clojure.string :as str]
            [loyly.digest :as d]
            [loyly.gate-adapter :as gate-ad]
            [loyly.grader-shards :as shards]
            [loyly.grading-room :as room]
            [loyly.hjson :as hjson]
            [loyly.node.pi-worker.util :as u]
            [loyly.panel-adapter :as panel-ad]
            [loyly.platform :as plat]
            [promesa.core :as p]))

(defn build-gate-task [{:keys [scratch pi-dir effects audit]}]
  (let [{:keys [candidate-digest gate-room-for]} effects]
    #js {:name "loyly.proto.gate"
         :initial (fn [] #js {:phase "verify"})
         :phases
         #js {"verify"
              (fn [task runtime ctx]
                (let [attempt (.. task -input -attempt)
                      digest (candidate-digest)
                      r (gate-ad/run-gate {:room (gate-room-for attempt digest)
                                           :out (plat/path scratch (str "gate-" attempt "-evidence"))
                                           :candidate-sha256 digest
                                           :gate-host (plat/path pi-dir "gate-host.sh")
                                           :spawn-fn (u/spawn-sync-hook pi-dir)})]
                  (u/commit-with-audit!
                   {:runtime runtime :audit audit :task task
                    :stage "gate" :outcome (if (:passed r) "passed" "failed")
                    :extra {:attempt attempt :gate_log (:log r) :gate_log_sha256 (:log-sha256 r)
                            :exit (:exit r) :candidate_digest digest :reconciled (:reconciled r)}
                    :next-state {:status "terminal"
                                 :outcome {:status "completed"
                                           :result {:passed (:passed r) :log (:log r)
                                                    :logSha256 (:log-sha256 r) :candidateSha256 digest}}}
                    :ctx ctx})))}}))

(defn- grade-fixture! [{:keys [scratch grading-room audit]} task runtime ctx]
  (let [selected (->> (str/split-lines (str/trim (plat/read-text (plat/path grading-room "checklist.txt"))))
                      (remove str/blank?))
        verdicts (mapv (fn [id]
                         (array-map "id" id
                                    "verdict" (if (= id "01-010") "fail" "pass")
                                    "evidence" (str "prototype fixture grader observed " id)))
                       selected)
        vfile (plat/path scratch "verdicts.json")]
    (hjson/spit-utf8 vfile (hjson/compact-json verdicts))
    (u/commit-with-audit!
     {:runtime runtime :audit audit :task task
      :stage "grade" :outcome "completed"
      :extra {:fixture true :item_count (count verdicts)
              :fail_count (count (filter #(= "fail" (get % "verdict")) verdicts))
              :verdicts_sha256 (d/file-sha256 vfile)}
      :next-state {:status "terminal" :outcome {:status "completed" :result {:count (count verdicts)}}}
      :ctx ctx})))

(defn- launch-grader-shard [{:keys [grader instr scratch run-id repo]} shard]
  (-> (u/run-builder-async!
       {:command (:command grader) :room (:out shard) :instruction instr
        :image (:image grader) :evidence-dir (plat/path scratch "grader-evidence" (:id shard))
        :session-id (str run-id "-grade-" (:id shard)) :model (:model grader)
        :state-root (plat/path repo ".pi" "harness" ".state")
        :pi-settings (:settings grader)
        :prompt "Grade your selected checklist scope now, as the attached instruction says."
        :room-label (str "the " (:id shard) " grading room")
        :image-additions-path "/workspace/work/image-additions.txt"
        :readonly-inputs true
        :bash-timeout-floor-seconds 300
        :bash-timeout-ceiling-seconds 300})
      (p/then (fn [v] {:ok true :value v :shard shard}))
      (p/catch (fn [e] {:ok false :reason (str e) :shard shard}))))

(defn- shard-failure-message [{:keys [ok value reason shard]}]
  (cond
    (not ok) (str (:id shard) ": " reason)
    (not (zero? (:exit value))) (str (:id shard) ": exit " (:exit value))))

(defn- check! [ok? msg]
  (when-not ok? (throw (ex-info msg {}))))

(defn- run-live-grade [{:keys [cfg scratch room-dir grading-room pi-dir repo run-id
                               schema-file attached-schema-sha256]} cand-sha]
  (let [{:keys [grader grader-shard-count project blind-required]} cfg
        instr (plat/path pi-dir (:instruction-file grader))
        verify-room! #(room/verify-grading-room
                       {:out grading-room :candidate-sha256 cand-sha
                        :checklist-sha256 (:approved-checklist-sha256 cfg)
                        :schema-sha256 (:schema-sha256 grader)
                        :project project :blind-review blind-required})]
    (check! grader "independent grader not configured")
    (u/check-digests!
     [[(d/file-sha256 instr) (:instruction-sha256 grader)]
      [(d/file-sha256 (:command grader)) (:command-sha256 grader)]
      [(d/file-sha256 (plat/path (:image grader) "manifest.json")) (:image-sha256 grader)]
      [(d/file-sha256 (:settings grader)) (:settings-sha256 grader)]
      [attached-schema-sha256 (:schema-sha256 grader)]]
     "grader instruction, command, image, settings or schema differs from approved digest")
    (verify-room!)
    (let [sh (shards/prepare-shards
              {:grading-room grading-room :source-room room-dir :scratch scratch
               :schema-file schema-file :candidate-sha256 cand-sha
               :schema-sha256 (:schema-sha256 grader) :count grader-shard-count
               :project project :blind-review blind-required})]
      (p/let [launches (p/all (mapv #(launch-grader-shard {:grader grader :instr instr :scratch scratch
                                                           :run-id run-id :repo repo} %) sh))]
        (let [failures (keep shard-failure-message launches)]
          (check! (empty? failures) (str "grader shards failed: " (str/join "; " failures))))
        (verify-room!)
        (let [judged (shards/combine-shards {:grading-room grading-room :shards sh
                                             :candidate-sha256 cand-sha
                                             :schema-sha256 (:schema-sha256 grader)})]
          (hjson/spit-utf8 (plat/path scratch "verdicts.json") (hjson/compact-json (:verdicts judged)))
          (plat/copy (plat/path grading-room "work" "surprises.json") (plat/path scratch "surprises.json"))
          {:judged judged
           :reconciled (boolean (some #(get-in % [:value :reconciled]) launches))
           :shard-count (count sh)
           :shard-receipts (mapv (fn [shard {:keys [value]}]
                                   {:id (:id shard) :items (:items shard)
                                    :checklist_sha256 (:checklist-sha256 shard)
                                    :reconciled (:reconciled value)})
                                 sh launches)})))))

(defn- grade-audit-extra [{:keys [grader scratch judged reason reconciled shard-count shard-receipts]}]
  {:model (:model grader) :fixture (u/fixture-model? grader)
   :item_count (count (:verdicts judged)) :pass_count (or (:pass judged) 0)
   :shard_count (or shard-count 0) :shards (or shard-receipts [])
   :allure_results_sha256 (:allure-sha256 judged)
   :schema_sha256 (:schema-sha256 grader)
   :verdicts_sha256 (when judged (d/file-sha256 (plat/path scratch "verdicts.json")))
   :surprises_sha256 (when judged (d/file-sha256 (plat/path scratch "surprises.json")))
   :reconciled (boolean reconciled)
   :reason_code (when reason "grader-effect-or-verdict")})

(defn- grade-live! [{:keys [env task runtime ctx cand-sha]}]
  (let [{:keys [cfg scratch audit]} env
        grader (:grader cfg)
        err-log (plat/path scratch "grade-error.log")]
    (p/let [{:keys [judged reason reconciled shard-count shard-receipts]}
            (u/guarded-effect err-log #(run-live-grade env cand-sha))]
      (u/commit-with-audit!
       {:runtime runtime :audit audit :task task
        :stage "grade" :outcome (if judged "completed" "failed")
        :extra (grade-audit-extra {:grader grader :scratch scratch :judged judged :reason reason
                                   :reconciled reconciled :shard-count shard-count
                                   :shard-receipts shard-receipts})
        :next-state (if judged
                      {:status "terminal"
                       :outcome {:status "completed"
                                 :result {:count (count (:verdicts judged)) :pass (:pass judged)}}}
                      {:status "terminal" :outcome (u/legacy-failure "grade" {})})
        :ctx ctx}))))

(defn build-grade-task [env]
  #js {:name "loyly.proto.grade"
       :initial (fn [] #js {:phase "file"})
       :phases
       #js {"file"
            (fn [task runtime ctx]
              (if (:live (:cfg env))
                (grade-live! {:env env :task task :runtime runtime :ctx ctx :cand-sha (.. task -input -candidateSha256)})
                (grade-fixture! env task runtime ctx)))}})

(defn- run-panel-effect [{:keys [panel scratch pi-dir gondolin-fn cand-sha]}]
  (check! panel "grading panel not configured")
  (let [res (panel-ad/run-durable-panel
             {:scratch scratch :image (:image panel)
              :plan-file (plat/path pi-dir (:plan-file panel))
              :approved-plan-sha256 (:plan-sha256 panel)
              :approved-image-sha256 (:image-sha256 panel)
              :pi-durable pi-dir :gondolin-fn gondolin-fn})]
    (check! (= (get-in res [:manifest "candidate_sha256"]) cand-sha)
            "panel VM candidate differs from gated candidate")
    {:result res}))

(defn build-panel-task [{:keys [cfg scratch pi-dir gondolin-fn audit]}]
  (let [panel (:panel cfg)]
    #js {:name "loyly.proto.panel"
         :initial (fn [] #js {:phase "run"})
         :phases
         #js {"run"
              (fn [task runtime ctx]
                (let [cand-sha (.. task -input -candidateSha256)
                      err-log (plat/path scratch "panel-error.log")]
                  (p/let [{:keys [result reason]}
                          (u/guarded-effect err-log #(run-panel-effect {:panel panel :scratch scratch
                                                                        :pi-dir pi-dir :gondolin-fn gondolin-fn
                                                                        :cand-sha cand-sha}))]
                    (u/commit-with-audit!
                     {:runtime runtime :audit audit :task task
                      :stage "panel" :outcome (if result "completed" "failed")
                      :extra {:candidate_sha256 cand-sha :plan_sha256 (:plan-sha256 panel)
                              :image_sha256 (:image-sha256 panel)
                              :manifest_sha256 (when result (d/file-sha256 (plat/path (:out result) "manifest.json")))
                              :attempt (:attempt result)
                              :workers (mapv (fn [row] {:id (get row "id") :status (get row "status")})
                                             (or (get-in result [:manifest "producers"]) []))
                              :reconciled (boolean (:reconciled result))
                              :reason_code (when reason "panel-vm-effect")}
                      :next-state (if result
                                    {:status "terminal" :outcome {:status "completed" :result {:attempt (:attempt result)}}}
                                    {:status "terminal" :outcome (u/legacy-failure "panel" {})})
                      :ctx ctx}))))}}))
