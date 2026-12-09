(ns loyly.node.pi-worker.builder
  "Durable Pi builder child task definition for loyly.node.pi-worker."
  (:require [loyly.builder-adapter :as builder-ad]
            [loyly.continuation :as cont]
            [loyly.digest :as d]
            [loyly.node.pi-worker.util :as u]
            [loyly.platform :as plat]
            [promesa.core :as p]))

(defn- make-builder-req [{:keys [cfg scratch room-dir repo run-id builder-store]} attempt instr extra]
  (let [builder (:builder cfg)]
    (merge {:command (:command builder)
            :room room-dir
            :instruction instr
            :image (:image builder)
            :evidence-dir (plat/path scratch (str "builder-" attempt "-evidence"))
            :session-id (str run-id "-attempt-" attempt)
            :model (:model builder)
            :state-root (plat/path repo ".pi" "harness" ".state")
            :store-path builder-store
            :parent-conversation-receipt
            (when (> attempt 1) (u/builder-receipt-path scratch (dec attempt)))}
           extra)))

(defn- announce-phase [{:keys [cfg audit]} task runtime ctx]
  (let [{:keys [live builder]} cfg
        {:keys [attempt previousFailureKind previousFailureSha256]} (u/task-input task)]
    (u/commit-with-audit!
     {:runtime runtime :audit audit :task task
      :stage (if (= 1 attempt) "build" "repair") :outcome "started"
      :extra {:attempt attempt
              :session_id (str "builder-" attempt)
              :fixture (or (not live) (u/fixture-model? builder))
              :model (:model builder)
              :previous_failure_kind previousFailureKind
              :previous_failure_log_sha256 previousFailureSha256}
      :next-state (if live
                    {:status "running" :checkpoint {:phase "materialize"}}
                    {:status "sleeping" :until (+ (plat/now-ms) 1200)
                     :checkpoint {:phase "materialize"}})
      :ctx ctx})))

(defn- materialize-fixture! [{:keys [env task runtime ctx attempt]}]
  (let [{:keys [cfg room-dir pi-dir audit]} env
        target (plat/path room-dir "impl")
        red? (or (= (:mode cfg) "three-red") (= 1 attempt))]
    (plat/delete-tree target)
    (plat/create-dirs (plat/parent target))
    (plat/copy-tree (plat/path pi-dir "fixture" "legacy-app") target)
    (when red?
      (plat/write-text (plat/path target "test.sh")
                       "#!/bin/sh\necho 'fixture red suite'\nexit 1\n")
      (plat/set-executable! (plat/path target "test.sh")))
    (.commit runtime
             (fn [tx]
               (p/let [_ (u/append-audits!
                          audit tx task
                          [["builder-continuation" "completed"
                            {:attempt attempt :session_id (str "builder-" attempt)
                             :remaining_uncarried 0 :fixture true}]
                           [(if (= 1 attempt) "build" "repair") "completed"
                            {:attempt attempt
                             :candidate_digest (d/file-sha256 (plat/path target "test.sh"))
                             :fixture true}]])]
                 #js {:status "terminal"
                      :outcome #js {:status "completed" :result #js {:red red?}}}))
             ctx)))

(defn- run-live-materialize [{:keys [cfg scratch room-dir builder-store effects] :as env}
                             attempt input base-instr]
  (let [builder (:builder cfg)
        {:keys [candidate-digest verify-builder-scope clear-builder-test-artifacts]} effects]
    (u/check-digests!
     [[(d/file-sha256 base-instr) (:instruction-sha256 builder)]
      [(d/file-sha256 (:command builder)) (:command-sha256 builder)]
      [(d/file-sha256 (plat/path (:image builder) "manifest.json")) (:image-sha256 builder)]]
     "builder inputs changed after render")
    (let [instr (u/resolve-builder-instruction! scratch base-instr attempt input)]
      (p/let [r (u/run-builder-async! (make-builder-req env attempt instr nil))]
        (u/verify-builder-result!
         {:r r :room-dir room-dir :scratch scratch :builder-store builder-store
          :attempt attempt :verify-scope verify-builder-scope
          :clear-artifacts clear-builder-test-artifacts
          :exit-prefix "builder host exited "
          :missing-msg "builder did not leave both legacy app entrypoints"
          :extra-err {:instruction instr}})
        {:digest (candidate-digest) :reconciled (:reconciled r) :instruction instr}))))

(defn- materialize-audit-extra [{:keys [attempt session-id digest instruction reconciled reason err-log retryable builder scratch]}]
  (merge {:attempt attempt :session_id session-id :candidate_digest digest
          :instruction_sha256 (when (and instruction (plat/exists? instruction))
                                (d/file-sha256 instruction))
          :reconciled (boolean reconciled)
          :reason_code (when reason "builder-effect-or-scope")
          :failure_log (when reason err-log)
          :failure_log_sha256 (when reason (d/file-sha256 err-log))
          :retryable (boolean retryable)
          :fixture (u/fixture-model? builder)}
         (u/builder-lineage scratch attempt)))

(defn- materialize-live! [{:keys [env task runtime ctx input]}]
  (let [{:keys [cfg scratch run-id audit]} env
        {:keys [attempt]} input
        builder (:builder cfg)
        session-id (str run-id "-attempt-" attempt)
        base-instr (plat/path scratch "prompt.txt")
        err-log (plat/path scratch (str "builder-" attempt "-error.log"))]
    (p/let [{:keys [digest reason retryable reconciled instruction]}
            (u/guarded-effect
             err-log
             #(run-live-materialize env attempt input base-instr)
             (fn [data]
               {:retryable (boolean (:retryable data))
                :reconciled (boolean (:reconciled data))
                :instruction (or (:instruction data) base-instr)}))]
      (u/commit-with-audit!
       {:runtime runtime :audit audit :task task
        :stage (if (= 1 attempt) "build" "repair")
        :outcome (if digest "completed" "failed")
        :extra (materialize-audit-extra
                {:attempt attempt :session-id session-id :digest digest :instruction instruction
                 :reconciled reconciled :reason reason :err-log err-log :retryable retryable
                 :builder builder :scratch scratch})
        :next-state (if digest
                      {:status "running"
                       :checkpoint {:phase "maybe-continue" :continuation 0 :candidateDigest digest}}
                      {:status "terminal"
                       :outcome (u/legacy-failure "build"
                                                  {:retryable (boolean retryable)
                                                   :failureLog err-log
                                                   :failureSha256 (d/file-sha256 err-log)})})
        :ctx ctx}))))

(defn- assert-candidate-unchanged! [verify-builder-scope candidate-digest expected]
  (verify-builder-scope true)
  (when-not (= (candidate-digest) expected)
    (throw (ex-info "candidate changed between builder turns" {}))))

(defn- maybe-continue-phase [{:keys [cfg scratch room-dir run-id effects audit]} task runtime ctx]
  (let [builder (:builder cfg)
        {:keys [candidate-digest verify-builder-scope]} effects
        {:keys [continuation candidateDigest]} (u/task-cp task)
        {:keys [attempt]} (u/task-input task)
        _ (assert-candidate-unchanged! verify-builder-scope candidate-digest candidateDigest)
        ids (cont/selected-uncarried room-dir (plat/path scratch "checklist.json"))]
    (if (or (empty? ids) (>= continuation cont/MAX_CONTINUATIONS))
      (u/commit-with-audit!
       {:runtime runtime :audit audit :task task
        :stage "builder-continuation" :outcome "stopped"
        :extra {:attempt attempt :session_id (str run-id "-attempt-" attempt)
                :continuations continuation :remaining_uncarried ids
                :reason (if (seq ids) "limit" "all-carried")
                :fixture (u/fixture-model? builder)}
        :next-state {:status "terminal"
                     :outcome {:status "completed"
                               :result {:candidateDigest candidateDigest
                                        :continuations continuation
                                        :remainingUncarried ids}}}
        :ctx ctx})
      (let [next-c (inc continuation)]
        (u/commit-with-audit!
         {:runtime runtime :audit audit :task task
          :stage "builder-continuation" :outcome "scheduled"
          :extra {:attempt attempt :continuation next-c :continued_ids ids
                  :candidate_before candidateDigest :fixture (u/fixture-model? builder)}
          :next-state {:status "running"
                       :checkpoint {:phase "continue" :continuation next-c
                                    :candidateDigest candidateDigest :ids ids}}
          :ctx ctx})))))

(defn- ensure-continuation-instruction! [instr ids]
  (let [prompt (cont/continuation-prompt ids)]
    (when-not (plat/exists? instr) (plat/write-text instr prompt))
    (when-not (= (plat/read-text instr) prompt)
      (throw (ex-info "continuation instruction changed after scheduling" {})))))

(defn- run-live-continuation [{:keys [cfg scratch room-dir builder-store effects] :as env}
                              {:keys [attempt session-id request-id instr ev-dir candidateDigest ids]}]
  (let [builder (:builder cfg)
        {:keys [candidate-digest verify-builder-scope clear-builder-test-artifacts]} effects
        drifted? (or (not= (candidate-digest) candidateDigest)
                     (not= (cont/selected-uncarried room-dir (plat/path scratch "checklist.json")) ids))]
    (verify-builder-scope true)
    (when (and (not (builder-ad/has-builder-launch? ev-dir session-id request-id)) drifted?)
      (throw (ex-info "candidate or uncarried list changed before continuation" {})))
    (ensure-continuation-instruction! instr ids)
    (u/check-digests!
     [[(d/file-sha256 (:command builder)) (:command-sha256 builder)]
      [(d/file-sha256 (plat/path (:image builder) "manifest.json")) (:image-sha256 builder)]]
     "builder command or image changed before continuation")
    (p/let [r (u/run-builder-async!
               (make-builder-req env attempt instr
                                 {:request-id request-id
                                  :prompt "Continue this same builder session now."}))]
      (u/verify-builder-result!
       {:r r :room-dir room-dir :scratch scratch :builder-store builder-store
        :attempt attempt :verify-scope verify-builder-scope
        :clear-artifacts clear-builder-test-artifacts
        :exit-prefix "builder continuation exited "
        :missing-msg "builder continuation removed a legacy app entrypoint"})
      {:digest (candidate-digest) :reconciled (:reconciled r)})))

(defn- continuation-next-state [{:keys [digest candidateDigest continuation remaining retryable err-log]}]
  (cond
    (nil? digest)
    {:status "terminal"
     :outcome (u/legacy-failure "continuation"
                                {:retryable (boolean retryable)
                                 :failureLog err-log
                                 :failureSha256 (d/file-sha256 err-log)})}
    (= digest candidateDigest)
    {:status "terminal"
     :outcome {:status "completed"
               :result {:candidateDigest digest :continuations continuation
                        :remainingUncarried remaining}}}
    :else
    {:status "running"
     :checkpoint {:phase "maybe-continue" :continuation continuation
                  :candidateDigest digest}}))

(defn- continuation-audit-extra [{:keys [attempt continuation session-id request-id ids candidateDigest
                                         digest instr reconciled remaining reason err-log retryable builder scratch]}]
  (merge {:attempt attempt :continuation continuation :session_id session-id
          :request_id request-id :continued_ids ids
          :candidate_before candidateDigest :candidate_after digest
          :instruction_sha256 (when (plat/exists? instr) (d/file-sha256 instr))
          :reconciled (boolean reconciled)
          :changed (when digest (not= digest candidateDigest))
          :remaining_uncarried remaining
          :reason_code (when reason "builder-continuation-effect-or-scope")
          :failure_log (when reason err-log)
          :failure_log_sha256 (when reason (d/file-sha256 err-log))
          :retryable (boolean retryable)
          :fixture (u/fixture-model? builder)}
         (u/builder-lineage scratch attempt)))

(defn- continue-phase [{:keys [cfg scratch room-dir run-id audit] :as env} task runtime ctx]
  (let [builder (:builder cfg)
        {:keys [continuation candidateDigest ids]} (u/task-cp task)
        {:keys [attempt]} (u/task-input task)
        session-id (str run-id "-attempt-" attempt)
        request-id (str session-id "-c" continuation)
        instr (plat/path scratch (str "continuation-" attempt "-" continuation ".md"))
        ev-dir (plat/path scratch (str "builder-" attempt "-evidence"))
        err-log (plat/path scratch (str "continuation-" attempt "-" continuation "-error.log"))]
    (p/let [{:keys [digest reason retryable reconciled]}
            (u/guarded-effect
             err-log
             #(run-live-continuation env {:attempt attempt :session-id session-id :request-id request-id
                                          :instr instr :ev-dir ev-dir
                                          :candidateDigest candidateDigest :ids ids})
             (fn [data] {:retryable (boolean (:retryable data))
                         :reconciled (boolean (:reconciled data))}))]
      (let [remaining (when digest (cont/selected-uncarried room-dir (plat/path scratch "checklist.json")))]
        (u/commit-with-audit!
         {:runtime runtime :audit audit :task task
          :stage "builder-continuation" :outcome (if digest "completed" "failed")
          :extra (continuation-audit-extra
                  {:attempt attempt :continuation continuation :session-id session-id
                   :request-id request-id :ids ids :candidateDigest candidateDigest
                   :digest digest :instr instr :reconciled reconciled :remaining remaining
                   :reason reason :err-log err-log :retryable retryable :builder builder :scratch scratch})
          :next-state (continuation-next-state {:digest digest :candidateDigest candidateDigest
                                                :continuation continuation :remaining remaining
                                                :retryable retryable :err-log err-log})
          :ctx ctx})))))

(defn build-builder-task [env]
  #js {:name "loyly.proto.builder"
       :initial (fn [] #js {:phase "announce"})
       :phases
       #js {"announce" (fn [task runtime ctx] (announce-phase env task runtime ctx))
            "materialize" (fn [task runtime ctx]
                            (let [input (u/task-input task)]
                              (if (:live (:cfg env))
                                (materialize-live! {:env env :task task :runtime runtime :ctx ctx :input input})
                                (materialize-fixture! {:env env :task task :runtime runtime :ctx ctx :attempt (:attempt input)}))))
            "maybe-continue" (fn [task runtime ctx] (maybe-continue-phase env task runtime ctx))
            "continue" (fn [task runtime ctx] (continue-phase env task runtime ctx))}})
