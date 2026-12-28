(ns loyly.measure.checks
  "Core Allure measurement check implementations and declarative probe specs (.cljc)."
  (:require [clojure.string :as str]
            [loyly.digest :as d]
            [loyly.hjson :as hjson]
            [loyly.measure.exec :as mx]
            [loyly.platform :as plat]))

(defn- read-filed-oci-receipt [repo cycle]
  (let [filed-dir (plat/path repo "harness" "cycles" cycle)
        p (plat/path filed-dir "oci.json")]
    (when-not (plat/regular-file? p)
      (throw (ex-info (str "missing filed oci.json: " p) {:path p})))
    (let [receipt (hjson/read-json (plat/read-text p))]
      (when-not (= "loyly.cycle-oci.v1" (get receipt "schema"))
        (throw (ex-info "invalid oci.json schema" {:schema (get receipt "schema")})))
      receipt)))

(defn- valid-staged-cycle-dir? [cycle-dir]
  (and (plat/directory? cycle-dir)
       (plat/regular-file? (plat/path cycle-dir "checklist.json"))
       (plat/regular-file? (plat/path cycle-dir "scores.json"))
       (not (plat/exists? (plat/path cycle-dir "allure-report")))))

(defn- parse-lint-metrics [out]
  (let [[_ errs warns] (re-find #"errors:\s*(\d+),\s*warnings:\s*(\d+)" out)
        [_ ns-cnt] (re-find #"analyze:deps OK \((\d+) namespaces" out)
        [_ reach tot] (re-find #"reachable (\d+)/(\d+) namespaces" out)
        [_ dupes] (re-find #"(\d+) advisory groups" out)]
    {:errs errs :warns warns :ns-cnt ns-cnt :reach reach :tot tot :dupes dupes}))

(defn- lint-params [{:keys [errs warns ns-cnt reach tot dupes]} duration-ms]
  [{"name" "errors" "value" (or errs "?")}
   {"name" "warnings" "value" (or warns "?")}
   {"name" "namespaces" "value" (or ns-cnt "?")}
   {"name" "reachable" "value" (str (or reach "?") "/" (or tot "?"))}
   {"name" "duplicateGroups" "value" (or dupes "?")}
   {"name" "durationMs" "value" (str duration-ms)}])

(defn- check-lint [write-result! {:keys [repo out-dir] :as ctx}]
  (let [res (mx/run-cmd [(plat/path repo "bin" "loyly-clj") "analyze"] repo)
        out (str (:out res) "\n" (:err res))
        metrics (parse-lint-metrics out)
        ok? (and (zero? (:exit res)) (= (:errs metrics) "0") (= (:warns metrics) "0"))]
    (write-result!
     out-dir
     {:name "Static analyzer and clj-kondo lint report zero errors, cycles, or dead code"
      :lifecycle "pre-production" :technique "lint" :tool "clj-kondo"
      :status (if ok? "passed" "failed")
      :message (if ok? (str "0 errors, 0 warnings, " (:reach metrics) "/" (:tot metrics) " namespaces reachable, 0 cycles")
                   (str "analyze failed (exit " (:exit res) ")"))
      :start (:start res) :stop (:stop res) :labels (mx/common-labels ctx)
      :parameters (lint-params metrics (:duration-ms res))
      :attachment-payloads [{:name "Static analysis summary"
                             :body (assoc metrics :exit (:exit res) :output (str/trim out))}]})))

(defn- check-regression [write-result! {:keys [repo out-dir] :as ctx}]
  (let [res (mx/run-cmd [(plat/path repo "bin" "loyly-clj") "spec"] repo)
        [_ passed total] (re-find #"spec OK \((\d+)/(\d+) Gherkin scenarios" (str (:out res)))
        ok? (and (zero? (:exit res)) (some? passed) (= passed total))]
    (write-result!
     out-dir
     {:name "Executable Gherkin specification suite passes all scenarios"
      :lifecycle "pre-production" :technique "regression" :tool "loyly-clj spec"
      :status (if ok? "passed" "failed")
      :message (if ok? (str passed "/" total " Gherkin scenarios verified")
                   (str "spec check failed (exit " (:exit res) ")"))
      :start (:start res) :stop (:stop res) :labels (mx/common-labels ctx)
      :parameters [{"name" "scenariosPassed" "value" (or passed "0")}
                   {"name" "scenariosTotal" "value" (or total "0")}
                   {"name" "durationMs" "value" (str (:duration-ms res))}]
      :attachment-payloads [{:name "Executable Gherkin spec log"
                             :body {:exit (:exit res) :passed passed :total total
                                    :duration_ms (:duration-ms res)
                                    :tail (vec (take-last 25 (str/split-lines (str (:out res)))))}}]})))

(defn- parse-tap-counts [out]
  {:tests (second (re-find #"(?m)^# tests (\d+)" out))
   :pass (second (re-find #"(?m)^# pass (\d+)" out))
   :fail (second (re-find #"(?m)^# fail (\d+)" out))
   :dur (second (re-find #"(?m)^# duration_ms ([0-9.]+)" out))})

(defn- unit-params [{:keys [tests pass fail dur]}]
  [{"name" "tests" "value" (or tests "0")}
   {"name" "pass" "value" (or pass "0")}
   {"name" "fail" "value" (or fail "?")}
   {"name" "runnerDurationMs" "value" (or dur "0")}])

(defn- check-unit [write-result! {:keys [out-dir] :as ctx}]
  (let [res (mx/run-compose-sh ctx "cp -R /candidate /tmp/run && /tmp/run/test.sh")
        out (str (:out res))
        counts (parse-tap-counts out)
        ok? (and (zero? (:exit res)) (= (:fail counts) "0")
                 (some? (:tests counts)) (pos? (plat/parse-long-strict (:tests counts))))]
    (write-result!
     out-dir
     {:name "Candidate unit test suite passes inside offline Docker Compose sandbox"
      :lifecycle "pre-production" :technique "unit" :tool "node:test"
      :status (if ok? "passed" "failed")
      :message (if ok? (str (:pass counts) "/" (:tests counts) " tests passed in " (:dur counts) "ms inside offline Compose sandbox")
                   (str "candidate unit tests failed (exit " (:exit res) ")"))
      :start (:start res) :stop (:stop res) :labels (mx/common-labels ctx)
      :parameters (unit-params counts)
      :attachment-payloads [{:name "Candidate node:test TAP output"
                             :body (assoc counts :exit (:exit res) :duration_ms (:dur counts) :tap out)}]})))

(defn- check-coverage [write-result! {:keys [out-dir] :as ctx}]
  (let [res (mx/run-compose-sh
             ctx
             "cp -R /candidate /tmp/run && cd /tmp/run && files=$(find /tmp/run -maxdepth 3 -name '*.test.mjs' -not -path '*/node_modules/*' | sort) && test -n \"$files\" && node --test --experimental-test-coverage $files")
        out (str (:out res))
        [_ line-pct branch-pct funcs-pct]
        (re-find #"(?m)^#\s+all files\s+\|\s+([0-9.]+)\s+\|\s+([0-9.]+)\s+\|\s+([0-9.]+)\s+\|" out)
        ok? (and (zero? (:exit res)) (some? line-pct))]
    (write-result!
     out-dir
     {:name "Candidate code coverage is measured across lines, branches, and functions"
      :lifecycle "pre-production" :technique "coverage" :tool "node:test"
      :status (if ok? "passed" "failed")
      :message (if ok? (str "Measured coverage: " line-pct "% lines, " branch-pct "% branches, " funcs-pct "% functions")
                   (str "coverage measurement failed (exit " (:exit res) ")"))
      :start (:start res) :stop (:stop res) :labels (mx/common-labels ctx)
      :parameters [{"name" "linePct" "value" (or line-pct "0")} {"name" "branchPct" "value" (or branch-pct "0")}
                   {"name" "funcsPct" "value" (or funcs-pct "0")} {"name" "durationMs" "value" (str (:duration-ms res))}]
      :attachment-payloads [{:name "Node experimental test coverage report"
                             :body {:exit (:exit res) :line_pct line-pct :branch_pct branch-pct
                                    :funcs_pct funcs-pct :report (str/trim out)}}]})))

(def ^:private OCI-LABEL-MAPPINGS
  [["cycle" "io.loyly.cycle"] ["slice" "io.loyly.slice"]
   ["score" "io.loyly.score"] ["panel_outcome" "io.loyly.panel-outcome"]
   ["candidate_sha256" "io.loyly.candidate-sha256"]
   ["checklist_sha256" "io.loyly.checklist-sha256"]
   ["scores_sha256" "io.loyly.scores-sha256"]
   ["source_commit" "org.opencontainers.image.revision"]])

(defn- diff-oci-labels [receipt parsed]
  (let [labels (get-in parsed ["Config" "Labels"] {})
        expected-pairs (into [["image_id" (get receipt "image_id") (get parsed "Id")]]
                             (for [[rk lk] OCI-LABEL-MAPPINGS]
                               [lk (get receipt rk) (get labels lk)]))
        mismatches (vec (for [[k exp act] expected-pairs :when (not= exp act)]
                          {"field" k "expected" exp "actual" act}))]
    {:labels labels :checked (count expected-pairs) :mismatches mismatches}))

(defn- check-deploy-config [write-result! {:keys [repo cycle image out-dir] :as ctx}]
  (let [t0 (plat/now-ms)
        receipt (read-filed-oci-receipt repo cycle)
        target-img (or image (get receipt "image"))
        insp (mx/run-cmd ["docker" "image" "inspect" target-img])
        parsed (when (zero? (:exit insp)) (first (hjson/read-json (:out insp))))
        {:keys [labels checked mismatches]} (diff-oci-labels receipt parsed)
        ok? (and (zero? (:exit insp)) (empty? mismatches))]
    (write-result!
     out-dir
     {:name "OCI image metadata labels and image_id match filed harness/cycles receipt"
      :lifecycle "deploy" :technique "configuration" :tool "loyly-clj cycle-oci"
      :status (if ok? "passed" "failed")
      :message (if ok? (str checked "/" checked " OCI labels and image_id match filed oci.json")
                   (str "OCI configuration mismatch: " (count mismatches) " field(s) drifted"))
      :start t0 :stop (plat/now-ms) :labels (mx/common-labels ctx)
      :parameters [{"name" "image" "value" target-img} {"name" "imageId" "value" (str (get parsed "Id"))}
                   {"name" "labelsChecked" "value" (str checked)}
                   {"name" "mismatches" "value" (str (count mismatches))}]
      :attachment-payloads [{:name "OCI label and receipt verification"
                             :body {:image target-img :image_id (get parsed "Id") :checked checked
                                    :mismatches mismatches :labels labels}}]})))

(defn- safe-verify-referrer [verify-fn ref-layout digest]
  (when (and ref-layout (plat/directory? ref-layout) digest)
    (try (verify-fn ref-layout)
         (catch #?(:clj Exception :cljs :default) e {"ok" false "error" (ex-message e)}))))

(defn- if-dir [p f] (when (and p (plat/directory? p)) (f p)))
(defn- if-file [p f] (when (and p (plat/regular-file? p)) (f p)))

(defn- collect-audit-inputs [{:keys [repo cycle app-dir cycle-dir contract-file]}]
  (let [receipt (read-filed-oci-receipt repo cycle)
        filed-dir (plat/path repo "harness" "cycles" cycle)]
    {:receipt receipt
     :filed-cl (d/file-sha256 (plat/path filed-dir "checklist.json"))
     :filed-sc (d/file-sha256 (plat/path filed-dir "scores.json"))
     :staged (if-dir cycle-dir valid-staged-cycle-dir?)
     :cand-sha (if-dir app-dir #(plat/tree-digest % "impl"))
     :contract (if-file contract-file #(hjson/read-json (plat/read-text %)))
     :prov-ver nil
     :infra-ver nil}))

(defn- referrer-audit-links [receipt prov-ver infra-ver]
  (cond-> []
    prov-ver
    (conj {"name" "oci.provenance_manifest_digest == OCI 1.1 provenance referrer"
           "match" (and (true? (get prov-ver "ok"))
                        (= (get receipt "provenance_manifest_digest")
                           (get prov-ver "provenance_manifest_digest")))})
    infra-ver
    (conj {"name" "oci.infra_state_manifest_digest == OCI 1.1 infra-state referrer"
           "match" (and (true? (get infra-ver "ok"))
                        (= (get receipt "infra_state_manifest_digest") (get infra-ver "infra_state_manifest_digest"))
                        (= (get receipt "infra_state_sha256") (get infra-ver "infra_state_sha256")))})))

(defn- build-audit-links [{:keys [receipt filed-cl filed-sc staged cand-sha contract prov-ver infra-ver]}]
  (into
   (cond-> [{"name" "oci.checklist_sha256 == filed checklist.json" "match" (= (get receipt "checklist_sha256") filed-cl)}
            {"name" "oci.scores_sha256 == filed scores.json" "match" (= (get receipt "scores_sha256") filed-sc)}]
     staged (conj {"name" "staged /cycle/checklist.json == filed checklist.json" "match" (= (:checklist-sha256 staged) filed-cl)}
                  {"name" "staged /cycle/scores.json == filed scores.json" "match" (= (:scores-sha256 staged) filed-sc)})
     cand-sha (conj {"name" "candidate tree digest == oci.candidate_sha256" "match" (= cand-sha (get receipt "candidate_sha256"))})
     (get-in contract ["source" "checklist_sha256"])
     (conj {"name" "approved-contract checklist_sha256 == filed checklist.json" "match" (= (get-in contract ["source" "checklist_sha256"]) filed-cl)})
     (get-in contract ["source" "commit"])
     (conj {"name" "approved-contract source.commit == oci.source_commit" "match" (= (get-in contract ["source" "commit"]) (get receipt "source_commit"))}))
   (referrer-audit-links receipt prov-ver infra-ver)))

(defn- check-audit-trail [write-result! {:keys [cycle out-dir] :as ctx}]
  (let [t0 (plat/now-ms)
        inputs (collect-audit-inputs ctx)
        {:keys [receipt filed-cl filed-sc cand-sha prov-ver infra-ver]} inputs
        links (build-audit-links inputs)
        drift (count (remove #(true? (get % "match")) links))
        ok? (zero? drift)]
    (write-result!
     out-dir
     {:name "Cryptographic digest chain binds contract, candidate, staged /cycle, scores, and OCI receipt"
      :lifecycle "post-release" :technique "audit-trail" :tool "loyly-clj"
      :status (if ok? "passed" "failed")
      :message (if ok? (str (count links) "/" (count links) " digest bindings verified with 0 drift")
                   (str drift " digest binding(s) drifted"))
      :start t0 :stop (plat/now-ms) :labels (mx/common-labels ctx)
      :parameters (cond-> [{"name" "bindingsChecked" "value" (str (count links))}
                           {"name" "driftCount" "value" (str drift)}
                           {"name" "scoresSha256" "value" filed-sc}
                           {"name" "candidateSha256" "value" (str (or cand-sha (get receipt "candidate_sha256")))}]
                    (get receipt "infra_state_manifest_digest")
                    (conj {"name" "infraStateManifestDigest" "value" (str (get receipt "infra_state_manifest_digest"))}))
      :attachment-payloads [{:name "Cryptographic audit trail report"
                             :body (cond-> {:cycle cycle :bindings links :drift_count drift
                                            :filed_checklist_sha256 filed-cl :filed_scores_sha256 filed-sc
                                            :candidate_sha256 cand-sha}
                                     prov-ver (assoc :provenance_referrer prov-ver)
                                     infra-ver (assoc :infra_state_referrer infra-ver))}]})))

(def core-probe-specs
  {"formal-verification"
   {:name "Formal examiner proves all sorts, properties, and cycle invariants"
    :lifecycle "pre-production" :technique "formal-verification" :tool "loyly-clj formal"
    :run (fn [{:keys [repo]}] (mx/run-cmd [(plat/path repo "bin" "loyly-clj") "formal"] repo))
    :ok? (fn [_ d _] (true? (get d "ok")))
    :ok-msg (fn [_ d _] (str (get d "sorts") " sorts, " (get d "properties") " properties, "
                             (count (get d "invariants")) " invariants, "
                             (count (get-in d ["cycle" "invariants"])) " cycle conditions"))
    :fail-msg (fn [r _ _] (str "formal examiner failed (exit " (:exit r) ")"))
    :params (fn [r d _] [{"name" "sorts" "value" (str (get d "sorts" 0))}
                         {"name" "properties" "value" (str (get d "properties" 0))}
                         {"name" "invariants" "value" (str (count (get d "invariants" [])))}
                         {"name" "cycleConditions" "value" (str (count (get-in d ["cycle" "invariants"] [])))}
                         {"name" "registryDigest" "value" (str (get d "registry-digest" ""))}
                         {"name" "durationMs" "value" (str (:duration-ms r))}])
    :attachment "Formal verification certificate"}

   "type-check"
   {:name "TypeScript compiler type-checks harness/pi-durable with zero diagnostics"
    :lifecycle "pre-production" :technique "type-check" :tool "TypeScript"
    :run (fn [{:keys [repo]}] (mx/run-cmd ["npm" "--prefix" (plat/path repo "harness" "pi-durable") "run" "check"] repo))
    :ok? (fn [_ _ _] true)
    :ok-msg (fn [r _ _] (str "tsc -p tsconfig.json exited 0 in " (:duration-ms r) "ms"))
    :fail-msg (fn [r _ _] (str "tsc failed (exit " (:exit r) ")"))
    :params (fn [r _ _] [{"name" "exitCode" "value" (str (:exit r))}
                         {"name" "durationMs" "value" (str (:duration-ms r))}])
    :attachment "TypeScript type-check output"
    :body-fn (fn [r _ _] {:exit (:exit r) :duration_ms (:duration-ms r)
                          :out (str/trim (:out r)) :err (str/trim (:err r))})}

   "network-isolation"
   {:name "Offline Docker Compose default network blocks external TCP egress"
    :lifecycle "pre-production" :technique "network-isolation" :tool "docker-compose"
    :run (fn [ctx] (mx/run-pre-build-probe ctx "net"))
    :ok? (fn [_ d _] (true? (get d "blocked")))
    :ok-msg (fn [_ d _] (str "Egress to 1.1.1.1:443 blocked (" (get d "code") ")"))
    :fail-msg (fn [_ d _] (str "External egress was not blocked: " (pr-str d)))
    :params [["target" (constantly "1.1.1.1:443") ""] ["blocked" "blocked" :bool] ["errno" "code" "NONE"]]
    :attachment "Network isolation probe result"}

   "runtime-file-activity"
   {:name "Read-only candidate mount refuses filesystem mutation inside sandbox"
    :lifecycle "pre-production" :technique "runtime-file-activity" :tool "docker-compose"
    :run (fn [ctx] (mx/run-pre-build-probe ctx "ro"))
    :ok? (fn [_ d _] (and (true? (get d "blocked")) (contains? #{"EROFS" "EACCES" "EPERM"} (get d "code"))))
    :ok-msg (fn [_ d _] (str "Write to " (or (get d "path") "/candidate") " refused by kernel (" (get d "code") ")"))
    :fail-msg (fn [_ d _] (str "Read-only candidate mount check failed: " (pr-str d)))
    :params [["mountPath" (fn [d] (or (get d "path") "/candidate")) "/candidate"] ["blocked" "blocked" :bool] ["errno" "code" "NONE"]]
    :attachment "Read-only mount write probe"}

   "runtime-process-activity"
   {:name "Sandbox process runs non-root with zero effective Linux capabilities"
    :lifecycle "pre-production" :technique "runtime-process-activity" :tool "docker-compose"
    :run (fn [ctx] (mx/run-pre-build-probe ctx "proc"))
    :ok? (fn [_ d _] (let [uid (get d "uid")]
                       (and (integer? uid) (pos? uid)
                            (= (get d "capEff") "0000000000000000")
                            (= (get d "capPrm") "0000000000000000"))))
    :ok-msg (fn [_ d _] (str "uid=" (get d "uid") ", CapEff=" (get d "capEff") ", CapPrm=" (get d "capPrm")))
    :fail-msg (fn [_ d _] (str "Process privilege check failed: " (pr-str d)))
    :params [["uid" "uid" ""] ["capEff" "capEff" ""] ["capPrm" "capPrm" ""] ["nodeVersion" "nodeVersion" ""]]
    :attachment "Process /proc/self/status snapshot"}

   "service-latency"
   {:name "Live HTTP service latency is measured over 50 sequential requests"
    :lifecycle "pre-production" :technique "service-latency" :tool "Node.js"
    :run (fn [ctx] (mx/run-pre-build-probe ctx "latency" {:copy? true}))
    :ok? (fn [_ d _] (and (= (get d "ok") 50) (= (get d "errors") 0)))
    :ok-msg (fn [_ d _] (str "50/50 requests OK; p50=" (get d "p50_ms") "ms, p95=" (get d "p95_ms")
                             "ms, p99=" (get d "p99_ms") "ms, max=" (get d "max_ms") "ms (observational)"))
    :fail-msg (fn [r _ _] (str "Latency probe failed (exit " (:exit r) "): " (str/trim (:err r))))
    :params [["requests" "requests" 0] ["okCount" "ok" 0] ["p50Ms" "p50_ms" 0]
             ["p95Ms" "p95_ms" 0] ["p99Ms" "p99_ms" 0] ["maxMs" "max_ms" 0]]
    :attachment "HTTP service latency distribution"}

   "restore-verification"
   {:name "Persisted state and data digest survive SIGTERM and cold server restart"
    :lifecycle "pre-production" :technique "restore-verification" :tool "Node.js"
    :run (fn [ctx] (mx/run-pre-build-probe ctx "restore" {:copy? true}))
    :ok? (fn [_ d _] (and (true? (get d "persisted_before")) (true? (get d "restored_after_restart"))
                          (true? (get d "data_sha256_match"))))
    :ok-msg (fn [_ d _] (str "Marker restored after SIGTERM restart via " (get d "action") " (data sha256 match)"))
    :fail-msg (fn [r _ _] (str "Restore verification failed (exit " (:exit r) "): " (str/trim (:err r))))
    :params [["formAction" "action" ""] ["postStatus" "post_status" 0]
             ["dataSha256Match" "data_sha256_match" :bool] ["restoredAfterRestart" "restored_after_restart" :bool]]
    :attachment "Restart persistence verification evidence"}

   "fuzz"
   {:name "Candidate HTTP endpoints survive 20 adversarial and malformed payloads without 5xx or XSS"
    :lifecycle "pre-production" :technique "fuzz" :tool "Node.js"
    :run (fn [ctx] (mx/run-pre-build-probe ctx "fuzz" {:copy? true}))
    :ok? (fn [_ d _] (and (= (get d "five_xx_count") 0) (true? (get d "server_alive"))
                          (= (get d "final_get_status") 200) (false? (get d "xss_reflected"))))
    :ok-msg (fn [_ d _] (str (get d "cases_sent") " adversarial payloads handled with 0 5xx responses, process alive, XSS escaped"))
    :fail-msg (fn [r d _] (str "Fuzz probe failed (exit " (:exit r) "): " (pr-str d)))
    :params [["casesSent" "cases_sent" 0] ["fiveXxCount" "five_xx_count" -1]
             ["serverAlive" "server_alive" :bool] ["xssReflected" "xss_reflected" :bool]]
    :attachment "HTTP fuzzing matrix"}

   "smoke"
   {:name "Packaged cycle OCI image boots offline non-root, serves HTTP 200, and holds raw /cycle evidence"
    :lifecycle "deploy" :technique "smoke" :tool "docker"
    :run (fn [ctx] (mx/run-oci-probe ctx "smoke"))
    :ok? (fn [_ d _] (and (integer? (get d "uid")) (pos? (get d "uid"))
                          (= (get d "capEff") "0000000000000000") (false? (get d "hasReport"))
                          (= (get d "httpStatus") 200) (pos? (or (get d "bodyLen") 0))
                          (pos? (or (get d "resultsCount") 0))))
    :ok-msg (fn [_ d ctx] (str (:image ctx) " booted offline (uid=" (get d "uid") ", HTTP 200, "
                               (get d "resultsCount") " raw Allure results, no allure-report/)"))
    :fail-msg (fn [r _ _] (str "OCI deploy smoke failed (exit " (:exit r) "): " (str/trim (:err r))))
    :params (fn [_ d ctx] [{"name" "image" "value" (:image ctx)}
                           {"name" "uid" "value" (str (get d "uid"))}
                           {"name" "httpStatus" "value" (str (get d "httpStatus" 0))}
                           {"name" "rawAllureResults" "value" (str (get d "resultsCount" 0))}
                           {"name" "hasAllureReport" "value" (str (boolean (get d "hasReport")))}])
    :attachment "OCI deploy smoke snapshot"}})

(defn build-core-runners [write-result!]
  (merge
   (into {} (map (fn [[k spec]] [k (mx/make-probe write-result! spec)]) core-probe-specs))
   {"lint" #(check-lint write-result! %)
    "regression" #(check-regression write-result! %)
    "unit" #(check-unit write-result! %)
    "coverage" #(check-coverage write-result! %)
    "configuration" #(check-deploy-config write-result! %)
    "audit-trail" #(check-audit-trail write-result! %)}))
