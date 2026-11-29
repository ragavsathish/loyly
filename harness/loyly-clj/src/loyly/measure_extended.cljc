(ns loyly.measure-extended
  "Extended real Allure lifecycle measurements (16 additional techniques across
   pre-production, deploy, and release) wired into loyly.measure-allure (.cljc).

   Zero fabricated metrics, zero invented thresholds, and zero product literals:
   all candidate HTTP probes discover form/endpoint contracts dynamically from
   GET / and execute inside offline Docker Compose or the sealed OCI image."
  (:require [clojure.string :as str]
            [loyly.cycle-oci :as cycle-oci]
            [loyly.hjson :as hjson]
            [loyly.platform :as plat]))

(def PRE-BUILD-EXTENDED
  ["property-based" "mutation" "benchmark" "load" "performance"
   "profiling" "http-record-replay" "api-spec" "logs" "chaos"])

(def POST-BUILD-EXTENDED
  ["workload-health" "recovery-verification" "metrics"
   "network-connectivity" "tap-compare" "promotion-analysis"])

;; ---------------------------------------------------------------- declarative runner table

(defn build-runners
  "Build the map of 16 extended check runners using core helpers from loyly.measure-allure."
  [{:keys [write-result! make-probe run-pre-build-probe run-oci-probe last-json-line common-labels]}]
  (let [pre (fn [probe-name] (fn [ctx] (run-pre-build-probe ctx probe-name {:copy? true})))
        oci (fn [probe-name] (fn [ctx] (run-oci-probe ctx probe-name)))
        probe-specs
        {"property-based"
         {:name "Randomized stateful HTTP property checks preserve server and storage invariants"
          :lifecycle "pre-production" :technique "property-based" :tool "fast-check"
          :run (pre "property")
          :ok? (fn [_ d _] (and (= (get d "five_xx") 0) (= (get d "get_ok") (get d "operations"))
                                (= (get d "json_valid_steps") (get d "operations")) (true? (get d "alive"))))
          :ok-msg (fn [_ d _] (str (get d "operations") " randomized stateful operations: 0 5xx, "
                                   (get d "json_valid_steps") "/" (get d "operations") " valid storage states"))
          :fail-msg (fn [_ d _] (str "Property-based HTTP probe failed: " (pr-str d)))
          :params [["operations" "operations" 0] ["fiveXx" "five_xx" -1] ["validStates" "json_valid_steps" 0]]
          :attachment "Stateful property test summary"}

         "mutation"
         {:name "Single-point source mutation testing measures candidate test kill rate"
          :lifecycle "pre-production" :technique "mutation" :tool "acorn"
          :run (pre "mutation")
          :ok? (fn [_ d _] (pos? (or (get d "sampled") 0)))
          :ok-msg (fn [_ d _] (str (get d "killed") "/" (get d "sampled") " stratified mutants killed across "
                                   (get d "files_covered") " files (" (get d "kill_rate_pct") "% of "
                                   (get d "total_candidates") " sites, " (get d "workers") " workers, observational)"))
          :fail-msg (fn [r _ _] (str "Mutation probe failed: " (str/trim (:err r))))
          :params [["totalCandidates" "total_candidates" 0] ["filesCovered" "files_covered" 0]
                   ["workers" "workers" 1] ["sampled" "sampled" 0] ["killed" "killed" 0]
                   ["survived" "survived" 0] ["killRatePct" "kill_rate_pct" 0]]
          :attachment "Mutation testing report"}

         "benchmark"
         {:name "Concurrent HTTP throughput benchmark measures sustained requests per second"
          :lifecycle "pre-production" :technique "benchmark" :tool "autocannon"
          :run (pre "benchmark")
          :ok? (fn [_ d _] (and (= (get d "errors") 0) (pos? (or (get d "ok") 0))))
          :ok-msg (fn [_ d _] (str (get d "ok") "/" (get d "requests") " OK at concurrency "
                                   (get d "concurrency") ": " (get d "req_per_sec") " req/s (observational)"))
          :fail-msg (fn [r _ _] (str "Benchmark probe failed: " (str/trim (:err r))))
          :params [["requests" "requests" 0] ["concurrency" "concurrency" 0]
                   ["reqPerSec" "req_per_sec" 0] ["meanMs" "mean_ms" 0]]
          :attachment "HTTP throughput benchmark"}

         "load"
         {:name "Mixed concurrent read/write load handles 20 parallel clients with zero 5xx"
          :lifecycle "pre-production" :technique "load" :tool "autocannon"
          :run (pre "load")
          :ok? (fn [_ d _] (and (= (get d "five_xx") 0) (= (get d "net_errors") 0)))
          :ok-msg (fn [_ d _] (str (get d "ok") "/" (get d "total_requests") " OK (" (get d "req_per_sec")
                                   " req/s, p95=" (get d "p95_ms") "ms, p99=" (get d "p99_ms") "ms, 0% errors)"))
          :fail-msg (fn [_ d _] (str "Load probe failed: " (pr-str d)))
          :params [["concurrency" "concurrency" 0] ["totalRequests" "total_requests" 0]
                   ["reqPerSec" "req_per_sec" 0] ["errorRatePct" "error_rate_pct" 0]
                   ["p95Ms" "p95_ms" 0] ["p99Ms" "p99_ms" 0]]
          :attachment "Concurrent load profile"}

         "performance"
         {:name "Cold-start latency, kernel VmRSS footprint, and HTML payload size are measured"
          :lifecycle "pre-production" :technique "performance" :tool "Node.js"
          :run (pre "perf")
          :ok? (fn [_ d _] (pos? (or (get d "payload_bytes") 0)))
          :ok-msg (fn [_ d _] (str "cold_start=" (get d "cold_start_ms") "ms, idle_rss="
                                   (get d "idle_rss_kb") "KB, post_load_rss=" (get d "post_load_rss_kb")
                                   "KB, payload=" (get d "payload_bytes") "B (observational)"))
          :fail-msg (fn [r _ _] (str "Performance probe failed: " (str/trim (:err r))))
          :params [["coldStartMs" "cold_start_ms" 0] ["idleRssKb" "idle_rss_kb" 0]
                   ["postLoadRssKb" "post_load_rss_kb" 0] ["payloadBytes" "payload_bytes" 0]]
          :attachment "Performance & memory snapshot"}

         "profiling"
         {:name "V8 CPU profiler captures call-graph nodes and hot functions under HTTP traffic"
          :lifecycle "pre-production" :technique "profiling" :tool "V8 --cpu-prof"
          :run (pre "profile")
          :ok? (fn [_ d _] (pos? (or (get d "samples") 0)))
          :ok-msg (fn [_ d _] (str (get d "samples") " CPU samples across " (get d "nodes")
                                   " V8 nodes (" (get d "duration_ms") "ms)"))
          :fail-msg (fn [r _ _] (str "CPU profiling failed: " (str/trim (:err r))))
          :params [["samples" "samples" 0] ["nodes" "nodes" 0] ["profileDurationMs" "duration_ms" 0]]
          :attachment "V8 CPU profile summary"}

         "http-record-replay"
         {:name "Recorded HTTP session replays identically against a fresh candidate instance"
          :lifecycle "pre-production" :technique "http-record-replay" :tool "Node.js"
          :run (pre "record-replay")
          :ok? (fn [_ d _] (true? (get d "deterministic")))
          :ok-msg (fn [_ d _] (str (get d "replayed_matches") "/" (get d "recorded")
                                   " replayed HTTP exchanges matched status, content-type, and body digest"))
          :fail-msg (fn [_ d _] (str "HTTP record-replay diverged: " (pr-str d)))
          :params [["recordedExchanges" "recorded" 0] ["replayedMatches" "replayed_matches" 0]
                   ["deterministic" "deterministic" :bool]]
          :attachment "Recorded HTTP transcript"}

         "api-spec"
         {:name "Public HTTP/HTML surface conforms to status, content-type, doctype, and 4xx rules"
          :lifecycle "pre-production" :technique "api-spec" :tool "Node.js"
          :run (pre "api-spec")
          :ok? (fn [_ d _] (and (pos? (or (get d "total") 0)) (= (get d "passed") (get d "total"))))
          :ok-msg (fn [_ d _] (str (get d "passed") "/" (get d "total") " HTTP contract assertions passed"))
          :fail-msg (fn [_ d _] (str "API contract conformance failed: " (pr-str d)))
          :params [["assertionsPassed" "passed" 0] ["assertionsTotal" "total" 0]]
          :attachment "HTTP surface contract assertions"}

         "logs"
         {:name "Runtime stdout/stderr logs remain free of uncaught exceptions under normal and error traffic"
          :lifecycle "pre-production" :technique "logs" :tool "Node.js"
          :run (pre "logs")
          :ok? (fn [_ d _] (false? (get d "uncaught_errors")))
          :ok-msg (fn [_ d _] (str "stdout=" (get d "stdout_lines") " lines, stderr="
                                   (get d "stderr_lines") " lines, 0 uncaught exceptions"))
          :fail-msg (fn [_ d _] (str "Runtime logs reported uncaught exception: " (pr-str d)))
          :params [["stdoutLines" "stdout_lines" 0] ["stderrLines" "stderr_lines" 0]
                   ["uncaughtErrors" "uncaught_errors" :bool]]
          :attachment "Captured runtime log sample"}

         "chaos"
         {:name "Candidate survives abrupt TCP resets and repeated SIGKILL crashes without storage corruption"
          :lifecycle "pre-production" :technique "chaos" :tool "Node.js"
          :run (pre "chaos")
          :ok? (fn [_ d _] (and (= (get d "status_after_resets") 200)
                                (= (get d "sigkills_survived") (get d "sigkill_cycles"))
                                (true? (get d "json_intact"))))
          :ok-msg (fn [_ d _] (str (get d "tcp_resets_injected") " mid-POST TCP resets + "
                                   (get d "sigkills_survived") "/" (get d "sigkill_cycles")
                                   " SIGKILL crash loops survived with intact JSON storage"))
          :fail-msg (fn [r _ _] (str "Chaos fault injection failed: " (str/trim (:err r))))
          :params [["tcpResetsInjected" "tcp_resets_injected" 0]
                   ["sigkillsSurvived" "sigkills_survived" 0]
                   ["jsonIntact" "json_intact" :bool]]
          :attachment "Chaos fault-injection log"}

         "workload-health"
         {:name "OCI workload passes readiness, sustained liveness probes, and graceful SIGTERM shutdown"
          :lifecycle "deploy" :technique "workload-health" :tool "docker"
          :run (oci "workload-health")
          :ok? (fn [_ d _] (and (= (get d "liveness_ok") 5) (not= (get d "exit_signal") "TIMEOUT")))
          :ok-msg (fn [_ d _] (str "ready in " (get d "ready_ms") "ms, 5/5 liveness OK, SIGTERM exit in "
                                   (get d "graceful_stop_ms") "ms"))
          :fail-msg (fn [r _ _] (str "OCI workload health failed: " (str/trim (:err r))))
          :params [["readyMs" "ready_ms" 0]
                   ["livenessOk" (fn [d] (str (get d "liveness_ok" 0) "/5")) "0/5"]
                   ["gracefulStopMs" "graceful_stop_ms" 0]]
          :attachment "OCI workload health snapshot"}

         "recovery-verification"
         {:name "OCI workload recovers committed state cleanly after abrupt SIGKILL (kill -9)"
          :lifecycle "deploy" :technique "recovery-verification" :tool "docker"
          :run (oci "recovery")
          :ok? (fn [_ d _] (and (true? (get d "recovered")) (true? (get d "sha_match"))))
          :ok-msg (fn [_ _ ctx] (str "Committed state survived SIGKILL inside " (:image ctx) " (data sha256 verified)"))
          :fail-msg (fn [r _ _] (str "SIGKILL recovery failed: " (str/trim (:err r))))
          :params [["recovered" "recovered" :bool] ["dataSha256Match" "sha_match" :bool]]
          :attachment "SIGKILL crash recovery evidence"}

         "metrics"
         {:name "Running OCI container emits kernel process metrics (VmRSS, threads, open FDs)"
          :lifecycle "deploy" :technique "metrics" :tool "docker"
          :run (oci "metrics")
          :ok? (fn [_ d _] (and (pos? (or (get d "threads") 0)) (pos? (or (get d "open_fds") 0))))
          :ok-msg (fn [_ d _] (str "VmRSS=" (get d "vm_rss") ", threads=" (get d "threads")
                                   ", open_fds=" (get d "open_fds") " (observational)"))
          :fail-msg (fn [r _ _] (str "Container metrics collection failed: " (str/trim (:err r))))
          :params [["vmRss" "vm_rss" ""] ["threads" "threads" 0] ["openFds" "open_fds" 0]]
          :attachment "OCI container /proc metrics snapshot"}

         "network-connectivity"
         {:name "OCI container accepts loopback TCP/HTTP on declared EXPOSE port while denying egress"
          :lifecycle "deploy" :technique "network-connectivity" :tool "docker"
          :run (oci "network-connectivity")
          :ok? (fn [_ d _] (and (true? (get d "loopback_tcp")) (= (get d "http_status") 200)
                                (true? (get d "external_egress_blocked"))))
          :ok-msg (fn [_ _ ctx] (str "Loopback port " (or (:port ctx) 8901) " reachable (HTTP 200) with external egress blocked"))
          :fail-msg (fn [_ d _] (str "Network connectivity probe failed: " (pr-str d)))
          :params (fn [_ d ctx] [{"name" "exposedPort" "value" (str (or (:port ctx) 8901))}
                                 {"name" "loopbackTcp" "value" (str (boolean (get d "loopback_tcp")))}
                                 {"name" "externalBlocked" "value" (str (boolean (get d "external_egress_blocked")))}])
          :attachment "OCI network connectivity matrix"}}

        check-tap-compare
        (fn [{:keys [compose app-dir image port target-image out-dir] :as ctx}]
          (let [t0 (plat/now-ms)
                p (or port 8901)
                use-compose? (and (not target-image)
                                  (string? compose) (plat/regular-file? compose)
                                  (string? app-dir) (plat/directory? app-dir))
                mode (if use-compose? "compose-vs-oci" "oci-vs-oci")
                c-res (if use-compose?
                        (run-pre-build-probe ctx "tap-compose" {:copy? true :args [p]})
                        (run-oci-probe ctx "tap-oci"))
                o-res (run-oci-probe ctx "tap-oci")
                c-snaps (get (last-json-line (:out c-res)) "snaps")
                o-snaps (get (last-json-line (:out o-res)) "snaps")
                diffs (when (and (seq c-snaps) (= (count c-snaps) (count o-snaps)))
                        (vec (for [i (range (count c-snaps))
                                   :let [a (nth c-snaps i) b (nth o-snaps i)]
                                   :when (not= a b)]
                               {"index" i "baseline" a "oci" b})))
                ok? (and (zero? (:exit c-res)) (zero? (:exit o-res)) (some? diffs) (empty? diffs))]
            (write-result!
             out-dir
             {:name (if use-compose?
                      "Differential tap-compare proves Compose candidate and sealed OCI image serve identical responses"
                      "Differential tap-compare proves independent boots of sealed OCI image serve identical responses")
              :lifecycle "release" :technique "tap-compare" :tool "loyly-clj"
              :status (if ok? "passed" "failed")
              :message (cond
                         ok? (str (count c-snaps) "/" (count c-snaps) " HTTP probes matched identically ("
                                  (if use-compose? "Compose vs " "OCI replay on ") image ")")
                         (or (not (zero? (:exit c-res))) (not (zero? (:exit o-res)))
                             (empty? c-snaps) (empty? o-snaps))
                         (str "Tap-compare failed: target did not answer HTTP probes (baseline exit="
                              (:exit c-res) ", oci exit=" (:exit o-res) ", probes=" (count (or c-snaps [])) ")")
                         :else (str "Tap-compare diverged: " (count (or diffs [])) " diff(s)"))
              :start t0 :stop (plat/now-ms) :labels (common-labels ctx)
              :parameters [{"name" "mode" "value" mode}
                           {"name" "probesCompared" "value" (str (count (or c-snaps [])))}
                           {"name" "diffs" "value" (str (count (or diffs [])))}
                           {"name" "targetImage" "value" (str image)}]
              :attachment-payloads [{:name "Differential tap-compare snapshot"
                                     :body {:mode mode :baseline c-snaps :oci o-snaps :diffs diffs}}]})))

        check-promotion
        (fn [{:keys [repo cycle cycle-dir out-dir] :as ctx}]
          (let [t0 (plat/now-ms)
                receipt (cycle-oci/verify-filed-receipt repo cycle)
                filed-dir (plat/path repo "harness" "cycles" cycle)
                scores (hjson/read-json (plat/read-text (plat/path filed-dir "scores.json")))
                checklist (hjson/read-json (plat/read-text (plat/path filed-dir "checklist.json")))
                panel (when-let [p (and cycle-dir (plat/path cycle-dir "panel-assessment.json"))]
                        (when (plat/regular-file? p) (hjson/read-json (plat/read-text p))))
                total-items (count (or (get checklist "items") []))
                passed-items (count (filter #(= "pass" (or (get % "verdict") (get % "result")))
                                            (or (get scores "items") [])))
                staged-ok? (boolean (when (and cycle-dir (plat/directory? cycle-dir))
                                      (cycle-oci/validate-cycle-dir cycle-dir)))
                vv-statuses (when (and out-dir (plat/directory? out-dir))
                              (into {}
                                    (keep (fn [p]
                                            (when (and (plat/regular-file? p)
                                                       (str/ends-with? (plat/file-name p) "-result.json"))
                                              (when-let [r (try (hjson/read-json (plat/read-text p))
                                                                (catch #?(:clj Exception :cljs :default) _ nil))]
                                                (let [tech (some #(when (= "technique" (get % "name")) (get % "value"))
                                                                 (get r "labels"))]
                                                  (when (#{"unit" "smoke" "audit-trail"} tech)
                                                    [tech (get r "status")])))))
                                          (sort (plat/list-dir out-dir)))))
                vv-failed (vec (sort (keep (fn [[t st]] (when (not= "passed" st) t)) vv-statuses)))
                gates [{"gate" "filed scores pass 100% of checklist items"
                        "passed" (and (pos? total-items) (= passed-items total-items))}
                       {"gate" "panel assessment ready-for-review with 0 gaps"
                        "passed" (and (= "ready-for-review" (get receipt "panel_outcome"))
                                      (or (nil? panel) (empty? (get panel "gaps"))))}
                       {"gate" "filed oci.json receipt matches checklist and scores digests"
                        "passed" (some? receipt)}
                       {"gate" "staged /cycle holds raw allure-results only (no allure-report)"
                        "passed" (or (nil? cycle-dir) staged-ok?)}
                       {"gate" "vv-minimal OCI runtime checks (unit, smoke, audit-trail) have zero failures"
                        "passed" (empty? vv-failed)}]
                gates-passed (count (filter #(true? (get % "passed")) gates))
                ok? (= gates-passed (count gates))]
            (write-result!
             out-dir
             {:name "Release promotion analysis evaluates automated gates while preserving explicit human acceptance boundary"
              :lifecycle "release" :technique "promotion-analysis" :tool "loyly-clj"
              :status (if ok? "passed" "failed")
              :message (if ok?
                         (str gates-passed "/" (count gates) " automated promotion gates passed ("
                              passed-items "/" total-items " score, panel=" (get receipt "panel_outcome")
                              ", pushed=" (boolean (get receipt "pushed")) ", explicit operator acceptance still required)")
                         (str "Promotion analysis failed: " gates-passed "/" (count gates) " automated gates passed"
                              (when (seq vv-failed) (str " (vv-minimal failed: " (str/join ", " vv-failed) ")"))))
              :start t0 :stop (plat/now-ms) :labels (common-labels ctx)
              :parameters [{"name" "automatedGatesPassed" "value" (str gates-passed "/" (count gates))}
                           {"name" "score" "value" (str passed-items "/" total-items)}
                           {"name" "panelOutcome" "value" (str (get receipt "panel_outcome"))}
                           {"name" "vvMinimalFailed" "value" (if (seq vv-failed) (str/join "," vv-failed) "none")}
                           {"name" "registryPushed" "value" (str (boolean (get receipt "pushed")))}
                           {"name" "humanAcceptanceRequired" "value" "true"}]
              :attachment-payloads [{:name "Release promotion gate report"
                                     :body {:cycle cycle :gates gates :score (str passed-items "/" total-items)
                                            :panel_outcome (get receipt "panel_outcome")
                                            :vv_minimal_statuses vv-statuses
                                            :vv_minimal_failed vv-failed
                                            :registry_pushed (boolean (get receipt "pushed"))
                                            :human_acceptance_required true}}]})))]
    (assoc (into {} (map (fn [[k spec]] [k (make-probe spec)]) probe-specs))
           "tap-compare" check-tap-compare
           "promotion-analysis" check-promotion)))
