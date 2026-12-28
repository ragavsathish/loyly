#!/usr/bin/env bash
set -euo pipefail
DIR="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$DIR/../.." && pwd)"
cd "$DIR"
bb -e "
(require '[babashka.fs :as fs]
         '[clojure.string :as str]
         '[loyly.digest :as d]
         '[loyly.formal.models :as models]
         '[loyly.hjson :as hjson]
         '[loyly.panel-compile :as panel-compile]
         '[loyly.reassess-panel :as reassess]
         '[loyly.render-allure :as render-allure]
         '[loyly.replay-export :as replay-export]
         '[loyly.sandbox :as sandbox])
(defn hex [n c] (apply str (repeat n c)))
(defn wf! [p s] (fs/create-dirs (fs/parent p)) (spit (str p) s :encoding \"UTF-8\") (str p))
;; @cycle-007
(let [tmp (str (fs/create-temp-dir {:prefix \"loyly-pdr-\"}))]
  (try
    (let [vf (wf! (fs/path tmp \"final-verdicts.json\") (hjson/compact-json [{\"id\" \"01-001\" \"verdict\" \"pass\" \"evidence\" \"ok\"}]))
          before (d/file-sha256 vf)
          summary (panel-compile/build-panel-summary-shape
                   {:candidate-sha256 (d/sha256-string \"cand\") :plan-sha256 (d/sha256-string \"plan\")
                    :original-score-sha256 before
                    :evaluation {:panel-outcome \"not-ready\" :gaps [\"runtime-gap\"]
                                 :checks [{\"id\" \"check-1\"}] :items [\"01-001\"]}})
          report (models/generate :panel-report :seed 1)]
      (assert (= \"not-ready\" (get summary \"panel_outcome\")))
      (assert (true? (get report \"original_score_unchanged\")))
      (assert (= before (d/file-sha256 vf))))
    (println \"  ok    @cycle-007\")
    ;; @cycle-010
    (assert (try (reassess/check-reassessment {\"schema\" \"loyly.pi-panel-reassessment.v1\"} {:root \"$REPO\"}) false (catch Exception _ true)))
    (println \"  ok    @cycle-010\")
    ;; @cycle-011
    (let [out (str (fs/path tmp \"reassess\"))
          vm-dir (str (fs/path tmp \"vm\"))
          rep-dir (str (fs/path tmp \"report\"))
          h40 (hex 40 \"a\") h64 (hex 64 \"b\")
          _ (do (fs/create-dirs out)
                (wf! (fs/path vm-dir \"manifest.json\") \"{\\\"ok\\\":true}\\n\")
                (wf! (fs/path rep-dir \"panel-manifest.json\") \"{\\\"ok\\\":true}\\n\"))
          base {:config {\"controller_commit\" h40 \"source_commit\" h40 \"candidate_sha256\" h64 \"plan_sha256\" h64}
                :out out :score {:score-sha256 h64 :score \"10/11\"}
                :input {\"panel_manifest_sha256\" h64} :vm-dir vm-dir :vm-attempt 1
                :report-dir rep-dir :report-attempt 1 :panel-outcome \"ready\" :allure-cases 12}
          r (reassess/finalize-reassessment-receipt base)]
      (assert (true? (get r \"original_cycle_unchanged\")))
      (assert (try (reassess/finalize-reassessment-receipt (assoc base :panel-outcome \"not-ready\")) false (catch Exception _ true))))
    (println \"  ok    @cycle-011\")
    ;; @cycle-016
    (let [d1 (str (fs/path tmp \"run-fixture\"))
          _ (fs/create-dirs d1)
          r1 (replay-export/export-run d1 [{\"seq\" 1 \"stage\" \"build\" \"outcome\" \"completed\" \"fixture\" true \"path\" (str d1 \"/work\")}])]
      (assert (= \"fixture evidence\" (get r1 \"provenance\")))
      (assert (not (str/includes? (slurp (str (fs/path d1 \"audit.v1.jsonl\"))) d1))))
    (println \"  ok    @cycle-016\")
    ;; @cycle-017
    (let [sc (str (fs/path tmp \"scored\"))]
      (wf! (fs/path sc \"fenced-room\" \"impl\" \"app.txt\") \"mutated\\n\")
      (wf! (fs/path sc \"grading-room\" \".grading-room.json\") (hjson/compact-json {\"blindReview\" false}))
      (wf! (fs/path sc \"score-input.json\") (hjson/compact-json {\"schema\" \"loyly.score-input.v1\" \"candidate_sha256\" (hex 64 \"0\")}))
      (assert (try (render-allure/render-scored-allure sc {:pi-durable \"$REPO/harness/schemas\" :audit-rows []}) false (catch Exception _ true))))
    (println \"  ok    @cycle-017\")
    ;; @cycle-018 & @cycle-019
    (let [room (str (fs/path tmp \"room\")) work (str (fs/path room \"work\"))]
      (doseq [p [(fs/path room \"plan\") (fs/path room \"impl\") work]] (fs/create-dirs p))
      (let [dcmd (sandbox/build-command (sandbox/room-spec :grader {:backend \"docker\" :room room :work work :image \"node:22-alpine\" :cmd [\"node\" \"grade.mjs\"]}))]
        (assert (some #{\"--cap-drop\"} (:cmd dcmd)))
        (assert (some #{\"none\"} (:cmd dcmd))))
      (assert (try (sandbox/validate-compose-config {\"services\" {\"app\" {\"image\" \"alpine\" \"privileged\" true}}}) false (catch Exception _ true))))
    (println \"  ok    @cycle-018\")
    (println \"  ok    @cycle-019\")
    (finally (fs/delete-tree tmp))))
(println \"pi-durable-runner plugin OK (7/7)\")
"
