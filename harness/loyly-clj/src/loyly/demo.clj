(ns loyly.demo
  "Smoke loyly-clj (.cljc + formal): measure + loyly + receipt + verdicts + grading-room digests."
  (:require [babashka.cli :as cli]
            [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]
            [loyly.allure-results :as allure]
            [loyly.blind-review :as blind]
            [loyly.builder-adapter :as builder]
            [loyly.continuation :as cont]
            [loyly.cycle-core :as life]
            [loyly.cycle-effects :as effects]
            [loyly.digest :as d]
            [loyly.drivers :as drivers]
            [loyly.evidence.panel-policy :as panel-pol]
            [loyly.evidence.validate-identity :as ident]
            [loyly.evidence.validate-verdicts :as contracts]
            [loyly.formal.models :as formal]
            [loyly.formal.trace :as ftrace]
            [loyly.gate-adapter :as gate]
            [loyly.gen-checklist :as checklist]
            [loyly.grader-shards :as shards]
            [loyly.grading-room :as room]
            [loyly.hjson :as hjson]
            [loyly.launch-config :as launch]
            [loyly.live-contract :as live]
            [loyly.panel-adapter :as panel-ad]
            [loyly.panel-compile :as compile]
            [loyly.panel-selection :as panel]
            [loyly.panel-vm :as panel-vm]
            [loyly.project.loyly :as loyly]
            [loyly.receipt-fields :as fields]
            [loyly.replay-evidence :as replay]
            [loyly.score :as score]
            [loyly.score-receipt :as receipt]
            [loyly.scoreboard :as board]
            [loyly.validate-verdicts :as vv]
            [loyly.worker-config :as worker]))

(defn- die [msg]
  (hjson/err (str msg "\n"))
  (System/exit 1))

(defn- check! [ok? msg]
  (when-not ok? (die msg)))

(defn- sh! [& args]
  (let [{:keys [exit out err]} @(p/process (vec args) {:out :string :err :string})]
    (check! (zero? exit) (str (str/join " " args) " failed: " err out))
    out))

(defn- hex [n ch] (apply str (repeat n ch)))

(defn -main [& args]
  (let [repo (fs/file (fs/absolutize (or (:root (cli/parse-opts args)) ".")))
        scratch (fs/file (fs/temp-dir) (str "loyly-clj-" (System/currentTimeMillis)))
        instrument (fs/file scratch "instrument")
        checklist-file (fs/file scratch "checklist.json")]
    (fs/create-dirs (fs/path scratch "harness" "cycles" "02"))
    (sh! "git" "clone" "-q" "--depth" "1" (str "file://" repo) (str instrument))
    (doseq [d (fs/list-dir (fs/path instrument "docs" "plan"))
            :when (and (fs/directory? d) (not= (fs/file-name d) loyly/BOOKING_SLICE))]
      (fs/delete-tree d))
    (fs/delete-tree (fs/path instrument "harness" "cycles" "02"))
    (fs/create-dirs (fs/path instrument "harness" "cycles" "02"))
    (checklist/generate {:root (str instrument) :out (str checklist-file)})
    (fs/copy checklist-file (fs/path instrument "harness" "cycles" "02" "checklist.json"))
    (let [checklist (hjson/read-json (slurp checklist-file :encoding "UTF-8"))
          items (get checklist "items")
          sources (->> items
                       (map #(second (re-matches #"^(docs/plan/\d\d-[a-z][a-z0-9-]*/spec\.feature):\d+$"
                                                 (get % "source"))))
                       set sort vec)
          specs (mapv #(array-map "file" % "sha256" (d/file-sha256 (fs/path instrument %))) sources)
          pi-durable (fs/file instrument "harness" "pi-durable")
          panel-plan (hjson/read-json (slurp (fs/file pi-durable loyly/DEFAULT_PANEL_PLAN) :encoding "UTF-8"))
          panel-sel (panel/validate-panel-selection panel-plan checklist)
          workers (panel-vm/specialist-workers panel-plan pi-durable)
          cert (ftrace/certificate (str repo))
          cat (drivers/catalog)
          shard-parts (shards/partition-by-rule items 2)]
      (check! (loyly/requires-blind-handoff loyly/PROJECT_ID items) "expected booking-core checklist to require blind handoff")
      (check! (= "pass" (:verdict (loyly/parse-blind-agent-answer
                                   "REQUEST: pukuhuone 9 | Thursday | 17:00"
                                   "pukuhuone 9 is closed Monday; try Thursday 17:00 instead.")))
              "blind answer parse failed")
      (blind/validate-blind-response-shape
       (array-map "schema" loyly/BLIND_RESPONSE "packet_sha256" (hex 64 "c")
                  "reviewer_kind" "agent" "reviewer" "spike-agent"
                  "had_not_read_configuration" true "saw_only_refusal" true
                  "answer" "REQUEST: pukuhuone 9 | Thursday | 17:00"
                  "verdict" "pass" "reason" "named from refusal" "reviewed_at" 1)
       (hex 64 "c"))
      (live/verify-selected-specs (str instrument) (array-map "specs" specs) checklist)
      (check! (= 3 (count workers)) "expected three legacy specialist workers")
      (check! (seq (:specialists panel-sel)) "expected specialist checks on booking-core panel plan")
      (check! (contracts/selected-checklist? checklist) "contracts selected-checklist? rejected booking-core")
      (check! (and (:registry-digest cert) (get-in cert [:panel :ok])) "formal certificate failed")
      (formal/assert! :sha256 (:registry-digest cert))
      (check! (= ["pi" "adapter"] (mapv :id (:drivers cat))) "drivers catalog drifted (expected pi/adapter)")
      (doseq [drv (:drivers cat)]
        (when-let [ext (:extension drv)] (check! (fs/regular-file? (fs/path repo ext)) (str "driver extension missing: " ext)))
        (when-let [skill (:skill drv)] (check! (fs/regular-file? (fs/path repo skill)) (str "adapter skill missing: " skill))))

      ;; Gate / builder receipt helpers against scratch fixtures.
      (let [gate-out (fs/file scratch "gate-out")
            cand-sha (hex 64 "a")
            room-path (str (fs/absolutize instrument))
            ev (fs/file scratch "builder-evidence" "launch-1")
            instr (fs/file scratch "builder-instr.txt")
            img (fs/file scratch "builder-image")
            instr-abs (str (fs/absolutize instr))
            img-abs (str (fs/absolutize img))]
        (fs/create-dirs gate-out)
        (hjson/spit-utf8 (fs/file gate-out "gate.log") "gate ok\n")
        (hjson/spit-utf8 (fs/file gate-out "receipt.txt")
                         (str "room=" room-path "\ncandidate_sha256=" cand-sha "\nexit=0\nlog_sha256="
                              (d/file-sha256 (fs/file gate-out "gate.log")) "\n"))
        (check! (= 0 (:exit (gate/read-gate-receipt (str (fs/absolutize gate-out)) room-path cand-sha)))
                "gate receipt parse failed")
        (fs/create-dirs ev)
        (hjson/spit-utf8 instr "build\n")
        (fs/create-dirs img)
        (hjson/spit-utf8 (fs/file img "manifest.json") (hjson/compact-json {"assets" {} "checksums" {}}))
        (hjson/spit-utf8 (fs/file ev "launch.txt")
                         (str "session_id=s1\nrequest_id=s1\ninstruction_sha256=" (hex 64 "b")
                              "\nmodel=test\nroom=" room-path "\nbuilder_image=" img-abs "\n"))
        (check! (builder/has-builder-launch? (str (fs/absolutize (fs/parent ev))) "s1" "s1") "builder launch lookup failed")
        (check! (= "s1" (get (fields/parse-fields (fs/file ev "launch.txt")) "session_id")) "receipt fields parse failed")
        (check! (:reconciled (builder/reconcile-builder-launch
                              {:command instr-abs :room room-path :instruction instr-abs :image img-abs
                               :evidence-dir (str (fs/absolutize (fs/parent ev))) :state-root (str (fs/absolutize scratch))
                               :session-id "s1" :request-id "s1" :instruction-sha256 (hex 64 "b")
                               :model "test" :readonly-inputs false}))
                "reconcile-builder-launch failed"))

      ;; Worker config, launch env, identity, continuation, panel-compile, blind-probe, effects, replay
      (let [cfg (worker/parse-worker-config (str repo) (str scratch) "repair" {})
            env (launch/worker-environment
                 {:config (array-map "schema" "loyly.pi-live-run.v1" "run_id" "spike" "score_cycle" "02"
                                     "source" (array-map "commit" (hex 40 "0") "checklist_sha256" (hex 64 "c"))
                                     "builder" (array-map "command" "/c" "command_sha256" (hex 64 "1")
                                                          "image" "/i" "image_sha256" (hex 64 "2")
                                                          "model" "m" "instruction_sha256" (hex 64 "3"))
                                     "grader" (array-map "command" "/c" "command_sha256" (hex 64 "1")
                                                         "image" "/i" "image_sha256" (hex 64 "2")
                                                         "model" "g" "settings" "/s" "settings_sha256" (hex 64 "4")
                                                         "instruction_sha256" (hex 64 "5") "schema_sha256" (hex 64 "6")
                                                         "shards" 3))
                  :source "/src"}
                 {"PATH" "/bin" "LOYLY_IGNORED" "x"})
            {:keys [plan-dir slice-key]} (ident/parse-plan-source (get (first items) "source"))
            full (ident/allure-full-name {:project loyly/PROJECT_ID :slice-key slice-key :item-id (get (first items) "id")})
            summary (compile/build-panel-summary-shape
                     {:candidate-sha256 (hex 64 "a") :plan-sha256 (hex 64 "b") :original-score-sha256 (hex 64 "c")
                      :evaluation {:panel-outcome "ready-for-review" :gaps [] :checks [] :items []}})
            manifest (array-map "schema" loyly/PANEL_VM_RUN "source_commit" (hex 40 "0")
                                "candidate_sha256" (hex 64 "a") "allure_schema_sha256" (hex 64 "s")
                                "score_state" "pre-score" "plan_sha256" (hex 64 "b")
                                "parallel_overlap_ms" 7 "producers" [{"started" 1 "stopped" 10} {"started" 2 "stopped" 9}])
            html (str "<form method=\"post\" action=\"/book\"><input name=\"household\"/>"
                      "<select name=\"resource\"><option value=\"r9\">pukuhuone 9</option></select>"
                      "<input name=\"weekday\"/><input name=\"start\"/></form>")
            fx (effects/create-cycle-effects
                {:root (str repo) :scratch (str scratch) :room (str instrument)
                 :cut (str (fs/path scratch "cut")) :source-root (str instrument)
                 :approved-source-repo (str repo) :digest-candidate #(room/candidate-digest %)})
            logged ((:measure-log fx) "spike-measure" #(do {:stdout "ok\n"}))
            selected (panel-ad/select-panel-attempt
                      {:root (str (fs/file scratch "panel-attempts"))
                       :launch (fn [out] (fs/create-dirs out) (hjson/spit-utf8 (fs/file out "manifest.json") "{}\n") {:ok true})
                       :verify (fn [_] {:ok true})})
            ev (replay/summary {"name" "n" "status" "passed" "stage" "finished"
                                "statusDetails" {"message" "ok"} "steps" [] "attachments" []}
                               "01-001" 1 "grade" (hex 64 "d") (str scratch))]
        (compile/verify-specialist-bindings
         {:plan panel-plan :plan-sha256 (hex 64 "b") :manifest manifest
          :candidate-sha256 (hex 64 "a") :schema-sha256 (hex 64 "s")
          :score-sha256 nil :source-commit (hex 40 "0") :specs [1 2]} [])
        (doseq [[ok? msg]
                [[(and (= "repair" (:mode cfg)) (false? (:live cfg))) "worker-config repair mode failed"]
                 [(and (= "spike" (get env "LOYLY_RUN_ID")) (not (contains? env "LOYLY_IGNORED"))) "launch-config env mapping failed"]
                 [(= 2 (count shard-parts)) "expected two grader shards for booking-core rules"]
                 [(and (seq plan-dir) (seq full)) "allure identity helpers failed"]
                 [(str/includes? (cont/continuation-prompt ["01-001" "01-002"]) "@item-01-001") "continuation prompt missing item"]
                 [(= 3 cont/MAX_CONTINUATIONS) "continuation MAX_CONTINUATIONS drifted"]
                 [(vector? (cont/selected-uncarried (str instrument) (str checklist-file))) "selected-uncarried should return a vector"]
                 [(= "gondolin-qemu-vm" (compile/specialist-runtime {"id" "protocol"} {"vm_exit_code" 0} {"schema" loyly/PANEL_VM_RUN}))
                  "panel-compile specialist-runtime failed"]
                 [(= loyly/PANEL_SUMMARY (get summary "schema")) "panel-compile summary shape failed"]
                 [(= "/book" (loyly/booking-form-action html)) "blind-probe booking-form-action failed"]
                 [(str/includes? (loyly/resolve-room-in-public-form html "household=12&resource=%40room%3A9&weekday=Thursday&start=17%3A00"
                                                                    "REQUEST: pukuhuone 9 | Thursday | 17:00")
                                 "resource=r9") "blind-probe resolve-room failed"]
                 [(and (zero? (:code logged)) (= (effects/hash-value "ok\n") (:sha256 logged))) "cycle-effects measure-log failed"]
                 [(and (= 1 (:attempt selected)) (false? (:reconciled selected))) "panel-adapter select-panel-attempt failed"]
                 [(= "loyly.replay-evidence.v1" (get ev "schema")) "replay-evidence summary failed"]
                 [(nil? (replay/project-grade-row [{"stage" "grade" "outcome" "failed"}])) "project-grade-row should skip incomplete grade rows"]
                 [(= ["prepare" "build" "gate" "grade" "blind-review" "score" "panel" "done"] life/PHASES) "cycle-core PHASES drifted"]
                 [((:prove-cut fx)) "prove-cut with no commit should return true"]
                 [(= "pass" (:verdict (blind/parse-review-answer {"answer" "REQUEST: pukuhuone 9 | Thursday | 17:00"}
                                                                 "pukuhuone 9 is closed Monday; try Thursday 17:00 instead.")))
                  "blind parse-review-answer failed"]]]
          (check! ok? msg))
        (doseq [[f label] [[allure/read-allure-results "allure-results read-allure-results"]
                           [replay/project-replay-evidence "project-replay-evidence"]
                           [live/check-live-run "check-live-run"]
                           [live/verify-pinned-agents "verify-pinned-agents"]
                           [gate/live-pid? "gate live-pid?"]
                           [gate/run-gate "gate run-gate"]
                           [builder/run-builder "builder run-builder"]
                           [builder/live-pid? "builder live-pid?"]
                           [panel-ad/run-durable-panel "run-durable-panel"]
                           [panel-ad/run-durable-panel-report "run-durable-panel-report"]
                           [shards/combine-shards "combine-shards"]
                           [loyly/match-public-json-booking "match-public-json-booking"]
                           [blind/prepare-blind-review "prepare-blind-review"]
                           [blind/probe-blind-answer "probe-blind-answer"]
                           [blind/write-blind-agent-allure "write-blind-agent-allure"]
                           [blind/final-verdicts-from-blind-review "final-verdicts-from-blind-review"]
                           [panel-pol/evaluate-panel "panel-policy evaluate-panel"]]]
          (check! (fn? f) (str label " missing"))))

      ;; Blind packet, grading room, scoring, receipts, shards, pinned image
      (let [packet-dir (fs/file scratch "blind-packet")
            refusal "pukuhuone 9 closed Monday; try Thursday 17:00\n"
            _ (do (fs/create-dirs packet-dir)
                  (hjson/spit-utf8 (fs/file packet-dir "refusal.txt") refusal)
                  (hjson/spit-utf8 (fs/file packet-dir "question.txt") loyly/BLIND_QUESTION)
                  (hjson/spit-utf8 (fs/file packet-dir "packet.json")
                                   (hjson/compact-json
                                    (array-map "schema" loyly/BLIND_PACKET "item" loyly/BLIND_ITEM_ID
                                               "candidate_sha256" (hex 64 "a") "checklist_sha256" (hex 64 "b")
                                               "spec_sha256" (hex 64 "e") "allure_results_sha256" (hex 64 "d")
                                               "refusal_sha256" (d/sha256-string refusal)))))
            _ (check! (re-matches #"[0-9a-f]{64}" (:packet-sha256 (blind/verify-packet-files (str packet-dir))))
                      "verify-packet-files failed")
            verdicts (mapv (fn [item]
                             (if (= (get item "id") loyly/BLIND_ITEM_ID)
                               (array-map "id" loyly/BLIND_ITEM_ID "verdict" "fail" "evidence" (str loyly/PENDING_SUBAGENT " (spike)"))
                               (array-map "id" (get item "id") "verdict" "pass" "evidence" (str "observed " (get item "id")))))
                           items)
            verdicts-file (fs/file scratch "verdicts.json")
            room-dir (fs/file scratch "grading-room")
            _ (do (hjson/spit-utf8 verdicts-file (hjson/compact-json verdicts))
                  (fs/create-dirs (fs/path room-dir "work"))
                  (fs/copy checklist-file (fs/path room-dir "checklist.json"))
                  (hjson/spit-utf8 (fs/file room-dir "work" "verdicts.json") (hjson/compact-json verdicts))
                  (hjson/spit-utf8 (fs/file room-dir "work" "surprises.json") "[]")
                  (hjson/spit-utf8 (fs/file room-dir loyly/BLIND_REFUSAL_FILE) refusal))
            judged (vv/validate-verdicts (str room-dir))
            _ (check! (pos? (:pass judged)) "expected some passing verdicts")
            cand (fs/file scratch "candidate")
            _ (do (fs/create-dirs (fs/path cand "impl"))
                  (hjson/spit-utf8 (fs/file cand "impl" "start.sh") "#!/bin/sh\necho ok\n")
                  (fs/set-posix-file-permissions (fs/path cand "impl" "start.sh") "rwxr-xr-x"))
            cand-sha (room/candidate-digest (str cand))
            schema-file (fs/file repo "harness" "pi-durable" "allure-lifecycle-result.schema.json")
            _ (check! (fs/regular-file? schema-file) (str "missing schema at " schema-file))
            checklist-sha (d/file-sha256 checklist-file)
            schema-sha (d/file-sha256 schema-file)
            grade-out (fs/file scratch "grade-out")
            receipt-map (room/prepare-grading-room
                         {:source-room (str instrument) :candidate-room (str cand)
                          :checklist-file (str (fs/absolutize checklist-file))
                          :schema-file (str (fs/absolutize schema-file))
                          :out (str (fs/absolutize grade-out))
                          :candidate-sha256 cand-sha :checklist-sha256 checklist-sha :schema-sha256 schema-sha})
            _ (room/verify-grading-room
               {:out (str (fs/absolutize grade-out)) :candidate-sha256 cand-sha
                :checklist-sha256 checklist-sha :schema-sha256 schema-sha})
            _ (score/score-cycle {:root (str instrument) :cycle "02" :verdicts-path (str verdicts-file)})
            _ (receipt/bind-score-input
               {:scratch (str scratch) :source-root (str repo) :instrument (str instrument)
                :candidate-sha256 cand-sha :verdicts-file (str verdicts-file) :score-cycle "02"})
            verified (receipt/verify-scored-cycle
                      {:scratch (str scratch) :instrument (str instrument)
                       :verdicts-file (str verdicts-file) :cycle "02"})
            board (board/report {:root (str instrument) :cycle "02"})
            plan-path (fs/file pi-durable loyly/DEFAULT_PANEL_PLAN)
            here (fs/file scratch "panel-plans")
            img (fs/file scratch "pinned-image")]
        (check! (map? (:binding (panel-vm/panel-score-context (str scratch)))) "panel-score-context binding missing")
        (check! (= 2 (count (shards/prepare-shards
                             {:grading-room (str (fs/absolutize grade-out)) :source-room (str instrument)
                              :scratch (str scratch) :schema-file (str (fs/absolutize schema-file))
                              :candidate-sha256 cand-sha :schema-sha256 schema-sha :shard-count 2})))
                "prepare-shards expected two shards")
        (fs/create-dirs here)
        (fs/copy plan-path (fs/path here loyly/DEFAULT_PANEL_PLAN))
        (check! (.endsWith ^String (replay/panel-plan-for-manifest (str here) {"plan_sha256" (d/file-sha256 plan-path)})
                           loyly/DEFAULT_PANEL_PLAN)
                "panel-plan-for-manifest failed")
        (fs/create-dirs img)
        (hjson/spit-utf8 (fs/file img "manifest.json")
                         (hjson/compact-json {"assets" {"rootfs" "rootfs.tar"} "checksums" {"rootfs" (d/sha256-string "root")}}))
        (hjson/spit-utf8 (fs/file img "rootfs.tar") "root")
        (live/verify-pinned-image (str img) (d/file-sha256 (fs/file img "manifest.json")))
        (check! (pos? (count (get (live/derive-approved-checklist
                                   {:config (array-map "schema" "loyly.pi-live-run.v1"
                                                       "source" (array-map "checklist_sha256" checklist-sha "specs" specs))
                                    :source (str instrument) :scratch (str (fs/file scratch "approved"))})
                                  "items")))
                "derive-approved-checklist failed")
        (hjson/out (str "loyly-clj demo OK: " (:score verified) " pass=" (:pass judged)
                        " plans=" (count (get receipt-map "sourcePlans"))
                        " panel-specialists=" (count workers) " shards=" (count shard-parts)
                        " blind-item=" loyly/BLIND_ITEM_ID "\n"
                        (str/trim-newline (:text board)) "\nscratch=" scratch "\n")))))
  nil)
