(ns loyly.spec-check.cycle-model
  "Executable Gherkin checks for @cycle-023 .. @cycle-026 (affordances & Bayesian posterior)."
  (:require [babashka.fs :as fs]
            [loyly.affordances :as aff]
            [loyly.hjson :as hjson]
            [loyly.posterior :as post]
            [loyly.project.loyly :as loyly]
            [loyly.spec-check.support :as s]))

(defn check-cycle-023 [_repo]
  (s/with-temp-dir
    (fn [tmp]
      (let [tok (s/write-file! (fs/path tmp "tokens.json")
                               (str (hjson/compact-json
                                     {"$schema" "https://www.designtokens.org/schemas/2025.10/format.json"
                                      "color" {"primary" {"$type" "color" "$value" {"hex" "#112233"}}}}) "\n"))
            _ (s/write-file! (fs/path tmp "base.yaml")
                             (str "slice: s1\nversion: 1\naudience:\n  user: person\n"
                                  "actions:\n  ActA:\n    intent: Do A\n    submit: Go\n    audience: [user]\n"
                                  "    input:\n      who: {component: textbox, type: string, label: Who}\n"
                                  "    call: {method: POST, path: /api/a, body: {who: \"{who}\"}}\n"
                                  "    tool: {name: actA}\n"
                                  "screens:\n  Home:\n    path: /\n    offers: [ActA]\n    links: {Next: Sub}\n"
                                  "ui:\n  action: card\n  submit: button\n  outcome: alert\n  refusal: alert\n  link: link\n  tokens: tokens.json\n"
                                  "conformance:\n  - every action is offered\nsteps:\n  \"user does A\": ActA\n"))
            child (s/write-file! (fs/path tmp "child.yaml")
                                 (str "slice: s2\nextends: base.yaml\nversion: 1\n"
                                      "actions:\n  ActB:\n    intent: Do B\n    submit: Go B\n    audience: [user]\n"
                                      "    input:\n      choice: {component: select, type: string, label: Choice}\n"
                                      "    call: {method: POST, path: \"/api/b/{choice}\", body: {choice: \"{choice}\"}}\n"
                                      "    tool: {name: actB}\n"
                                      "screens:\n  Sub:\n    path: /sub\n    reachedFrom: Home\n    offers: [ActB]\n    links: {Back: Home}\n"
                                      "steps:\n  \"user does B\": ActB\n"))
            bnd (s/write-file! (fs/path tmp "binding.yaml")
                               "system: TestDS\nrecognise:\n  card: .c\n  textbox: input\n  select: select\n  button: button\n  alert: .a\n  link: a\n")
            bad-bnd (s/write-file! (fs/path tmp "bad-binding.yaml") "system: BrokenDS\nrecognise:\n  card: .c\n")
            loaded (aff/load-contract child)
            ok-res (aff/validate-contract loaded :tokens-path tok :binding-path bnd)
            call (aff/resolve-action-call loaded "actB" {"choice" "x"})
            bad-b (aff/validate-contract loaded :tokens-path tok :binding-path bad-bnd)
            unreach (aff/validate-contract (assoc-in loaded ["screens" "Orphan"] {"path" "/orphan" "offers" ["ActA"]}))
            dup-tool (aff/validate-contract (assoc-in loaded ["actions" "ActB" "tool" "name"] "actA"))]
        (s/assert-all! [[(true? (:ok ok-res)) "valid composed affordances pass"]
                        [(= 2 (get-in ok-res [:counts :actions])) "composed actions count = 2"]
                        [(= "/api/b/x" (:path call)) "resolved action call path interpolated"]
                        [(= {"choice" "x"} (:body call)) "resolved action call body interpolated"]
                        [(false? (:ok bad-b)) "missing binding selectors refused"]
                        [(false? (:ok unreach)) "unreachable screen refused"]
                        [(false? (:ok dup-tool)) "duplicate tool.name refused"]])))))

(defn- write-synthetic-cycle! [tmp cc items]
  (s/write-file! (fs/path tmp cc "scores.json")
                 (str (hjson/compact-json {"cycle" cc "items" items}) "\n")))

(defn check-cycle-024 [_repo]
  (s/with-temp-dir
    (fn [tmp]
      (doseq [[cc gap-ok? flaky-ok?] [["01" false true] ["02" false false] ["03" false true] ["04" false true]]]
        (write-synthetic-cycle! tmp cc
                                [{"id" "01-001" "verdict" "pass" "evidence" "ok"}
                                 {"id" "01-002" "verdict" (if flaky-ok? "pass" "fail") "evidence" "observed"}
                                 {"id" "02-001" "verdict" (if gap-ok? "pass" "fail")
                                  "evidence" (if gap-ok? "ok" "not reached: no clock")}]))
      (let [ds (post/load-cycle-dataset {:cycles-dir tmp :oracle-pass 114 :oracle-total 114})
            res (post/fit-posterior ds :seed 7 :warmup 120 :samples 240)
            ds-low-o (post/load-cycle-dataset {:cycles-dir tmp :oracle-pass 20 :oracle-total 114})
            res-low-o (post/fit-posterior ds-low-o :seed 7 :warmup 60 :samples 100)
            by-id (into {} (map (juxt :item identity) (:ranked_gaps res)))
            g0 (first (:graders res))
            exported (post/export-numpyro-data ds)]
        (s/assert-all! [[(= "loyly.posterior.v1" (:schema res)) "posterior schema matches"]
                        [(= "02-001" (:item (first (:ranked_gaps res)))) "persistent unreached item ranked #1 gap"]
                        [(= 4 (:unreached_count (get by-id "02-001"))) "unreached count recorded under INV-6"]
                        [(> (:p_spec_gap (get by-id "02-001")) (:p_spec_gap (get by-id "01-002"))) "gap > one-off miss"]
                        [(> (:sensitivity_mean g0) (:false_pass_mean g0)) "s > f enforced"]
                        [(> (:youden_j g0) 0.0) "Youden's J > 0"]
                        [(> (get-in res [:instrument :omega_mean]) (get-in res-low-o [:instrument :omega_mean])) "omega moves with oracle goldens"]
                        [(= (count (:v exported)) (count (:i_of_v exported)) (count (:t_of_v exported))) "exported arrays aligned"]])))))

(defn check-cycle-025 [_repo]
  (s/with-temp-dir
    (fn [tmp]
      (doseq [cc ["01" "02" "03"]]
        (write-synthetic-cycle! tmp cc [{"id" "01-001" "verdict" "pass" "evidence" "ok"}
                                        {"id" "01-002" "verdict" "pass" "evidence" "ok"}
                                        {"id" "02-001" "verdict" "fail" "evidence" "not reached: no clock"}]))
      (s/write-file! (fs/path tmp "01" "results" "a-result.json")
                     (hjson/compact-json {"status" "passed" "labels" [{"name" "tool" "value" "Playwright"} {"name" "tag" "value" "@item-01-001"}]}))
      (s/write-file! (fs/path tmp "01" "results" "b-result.json")
                     (hjson/compact-json {"status" "failed" "labels" [{"name" "tool" "value" "Playwright"} {"name" "tag" "value" "@item-01-001"}]}))
      (s/write-file! (fs/path tmp "anchors.json") (hjson/compact-json {"01-001" 1}))
      (let [ds-strict (post/load-cycle-dataset {:cycles-dir tmp :judge-goldens {"default-grader" {:a 49 :b 1 :c 1 :d 49}}})
            res-strict (post/fit-posterior ds-strict :seed 11 :warmup 120 :samples 240)
            ds-noisy (post/load-cycle-dataset {:cycles-dir tmp :judge-goldens {"default-grader" {:a 10 :b 10 :c 10 :d 10}}})
            res-noisy (post/fit-posterior ds-noisy :seed 11 :warmup 120 :samples 240)
            pw-tool (first (:tools res-strict))
            g-strict (first (:graders res-strict))
            g-noisy (first (:graders res-noisy))
            ppc (:ppc res-strict)
            exported (post/export-numpyro-data ds-strict)]
        (s/assert-all! [[(= 1 (:tool_observation_count res-strict)) "repeat suite runs collapsed to 1 tool observation"]
                        [(= "Playwright" (:tool pw-tool)) "tool reporter identified"]
                        [(= 2 (:collapsed_runs pw-tool)) "collapsed run count preserved"]
                        [(= [0] (:r exported)) "fail-closed collapse when one repeat run failed"]
                        [(= 3 (:anchored_cell_count res-strict)) "deterministic anchor applied across 3 cycles"]
                        [(true? (:anchored g-strict)) "judge golden anchor flag set"]
                        [(> (:sensitivity_mean g-strict) (:sensitivity_mean g-noisy)) "judge goldens move grader sensitivity"]
                        [(< (:false_pass_mean g-strict) (:false_pass_mean g-noisy)) "judge goldens move grader false-pass"]
                        [(number? (:bayesian_p ppc)) "PPC computes bayesian_p"]
                        [(number? (:max_cycle_abs_err ppc)) "PPC computes max_cycle_abs_err"]
                        [(= 3 (count (:by_cycle ppc))) "PPC reports calibration for every cycle"]
                        [(true? (:ppc_ok ppc)) "well-specified synthetic fit passes PPC gate"]])))))

(defn check-cycle-026 [repo]
  (let [cycles-dir (str (fs/path repo "harness" "cycles"))
        model-path (str (fs/path repo "harness" "project" loyly/PROJECT_ID "model.json"))
        ds (post/load-cycle-dataset {:cycles-dir cycles-dir :model-path model-path})
        fit (post/fit-posterior ds :seed 7 :warmup 120 :samples 240)
        diag (:diagnostics fit)
        sbc (post/run-sbc ds :replicates 4 :planted-gaps 3 :seed 7 :warmup 120 :samples 200)]
    (s/assert-all! [[(pos? (:ess_mu diag)) "ESS(mu) is positive"]
                    [(pos? (:ess_pi diag)) "ESS(pi) is positive"]
                    [(>= (:split_rhat_mu diag) 1.0) "split-R-hat(mu) >= 1.0"]
                    [(boolean? (:diagnostics_ok diag)) "diagnostics_ok boolean emitted"]
                    [(= "loyly.posterior-sbc.v1" (:schema sbc)) "SBC schema emitted"]
                    [(= 4 (:replicates sbc)) "SBC ran requested replicate count"]
                    [(>= (:mean_gap_auroc sbc) 0.85) "SBC planted-gap AUROC >= 0.85"]
                    [(> (:gap_separation sbc) 0.15) "SBC separates true gaps from carried items"]
                    [(true? (:sbc_ok sbc)) "SBC calibration gate passes on real plate geometry"]])))
