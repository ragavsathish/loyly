(ns loyly.gate-adapter
  "PoC port of receipt reconciliation from harness/pi-durable/gate-adapter.ts.
  Process spawn / gate-host.sh stay on the TS side."
  (:require [clojure.string :as str]
            [loyly.digest :as d]
            [loyly.hjson :as hjson]
            [loyly.platform :as plat]
            [loyly.receipt-fields :as fields]))

(defn read-gate-receipt
  "Port of receipt(out, room, candidateSha256). Nil when no receipt yet."
  [out room candidate-sha256]
  (let [path (plat/path out "receipt.txt")]
    (when (plat/regular-file? path)
      (let [result (fields/parse-fields path)
            log-sha (get result "log_sha256")
            exit (get result "exit")]
        (when (or (not= (get result "room") room)
                  (not= (get result "candidate_sha256") candidate-sha256)
                  (nil? exit)
                  (not (re-matches #"\d+" exit))
                  (nil? log-sha)
                  (not (re-matches #"[0-9a-f]{64}" log-sha))
                  (not= log-sha (d/file-sha256 (plat/path out "gate.log"))))
          (throw (ex-info "gate receipt does not match room, candidate or log" {})))
        {:exit (plat/parse-long-strict exit)
         :log-sha256 log-sha
         :receipt (str path)}))))

(defn- check!
  ([ok? msg] (check! ok? msg {}))
  ([ok? msg data] (when-not ok? (throw (ex-info msg data)))))

(defn assert-gate-args
  [{:keys [room out candidate-sha256]}]
  (check! (and (plat/absolute? (plat/path room))
               (plat/absolute? (plat/path out))
               (some? (re-matches #"[0-9a-f]{64}" (str candidate-sha256))))
          "gate needs absolute paths and a candidate SHA-256")
  (check! (plat/regular-file? (plat/path room "harness" "verify.sh"))
          "legacy gate missing"))

(defn live-pid?
  "True when pid is a live gate-host wrapper (injectable `:ps-fn` for tests)."
  [pid & {:keys [ps-fn host-marker]
          :or {host-marker "gate-host.sh"}}]
  (let [ps-fn (or ps-fn
                  (fn [id]
                    (let [{:keys [exit out]}
                          (plat/exec-sync ["ps" "-p" (str id) "-o" "command="])]
                      (and (zero? exit) (str/includes? out host-marker)))))]
    (when (re-matches #"^\d+$" (str pid))
      (ps-fn pid))))

(defn- wait-for-running-file! [running pause-fn]
  (dotimes [_ 100]
    (when-not (plat/regular-file? running)
      (pause-fn 50)))
  (check! (plat/regular-file? running)
          "gate launch was interrupted before process receipt"))

(defn- poll-live-gate! [{:keys [receipt-fn live-fn pause-fn pid timeout-ms]}]
  (let [began (plat/now-ms)]
    (loop []
      (let [done (receipt-fn)]
        (cond
          done (assoc done :reconciled true)
          (live-fn pid)
          (do
            (check! (<= (- (plat/now-ms) began) timeout-ms)
                    "surviving gate exceeded deadline")
            (pause-fn 250)
            (recur))
          :else
          (let [final-done (receipt-fn)]
            (check! (some? final-done)
                    "gate process ended without a receipt; discard its gate room and retry separately")
            (assoc final-done :reconciled true)))))))

(defn- reconcile-existing-intent!
  [{:keys [intent running room candidate-sha256 receipt-fn pause-fn live-fn timeout-ms]}]
  (let [recorded (hjson/read-json (plat/read-text intent))]
    (check! (and (= (get recorded "room") room)
                 (= (get recorded "candidateSha256") candidate-sha256))
            "gate intent differs from candidate")
    (wait-for-running-file! running pause-fn)
    (let [started (fields/parse-fields running)]
      (check! (and (= (get started "room") room)
                   (= (get started "candidate_sha256") candidate-sha256))
              "gate running receipt differs from candidate")
      (poll-live-gate! {:receipt-fn receipt-fn :live-fn live-fn :pause-fn pause-fn
                        :pid (get started "pid") :timeout-ms timeout-ms}))))

(defn- launch-new-gate!
  [{:keys [intent room candidate-sha256 spawn-fn pause-fn receipt-fn args]}]
  (check! (not (plat/exists? intent)) "gate intent already exists")
  (hjson/spit-utf8 intent
                   (str (hjson/compact-json {"room" room "candidateSha256" candidate-sha256}) "\n"))
  (check! (some? spawn-fn) "gate spawn not implemented in loyly-clj; pass :spawn-fn")
  (let [spawned (spawn-fn args)]
    (check! (not (:error spawned)) "gate spawn failed" (or spawned {}))
    (when (:wait-ms spawned) (pause-fn (:wait-ms spawned)))
    (if-let [done (receipt-fn)]
      (assoc done :reconciled false)
      (throw (ex-info "gate exited without a receipt" {})))))

(defn run-gate
  "Run or reconcile the legacy gate. Inject `:spawn-fn`, `:pause-fn`, `:live-fn`."
  [{:keys [room out candidate-sha256 timeout-ms spawn-fn pause-fn live-fn]
    :or {timeout-ms 3600000
         pause-fn (fn [ms] (plat/sleep-ms ms))
         live-fn live-pid?}
    :as args}]
  (assert-gate-args args)
  (plat/create-dirs out)
  (let [receipt-fn #(read-gate-receipt out room candidate-sha256)
        intent (plat/path out "intent.json")]
    (if-let [done (receipt-fn)]
      (assoc done :reconciled true)
      (let [ctx {:intent intent :running (plat/path out "running.txt")
                 :room room :candidate-sha256 candidate-sha256
                 :receipt-fn receipt-fn :pause-fn pause-fn
                 :live-fn live-fn :timeout-ms timeout-ms
                 :spawn-fn spawn-fn :args args}]
        (if (plat/regular-file? intent)
          (reconcile-existing-intent! ctx)
          (launch-new-gate! ctx))))))
