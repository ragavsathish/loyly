(ns loyly.cycle-core
  "Core cycle lifecycle policy and canonical phase list (.cljc).

   7 active phases + terminal done:
     prepare -> build -> gate -> grade -> blind-review -> score -> panel -> done")

(def PHASES
  ["prepare" "build" "gate" "grade" "blind-review" "score" "panel" "done"])

(defn- assert-attempt! [attempt max-build-attempts msg]
  (when-not (and (integer? attempt) (<= 1 attempt max-build-attempts))
    (throw (ex-info msg {:attempt attempt}))))

(defn- after-build-transition [max-build-attempts attempt outcome]
  (assert-attempt! attempt max-build-attempts "invalid build attempt")
  (let [result (get outcome "result")
        retryable? (boolean (get result "retryable"))]
    (cond
      (= (get outcome "status") "completed")
      {"phase" "gate" "attempt" attempt}

      (and retryable? (< attempt max-build-attempts))
      (cond-> {"phase" "build" "attempt" (inc attempt) "retry" "builder"}
        (contains? result "failureLog") (assoc "failureLog" (get result "failureLog"))
        (contains? result "failureSha256") (assoc "failureSha256" (get result "failureSha256")))

      :else
      {"terminal" true
       "reason" (if retryable? "builder-attempts-exhausted" "builder-attempt-failed")
       "exhausted" retryable?
       "attempt" attempt})))

(defn- after-gate-transition [max-build-attempts attempt outcome]
  (assert-attempt! attempt max-build-attempts "invalid gate attempt")
  (let [result (get outcome "result")]
    (cond
      (or (not= (get outcome "status") "completed") (nil? result))
      {"terminal" true "reason" "gate-effect-failed" "attempt" attempt}

      (get result "passed")
      (cond-> {"phase" "grade" "attempt" attempt}
        (contains? result "candidateSha256") (assoc "candidateSha256" (get result "candidateSha256")))

      (< attempt max-build-attempts)
      (cond-> {"phase" "build" "attempt" (inc attempt) "retry" "gate"}
        (contains? result "log") (assoc "failureLog" (get result "log"))
        (contains? result "logSha256") (assoc "failureSha256" (get result "logSha256")))

      :else
      {"terminal" true "reason" "gate-attempts-exhausted" "exhausted" true "attempt" attempt})))

(defn- pass-or-terminal [next-phase terminal-reason]
  (fn [passed?]
    (if passed? {"phase" next-phase} {"terminal" true "reason" terminal-reason})))

(defn- after-grade-transition [blind? outcome]
  (if (= (get outcome "status") "completed")
    {"phase" (if blind? "blind-review" "score")}
    {"terminal" true "reason" "grader-effect-or-verdict"}))

(defn create-lifecycle
  "Return transition functions for the simplified cycle API:
   {:max-build-attempts :blind-review? :panel?
    :after-build :after-gate :after-grade :after-blind-review :after-score :after-panel}."
  [& {:keys [max-build-attempts blind-review? panel?]
      :or {max-build-attempts 3 blind-review? false panel? false}}]
  (when-not (and (integer? max-build-attempts) (>= max-build-attempts 1))
    (throw (ex-info "invalid lifecycle policy" {})))
  (let [blind? (boolean blind-review?)
        panel-enabled? (boolean panel?)]
    {:max-build-attempts max-build-attempts
     :blind-review? blind?
     :panel? panel-enabled?
     :after-build #(after-build-transition max-build-attempts %1 %2)
     :after-gate #(after-gate-transition max-build-attempts %1 %2)
     :after-grade #(after-grade-transition blind? %)
     :after-blind-review (pass-or-terminal "score" "blind-review-effect")
     :after-score (pass-or-terminal (if panel-enabled? "panel" "done") "score-effect")
     :after-panel (pass-or-terminal "done" "panel-effect")}))

(defn decide-attempt
  "Codex/Cursor decide: afterBuild (+ afterGate when build reached gate)."
  [attempt build gate]
  (let [life (create-lifecycle :max-build-attempts 3)
        after-build ((:after-build life) attempt build)]
    (if (or (contains? after-build "terminal")
            (not= (get after-build "phase") "gate"))
      {"afterBuild" after-build}
      {"afterBuild" after-build
       "afterGate" ((:after-gate life) attempt gate)})))
