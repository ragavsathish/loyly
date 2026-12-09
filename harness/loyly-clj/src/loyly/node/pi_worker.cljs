(ns loyly.node.pi-worker
  "ClojureScript Node durable Pi cycle worker (.cljs).

  Executes all cycle domain logic through shared .cljc core modules and
  delegates ONLY the @earendil-works/pi-durable SDK boundary (Harness,
  defineTask, defineEntry, defineExtension, SQLite store) to the minimal
  harness/pi-durable/pi-extension.ts shim."
  (:require [clojure.string :as str]
            [loyly.blind-agent :as blind-agent]
            [loyly.blind-review :as blind]
            [loyly.builder-adapter :as builder-ad]
            [loyly.continuation :as cont]
            [loyly.cycle-core :as life]
            [loyly.cycle-effects :as fx]
            [loyly.digest :as d]
            [loyly.gate-adapter :as gate-ad]
            [loyly.gen-checklist :as checklist]
            [loyly.grader-shards :as shards]
            [loyly.grading-room :as room]
            [loyly.hjson :as hjson]
            [loyly.node.runtime :as rt]
            [loyly.panel-adapter :as panel-ad]
            [loyly.platform :as plat]
            [loyly.project.loyly :as loyly]
            [loyly.score :as score]
            [loyly.score-receipt :as receipt]
            [loyly.scoreboard :as board]
            [loyly.worker-config :as wcfg]
            [promesa.core :as p]))

;; ---- Combinators & shared helpers ------------------------------------------

(defn- task-cp [task]
  (js->clj (.. task -state -checkpoint) :keywordize-keys true))

(defn- task-input [task]
  (js->clj (.-input task) :keywordize-keys true))

(defn- fixture-model? [spec]
  (str/starts-with? (str (:model spec)) "test/"))

(defn- spawn-sync-hook
  ([] (spawn-sync-hook nil))
  ([default-dir]
   (fn [cmd opts]
     (plat/exec-sync cmd {:dir (or (:dir opts) default-dir) :env (:env opts)}))))

(defn- terminal-fail [stage]
  {:status "terminal"
   :outcome {:status "failed" :error stage}})

(defn- legacy-failure [error extra]
  (merge {:status "failed" :error error} extra))

(defn- commit-state! [runtime state ctx]
  (.commit runtime (fn [_tx] (clj->js state)) ctx))

(defn- append-audits! [audit tx task entries]
  (reduce (fn [acc [stage outcome extra]]
            (p/then acc (fn [_] (audit tx task stage outcome (clj->js (or extra {}))))))
          (p/resolved nil)
          entries))

(defn- commit-with-audit! [runtime audit task stage outcome extra next-state ctx]
  (.commit runtime
           (fn [tx]
             (p/let [_ (audit tx task stage outcome (clj->js (or extra {})))]
               (clj->js next-state)))
           ctx))

(defn- guarded-effect
  "Run async effect thunk `f`, writing any failure stack/message to `err-log`."
  ([err-log f] (guarded-effect err-log f nil))
  ([err-log f extra-err-fn]
   (-> (p/resolved nil)
       (p/then (fn [_] (f)))
       (p/catch (fn [e]
                  (let [reason (str (or (.-stack e) (ex-message e) e))
                        data (ex-data e)]
                    (plat/write-text err-log (str reason "\n"))
                    (merge {:reason reason}
                           (when extra-err-fn (extra-err-fn data)))))))))

(defn- check-digests! [pairs msg]
  (when (some (fn [[actual expected]] (not= actual expected)) pairs)
    (throw (ex-info msg {}))))

(defn- run-audited-pipeline
  "Execute sequential [stage-name step-fn] entries, short-circuiting on first failure."
  [steps]
  (reduce (fn [acc [stage step-fn]]
            (let [{:keys [ok? entry]} (step-fn)
                  audits (conj (:audits acc) entry)]
              (if ok?
                (assoc acc :audits audits)
                (reduced {:failed stage :audits audits}))))
          {:failed nil :audits []}
          steps))

(defn- child-phase
  "Phase handler that spawns a durable child task on first entry and awaits its outcome on resume."
  [{:keys [phase Child audit on-spawn on-outcome]}]
  (fn [task runtime ctx]
    (let [cp (task-cp task)]
      (if-let [child-id (:waiting cp)]
        (p/let [outcomes (.outcomes runtime #js [child-id] ctx)]
          (on-outcome task runtime ctx cp (js->clj (aget outcomes 0))))
        (let [{:keys [before-commit input audit-entry waiting-cp]} (on-spawn cp)]
          (when before-commit (before-commit))
          (.commit runtime
                   (fn [tx]
                     (p/let [_ (when audit-entry
                                 (let [[stage outcome extra] audit-entry]
                                   (audit tx task stage outcome (clj->js extra))))
                             id (.createTask tx Child (clj->js input)
                                             #js {:ownership #js {:kind "task" :taskId (.-id task)}})]
                       (clj->js {:status "waiting"
                                 :checkpoint (assoc waiting-cp :phase phase :waiting id)
                                 :on [id]
                                 :policy "failFast"})))
                   ctx))))))

;; ---- Builder helpers -------------------------------------------------------

(defn- builder-receipt-path [scratch attempt]
  (plat/path scratch (str "builder-" attempt "-evidence") "session.json"))

(defn- builder-lineage [scratch attempt]
  (let [p (builder-receipt-path scratch attempt)]
    (if-not (plat/exists? p)
      {}
      (try
        (let [rcpt (hjson/read-json (plat/bytes->utf8 (plat/read-bytes p)))]
          {:conversation_id (get rcpt "conversationId")
           :parent_conversation_id (get rcpt "parentConversationId")
           :fork_entry_id (get rcpt "forkEntryId")
           :session_receipt_sha256 (d/file-sha256 p)})
        (catch :default _ {})))))

(defn- can-fork-builder-attempt? [scratch builder-store attempt]
  (let [p (builder-receipt-path scratch attempt)]
    (and (plat/exists? p)
         (let [rcpt (hjson/read-json (plat/read-text p))
               cid (get rcpt "conversationId")
               lid (get rcpt "lastEntryId")]
           (and (= (get rcpt "store") builder-store)
                (integer? cid) (pos? cid)
                (integer? lid) (pos? lid))))))

(defn- run-builder-async! [req]
  (p/resolved (builder-ad/run-builder (assoc req :spawn-fn (spawn-sync-hook)))))

(defn- verify-builder-result!
  [{:keys [r room-dir scratch builder-store attempt verify-scope clear-artifacts
           exit-prefix missing-msg extra-err]}]
  (let [err-data (merge {:retryable (can-fork-builder-attempt? scratch builder-store attempt)
                         :reconciled (:reconciled r)}
                        extra-err)]
    (when-not (zero? (:exit r))
      (verify-scope false)
      (throw (ex-info (str exit-prefix (:exit r)) err-data)))
    (verify-scope false)
    (when (or (not (plat/exists? (plat/path room-dir "impl" "start.sh")))
              (not (plat/exists? (plat/path room-dir "impl" "test.sh"))))
      (throw (ex-info missing-msg err-data)))
    (clear-artifacts)))

(defn- resolve-builder-instruction! [scratch base-instr attempt input]
  (if (<= attempt 1)
    base-instr
    (let [{:keys [previousFailureLog previousFailureKind previousFailureSha256]} input]
      (when (or (not (str/starts-with? (str previousFailureLog) (str scratch "/")))
                (not (plat/exists? previousFailureLog))
                (not= (d/file-sha256 previousFailureLog) previousFailureSha256)
                (not (#{"gate" "builder"} previousFailureKind)))
        (throw (ex-info "repair evidence differs from committed receipt" {})))
      (let [rp (plat/path scratch (str "repair-" attempt ".md"))]
        (plat/write-text
         rp
         (str (plat/read-text base-instr)
              "\n\n# Previous " previousFailureKind " failure\n\n"
              "Continue the existing impl/ from the prior attempt. Repair the failure below, then run the suite and HTTP probe.\n\n"
              (plat/read-text previousFailureLog) "\n"))
        rp))))

;; ---- Child task builders ---------------------------------------------------

(defn- build-builder-task
  [{:keys [cfg scratch room-dir pi-dir repo run-id builder-store effects audit]}]
  (let [{:keys [live builder mode]} cfg
        {:keys [candidate-digest verify-builder-scope clear-builder-test-artifacts]} effects
        base-req (fn [attempt instr extra]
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
                           (when (> attempt 1) (builder-receipt-path scratch (dec attempt)))}
                          extra))]
    #js {:name "loyly.proto.builder"
         :initial (fn [] #js {:phase "announce"})
         :phases
         #js {"announce"
              (fn [task runtime ctx]
                (let [{:keys [attempt previousFailureKind previousFailureSha256]} (task-input task)]
                  (commit-with-audit!
                   runtime audit task (if (= 1 attempt) "build" "repair") "started"
                   {:attempt attempt
                    :session_id (str "builder-" attempt)
                    :fixture (or (not live) (fixture-model? builder))
                    :model (:model builder)
                    :previous_failure_kind previousFailureKind
                    :previous_failure_log_sha256 previousFailureSha256}
                   (if live
                     {:status "running" :checkpoint {:phase "materialize"}}
                     {:status "sleeping" :until (+ (plat/now-ms) 1200)
                      :checkpoint {:phase "materialize"}})
                   ctx)))

              "materialize"
              (fn [task runtime ctx]
                (let [{:keys [attempt] :as input} (task-input task)]
                  (if-not live
                    (let [target (plat/path room-dir "impl")
                          red? (or (= mode "three-red") (= 1 attempt))]
                      (plat/delete-tree target)
                      (plat/create-dirs (plat/parent target))
                      (plat/copy-tree (plat/path pi-dir "fixture" "legacy-app") target)
                      (when red?
                        (plat/write-text (plat/path target "test.sh")
                                         "#!/bin/sh\necho 'fixture red suite'\nexit 1\n")
                        (plat/set-executable! (plat/path target "test.sh")))
                      (.commit runtime
                               (fn [tx]
                                 (p/let [_ (append-audits!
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
                               ctx))
                    (let [session-id (str run-id "-attempt-" attempt)
                          base-instr (plat/path scratch "prompt.txt")
                          err-log (plat/path scratch (str "builder-" attempt "-error.log"))]
                      (p/let [{:keys [digest reason retryable reconciled instruction]}
                              (guarded-effect
                               err-log
                               (fn []
                                 (check-digests!
                                  [[(d/file-sha256 base-instr) (:instruction-sha256 builder)]
                                   [(d/file-sha256 (:command builder)) (:command-sha256 builder)]
                                   [(d/file-sha256 (plat/path (:image builder) "manifest.json"))
                                    (:image-sha256 builder)]]
                                  "builder inputs changed after render")
                                 (let [instr (resolve-builder-instruction! scratch base-instr attempt input)]
                                   (p/let [r (run-builder-async! (base-req attempt instr nil))]
                                     (verify-builder-result!
                                      {:r r :room-dir room-dir :scratch scratch
                                       :builder-store builder-store :attempt attempt
                                       :verify-scope verify-builder-scope
                                       :clear-artifacts clear-builder-test-artifacts
                                       :exit-prefix "builder host exited "
                                       :missing-msg "builder did not leave both legacy app entrypoints"
                                       :extra-err {:instruction instr}})
                                     {:digest (candidate-digest) :reconciled (:reconciled r) :instruction instr})))
                               (fn [data]
                                 {:retryable (boolean (:retryable data))
                                  :reconciled (boolean (:reconciled data))
                                  :instruction (or (:instruction data) base-instr)}))]
                        (commit-with-audit!
                         runtime audit task (if (= 1 attempt) "build" "repair")
                         (if digest "completed" "failed")
                         (merge {:attempt attempt
                                 :session_id session-id
                                 :candidate_digest digest
                                 :instruction_sha256 (when (and instruction (plat/exists? instruction))
                                                       (d/file-sha256 instruction))
                                 :reconciled (boolean reconciled)
                                 :reason_code (when reason "builder-effect-or-scope")
                                 :failure_log (when reason err-log)
                                 :failure_log_sha256 (when reason (d/file-sha256 err-log))
                                 :retryable (boolean retryable)
                                 :fixture (fixture-model? builder)}
                                (builder-lineage scratch attempt))
                         (if digest
                           {:status "running"
                            :checkpoint {:phase "maybe-continue" :continuation 0 :candidateDigest digest}}
                           {:status "terminal"
                            :outcome (legacy-failure "build"
                                                     {:retryable (boolean retryable)
                                                      :failureLog err-log
                                                      :failureSha256 (d/file-sha256 err-log)})})
                         ctx))))))

              "maybe-continue"
              (fn [task runtime ctx]
                (let [{:keys [continuation candidateDigest]} (task-cp task)
                      {:keys [attempt]} (task-input task)]
                  (verify-builder-scope true)
                  (when-not (= (candidate-digest) candidateDigest)
                    (throw (ex-info "candidate changed between builder turns" {})))
                  (let [ids (cont/selected-uncarried room-dir (plat/path scratch "checklist.json"))]
                    (if (or (empty? ids) (>= continuation cont/MAX_CONTINUATIONS))
                      (commit-with-audit!
                       runtime audit task "builder-continuation" "stopped"
                       {:attempt attempt :session_id (str run-id "-attempt-" attempt)
                        :continuations continuation :remaining_uncarried ids
                        :reason (if (seq ids) "limit" "all-carried")
                        :fixture (fixture-model? builder)}
                       {:status "terminal"
                        :outcome {:status "completed"
                                  :result {:candidateDigest candidateDigest
                                           :continuations continuation
                                           :remainingUncarried ids}}}
                       ctx)
                      (let [next-c (inc continuation)]
                        (commit-with-audit!
                         runtime audit task "builder-continuation" "scheduled"
                         {:attempt attempt :continuation next-c :continued_ids ids
                          :candidate_before candidateDigest :fixture (fixture-model? builder)}
                         {:status "running"
                          :checkpoint {:phase "continue" :continuation next-c
                                       :candidateDigest candidateDigest :ids ids}}
                         ctx))))))

              "continue"
              (fn [task runtime ctx]
                (let [{:keys [continuation candidateDigest ids]} (task-cp task)
                      {:keys [attempt]} (task-input task)
                      session-id (str run-id "-attempt-" attempt)
                      request-id (str session-id "-c" continuation)
                      instr (plat/path scratch (str "continuation-" attempt "-" continuation ".md"))
                      ev-dir (plat/path scratch (str "builder-" attempt "-evidence"))
                      err-log (plat/path scratch (str "continuation-" attempt "-" continuation "-error.log"))]
                  (p/let [{:keys [digest reason retryable reconciled]}
                          (guarded-effect
                           err-log
                           (fn []
                             (verify-builder-scope true)
                             (when (and (not (builder-ad/has-builder-launch? ev-dir session-id request-id))
                                        (or (not= (candidate-digest) candidateDigest)
                                            (not= (cont/selected-uncarried room-dir (plat/path scratch "checklist.json")) ids)))
                               (throw (ex-info "candidate or uncarried list changed before continuation" {})))
                             (let [prompt (cont/continuation-prompt ids)]
                               (when-not (plat/exists? instr) (plat/write-text instr prompt))
                               (when-not (= (plat/read-text instr) prompt)
                                 (throw (ex-info "continuation instruction changed after scheduling" {}))))
                             (check-digests!
                              [[(d/file-sha256 (:command builder)) (:command-sha256 builder)]
                               [(d/file-sha256 (plat/path (:image builder) "manifest.json")) (:image-sha256 builder)]]
                              "builder command or image changed before continuation")
                             (p/let [r (run-builder-async!
                                        (base-req attempt instr
                                                  {:request-id request-id
                                                   :prompt "Continue this same builder session now."}))]
                               (verify-builder-result!
                                {:r r :room-dir room-dir :scratch scratch
                                 :builder-store builder-store :attempt attempt
                                 :verify-scope verify-builder-scope
                                 :clear-artifacts clear-builder-test-artifacts
                                 :exit-prefix "builder continuation exited "
                                 :missing-msg "builder continuation removed a legacy app entrypoint"})
                               {:digest (candidate-digest) :reconciled (:reconciled r)}))
                           (fn [data]
                             {:retryable (boolean (:retryable data))
                              :reconciled (boolean (:reconciled data))}))]
                    (let [remaining (when digest (cont/selected-uncarried room-dir (plat/path scratch "checklist.json")))]
                      (commit-with-audit!
                       runtime audit task "builder-continuation" (if digest "completed" "failed")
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
                               :fixture (fixture-model? builder)}
                              (builder-lineage scratch attempt))
                       (cond
                         (nil? digest)
                         {:status "terminal"
                          :outcome (legacy-failure "continuation"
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
                                       :candidateDigest digest}})
                       ctx)))))}}))

(defn- build-gate-task [{:keys [scratch pi-dir effects audit]}]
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
                                           :spawn-fn (spawn-sync-hook pi-dir)})]
                  (commit-with-audit!
                   runtime audit task "gate" (if (:passed r) "passed" "failed")
                   {:attempt attempt :gate_log (:log r) :gate_log_sha256 (:log-sha256 r)
                    :exit (:exit r) :candidate_digest digest :reconciled (:reconciled r)}
                   {:status "terminal"
                    :outcome {:status "completed"
                              :result {:passed (:passed r) :log (:log r)
                                       :logSha256 (:log-sha256 r) :candidateSha256 digest}}}
                   ctx)))}}))

(defn- build-grade-task
  [{:keys [cfg scratch room-dir grading-room pi-dir repo run-id schema-file attached-schema-sha256 audit]}]
  (let [{:keys [live grader grader-shard-count project blind-required]} cfg]
    #js {:name "loyly.proto.grade"
         :initial (fn [] #js {:phase "file"})
         :phases
         #js {"file"
              (fn [task runtime ctx]
                (let [cand-sha (.. task -input -candidateSha256)]
                  (if-not live
                    (let [selected (->> (str/split-lines (str/trim (plat/read-text (plat/path grading-room "checklist.txt"))))
                                        (remove str/blank?))
                          verdicts (mapv (fn [id]
                                           (array-map "id" id
                                                      "verdict" (if (= id "01-010") "fail" "pass")
                                                      "evidence" (str "prototype fixture grader observed " id)))
                                         selected)
                          vfile (plat/path scratch "verdicts.json")]
                      (hjson/spit-utf8 vfile (hjson/compact-json verdicts))
                      (commit-with-audit!
                       runtime audit task "grade" "completed"
                       {:fixture true :item_count (count verdicts)
                        :fail_count (count (filter #(= "fail" (get % "verdict")) verdicts))
                        :verdicts_sha256 (d/file-sha256 vfile)}
                       {:status "terminal" :outcome {:status "completed" :result {:count (count verdicts)}}}
                       ctx))
                    (let [instr (plat/path pi-dir (:instruction-file grader))
                          err-log (plat/path scratch "grade-error.log")
                          verify-room! #(room/verify-grading-room
                                         {:out grading-room :candidate-sha256 cand-sha
                                          :checklist-sha256 (:approved-checklist-sha256 cfg)
                                          :schema-sha256 (:schema-sha256 grader)
                                          :project project :blind-review blind-required})]
                      (p/let [{:keys [judged reason reconciled shard-count shard-receipts]}
                              (guarded-effect
                               err-log
                               (fn []
                                 (when-not grader (throw (ex-info "independent grader not configured" {})))
                                 (check-digests!
                                  [[(d/file-sha256 instr) (:instruction-sha256 grader)]
                                   [(d/file-sha256 (:command grader)) (:command-sha256 grader)]
                                   [(d/file-sha256 (plat/path (:image grader) "manifest.json")) (:image-sha256 grader)]
                                   [(d/file-sha256 (:settings grader)) (:settings-sha256 grader)]
                                   [attached-schema-sha256 (:schema-sha256 grader)]]
                                  "grader instruction, command, image, settings or schema differs from approved digest")
                                 (verify-room!)
                                 (let [sh (shards/prepare-shards
                                           {:grading-room grading-room :source-room room-dir
                                            :scratch scratch :schema-file schema-file
                                            :candidate-sha256 cand-sha :schema-sha256 (:schema-sha256 grader)
                                            :count grader-shard-count :project project
                                            :blind-review blind-required})]
                                   (p/let [launches
                                           (p/all
                                            (mapv (fn [shard]
                                                    (-> (run-builder-async!
                                                         {:command (:command grader) :room (:out shard)
                                                          :instruction instr :image (:image grader)
                                                          :evidence-dir (plat/path scratch "grader-evidence" (:id shard))
                                                          :session-id (str run-id "-grade-" (:id shard))
                                                          :model (:model grader)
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
                                                  sh))]
                                     (let [failures (keep (fn [{:keys [ok value reason shard]}]
                                                            (cond
                                                              (not ok) (str (:id shard) ": " reason)
                                                              (not (zero? (:exit value))) (str (:id shard) ": exit " (:exit value))))
                                                          launches)]
                                       (when (seq failures)
                                         (throw (ex-info (str "grader shards failed: " (str/join "; " failures)) {}))))
                                     (verify-room!)
                                     (let [judged (shards/combine-shards
                                                   {:grading-room grading-room :shards sh
                                                    :candidate-sha256 cand-sha
                                                    :schema-sha256 (:schema-sha256 grader)})]
                                       (hjson/spit-utf8 (plat/path scratch "verdicts.json")
                                                        (hjson/compact-json (:verdicts judged)))
                                       (plat/copy (plat/path grading-room "work" "surprises.json")
                                                  (plat/path scratch "surprises.json"))
                                       {:judged judged
                                        :reconciled (boolean (some #(get-in % [:value :reconciled]) launches))
                                        :shard-count (count sh)
                                        :shard-receipts (mapv (fn [shard {:keys [value]}]
                                                                {:id (:id shard) :items (:items shard)
                                                                 :checklist_sha256 (:checklist-sha256 shard)
                                                                 :reconciled (:reconciled value)})
                                                              sh launches)})))))]
                        (commit-with-audit!
                         runtime audit task "grade" (if judged "completed" "failed")
                         {:model (:model grader) :fixture (fixture-model? grader)
                          :item_count (count (:verdicts judged)) :pass_count (or (:pass judged) 0)
                          :shard_count (or shard-count 0) :shards (or shard-receipts [])
                          :allure_results_sha256 (:allure-sha256 judged)
                          :schema_sha256 (:schema-sha256 grader)
                          :verdicts_sha256 (when judged (d/file-sha256 (plat/path scratch "verdicts.json")))
                          :surprises_sha256 (when judged (d/file-sha256 (plat/path scratch "surprises.json")))
                          :reconciled (boolean reconciled)
                          :reason_code (when reason "grader-effect-or-verdict")}
                         (if judged
                           {:status "terminal"
                            :outcome {:status "completed"
                                      :result {:count (count (:verdicts judged)) :pass (:pass judged)}}}
                           {:status "terminal" :outcome (legacy-failure "grade" {})})
                         ctx))))))}}))

(defn- build-panel-task [{:keys [cfg scratch pi-dir gondolin-fn audit]}]
  (let [panel (:panel cfg)]
    #js {:name "loyly.proto.panel"
         :initial (fn [] #js {:phase "run"})
         :phases
         #js {"run"
              (fn [task runtime ctx]
                (let [cand-sha (.. task -input -candidateSha256)
                      err-log (plat/path scratch "panel-error.log")]
                  (p/let [{:keys [result reason]}
                          (guarded-effect
                           err-log
                           (fn []
                             (when-not panel (throw (ex-info "grading panel not configured" {})))
                             (let [res (panel-ad/run-durable-panel
                                        {:scratch scratch :image (:image panel)
                                         :plan-file (plat/path pi-dir (:plan-file panel))
                                         :approved-plan-sha256 (:plan-sha256 panel)
                                         :approved-image-sha256 (:image-sha256 panel)
                                         :pi-durable pi-dir :gondolin-fn gondolin-fn})]
                               (when-not (= (get-in res [:manifest "candidate_sha256"]) cand-sha)
                                 (throw (ex-info "panel VM candidate differs from gated candidate" {})))
                               {:result res})))]
                    (commit-with-audit!
                     runtime audit task "panel" (if result "completed" "failed")
                     {:candidate_sha256 cand-sha :plan_sha256 (:plan-sha256 panel)
                      :image_sha256 (:image-sha256 panel)
                      :manifest_sha256 (when result (d/file-sha256 (plat/path (:out result) "manifest.json")))
                      :attempt (:attempt result)
                      :workers (mapv (fn [row] {:id (get row "id") :status (get row "status")})
                                     (or (get-in result [:manifest "producers"]) []))
                      :reconciled (boolean (:reconciled result))
                      :reason_code (when reason "panel-vm-effect")}
                     (if result
                       {:status "terminal" :outcome {:status "completed" :result {:attempt (:attempt result)}}}
                       {:status "terminal" :outcome (legacy-failure "panel" {})})
                     ctx))))}}))

;; ---- Prepare pipeline & cycle orchestrator ---------------------------------

(defn- run-prepare-steps
  [{:keys [approved-commit approved-source-repo approved-checklist-sha256
           cut source-root live builder]}
   {:keys [scratch room-dir pi-dir repo command prove-cut proof-of-fence git-at measure-log]}]
  (run-audited-pipeline
   [["cut"
     (fn []
       (let [r (cond
                 (or (nil? approved-commit) (prove-cut))
                 {:code 0 :sha256 (fx/hash-value "original source: no cut requested")}
                 :else
                 (do
                   (when (plat/exists? cut)
                     (throw (ex-info "incomplete or changed original-source cut" {})))
                   (plat/create-dirs cut)
                   (let [r1 (command "cut-clone" "git"
                                     ["clone" "-q" "--no-local" "--no-checkout"
                                      approved-source-repo source-root]
                                     :cwd repo)
                         r2 (if (zero? (:code r1))
                              (command "cut-checkout" "git"
                                       ["checkout" "-q" "--detach" approved-commit]
                                       :cwd source-root)
                              r1)]
                     (when (and (zero? (:code r2))
                                (= (git-at source-root "rev-parse" "HEAD") approved-commit)
                                (= (git-at source-root "status" "--porcelain") ""))
                       (hjson/spit-utf8
                        (plat/path cut "cut.json")
                        (hjson/compact-json
                         (array-map "commit" approved-commit
                                    "project" source-root
                                    "source_repo" approved-source-repo))))
                     (if (prove-cut) r2 (assoc r2 :code 1)))))
             ok? (zero? (:code r))]
         {:ok? ok?
          :entry ["cut" (if ok? "pinned" "failed")
                  {:approved_commit approved-commit :source_root source-root
                   :log_sha256 (:sha256 r)}]}))]

    ["self-check"
     (fn []
       (let [r (command "preflight" "bash" ["harness/check.sh" "--local"])
             ok? (zero? (:code r))]
         {:ok? ok?
          :entry ["self-check" (if ok? "passed" "failed") {:log_sha256 (:sha256 r)}]}))]

    ["fence"
     (fn []
       (let [r (if (proof-of-fence)
                 {:code 0 :output "fence OK: reconciled"
                  :sha256 (fx/hash-value "fence OK: reconciled")}
                 (command "fence" "bash" ["harness/fence.sh" room-dir]))
             ok? (zero? (:code r))]
         {:ok? ok?
          :entry ["fence" (if ok? "passed" "failed")
                  {:room room-dir :log_sha256 (:sha256 r)}]}))]

    ["checklist"
     (fn []
       (let [out (plat/path scratch "checklist.json")
             r (measure-log "checklist"
                            #(do (checklist/generate {:root source-root :out out})
                                 {:stdout "checklist derived\n" :stderr ""}))
             zero-exit? (zero? (:code r))
             n (if zero-exit? (count (get (hjson/read-json (plat/read-text out)) "items")) 0)
             actual (when zero-exit? (d/file-sha256 out))
             ok? (and zero-exit? (or (nil? approved-commit) (= actual approved-checklist-sha256)))]
         {:ok? ok?
          :entry ["checklist" (if ok? "derived" "refused")
                  {:item_count n :checklist_sha256 actual
                   :approved_sha256 approved-checklist-sha256 :log_sha256 (:sha256 r)}]}))]

    ["render"
     (fn []
       (let [instruction (if live
                           (plat/read-text (plat/path pi-dir (:instruction-file builder)))
                           (str (plat/read-text (plat/path source-root "harness" "README.md"))
                                "\n\n"
                                (plat/read-text (plat/path source-root "docs" "plan"
                                                           loyly/BOOKING_SLICE "spec.feature"))))
             cmd-sha (when (and live (plat/exists? (:command builder)))
                       (d/file-sha256 (:command builder)))
             manifest (when live (plat/path (:image builder) "manifest.json"))
             img-sha (when (and manifest (plat/exists? manifest))
                       (d/file-sha256 manifest))
             instr-sha (fx/hash-value instruction)
             ok? (or (not live)
                     (and (= instr-sha (:instruction-sha256 builder))
                          (= cmd-sha (:command-sha256 builder))
                          (= img-sha (:image-sha256 builder))))]
         (when ok? (plat/write-text (plat/path scratch "prompt.txt") instruction))
         {:ok? ok?
          :entry ["render" (if ok? "completed" "refused")
                  {:instruction_sha256 instr-sha
                   :approved_instruction_sha256 (:instruction-sha256 builder)
                   :builder_command_sha256 cmd-sha
                   :approved_command_sha256 (:command-sha256 builder)
                   :builder_image_sha256 img-sha
                   :approved_image_sha256 (:image-sha256 builder)
                   :model (:model builder)}]}))]]))

(defn- schedule-retry! [runtime audit task decision kind log-key sha-key fork-from ctx]
  (let [next-attempt (get decision "attempt")
        log (get decision "failureLog")
        sha (get decision "failureSha256")]
    (commit-with-audit!
     runtime audit task "retry" "scheduled"
     {:attempt next-attempt log-key log sha-key sha :fork_from fork-from}
     {:status "running"
      :checkpoint {:phase "build" :attempt next-attempt
                   :previousFailureLog log :previousFailureSha256 sha
                   :previousFailureKind kind}}
     ctx)))

(defn- build-cycle-task
  [{:keys [cfg lifecycle scratch room-dir grading-room instrument pi-dir repo run-id score-cycle
           schema-file attached-schema-sha256 effects audit allure-cli-fn read-audit-rows-fn]}
   {:keys [Builder Gate Grade Panel]}]
  (let [{:keys [approved-checklist-sha256 source-root live grader blind-agent
                blind-required project panel]} cfg
        {:keys [command candidate-digest measure-log]} effects]
    #js {:name "loyly.proto.cycle"
         :initial (fn [] #js {:phase "prepare"})
         :phases
         #js {"prepare"
              (fn [task runtime ctx]
                (let [{:keys [failed audits]}
                      (run-prepare-steps cfg (assoc effects :scratch scratch :room-dir room-dir
                                                    :pi-dir pi-dir :repo repo))]
                  (.commit runtime
                           (fn [tx]
                             (p/let [_ (append-audits! audit tx task audits)]
                               (clj->js (if failed
                                          (terminal-fail failed)
                                          {:status "running" :checkpoint {:phase "build" :attempt 1}}))))
                           ctx)))

              "build"
              (child-phase
               {:phase "build" :Child Builder :audit audit
                :on-spawn
                (fn [{:keys [attempt previousFailureLog previousFailureSha256 previousFailureKind]}]
                  {:input {:attempt attempt :previousFailureLog previousFailureLog
                           :previousFailureSha256 previousFailureSha256
                           :previousFailureKind previousFailureKind}
                   :waiting-cp {:attempt attempt}})
                :on-outcome
                (fn [task runtime ctx {:keys [attempt]} outcome]
                  (let [decision ((:after-build lifecycle) attempt outcome)]
                    (cond
                      (= "builder" (get decision "retry"))
                      (schedule-retry! runtime audit task decision "builder"
                                       :previous_builder_log :previous_builder_log_sha256
                                       (builder-receipt-path scratch attempt) ctx)
                      (get decision "terminal")
                      (commit-with-audit!
                       runtime audit task "cycle" "failed"
                       {:reason (get decision "reason") :attempt attempt}
                       (if (get decision "exhausted")
                         {:status "terminal" :outcome {:status "completed" :result {:passed false :attempts attempt}}}
                         (terminal-fail "build"))
                       ctx)
                      :else
                      (commit-state! runtime {:status "running"
                                              :checkpoint {:phase (get decision "phase") :attempt attempt}}
                                     ctx))))})

              "gate"
              (child-phase
               {:phase "gate" :Child Gate :audit audit
                :on-spawn (fn [{:keys [attempt]}] {:input {:attempt attempt} :waiting-cp {:attempt attempt}})
                :on-outcome
                (fn [task runtime ctx {:keys [attempt]} outcome]
                  (let [decision ((:after-gate lifecycle) attempt outcome)]
                    (cond
                      (= "gate-effect-failed" (get decision "reason"))
                      (commit-with-audit! runtime audit task "cycle" "failed"
                                          {:reason (get decision "reason") :attempt attempt}
                                          (terminal-fail "gate") ctx)
                      (= "gate" (get decision "retry"))
                      (schedule-retry! runtime audit task decision "gate"
                                       :previous_gate_log :previous_gate_log_sha256
                                       (when live (builder-receipt-path scratch attempt)) ctx)
                      (get decision "terminal")
                      (commit-with-audit!
                       runtime audit task "cycle" "failed"
                       {:reason (get decision "reason") :attempts attempt}
                       {:status "terminal" :outcome {:status "completed" :result {:passed false :attempts attempt}}}
                       ctx)
                      :else
                      (commit-state! runtime
                                     {:status "running"
                                      :checkpoint {:phase (get decision "phase") :attempt attempt
                                                   :candidateSha256 (get decision "candidateSha256")}}
                                     ctx))))})

              "grade"
              (child-phase
               {:phase "grade" :Child Grade :audit audit
                :on-spawn
                (fn [cp]
                  (let [cand-sha (or (:candidateSha256 cp) (candidate-digest))]
                    {:before-commit
                     (fn []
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
                                              (str (str/join "\n" ids) "\n"))))))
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
                      (commit-with-audit! runtime audit task "cycle" "failed"
                                          {:reason (get decision "reason") :attempt (:attempt cp)}
                                          (terminal-fail "grade") ctx)
                      (commit-state! runtime
                                     {:status "running"
                                      :checkpoint {:phase (get decision "phase")
                                                   :attempt (:attempt cp)
                                                   :candidateSha256 (:candidateSha256 cp)}}
                                     ctx))))})

              "blind-review"
              (fn [task runtime ctx]
                (let [cp (task-cp task)
                      err-log (plat/path scratch "blind-review-error.log")]
                  (p/let [{:keys [res projected reason]}
                          (guarded-effect
                           err-log
                           (fn []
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
                                         :spawn-fn (spawn-sync-hook)})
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
                               {:res res :projected projected})))]
                    (let [ok? (some? projected)
                          decision ((:after-blind-review lifecycle) ok?)]
                      (commit-with-audit!
                       runtime audit task "blind-review" (if ok? "completed" "failed")
                       {:item loyly/BLIND_ITEM_ID :model (:model blind-agent)
                        :verdict (get-in res [:review "verdict"])
                        :raw_allure_sha256 (:raw-allure-sha256 projected)
                        :review_sha256 (:review-sha256 projected)
                        :agent_launch_receipt_sha256 (get-in res [:review "launch_receipt_sha256"])
                        :reconciled (boolean (:reconciled res))
                        :reason_code (when reason "blind-review-effect")}
                       (if (get decision "terminal")
                         (terminal-fail "blind-review")
                         {:status "running"
                          :checkpoint {:phase (get decision "phase") :attempt (:attempt cp)
                                       :candidateSha256 (:candidateSha256 cp)}})
                       ctx)))))

              "score"
              (fn [task runtime ctx]
                (let [cp (task-cp task)
                      cand-sha (:candidateSha256 cp)
                      verdicts-file (plat/path scratch (if (and live blind-required)
                                                         "final-verdicts.json" "verdicts.json"))
                      _ (when-not (plat/exists? instrument)
                          (let [r (command "instrument-clone" "git"
                                           ["clone" "-q" "--depth" "1" (str "file://" source-root) instrument]
                                           :cwd repo)]
                            (when-not (zero? (:code r)) (throw (ex-info "instrument clone failed" r)))))
                      cycle-dir (plat/path instrument "harness" "cycles" score-cycle)
                      _ (plat/create-dirs cycle-dir)
                      _ (plat/copy (plat/path scratch "checklist.json") (plat/path cycle-dir "checklist.json"))
                      _ (receipt/bind-score-input
                         {:scratch scratch :source-root source-root :instrument instrument
                          :candidate-sha256 cand-sha :verdicts-file verdicts-file :score-cycle score-cycle})
                      scored (measure-log "score"
                                          #(score/score-cycle {:root instrument :cycle score-cycle
                                                               :verdicts-path verdicts-file}))
                      verified (when (zero? (:code scored))
                                 (receipt/verify-scored-cycle
                                  {:scratch scratch :instrument instrument
                                   :verdicts-file verdicts-file :cycle score-cycle}))
                      board-res (when verified
                                  (measure-log "scoreboard"
                                               #(let [res (board/report {:root instrument :cycle score-cycle})]
                                                  {:stdout (:text res) :stderr ""})))
                      ok? (and verified board-res (zero? (:code board-res)))
                      decision ((:after-score lifecycle) ok?)]
                  (.commit runtime
                           (fn [tx]
                             (p/let [_ (append-audits!
                                        audit tx task
                                        (cond-> [["score" (if ok? "filed" "failed")
                                                  {:score (:score verified)
                                                   :score_file_sha256 (:score-sha256 verified)
                                                   :score_input_sha256 (d/file-sha256 (plat/path scratch "score-input.json"))
                                                   :log_sha256 (:sha256 scored)}]]
                                          ok? (conj ["scoreboard" "written" {:log_sha256 (:sha256 board-res)}])
                                          (and (not (get decision "terminal"))
                                               (not= "panel" (get decision "phase")))
                                          (conj ["cycle" "measured" {:attempt (:attempt cp) :score (:score verified)}])))]
                               (clj->js
                                (cond
                                  (get decision "terminal") (terminal-fail "score")
                                  (= "panel" (get decision "phase"))
                                  {:status "running"
                                   :checkpoint {:phase "panel" :attempt (:attempt cp)
                                                :candidateSha256 cand-sha :score (:score verified)}}
                                  :else
                                  {:status "terminal"
                                   :outcome {:status "completed"
                                             :result {:passed true :attempt (:attempt cp)
                                                      :score (:score verified)}}}))))
                           ctx)))

              "panel"
              (child-phase
               {:phase "panel" :Child Panel :audit audit
                :on-spawn
                (fn [cp]
                  {:input {:candidateSha256 (:candidateSha256 cp)}
                   :waiting-cp {:attempt (:attempt cp) :candidateSha256 (:candidateSha256 cp)
                                :score (:score cp)}})
                :on-outcome
                (fn [task runtime ctx cp outcome]
                  (if-not (= "completed" (get outcome "status"))
                    (commit-with-audit! runtime audit task "cycle" "failed"
                                        {:reason "panel-effect" :attempt (:attempt cp)}
                                        (terminal-fail "panel") ctx)
                    (let [spec-dir (plat/path scratch "panel-vm"
                                              (str "attempt-" (plat/pad-left-zero (get-in outcome ["result" "attempt"]) 2)))]
                      (p/let [rows (read-audit-rows-fn scratch)]
                        (let [rep (panel-ad/run-durable-panel-report
                                   {:scratch scratch :specialists spec-dir
                                    :plan-file (plat/path pi-dir (:plan-file panel))
                                    :pi-durable pi-dir :allure-cli-fn allure-cli-fn
                                    :audit-rows-fn (constantly rows)})
                              panel-outcome (get-in rep [:summary "panel_outcome"])
                              ok? (= "ready-for-review" panel-outcome)
                              decision ((:after-panel lifecycle) ok?)]
                          (.commit runtime
                                   (fn [tx]
                                     (p/let [_ (append-audits!
                                                audit tx task
                                                (cond-> [["panel-report" (if ok? "ready" "failed")
                                                          {:panel_outcome panel-outcome
                                                           :panel_manifest_sha256 (d/file-sha256 (plat/path (:out rep) "panel-manifest.json"))
                                                           :attempt (:attempt rep)}]]
                                                  (not (get decision "terminal"))
                                                  (conj ["cycle" "measured" {:attempt (:attempt cp) :score (:score cp)}])))]
                                       (clj->js
                                        (if (get decision "terminal")
                                          (terminal-fail "panel")
                                          {:status "terminal"
                                           :outcome {:status "completed"
                                                     :result {:passed true :attempt (:attempt cp)
                                                              :score (:score cp) :panelOutcome panel-outcome}}}))))
                                   ctx))))))})}}))

;; ---- Entrypoints -----------------------------------------------------------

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

(defn run-worker!
  "Execute the Pi durable cycle worker via .cljc core + minimal pi-extension.ts."
  [{:keys [repo scratch mode env gondolin-fn allure-cli-fn]}]
  (let [repo (rt/resolve-repo repo)
        pi-dir (plat/path repo "harness" "pi-durable")
        env-map (or env (plat/getenv))
        scratch (plat/absolutize (or scratch (plat/path pi-dir "scratch")))
        run-id (or (get env-map "LOYLY_RUN_ID") "prototype-cycle-1")
        score-cycle (or (get env-map "LOYLY_SCORE_CYCLE") "02")
        _ (when-not (re-matches #"[A-Za-z0-9._-]+" run-id)
            (rt/die! "LOYLY_RUN_ID contains unsafe characters"))
        _ (when-not (re-matches #"\d\d" score-cycle)
            (rt/die! "LOYLY_SCORE_CYCLE must be two digits"))
        cfg (wcfg/parse-worker-config repo scratch mode env-map)
        lifecycle (life/create-lifecycle
                   :blind-review? (boolean (and (:live cfg) (:blind-required cfg)))
                   :panel? (boolean (and (:live cfg) (:panel cfg))))
        room-dir (plat/path scratch "fenced-room")
        schema-file (plat/path pi-dir "allure-lifecycle-result.schema.json")
        _ (plat/create-dirs scratch)
        effects (fx/create-cycle-effects
                 {:root repo :scratch scratch :room room-dir :cut (:cut cfg)
                  :source-root (:source-root cfg)
                  :approved-source-repo (:approved-source-repo cfg)
                  :approved-commit (:approved-commit cfg)
                  :digest-candidate room/candidate-digest :environment env-map})]
    (p/let [ext (rt/import-esm (plat/path pi-dir "pi-extension.ts"))
            read-audit-rows-fn (fn [dir]
                                 (p/let [rows ((.-readAuditRows ext) (plat/absolutize dir))]
                                   (js->clj rows)))
            res ((.-runDurableCycle ext)
                 #js {:storePath (plat/path scratch "cycle.PROTOTYPE.sqlite")
                      :scratch scratch
                      :runId run-id
                      :mode (:mode cfg)
                      :cycleInput (clj->js (build-cycle-input cfg run-id score-cycle env-map))
                      :buildTasks
                      (fn [helpers]
                        (let [shared {:cfg cfg :lifecycle lifecycle :scratch scratch
                                      :room-dir room-dir
                                      :grading-room (plat/path scratch "grading-room")
                                      :instrument (plat/path scratch "instrument")
                                      :pi-dir pi-dir :repo repo :run-id run-id
                                      :score-cycle score-cycle
                                      :builder-store (plat/path scratch "builder-lineage" "session.sqlite")
                                      :schema-file schema-file
                                      :attached-schema-sha256 (d/file-sha256 schema-file)
                                      :effects effects :audit (.-audit helpers)
                                      :gondolin-fn gondolin-fn :allure-cli-fn allure-cli-fn
                                      :read-audit-rows-fn read-audit-rows-fn}]
                          #js {:builder (build-builder-task shared)
                               :gate (build-gate-task shared)
                               :grade (build-grade-task shared)
                               :panel (build-panel-task shared)
                               :cycle (fn [refs]
                                        (build-cycle-task
                                         shared
                                         {:Builder (.-Builder refs) :Gate (.-Gate refs)
                                          :Grade (.-Grade refs) :Panel (.-Panel refs)}))}))})]
      (let [outcome (get-in (js->clj (.-final res)) ["state" "outcome"])]
        (if (or (not= "completed" (get outcome "status"))
                (and (:live cfg) (not= true (get-in outcome ["result" "passed"]))))
          1
          0)))))
