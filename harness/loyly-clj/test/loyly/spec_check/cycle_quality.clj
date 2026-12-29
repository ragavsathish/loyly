(ns loyly.spec-check.cycle-quality
  "Executable Gherkin checks for @cycle-028 (plain-file independent evidence audit)
   and @cycle-030 (clean-room vs incremental-slice generation mode)."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [loyly.audit-evidence :as audit-cli]
            [loyly.evidence.audit :as audit]
            [loyly.hjson :as hjson]
            [loyly.live-contract :as live]
            [loyly.spec-check.support :as s]))

(defn- sample-audit-inputs []
  {:checklist {"items" [{"id" "01-001"} {"id" "01-002"}]}
   :good-verdicts [{"id" "01-001" "verdict" "pass" "evidence" "POST /book returned 201 and rendered booking confirmation"}
                   {"id" "01-002" "verdict" "pass" "evidence" "GET /slots reflected reserved Monday 18:00 slot after reload"}]
   :good-ch {"schema" "loyly.code-health.v1" "cycle" "02" "min_score" 9.0 "passed" true
             "files" [{"path" "impl/server.clj" "score" 10.0} {"path" "impl/store.clj" "score" 9.6}]
             "below_floor" []}})

(defn- assert-defective-audits! [checklist good-verdicts]
  (let [stub-v (assoc-in good-verdicts [0 "evidence"] "ok")
        bad-ch {"schema" "loyly.code-health.v1" "cycle" "02" "min_score" 9.5 "passed" false
                "files" [{"path" "impl/server.clj" "score" 8.2}]
                "below_floor" [{"path" "impl/server.clj" "score" 8.2}]}
        r-stub (audit/audit-cycle-evidence {:cycle "02" :checklist checklist :verdicts stub-v})
        r-surp (audit/audit-cycle-evidence
                {:cycle "02" :checklist checklist :verdicts good-verdicts
                 :surprises [{"item" "01-001" "observation" "orphan process leaked" "evidence_file" "work/log.txt"}]})
        r-blind (audit/audit-cycle-evidence
                 {:cycle "02" :checklist checklist :verdicts good-verdicts
                  :blind-results [{"item" "01-002" "usable" false "reason" "missing slot time"}]})
        r-ch (audit/audit-cycle-evidence
              {:cycle "02" :checklist checklist :verdicts good-verdicts :code-health bad-ch})]
    (s/assert-all!
     [[(= "NEEDS_WORK" (get r-stub "outcome")) "stub evidence flagged NEEDS_WORK"]
      [(= "stub-evidence" (get-in r-stub ["blocking_findings" 0 "code"])) "stub-evidence finding emitted"]
      [(= "NEEDS_WORK" (get r-surp "outcome")) "unresolved surprise flagged NEEDS_WORK"]
      [(= "unresolved-surprise" (get-in r-surp ["blocking_findings" 0 "code"])) "unresolved-surprise finding emitted"]
      [(= "NEEDS_WORK" (get r-blind "outcome")) "unusable blind review flagged NEEDS_WORK"]
      [(= "NEEDS_WORK" (get r-ch "outcome")) "sub-floor code health flagged NEEDS_WORK"]
      [(true? (get r-surp "original_score_unchanged")) "defective audit leaves original score unchanged"]])))

(defn check-cycle-028 [_repo]
  (let [{:keys [checklist good-verdicts good-ch]} (sample-audit-inputs)
        ok-res (audit/audit-cycle-evidence
                {:cycle "02" :checklist checklist :verdicts good-verdicts
                 :surprises [{"item" "01-001" "observation" "minor warning" "evidence_file" "work/warn.txt"
                              "waived" true "rationale" "harmless startup banner"}]
                 :blind-results [{"item" "01-002" "usable" true}]
                 :code-health good-ch})
        md (audit/render-audit-markdown ok-res)]
    (audit/validate-audit-receipt ok-res)
    (s/assert-all!
     [[(= "ACCEPTABLE" (get ok-res "outcome")) "clean evidence bundle produces ACCEPTABLE"]
      [(true? (get ok-res "original_score_unchanged")) "original_score_unchanged is true"]
      [(= "2/2" (get ok-res "filed_score")) "filed_score preserved"]
      [(str/includes? md "ACCEPTABLE") "markdown report renders outcome"]])
    (assert-defective-audits! checklist good-verdicts)
    (s/with-temp-dir
      (fn [tmp]
        (let [cl (s/write-file! (fs/path tmp "cl.json") (hjson/compact-json checklist))
              vf (s/write-file! (fs/path tmp "v.json") (hjson/compact-json good-verdicts))
              out-json (str (fs/path tmp "out" "audit.json"))
              out-md (str (fs/path tmp "out" "audit.md"))
              cli-res (audit-cli/run-audit!
                       {:cycle "02" :checklist cl :verdicts vf :out-json out-json :out-md out-md})]
          (s/assert-all! [[(= "ACCEPTABLE" (get cli-res "outcome")) "CLI runner produces ACCEPTABLE"]
                          [(fs/regular-file? out-json) "CLI runner writes JSON receipt"]
                          [(fs/regular-file? out-md) "CLI runner writes Markdown report"]]))))))

(defn check-cycle-030 [_repo]
  (let [hex40 (s/hex 40 "a")
        hex64 (s/hex 64 "b")
        seed {"cycle" "16" "source_commit" hex40 "candidate_sha256" hex64
              "image_digest" (str "sha256:" hex64)}]
    (s/assert-all!
     [[(= "clean-room" (:generation_mode (live/validate-generation-mode! {}))) "omitted generation_mode defaults to clean-room"]
      [(= "clean-room" (:generation_mode (live/validate-generation-mode! {"generation_mode" "clean-room"}))) "explicit clean-room passes"]
      [(= "incremental-slice" (:generation_mode (live/validate-generation-mode!
                                                 {"score_cycle" "19" "generation_mode" "incremental-slice" "baseline_seed" seed})))
       "incremental-slice with pinned prior seed passes"]])
    (s/assert-throws-all!
     [[#(live/validate-generation-mode! {"generation_mode" "clean-room" "baseline_seed" seed})
       #"forbids baseline_seed" "clean-room with baseline_seed refused"]
      [#(live/validate-generation-mode! {"generation_mode" "incremental-slice"})
       #"requires a baseline_seed" "incremental-slice without baseline_seed refused"]
      [#(live/validate-generation-mode! {"score_cycle" "16" "generation_mode" "incremental-slice" "baseline_seed" seed})
       #"must differ from score_cycle" "self-referencing baseline_seed cycle refused"]
      [#(live/validate-generation-mode! {"generation_mode" "hybrid"})
       #"invalid generation_mode" "unknown generation_mode refused"]])))
