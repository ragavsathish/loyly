(ns loyly.builder-adapter
  "Port of launch-receipt helpers from harness/pi-durable/builder-adapter.ts (.cljc)."
  (:require [clojure.string :as str]
            [loyly.digest :as d]
            [loyly.platform :as plat]
            [loyly.receipt-fields :as fields]))

(defn- receipt-matches-session? [receipt session-id request-id]
  (or (nil? (get receipt "session_id"))
      (nil? (get receipt "request_id"))
      (and (= (get receipt "session_id") session-id)
           (= (get receipt "request_id") request-id))))

(defn- read-matching-launch [evidence-dir name session-id request-id]
  (let [path (plat/path evidence-dir name "launch.txt")]
    (when (plat/regular-file? path)
      (let [receipt (fields/parse-fields path)]
        (when (receipt-matches-session? receipt session-id request-id)
          {:path (str path) :receipt receipt})))))

(defn latest-launch
  "Newest launch-N/launch.txt matching session/request, or pending incomplete."
  [evidence-dir session-id request-id]
  (when (plat/exists? evidence-dir)
    (->> (plat/list-dir evidence-dir)
         (map plat/file-name)
         (filter #(re-matches #"launch-\d+" %))
         (sort-by #(plat/parse-long-strict (subs % 7)) >)
         (some #(read-matching-launch evidence-dir % session-id request-id)))))

(defn has-builder-launch? [evidence-dir session-id request-id]
  (some? (latest-launch evidence-dir session-id request-id)))

(defn- readonly-inputs-match? [r readonly-inputs]
  (if readonly-inputs
    (= (get r "room_readonly_inputs") "1")
    (or (not (contains? r "room_readonly_inputs"))
        (= (get r "room_readonly_inputs") "0"))))

(defn- optional-field-match? [r k expected]
  (or (nil? expected) (= (get r k) expected)))

(defn- validate-receipt
  [found {:keys [instruction-sha256 model room image readonly-inputs
                 session-id request-id
                 bash-timeout-floor-seconds bash-timeout-ceiling-seconds
                 store-path parent-conversation-receipt]}]
  (when found
    (let [r (:receipt found)
          required-ok? (every? (fn [[k v]] (= (get r k) v))
                               [["session_id" session-id]
                                ["request_id" request-id]
                                ["instruction_sha256" instruction-sha256]
                                ["model" model]
                                ["room" room]
                                ["builder_image" image]])
          optional-ok? (and (optional-field-match? r "store" store-path)
                            (optional-field-match? r "parent_conversation_receipt" parent-conversation-receipt)
                            (optional-field-match? r "bash_timeout_floor" (some-> bash-timeout-floor-seconds str))
                            (optional-field-match? r "bash_timeout_ceiling" (some-> bash-timeout-ceiling-seconds str))
                            (readonly-inputs-match? r readonly-inputs))]
      (when-not (and required-ok? optional-ok?)
        (throw (ex-info
                "builder launch receipt differs from approved room, instruction, image or model"
                {}))))))

(defn- assert-absolute-paths! [paths]
  (doseq [path paths]
    (when-not (plat/absolute? (plat/path path))
      (throw (ex-info (str "builder path must be absolute: " path) {:path path})))))

(defn- assert-safe-id! [value label]
  (when-not (re-matches #"[A-Za-z0-9._-]+" value)
    (throw (ex-info (str "unsafe builder " label) {}))))

(defn- valid-timeout-floor? [v]
  (or (nil? v) (and (integer? v) (<= 1 v 1800))))

(defn- valid-timeout-ceiling? [v floor-v]
  (or (nil? v) (and (integer? v) (>= v (or floor-v 1800)))))

(defn- assert-timeouts! [floor-s ceiling-s]
  (cond
    (not (valid-timeout-floor? floor-s)) (throw (ex-info "invalid bash timeout floor" {}))
    (not (valid-timeout-ceiling? ceiling-s floor-s)) (throw (ex-info "invalid bash timeout ceiling" {}))))

(defn- valid-parent-receipt? [p]
  (and (plat/absolute? (plat/path p)) (plat/exists? p)))

(defn- assert-optional-store-paths! [store-path parent-receipt]
  (cond
    (and store-path (not (plat/absolute? (plat/path store-path))))
    (throw (ex-info "Pi store path must be absolute" {}))
    (and parent-receipt (not (valid-parent-receipt? parent-receipt)))
    (throw (ex-info "prior Pi conversation receipt missing" {}))))

(defn- assert-builder-args
  [{:keys [command room instruction image evidence-dir state-root session-id request-id
           bash-timeout-floor-seconds bash-timeout-ceiling-seconds
           store-path parent-conversation-receipt]}]
  (assert-absolute-paths! [command room instruction image evidence-dir state-root])
  (assert-safe-id! session-id "session ID")
  (assert-safe-id! (or request-id session-id) "request ID")
  (assert-timeouts! bash-timeout-floor-seconds bash-timeout-ceiling-seconds)
  (when-not (every? plat/exists? [room instruction image])
    (throw (ex-info "builder room, instruction, or image missing" {})))
  (assert-optional-store-paths! store-path parent-conversation-receipt))

(defn reconcile-builder-launch
  "Validate args and an existing launch receipt without spawning (TS runBuilder reconcile path)."
  [{:keys [evidence-dir session-id request-id] :as args}]
  (assert-builder-args args)
  (when-let [found (latest-launch evidence-dir session-id (or request-id session-id))]
    (validate-receipt found args)
    (assoc found :reconciled true)))

(defn- launch-bound? [found]
  (every? #(get-in found [:receipt %]) ["instruction_sha256" "model" "wrapper_pid"]))

(defn- ready-launch
  "Wait until launch receipt has binding fields, or nil."
  [evidence-dir session-id request-id & {:keys [pause-fn tries]
                                          :or {pause-fn #(plat/sleep-ms %) tries 100}}]
  (loop [n 0 found (latest-launch evidence-dir session-id request-id)]
    (cond
      (nil? found) nil
      (launch-bound? found) found
      (>= n tries) (throw (ex-info "builder launch receipt stayed incomplete" {}))
      :else (do (pause-fn 50)
                (recur (inc n) (latest-launch evidence-dir session-id request-id))))))

(defn live-pid?
  "Return whether pid still runs expected command (injectable `:ps-fn`)."
  [pid expected & {:keys [ps-fn]
                   :or {ps-fn (fn [p exp]
                                (try
                                  (let [cmd (plat/read-text (str "/proc/" p "/cmdline"))]
                                    (and (string? cmd) (str/includes? cmd exp)))
                                  (catch #?(:clj Exception :cljs :default) _ false)))}}]
  (when (re-matches #"^\d+$" (str pid))
    (ps-fn pid expected)))

(defn- try-reconcile-completed [evidence-dir session-id request-id ctx]
  (when-let [found (latest-launch evidence-dir session-id request-id)]
    (validate-receipt found ctx)
    (when-let [exit (get-in found [:receipt "exit"])]
      {:exit (plat/parse-long-strict exit) :reconciled true :receipt (:path found)})))

(defn- check!
  ([ok? msg] (check! ok? msg {}))
  ([ok? msg data] (when-not ok? (throw (ex-info msg data)))))

(defn- verify-completed-launch! [found child ctx]
  (validate-receipt found ctx)
  (let [raw-exit (get-in found [:receipt "exit"])
        _ (check! (and found raw-exit) "builder host exited without a completed launch receipt")
        exit (plat/parse-long-strict raw-exit)]
    (check! (or (nil? (:exit child)) (= exit (:exit child)))
            "builder process exit differs from its launch receipt")
    {:exit exit :reconciled false :receipt (:path found)}))

(defn- spawn-and-verify-builder! [{:keys [evidence-dir session-id spawn-fn pause-fn] :as args} request-id ctx]
  (check! (some? spawn-fn) "builder spawn not implemented in loyly-clj; pass :spawn-fn")
  (let [child (spawn-fn args)]
    (check! (not (:error child)) "builder spawn failed" (or child {}))
    (when (:wait-ms child) (pause-fn (:wait-ms child)))
    (verify-completed-launch!
     (ready-launch evidence-dir session-id request-id :pause-fn pause-fn)
     child ctx)))

(defn run-builder
  "Run or reconcile builder host. Inject `:spawn-fn`, `:pause-fn`, `:live-pid-fn`."
  [{:keys [instruction evidence-dir session-id request-id pause-fn readonly-inputs]
    :or {request-id nil pause-fn #(plat/sleep-ms %) readonly-inputs false}
    :as args}]
  (assert-builder-args args)
  (let [request-id (or request-id session-id)
        ctx (assoc args
                   :instruction-sha256 (d/file-sha256 instruction)
                   :request-id request-id
                   :readonly-inputs readonly-inputs)]
    (plat/create-dirs evidence-dir)
    (or (try-reconcile-completed evidence-dir session-id request-id ctx)
        (spawn-and-verify-builder! (assoc args :pause-fn pause-fn) request-id ctx))))
