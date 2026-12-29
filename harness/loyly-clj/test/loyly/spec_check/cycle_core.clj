(ns loyly.spec-check.cycle-core
  "Executable Gherkin checks for irreducible Core cycle invariants (@cycle-001..006, 008..009)."
  (:require [babashka.fs :as fs]
            [loyly.digest :as d]
            [loyly.formal.cycle :as formal-cycle]
            [loyly.hjson :as hjson]
            [loyly.live-contract :as live]
            [loyly.oracle :as oracle]
            [loyly.score-receipt :as receipt]
            [loyly.spec-check.support :as s]))

(defn check-cycle-001 [repo]
  (s/with-live-fixture repo
    (fn [{:keys [controller schemas-dir instructions-dir config]}]
      (s/assert! (= (:config (live/check-live-run config :root controller
                                                  :schemas-dir schemas-dir
                                                  :instructions-dir instructions-dir)) config)
                 "check-live-run returns verified config"))))

(defn check-cycle-002 [repo]
  (s/with-live-fixture repo
    (fn [{:keys [controller schemas-dir instructions-dir config]}]
      (s/assert-throws! #(live/check-live-run (assoc config "controller_commit" (s/hex 40 "0"))
                                              :root controller :schemas-dir schemas-dir :instructions-dir instructions-dir)
                        #"dirty or differs" "mismatched controller commit")
      (s/write-file! (fs/path controller "dirty.txt") "uncommitted\n")
      (s/assert-throws! #(live/check-live-run config :root controller :schemas-dir schemas-dir :instructions-dir instructions-dir)
                        #"dirty or differs" "dirty controller working tree"))))

(defn check-cycle-003 [repo]
  (s/with-live-fixture repo
    (fn [{:keys [controller source schemas-dir instructions-dir config]}]
      (s/assert-throws-all!
       [[#(live/check-live-run (assoc config "scratch" (str (fs/path source "nested-scratch")))
                               :root controller :schemas-dir schemas-dir :instructions-dir instructions-dir) #"separate" "scratch inside source"]
        [#(live/check-live-run (assoc-in config ["source" "repo"] controller)
                               :root controller :schemas-dir schemas-dir :instructions-dir instructions-dir) #"separate" "source equals controller root"]]))))

(defn check-cycle-004 [repo]
  (s/with-live-fixture repo
    (fn [{:keys [controller schemas-dir instructions-dir config]}]
      (s/assert-throws!
       #(live/check-live-run (assoc-in config ["grader" "model"] (get-in config ["builder" "model"]))
                             :root controller :schemas-dir schemas-dir :instructions-dir instructions-dir)
       #"different models" "builder and grader share model"))))

(defn check-cycle-005 [repo]
  (s/with-live-fixture repo
    (fn [{:keys [controller schemas-dir instructions-dir config]}]
      (let [v2 (-> config (dissoc "blind" "panel")
                   (assoc "schema" "harness.pi-live-run.v2" "project" "generic"))]
        (s/assert-throws! #(live/check-live-run v2 :root controller
                                                :schemas-dir schemas-dir
                                                :instructions-dir instructions-dir
                                                :require-blind-items #{"01-011"})
                          #"blind-review contract"
                          "v2 contract missing blind agent for project requiring blind handoff")))))

(defn check-cycle-006 [_repo]
  (let [p (formal-cycle/path)
        i-blind (.indexOf p "blind-review")
        i-score (.indexOf p "score")
        i-panel (.indexOf p "panel")]
    (s/assert-all! [[(and (>= i-blind 0) (< i-blind i-score)) "blind-review precedes score"]
                    [(and (>= i-panel 0) (< i-score i-panel)) "panel follows score"]
                    [(= #{"done"} formal-cycle/F) "done is the only terminal phase"]])))

(defn check-cycle-008 [_repo]
  (s/with-temp-dir
    (fn [tmp]
      (let [instrument (str (fs/path tmp "instrument"))
            scratch (str (fs/path tmp "scratch"))
            _ (fs/create-dirs scratch)
            head (s/init-git-repo! instrument {"README.md" "inst\n"})
            cl-path (s/write-file! (fs/path scratch "checklist.json")
                                   (hjson/write {"items" [{"id" "01-001" "name" "a" "rule" "R" "source" "s:1"}]
                                                 "counts" {"total" 1}}))
            inst-cl (s/write-file! (fs/path instrument "harness" "cycles" "02" "checklist.json") (slurp cl-path))
            v-path (s/write-file! (fs/path scratch "verdicts.json")
                                  (hjson/compact-json [{"id" "01-001" "verdict" "pass" "evidence" "ok"}]))
            _ (s/write-file! (fs/path scratch "score-input.json")
                             (hjson/compact-json {"schema" "loyly.score-input.v1" "source_commit" head
                                                  "candidate_sha256" (d/sha256-string "cand")
                                                  "checklist_sha256" (d/sha256-string "wrong-checklist")
                                                  "verdicts_sha256" (d/file-sha256 v-path)}))
            scores-path (fs/path instrument "harness" "cycles" "02" "scores.json")]
        (s/assert! (fs/regular-file? inst-cl) "instrument checklist present")
        (s/assert-throws! #(receipt/verify-scored-cycle {:scratch scratch :instrument instrument :verdicts-file v-path :cycle "02"})
                          #"differ from the bound" "mismatched checklist digest refuses")
        (s/assert! (not (fs/exists? scores-path)) "no score record written on refusal")
        (let [bad-v (s/write-file! (fs/path scratch "bad-verdicts.json")
                                   (hjson/compact-json [{"id" "99-999" "verdict" "pass" "evidence" "x"}]))]
          (with-redefs [hjson/refuse (fn [msg] (throw (ex-info msg {:refused true})))]
            (s/assert-throws! #(oracle/score-cycle {:root instrument :cycle "02" :verdicts-path bad-v})
                              #"not on the checklist" "score refuses unknown id"))
          (s/assert! (not (fs/exists? scores-path)) "no scores.json created on refusal"))))))

(defn check-cycle-009 [repo]
  (s/with-live-fixture repo
    (fn [{:keys [controller scratch schemas-dir instructions-dir config]}]
      (live/check-live-run config :root controller
                           :schemas-dir schemas-dir :instructions-dir instructions-dir
                           :make-checklist false)
      (s/assert-all! [[(not (fs/exists? (fs/path scratch "pi-audit.sqlite"))) "no worker audit db created"]
                      [(not (fs/exists? (fs/path scratch "score-input.json"))) "no score input written"]]))))
