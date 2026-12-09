(ns loyly.node.pi-worker.util
  "Shared durable-task combinators, audit helpers, and builder receipt helpers for loyly.node.pi-worker."
  (:require [clojure.string :as str]
            [loyly.builder-adapter :as builder-ad]
            [loyly.digest :as d]
            [loyly.hjson :as hjson]
            [loyly.platform :as plat]
            [promesa.core :as p]))

(defn task-cp [task]
  (js->clj (.. task -state -checkpoint) :keywordize-keys true))

(defn task-input [task]
  (js->clj (.-input task) :keywordize-keys true))

(defn fixture-model? [spec]
  (str/starts-with? (str (:model spec)) "test/"))

(defn spawn-sync-hook
  ([] (spawn-sync-hook nil))
  ([default-dir]
   (fn [cmd opts]
     (plat/exec-sync cmd {:dir (or (:dir opts) default-dir) :env (:env opts)}))))

(defn terminal-fail [stage]
  {:status "terminal"
   :outcome {:status "failed" :error stage}})

(defn legacy-failure [error extra]
  (merge {:status "failed" :error error} extra))

(defn commit-state! [runtime state ctx]
  (.commit runtime (fn [_tx] (clj->js state)) ctx))

(defn append-audits! [audit tx task entries]
  (reduce (fn [acc [stage outcome extra]]
            (p/then acc (fn [_] (audit tx task stage outcome (clj->js (or extra {}))))))
          (p/resolved nil)
          entries))

(defn commit-with-audit!
  [{:keys [runtime audit task stage outcome extra next-state ctx]}]
  (.commit runtime
           (fn [tx]
             (p/let [_ (audit tx task stage outcome (clj->js (or extra {})))]
               (clj->js next-state)))
           ctx))

(defn guarded-effect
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

(defn check-digests! [pairs msg]
  (when (some (fn [[actual expected]] (not= actual expected)) pairs)
    (throw (ex-info msg {}))))

(defn run-audited-pipeline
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

(defn child-phase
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

(defn builder-receipt-path [scratch attempt]
  (plat/path scratch (str "builder-" attempt "-evidence") "session.json"))

(defn builder-lineage [scratch attempt]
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

(defn can-fork-builder-attempt? [scratch builder-store attempt]
  (let [p (builder-receipt-path scratch attempt)]
    (and (plat/exists? p)
         (let [rcpt (hjson/read-json (plat/read-text p))
               cid (get rcpt "conversationId")
               lid (get rcpt "lastEntryId")]
           (and (= (get rcpt "store") builder-store)
                (integer? cid) (pos? cid)
                (integer? lid) (pos? lid))))))

(defn run-builder-async! [req]
  (p/resolved (builder-ad/run-builder (assoc req :spawn-fn (spawn-sync-hook)))))

(defn verify-builder-result!
  [{:keys [r room-dir scratch builder-store attempt verify-scope clear-artifacts
           exit-prefix missing-msg extra-err]}]
  (let [err-data (merge {:retryable (can-fork-builder-attempt? scratch builder-store attempt)
                         :reconciled (:reconciled r)}
                        extra-err)
        missing? (or (not (plat/exists? (plat/path room-dir "impl" "start.sh")))
                     (not (plat/exists? (plat/path room-dir "impl" "test.sh"))))]
    (verify-scope false)
    (cond
      (not (zero? (:exit r))) (throw (ex-info (str exit-prefix (:exit r)) err-data))
      missing? (throw (ex-info missing-msg err-data))
      :else (clear-artifacts))))

(defn- valid-repair-evidence? [scratch {:keys [previousFailureLog previousFailureKind previousFailureSha256]}]
  (and (str/starts-with? (str previousFailureLog) (str scratch "/"))
       (plat/exists? previousFailureLog)
       (= (d/file-sha256 previousFailureLog) previousFailureSha256)
       (boolean (#{"gate" "builder"} previousFailureKind))))

(defn resolve-builder-instruction! [scratch base-instr attempt input]
  (if (<= attempt 1)
    base-instr
    (let [{:keys [previousFailureLog previousFailureKind]} input]
      (when-not (valid-repair-evidence? scratch input)
        (throw (ex-info "repair evidence differs from committed receipt" {})))
      (let [rp (plat/path scratch (str "repair-" attempt ".md"))]
        (plat/write-text
         rp
         (str (plat/read-text base-instr)
              "\n\n# Previous " previousFailureKind " failure\n\n"
              "Continue the existing impl/ from the prior attempt. Repair the failure below, then run the suite and HTTP probe.\n\n"
              (plat/read-text previousFailureLog) "\n"))
        rp))))
