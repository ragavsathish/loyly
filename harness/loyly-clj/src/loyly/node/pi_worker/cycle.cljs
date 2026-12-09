(ns loyly.node.pi-worker.cycle
  "Durable Pi cycle orchestrator task phases for loyly.node.pi-worker."
  (:require [clojure.string :as str]
            [loyly.blind-agent :as blind-agent]
            [loyly.blind-review :as blind]
            [loyly.digest :as d]
            [loyly.grading-room :as room]
            [loyly.hjson :as hjson]
            [loyly.node.pi-worker.prepare :as prep]
            [loyly.node.pi-worker.util :as u]
            [loyly.panel-adapter :as panel-ad]
            [loyly.platform :as plat]
            [loyly.project.loyly :as loyly]
            [loyly.score :as score]
            [loyly.score-receipt :as receipt]
            [loyly.scoreboard :as board]
            [promesa.core :as p]))

(defn- schedule-retry! [{:keys [runtime audit task decision kind log-key sha-key fork-from ctx]}]
  (let [next-attempt (get decision "attempt")
        log (get decision "failureLog")
        sha (get decision "failureSha256")]
    (u/commit-with-audit!
     {:runtime runtime :audit audit :task task
      :stage "retry" :outcome "scheduled"
      :extra {:attempt next-attempt log-key log sha-key sha :fork_from fork-from}
      :next-state {:status "running"
                   :checkpoint {:phase "build" :attempt next-attempt
                                :previousFailureLog log :previousFailureSha256 sha
                                :previousFailureKind kind}}
      :ctx ctx})))

(defn- prepare-phase [{:keys [cfg scratch room-dir pi-dir repo effects audit]} task runtime ctx]
  (let [{:keys [failed audits]}
        (prep/run-prepare-steps cfg (assoc effects :scratch scratch :room-dir room-dir
                                           :pi-dir pi-dir :repo repo))]
    (.commit runtime
             (fn [tx]
               (p/let [_ (u/append-audits! audit tx task audits)]
                 (clj->js (if failed
                            (u/terminal-fail failed)
                            {:status "running" :checkpoint {:phase "build" :attempt 1}}))))
             ctx)))

(defn- build-phase [{:keys [lifecycle scratch audit]} Builder]
  (u/child-phase
   {:phase "build" :Child Builder :audit audit
    :on-spawn (fn [{:keys [attempt previousFailureLog previousFailureSha256 previousFailureKind]}]
                {:input {:attempt attempt :previousFailureLog previousFailureLog
                         :previousFailureSha256 previousFailureSha256
                         :previousFailureKind previousFailureKind}
                 :waiting-cp {:attempt attempt}})
    :on-outcome
    (fn [task runtime ctx {:keys [attempt]} outcome]
      (let [decision ((:after-build lifecycle) attempt outcome)]
        (cond
          (= "builder" (get decision "retry"))
          (schedule-retry! {:runtime runtime :audit audit :task task :decision decision
                            :kind "builder" :log-key :previous_builder_log
                            :sha-key :previous_builder_log_sha256
                            :fork-from (u/builder-receipt-path scratch attempt) :ctx ctx})
          (get decision "terminal")
          (u/commit-with-audit!
           {:runtime runtime :audit audit :task task :stage "cycle" :outcome "failed"
            :extra {:reason (get decision "reason") :attempt attempt}
            :next-state (if (get decision "exhausted")
                          {:status "terminal" :outcome {:status "completed" :result {:passed false :attempts attempt}}}
                          (u/terminal-fail "build"))
            :ctx ctx})
          :else
          (u/commit-state! runtime {:status "running"
                                    :checkpoint {:phase (get decision "phase") :attempt attempt}}
                           ctx))))}))

(defn- gate-phase [{:keys [cfg lifecycle scratch audit]} Gate]
  (u/child-phase
   {:phase "gate" :Child Gate :audit audit
    :on-spawn (fn [{:keys [attempt]}] {:input {:attempt attempt} :waiting-cp {:attempt attempt}})
    :on-outcome
    (fn [task runtime ctx {:keys [attempt]} outcome]
      (let [decision ((:after-gate lifecycle) attempt outcome)]
        (cond
          (= "gate-effect-failed" (get decision "reason"))
          (u/commit-with-audit!
           {:runtime runtime :audit audit :task task :stage "cycle" :outcome "failed"
            :extra {:reason (get decision "reason") :attempt attempt}
            :next-state (u/terminal-fail "gate") :ctx ctx})
          (= "gate" (get decision "retry"))
          (schedule-retry! {:runtime runtime :audit audit :task task :decision decision
                            :kind "gate" :log-key :previous_gate_log
                            :sha-key :previous_gate_log_sha256
                            :fork-from (when (:live cfg) (u/builder-receipt-path scratch attempt))
                            :ctx ctx})
          (get decision "terminal")
          (u/commit-with-audit!
           {:runtime runtime :audit audit :task task :stage "cycle" :outcome "failed"
            :extra {:reason (get decision "reason") :attempts attempt}
            :next-state {:status "terminal" :outcome {:status "completed" :result {:passed false :attempts attempt}}}
            :ctx ctx})
          :else
          (u/commit-state! runtime {:status "running"
                                    :checkpoint {:phase (get decision "phase") :attempt attempt
                                                 :candidateSha256 (get decision "candidateSha256")}}
                           ctx))))}))

(defn- prepare-grade-room! [{:keys [cfg scratch room-dir grading-room schema-file]} cand-sha]
  (let [{:keys [approved-checklist-sha256 source-root live grader blind-required project]} cfg]
    (if live
      (room/prepare-grading-room
       {:source-room source-root :candidate-room room-dir
        :checklist-file (plat/path scratch "checklist.json")
        :schema-file schema-file :out grading-room
        :candidate-sha256 cand-sha :checklist-sha256 approved-checklist-sha256
        :schema-sha256 (:schema-sha256 grader) :project project
        :blind-review blind-required})
      (do
        (plat/create-dirs grading-room)
        (let [ids (map #(get % "id")
                       (get (hjson/read-json (plat/read-text (plat/path scratch "checklist.json"))) "items"))]
          (plat/write-text (plat/path grading-room "checklist.txt")
                           (str (str/join "\n" ids) "\n")))))))

(defn- grade-phase [{:keys [cfg lifecycle grading-room attached-schema-sha256 effects audit] :as env} Grade]
  (let [{:keys [approved-checklist-sha256 live]} cfg]
    (u/child-phase
     {:phase "grade" :Child Grade :audit audit
      :on-spawn
      (fn [cp]
        (let [cand-sha (or (:candidateSha256 cp) ((:candidate-digest effects)))]
          {:before-commit #(prepare-grade-room! env cand-sha)
           :audit-entry ["grading-room" "prepared"
                         {:room grading-room :candidate_sha256 cand-sha
                          :checklist_sha256 approved-checklist-sha256
                          :schema_sha256 (when live attached-schema-sha256)}]
           :input {:candidateSha256 cand-sha}
           :waiting-cp {:attempt (:attempt cp) :candidateSha256 cand-sha}}))
      :on-outcome
      (fn [task runtime ctx cp outcome]
        (let [decision ((:after-grade lifecycle) outcome)]
          (if (get decision "terminal")
            (u/commit-with-audit!
             {:runtime runtime :audit audit :task task :stage "cycle" :outcome "failed"
              :extra {:reason (get decision "reason") :attempt (:attempt cp)}
              :next-state (u/terminal-fail "grade") :ctx ctx})
            (u/commit-state! runtime {:status "running"
                                      :checkpoint {:phase (get decision "phase")
                                                   :attempt (:attempt cp)
                                                   :candidateSha256 (:candidateSha256 cp)}}
                             ctx))))})))

(defn- run-blind-review-effect [{:keys [cfg scratch grading-room pi-dir repo run-id]}]
  (let [blind-agent (:blind-agent cfg)]
    (when-not blind-agent (throw (ex-info "blind review agent not configured" {})))
    (let [packet-dir (plat/path scratch "blind-agent-packet")
          _ (blind/prepare-blind-review {:grading-room grading-room :out packet-dir})
          res (blind-agent/run-blind-agent
               {:packet-dir packet-dir :grading-room grading-room
                :room (plat/path scratch "blind-agent-room")
                :instruction (plat/path pi-dir (:instruction-file blind-agent))
                :command (:command blind-agent) :image (:image blind-agent)
                :settings (:settings blind-agent) :model (:model blind-agent)
                :evidence-dir (plat/path scratch "blind-agent-evidence")
                :state-root (plat/path repo ".pi" "harness" ".state")
                :session-id (str run-id "-blind")
                :instruction-sha256 (:instruction-sha256 blind-agent)
                :command-sha256 (:command-sha256 blind-agent)
                :image-sha256 (:image-sha256 blind-agent)
                :settings-sha256 (:settings-sha256 blind-agent)
                :spawn-fn (u/spawn-sync-hook)})
          review-file (plat/path scratch "blind-agent-review.json")
          _ (hjson/spit-utf8 review-file (str (hjson/write (:review res)) "\n"))
          _ (when (:request res)
              (hjson/spit-utf8 (plat/path scratch "blind-agent-request.json")
                               (str (hjson/write (:request res)) "\n")))
          verif-dir (when (= "pass" (get (:review res) "verdict"))
                      (let [vdir (plat/path scratch "blind-agent-verification")]
                        (blind/probe-blind-answer
                         {:packet-dir packet-dir :review-file review-file
                          :grading-room grading-room :request (:request res) :out vdir})
                        vdir))
          allure-opts {:packet-dir packet-dir :review-file review-file
                       :grading-room grading-room :verification-dir verif-dir
                       :out (plat/path scratch "blind-agent-allure")}
          _ (blind/write-blind-agent-allure allure-opts)
          projected (blind/final-verdicts-from-blind-review allure-opts)]
      (hjson/spit-utf8 (plat/path scratch "final-verdicts.json")
                       (hjson/compact-json (:verdicts projected)))
      {:res res :projected projected})))

(defn- blind-review-phase [{:keys [cfg lifecycle scratch audit] :as env} task runtime ctx]
  (let [cp (u/task-cp task)
        blind-agent (:blind-agent cfg)
        err-log (plat/path scratch "blind-review-error.log")]
    (p/let [{:keys [res projected reason]} (u/guarded-effect err-log #(run-blind-review-effect env))]
      (let [ok? (some? projected)
            decision ((:after-blind-review lifecycle) ok?)]
        (u/commit-with-audit!
         {:runtime runtime :audit audit :task task
          :stage "blind-review" :outcome (if ok? "completed" "failed")
          :extra {:item loyly/BLIND_ITEM_ID :model (:model blind-agent)
                  :verdict (get-in res [:review "verdict"])
                  :raw_allure_sha256 (:raw-allure-sha256 projected)
                  :review_sha256 (:review-sha256 projected)
                  :agent_launch_receipt_sha256 (get-in res [:review "launch_receipt_sha256"])
                  :reconciled (boolean (:reconciled res))
                  :reason_code (when reason "blind-review-effect")}
          :next-state (if (get decision "terminal")
                        (u/terminal-fail "blind-review")
                        {:status "running"
                         :checkpoint {:phase (get decision "phase") :attempt (:attempt cp)
                                      :candidateSha256 (:candidateSha256 cp)}})
          :ctx ctx})))))

(defn- score-next-state [decision cp cand-sha verified]
  (cond
    (get decision "terminal") (u/terminal-fail "score")
    (= "panel" (get decision "phase"))
    {:status "running"
     :checkpoint {:phase "panel" :attempt (:attempt cp)
                  :candidateSha256 cand-sha :score (:score verified)}}
    :else
    {:status "terminal"
     :outcome {:status "completed"
               :result {:passed true :attempt (:attempt cp) :score (:score verified)}}}))

(defn- ensure-instrument-clone! [instrument source-root repo command]
  (when-not (plat/exists? instrument)
    (let [r (command "instrument-clone" "git"
                     ["clone" "-q" "--depth" "1" (str "file://" source-root) instrument]
                     :cwd repo)]
      (when-not (zero? (:code r)) (throw (ex-info "instrument clone failed" r))))))

(defn- run-score-and-board! [{:keys [scratch source-root instrument score-cycle verdicts-file cand-sha measure-log]}]
  (let [cycle-dir (plat/path instrument "harness" "cycles" score-cycle)]
    (plat/create-dirs cycle-dir)
    (plat/copy (plat/path scratch "checklist.json") (plat/path cycle-dir "checklist.json"))
    (receipt/bind-score-input
     {:scratch scratch :source-root source-root :instrument instrument
      :candidate-sha256 cand-sha :verdicts-file verdicts-file :score-cycle score-cycle})
    (let [scored (measure-log "score" #(score/score-cycle {:root instrument :cycle score-cycle
                                                           :verdicts-path verdicts-file}))
          verified (when (zero? (:code scored))
                     (receipt/verify-scored-cycle {:scratch scratch :instrument instrument
                                                   :verdicts-file verdicts-file :cycle score-cycle}))
          board-res (when verified
                      (measure-log "scoreboard"
                                   #(let [res (board/report {:root instrument :cycle score-cycle})]
                                      {:stdout (:text res) :stderr ""})))]
      {:scored scored :verified verified :board-res board-res
       :ok? (boolean (and verified board-res (zero? (:code board-res))))})))

(defn- score-phase [{:keys [cfg lifecycle scratch instrument repo score-cycle effects audit]} task runtime ctx]
  (let [cp (u/task-cp task)
        cand-sha (:candidateSha256 cp)
        {:keys [source-root live blind-required]} cfg
        verdicts-file (plat/path scratch (if (and live blind-required) "final-verdicts.json" "verdicts.json"))
        _ (ensure-instrument-clone! instrument source-root repo (:command effects))
        {:keys [scored verified board-res ok?]}
        (run-score-and-board! {:scratch scratch :source-root source-root :instrument instrument
                               :score-cycle score-cycle :verdicts-file verdicts-file
                               :cand-sha cand-sha :measure-log (:measure-log effects)})
        decision ((:after-score lifecycle) ok?)
        audits (cond-> [["score" (if ok? "filed" "failed")
                         {:score (:score verified)
                          :score_file_sha256 (:score-sha256 verified)
                          :score_input_sha256 (d/file-sha256 (plat/path scratch "score-input.json"))
                          :log_sha256 (:sha256 scored)}]]
                 ok? (conj ["scoreboard" "written" {:log_sha256 (:sha256 board-res)}])
                 (and (not (get decision "terminal")) (not= "panel" (get decision "phase")))
                 (conj ["cycle" "measured" {:attempt (:attempt cp) :score (:score verified)}]))]
    (.commit runtime
             (fn [tx]
               (p/let [_ (u/append-audits! audit tx task audits)]
                 (clj->js (score-next-state decision cp cand-sha verified))))
             ctx)))

(defn- commit-panel-report! [{:keys [env task runtime ctx cp outcome]}]
  (let [{:keys [cfg lifecycle scratch pi-dir audit allure-cli-fn read-audit-rows-fn]} env
        panel (:panel cfg)
        spec-dir (plat/path scratch "panel-vm"
                            (str "attempt-" (plat/pad-left-zero (get-in outcome ["result" "attempt"]) 2)))]
    (p/let [rows (read-audit-rows-fn scratch)]
      (let [rep (panel-ad/run-durable-panel-report
                 {:scratch scratch :specialists spec-dir
                  :plan-file (plat/path pi-dir (:plan-file panel))
                  :pi-durable pi-dir :allure-cli-fn allure-cli-fn
                  :audit-rows-fn (constantly rows)})
            panel-outcome (get-in rep [:summary "panel_outcome"])
            ok? (= "ready-for-review" panel-outcome)
            decision ((:after-panel lifecycle) ok?)
            audits (cond-> [["panel-report" (if ok? "ready" "failed")
                             {:panel_outcome panel-outcome
                              :panel_manifest_sha256 (d/file-sha256 (plat/path (:out rep) "panel-manifest.json"))
                              :attempt (:attempt rep)}]]
                     (not (get decision "terminal"))
                     (conj ["cycle" "measured" {:attempt (:attempt cp) :score (:score cp)}]))]
        (.commit runtime
                 (fn [tx]
                   (p/let [_ (u/append-audits! audit tx task audits)]
                     (clj->js
                      (if (get decision "terminal")
                        (u/terminal-fail "panel")
                        {:status "terminal"
                         :outcome {:status "completed"
                                   :result {:passed true :attempt (:attempt cp)
                                            :score (:score cp) :panelOutcome panel-outcome}}}))))
                 ctx)))))

(defn- panel-phase [{:keys [audit] :as env} Panel]
  (u/child-phase
   {:phase "panel" :Child Panel :audit audit
    :on-spawn (fn [cp]
                {:input {:candidateSha256 (:candidateSha256 cp)}
                 :waiting-cp {:attempt (:attempt cp) :candidateSha256 (:candidateSha256 cp)
                              :score (:score cp)}})
    :on-outcome (fn [task runtime ctx cp outcome]
                  (if (= "completed" (get outcome "status"))
                    (commit-panel-report! {:env env :task task :runtime runtime :ctx ctx :cp cp :outcome outcome})
                    (u/commit-with-audit!
                     {:runtime runtime :audit audit :task task :stage "cycle" :outcome "failed"
                      :extra {:reason "panel-effect" :attempt (:attempt cp)}
                      :next-state (u/terminal-fail "panel") :ctx ctx})))}))

(defn build-cycle-task [env {:keys [Builder Gate Grade Panel]}]
  #js {:name "loyly.proto.cycle"
       :initial (fn [] #js {:phase "prepare"})
       :phases
       #js {"prepare" (fn [task runtime ctx] (prepare-phase env task runtime ctx))
            "build" (build-phase env Builder)
            "gate" (gate-phase env Gate)
            "grade" (grade-phase env Grade)
            "blind-review" (fn [task runtime ctx] (blind-review-phase env task runtime ctx))
            "score" (fn [task runtime ctx] (score-phase env task runtime ctx))
            "panel" (panel-phase env Panel)}})
