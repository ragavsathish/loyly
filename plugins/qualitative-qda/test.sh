#!/usr/bin/env bash
set -euo pipefail
DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$DIR"
bb -e '
(require (quote [loyly.evidence.qualitative :as qual]))
(let [ok (qual/evaluate-icr-gate
          {:study-id "2026-12-kipina" :coder-a "gemini-flash" :coder-b "gpt-6-luna"
           :people-count 1 :excerpt-count 59
           :codes [{"code" "H1" "kappa" 0.71} {"code" "H4" "kappa" 0.95}]
           :claims [{"claim" "K1" "verdict" "record only" "author_authored" true}]})
      low-k (qual/evaluate-icr-gate
             {:study-id "2026-12-loyly" :coder-a "gemini-flash" :coder-b "gpt-6-luna"
              :people-count 1 :excerpt-count 46
              :codes [{"code" "H3" "kappa" 1.0} {"code" "E~" "kappa" 0.31}]
              :claims [{"claim" "K3" "verdict" "record only" "author_authored" true}]})
      bad-r3 (qual/evaluate-icr-gate
              {:study-id "2026-12-bad" :coder-a "gemini-flash" :coder-b "gpt-6-luna"
               :people-count 1 :excerpt-count 20
               :codes [{"code" "H1" "kappa" 0.85}]
               :claims [{"claim" "K1" "verdict" "supported" "author_authored" true}]})]
  (assert (true? (get ok "passed")))
  (assert (false? (get low-k "passed")))
  (assert (= ["E~"] (mapv #(get % "code") (get low-k "codes_below_kappa"))))
  (assert (false? (get bad-r3 "passed")))
  (assert (= ["K1"] (mapv #(get % "claim") (get bad-r3 "rule3_violations"))))
  (let [same-refused (try (qual/evaluate-icr-gate
                           {:study-id "same" :coder-a "gemini-flash" :coder-b "Gemini-Flash"
                            :people-count 1 :excerpt-count 10 :codes [{"code" "H1" "kappa" 1.0}]})
                          false (catch Exception _ true))]
    (assert same-refused "identical coder models refused")))
(println "  ok    @cycle-032")
(println "qualitative-qda plugin OK (1/1)")
'
