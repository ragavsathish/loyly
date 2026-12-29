#!/usr/bin/env bash
set -euo pipefail
DIR="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$DIR/../.." && pwd)"
cd "$DIR"
if [[ -z "${STAN_HOME:-}" || ! -d "${STAN_HOME:-}" ]]; then
  echo "ERROR: STAN_HOME must point to an installed CmdStan directory (got: '${STAN_HOME:-}')." >&2
  echo "Install CmdStan or run via plugins/bayesian-posterior/Dockerfile." >&2
  exit 1
fi
clojure -M -e "
(require '[babashka.fs :as fs]
         '[cheshire.core :as json]
         '[loyly.posterior :as post])
(defn write-cycle! [tmp cc items]
  (let [p (fs/path tmp cc \"scores.json\")]
    (fs/create-dirs (fs/parent p))
    (spit (str p) (str (json/generate-string {\"cycle\" cc \"items\" items}) \"\\n\"))))
;; @cycle-024
(let [tmp (str (fs/create-temp-dir {:prefix \"loyly-stan-\"}))]
  (try
    (doseq [[cc gap-ok? flaky-ok?] [[\"01\" false true] [\"02\" false false] [\"03\" false true] [\"04\" false true]]]
      (write-cycle! tmp cc [{\"id\" \"01-001\" \"verdict\" \"pass\" \"evidence\" \"ok\"}
                            {\"id\" \"01-002\" \"verdict\" (if flaky-ok? \"pass\" \"fail\") \"evidence\" \"observed\"}
                            {\"id\" \"02-001\" \"verdict\" (if gap-ok? \"pass\" \"fail\")
                             \"evidence\" (if gap-ok? \"ok\" \"not reached: no clock\")}]))
    (let [ds (post/load-cycle-dataset {:cycles-dir tmp :oracle-pass 114 :oracle-total 114})
          res (post/fit-posterior ds :chains 2 :warmup 200 :samples 250)
          ds-lo (post/load-cycle-dataset {:cycles-dir tmp :oracle-pass 20 :oracle-total 114})
          res-lo (post/fit-posterior ds-lo :chains 2 :warmup 150 :samples 150)
          by-id (into {} (map (juxt :item identity) (:ranked_gaps res)))
          g0 (first (:graders res))]
      (assert (= \"loyly.posterior.v1\" (:schema res)))
      (assert (= \"scicloj/cmdstan-clj+stan-nuts\" (:engine res)))
      (assert (= \"02-001\" (:item (first (:ranked_gaps res)))))
      (assert (= 4 (:unreached_count (get by-id \"02-001\"))))
      (assert (> (:sensitivity_mean g0) (:false_pass_mean g0)))
      (assert (> (get-in res [:instrument :omega_mean]) (get-in res-lo [:instrument :omega_mean]))))
    (println \"  ok    @cycle-024 (Stan NUTS)\")
    (finally (fs/delete-tree tmp))))
;; @cycle-025
(let [tmp (str (fs/create-temp-dir {:prefix \"loyly-stan-ppc-\"}))]
  (try
    (doseq [cc [\"01\" \"02\" \"03\"]]
      (write-cycle! tmp cc [{\"id\" \"01-001\" \"verdict\" \"pass\" \"evidence\" \"ok\"}
                            {\"id\" \"01-002\" \"verdict\" \"pass\" \"evidence\" \"ok\"}
                            {\"id\" \"02-001\" \"verdict\" \"fail\" \"evidence\" \"not reached: no clock\"}]))
    (fs/create-dirs (fs/path tmp \"01\" \"results\"))
    (spit (str (fs/path tmp \"01\" \"results\" \"a-result.json\"))
          (json/generate-string {\"status\" \"passed\" \"labels\" [{\"name\" \"tool\" \"value\" \"Playwright\"} {\"name\" \"tag\" \"value\" \"@item-01-001\"}]}))
    (spit (str (fs/path tmp \"01\" \"results\" \"b-result.json\"))
          (json/generate-string {\"status\" \"failed\" \"labels\" [{\"name\" \"tool\" \"value\" \"Playwright\"} {\"name\" \"tag\" \"value\" \"@item-01-001\"}]}))
    (spit (str (fs/path tmp \"anchors.json\")) (json/generate-string {\"01-001\" 1}))
    (let [ds (post/load-cycle-dataset {:cycles-dir tmp :judge-goldens {\"default-grader\" {:a 49 :b 1 :c 1 :d 49}}})
          res (post/fit-posterior ds :chains 2 :warmup 200 :samples 250)]
      (assert (= 1 (:tool_observation_count res)))
      (assert (true? (get-in res [:ppc :ppc_ok]))))
    (println \"  ok    @cycle-025 (Stan NUTS)\")
    (finally (fs/delete-tree tmp))))
;; @cycle-026 + @loyly-cycle-004
(let [ds (post/load-cycle-dataset {:cycles-dir \"$REPO/harness/cycles\" :model-path \"$REPO/harness/project/loyly/model.json\"})
      fit (post/fit-posterior ds :chains 2 :warmup 250 :samples 300)
      sbc (post/run-sbc ds :replicates 4 :planted-gaps 3 :seed 7 :chains 2 :warmup 200 :samples 250)
      comp-ids (set (map :component (:components fit)))]
  (assert (pos? (get-in fit [:diagnostics :ess_mu])))
  (assert (true? (:sbc_ok sbc)))
  (assert (contains? comp-ids \"01-booking-core\"))
  (assert (contains? comp-ids \"02-slot-lifecycle\"))
  (assert (> (get-in fit [:instrument :omega_mean]) 0.95))
  (println \"  ok    @cycle-026 (Stan NUTS + SBC)\")
  (println \"  ok    @loyly-cycle-004 (Stan NUTS)\"))
(println \"bayesian-posterior plugin (Scicloj cmdstan-clj) OK (4/4)\")
(shutdown-agents)
"
