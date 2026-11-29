(ns loyly.spec-check
  "Executable Gherkin spec runner for harness/specs/cycle.spec.feature and
   harness/project/loyly/cycle.spec.feature.

   Enforces strict 1-to-1 bidirectional tag coverage and executes every
   @cycle-*, @formal-*, @loyly-cycle-*, and @loyly-formal-* scenario against
   the real loyly.* and loyly.formal.* modules."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.set :as set]
            [clojure.string :as str]
            [loyly.builder-host :as builder-host]
            [loyly.cycle-oci :as cycle-oci]
            [loyly.digest :as d]
            [loyly.formal.cycle :as formal-cycle]
            [loyly.formal.main :as formal-main]
            [loyly.formal.models :as models]
            [loyly.formal.props :as props]
            [loyly.formal.theory :as theory]
            [loyly.formal.trace :as trace]
            [loyly.gen-checklist :as checklist]
            [loyly.hjson :as hjson]
            [loyly.launch-config :as launch-config]
            [loyly.live-contract :as live]
            [loyly.measure-allure :as measure]
            [loyly.panel-compile :as panel-compile]
            [loyly.panel-vm :as panel-vm]
            [loyly.project.loyly :as loyly]
            [loyly.reassess-panel :as reassess]
            [loyly.render-allure :as render-allure]
            [loyly.replay-export :as replay-export]
            [loyly.sandbox :as sandbox]
            [loyly.score :as score]
            [loyly.score-receipt :as receipt]))

(def ^:private TAG-RE #"^@(cycle-\d+|formal-\d+|loyly-cycle-\d+|loyly-formal-\d+)$")
(def ^:private SCENARIO-RE #"^\s*Scenario(?: Outline)?:\s*(.+?)\s*$")

(defn- default-repo []
  (let [cwd (str (fs/cwd))
        candidate (fs/path cwd ".." "..")]
    (if (fs/directory? (fs/path candidate "harness"))
      (str (fs/absolutize candidate))
      (str (fs/absolutize (fs/path cwd ".." ".." ".."))))))

(defn- parse-feature-scenarios
  "Extract tagged scenarios from a Gherkin .feature file."
  [repo rel-path]
  (let [full (fs/path repo rel-path)
        _ (when-not (fs/regular-file? full)
            (throw (ex-info (str "missing feature file: " rel-path) {:path (str full)})))
        lines (str/split-lines (slurp (str full) :encoding "UTF-8"))]
    (loop [idx 0
           pending-tags []
           acc []]
      (if (>= idx (count lines))
        acc
        (let [line (nth lines idx)
              trimmed (str/trim line)]
          (cond
            (str/starts-with? trimmed "@")
            (let [tags (->> (str/split trimmed #"\s+")
                            (filter #(re-matches TAG-RE %))
                            vec)]
              (recur (inc idx) (into pending-tags tags) acc))

            (re-matches SCENARIO-RE line)
            (let [title (second (re-matches SCENARIO-RE line))]
              (when (empty? pending-tags)
                (throw (ex-info (str "unstamped scenario in " rel-path ":" (inc idx) ": " title)
                                {:file rel-path :line (inc idx)})))
              (recur (inc idx)
                     []
                     (into acc
                           (map (fn [t]
                                  {:tag t
                                   :scenario title
                                   :file rel-path
                                   :line (inc idx)})
                                pending-tags))))

            (or (str/blank? trimmed) (str/starts-with? trimmed "#"))
            (recur (inc idx) pending-tags acc)

            :else
            (recur (inc idx) [] acc)))))))

(defn- with-temp-dir [f]
  (let [tmp (fs/create-temp-dir {:prefix "loyly-spec-"})]
    (try
      (f (str tmp))
      (finally
        (fs/delete-tree tmp)))))

(defn- git! [dir & args]
  (let [{:keys [exit out err]}
        @(p/process (into ["git" "-C" (str dir)] args)
                    {:out :string :err :string})]
    (when-not (zero? exit)
      (throw (ex-info (str "git failed: " (str/join " " args) " -> " err)
                      {:dir dir :args args :exit exit :err err})))
    (str/trim out)))

(defn- write-file! [path content]
  (fs/create-dirs (fs/parent path))
  (spit (str path) content :encoding "UTF-8")
  (str path))

(defn- init-git-repo! [dir files-map]
  (fs/create-dirs dir)
  (git! dir "init" "-q")
  (git! dir "config" "user.name" "Loyly Spec")
  (git! dir "config" "user.email" "spec@loyly.test")
  (doseq [[rel content] files-map]
    (write-file! (fs/path dir rel) content))
  (git! dir "add" "-A")
  (git! dir "commit" "-q" "-m" "fixture")
  (git! dir "rev-parse" "HEAD"))

(defn- assert! [pred msg]
  (when-not pred
    (throw (ex-info (str "assertion failed: " msg) {}))))

(defn- assert-throws! [f pattern msg]
  (let [thrown (try
                 (f)
                 nil
                 (catch Exception e e))]
    (when-not thrown
      (throw (ex-info (str "expected failure (" msg ") but succeeded") {})))
    (let [m (or (ex-message thrown) (str thrown))]
      (when (and pattern (not (re-find pattern m)))
        (throw (ex-info (str "unexpected error message for " msg ": " m)
                        {:expected pattern :actual m}))))
    thrown))

(defn- make-pinned-live-fixture!
  "Build isolated clean controller + source git repos and a valid live-run v1 contract."
  [tmp repo]
  (let [pi-durable (str (fs/path repo "harness" "pi-durable"))
        spec-rel (str "docs/plan/" loyly/BOOKING_SLICE "/spec.feature")
        spec-src (slurp (str (fs/path repo spec-rel)) :encoding "UTF-8")
        controller (str (fs/path tmp "controller"))
        source (str (fs/path tmp "source"))
        scratch (str (fs/path tmp "scratch"))
        image (str (fs/path tmp "image"))
        wrapper (write-file! (fs/path tmp "bin" "wrapper.sh") "#!/bin/sh\nexit 0\n")
        settings (write-file! (fs/path tmp "settings.json") "{}\n")
        kernel (write-file! (fs/path image "vmlinux") "dummy-kernel\n")
        manifest-content (hjson/compact-json
                          {"assets" {"kernel" "vmlinux"}
                           "checksums" {"kernel" (d/file-sha256 kernel)}})
        manifest (write-file! (fs/path image "manifest.json") (str manifest-content "\n"))
        controller-head (init-git-repo! controller {"README.md" "controller\n"})
        source-head (init-git-repo! source {spec-rel spec-src})
        checklist-tmp (str (fs/path tmp "derived-checklist.json"))
        _ (checklist/generate {:root source :out checklist-tmp})
        checklist-sha (d/file-sha256 checklist-tmp)
        spec-sha (d/file-sha256 (str (fs/path source spec-rel)))
        wrapper-sha (d/file-sha256 wrapper)
        settings-sha (d/file-sha256 settings)
        image-sha (d/file-sha256 manifest)
        builder-instr-sha (d/file-sha256 (str (fs/path pi-durable "builder-instruction.md")))
        grader-instr-sha (d/file-sha256 (str (fs/path pi-durable "grader-instruction-01.md")))
        blind-instr-sha (d/file-sha256 (str (fs/path pi-durable "blind-agent-instruction.md")))
        schema-sha (d/file-sha256 (str (fs/path pi-durable "allure-lifecycle-result.schema.json")))
        panel-plan-sha (d/file-sha256 (str (fs/path pi-durable loyly/DEFAULT_PANEL_PLAN)))
        config {"schema" "loyly.pi-live-run.v1"
                "run_id" "spec-check-01"
                "score_cycle" "02"
                "controller_commit" controller-head
                "source" {"repo" source
                          "commit" source-head
                          "checklist_sha256" checklist-sha
                          "specs" [{"file" spec-rel "sha256" spec-sha}]}
                "scratch" scratch
                "builder" {"command" wrapper
                           "command_sha256" wrapper-sha
                           "image" image
                           "image_sha256" image-sha
                           "model" "openai-codex/builder-test"
                           "instruction_sha256" builder-instr-sha}
                "grader" {"command" wrapper
                          "command_sha256" wrapper-sha
                          "image" image
                          "image_sha256" image-sha
                          "model" "anthropic/grader-test"
                          "instruction_sha256" grader-instr-sha
                          "settings" settings
                          "settings_sha256" settings-sha
                          "schema_sha256" schema-sha
                          "shards" 2}
                "blind" {"command" wrapper
                         "command_sha256" wrapper-sha
                         "image" image
                         "image_sha256" image-sha
                         "model" "anthropic/blind-test"
                         "instruction_sha256" blind-instr-sha
                         "settings" settings
                         "settings_sha256" settings-sha}
                "panel" {"image" image
                         "image_sha256" image-sha
                         "plan_file" loyly/DEFAULT_PANEL_PLAN
                         "plan_sha256" panel-plan-sha}}]
    {:controller controller
     :source source
     :scratch scratch
     :pi-durable pi-durable
     :config config}))

;;; --- Executable scenario checks --------------------------------------------

(defn- check-cycle-001 [repo]
  (with-temp-dir
    (fn [tmp]
      (let [{:keys [controller pi-durable config]} (make-pinned-live-fixture! tmp repo)
            res (live/check-live-run config :root controller :pi-durable pi-durable)]
        (assert! (= (:config res) config) "check-live-run returns verified config")))))

(defn- check-cycle-002 [repo]
  (with-temp-dir
    (fn [tmp]
      (let [{:keys [controller pi-durable config]} (make-pinned-live-fixture! tmp repo)
            bad-commit (assoc config "controller_commit" (apply str (repeat 40 "0")))]
        (assert-throws!
         #(live/check-live-run bad-commit :root controller :pi-durable pi-durable)
         #"dirty or differs"
         "mismatched controller commit")
        (write-file! (fs/path controller "dirty.txt") "uncommitted\n")
        (assert-throws!
         #(live/check-live-run config :root controller :pi-durable pi-durable)
         #"dirty or differs"
         "dirty controller working tree")))))

(defn- check-cycle-003 [repo]
  (with-temp-dir
    (fn [tmp]
      (let [{:keys [controller source pi-durable config]} (make-pinned-live-fixture! tmp repo)
            inside-source (assoc config "scratch" (str (fs/path source "nested-scratch")))
            same-root (assoc-in config ["source" "repo"] controller)]
        (assert-throws!
         #(live/check-live-run inside-source :root controller :pi-durable pi-durable)
         #"separate"
         "scratch inside source")
        (assert-throws!
         #(live/check-live-run same-root :root controller :pi-durable pi-durable)
         #"separate"
         "source equals controller root")))))

(defn- check-cycle-004 [repo]
  (with-temp-dir
    (fn [tmp]
      (let [{:keys [controller pi-durable config]} (make-pinned-live-fixture! tmp repo)
            same-model (assoc-in config ["grader" "model"] (get-in config ["builder" "model"]))]
        (assert-throws!
         #(live/check-live-run same-model :root controller :pi-durable pi-durable)
         #"different models"
         "builder and grader share model")))))

(defn- check-cycle-005 [repo]
  (with-temp-dir
    (fn [tmp]
      (let [{:keys [controller pi-durable config]} (make-pinned-live-fixture! tmp repo)
            v2 (-> config
                   (dissoc "blind" "panel")
                   (assoc "schema" "harness.pi-live-run.v2"
                          "project" loyly/PROJECT_ID))]
        (assert-throws!
         #(live/check-live-run v2 :root controller :pi-durable pi-durable)
         #"blind-review contract"
         "v2 contract missing blind agent for project requiring blind handoff")))))

(defn- check-cycle-006 [_repo]
  (let [p (formal-cycle/path)
        i-blind (.indexOf p "blind-review")
        i-score (.indexOf p "score")
        i-panel (.indexOf p "panel")]
    (assert! (and (>= i-blind 0) (< i-blind i-score)) "blind-review precedes score")
    (assert! (and (>= i-panel 0) (< i-score i-panel)) "panel follows score")
    (assert! (= #{"done"} formal-cycle/F) "done is the only terminal phase")))

(defn- check-cycle-007 [_repo]
  (with-temp-dir
    (fn [tmp]
      (let [verdicts-file (write-file! (fs/path tmp "final-verdicts.json")
                                       (hjson/compact-json [{"id" "01-001" "verdict" "pass" "evidence" "ok"}]))
            before-sha (d/file-sha256 verdicts-file)
            summary (panel-compile/build-panel-summary-shape
                     {:candidate-sha256 (d/sha256-string "cand")
                      :plan-sha256 (d/sha256-string "plan")
                      :original-score-sha256 before-sha
                      :evaluation {:panel-outcome "not-ready"
                                   :gaps ["runtime-gap"]
                                   :checks [{"id" "check-1"}]
                                   :items ["01-001"]}})
            report (models/generate :panel-report :seed 1)]
        (assert! (= "not-ready" (get summary "panel_outcome")) "not-ready outcome recorded")
        (assert! (= before-sha (get summary "original_score_sha256")) "summary binds original score digest")
        (assert! (true? (get report "original_score_unchanged")) "panel report records original_score_unchanged=true")
        (assert! (= before-sha (d/file-sha256 verdicts-file)) "filed verdicts unchanged on disk")))))

(defn- check-cycle-008 [_repo]
  (with-temp-dir
    (fn [tmp]
      (let [instrument (str (fs/path tmp "instrument"))
            scratch (str (fs/path tmp "scratch"))
            _ (fs/create-dirs scratch)
            head (init-git-repo! instrument {"README.md" "inst\n"})
            cl-path (write-file! (fs/path scratch "checklist.json")
                                 (hjson/write {"items" [{"id" "01-001" "name" "a" "rule" "R" "source" "s:1"}]
                                               "counts" {"total" 1}}))
            inst-cl (write-file! (fs/path instrument "harness" "cycles" "02" "checklist.json")
                                 (slurp cl-path))
            v-path (write-file! (fs/path scratch "verdicts.json")
                                (hjson/compact-json [{"id" "01-001" "verdict" "pass" "evidence" "ok"}]))
            _ (write-file! (fs/path scratch "score-input.json")
                           (hjson/compact-json {"schema" "loyly.score-input.v1"
                                                "source_commit" head
                                                "candidate_sha256" (d/sha256-string "cand")
                                                "checklist_sha256" (d/sha256-string "wrong-checklist")
                                                "verdicts_sha256" (d/file-sha256 v-path)}))]
        (assert! (fs/regular-file? inst-cl) "instrument checklist present")
        (assert-throws!
         #(receipt/verify-scored-cycle {:scratch scratch
                                        :instrument instrument
                                        :verdicts-file v-path
                                        :cycle "02"})
         #"differ from the bound"
         "mismatched checklist digest refuses")
        (assert! (not (fs/exists? (fs/path instrument "harness" "cycles" "02" "scores.json")))
                 "no score record written on refusal")
        ;; Also verify score tool refuses unknown id without writing scores.json
        (let [bad-v (write-file! (fs/path scratch "bad-verdicts.json")
                                 (hjson/compact-json [{"id" "99-999" "verdict" "pass" "evidence" "x"}]))]
          (with-redefs [hjson/refuse (fn [msg] (throw (ex-info msg {:refused true})))]
            (assert-throws!
             #(score/score-cycle {:root instrument :cycle "02" :verdicts-path bad-v})
             #"not on the checklist"
             "score refuses unknown id"))
          (assert! (not (fs/exists? (fs/path instrument "harness" "cycles" "02" "scores.json")))
                   "no scores.json created on refusal"))))))

(defn- check-cycle-009 [repo]
  (with-temp-dir
    (fn [tmp]
      (let [{:keys [controller scratch pi-durable config]} (make-pinned-live-fixture! tmp repo)]
        (live/check-live-run config :root controller :pi-durable pi-durable :make-checklist false)
        (assert! (not (fs/exists? (fs/path scratch "pi-audit.sqlite"))) "no worker audit db created")
        (assert! (not (fs/exists? (fs/path scratch "score-input.json"))) "no score input written")))))

(defn- check-cycle-010 [repo]
  (with-temp-dir
    (fn [tmp]
      (assert-throws!
       #(reassess/check-reassessment {"schema" "loyly.pi-panel-reassessment.v1"}
                                     {:root repo})
       #"fully pinned"
       "unpinned reassessment contract refused")
      (let [hex40 (apply str (repeat 40 "a"))
            hex64 (apply str (repeat 64 "b"))
            outside-cfg {"schema" "loyly.pi-panel-reassessment.v1"
                         "controller_commit" hex40
                         "source_commit" hex40
                         "candidate_sha256" hex64
                         "score_sha256" hex64
                         "plan_sha256" hex64
                         "image_sha256" hex64
                         "original" (str (fs/path tmp "orig"))
                         "out" (str (fs/path tmp "outside"))
                         "image" (str (fs/path tmp "image"))}]
        (assert-throws!
         #(reassess/check-reassessment outside-cfg {:root repo})
         #"private directory in the original scratch"
         "output outside original scratch refused")))))

(defn- check-cycle-011 [repo]
  (with-temp-dir
    (fn [tmp]
      (let [out (str (fs/path tmp "reassess"))
            vm-dir (str (fs/path tmp "vm"))
            report-dir (str (fs/path tmp "report"))
            _ (fs/create-dirs out)
            _ (write-file! (fs/path vm-dir "manifest.json") "{\"ok\":true}\n")
            _ (write-file! (fs/path report-dir "panel-manifest.json") "{\"ok\":true}\n")
            hex40 (apply str (repeat 40 "a"))
            hex64 (apply str (repeat 64 "b"))
            base {:config {"controller_commit" hex40
                           "source_commit" hex40
                           "candidate_sha256" hex64
                           "plan_sha256" hex64}
                  :out out
                  :score {:score-sha256 hex64 :score "10/11"}
                  :input {"panel_manifest_sha256" hex64}
                  :vm-dir vm-dir
                  :vm-attempt 1
                  :report-dir report-dir
                  :report-attempt 1
                  :panel-outcome "ready"
                  :allure-cases 12}
            r (reassess/finalize-reassessment-receipt base)]
        (assert! (true? (get r "original_cycle_unchanged")) "original_cycle_unchanged is true")
        (assert! (= "loyly.pi-panel-reassessment-result.v1" (get r "schema")) "receipt schema")
        ;; Idempotent replay succeeds
        (reassess/finalize-reassessment-receipt base)
        ;; Conflicting rewrite fails
        (assert-throws!
         #(reassess/finalize-reassessment-receipt (assoc base :panel-outcome "not-ready"))
         #"receipt changed"
         "conflicting receipt rewrite refused"))
      ;; Verify panel-vm accepts hardened docker-container receipts and rejects tampered ones
      (let [pi-durable (str (fs/path repo "harness" "pi-durable"))
            orig (str (fs/path tmp "panel-orig"))
            cut (str (fs/path orig "cut" "project"))
            cut-head (init-git-repo! cut {"README.md" "cut\n"})
            _ (write-file! (fs/path orig "fenced-room" "impl" "start.sh") "#!/bin/sh\nexit 0\n")
            cand-sha (d/tree-digest (str (fs/path orig "fenced-room" "impl")) "impl")
            plan-path (write-file!
                       (fs/path tmp "docker-only.panel.json")
                       (hjson/compact-json
                        {"schema" loyly/LEGACY_PANEL_PLAN
                         "project" loyly/BOOKING_SLICE
                         "feature" "Booking core"
                         "checks"
                         [{"id" "protocol" "source" "specialist" "role" "corroborating"
                           "tool" "Node.js" "technique" "acceptance" "items" ["01-010"]
                           "criterion" "races" "failure" "fails"
                           "target_runtime" "docker-container"}]}))
            img-digest (str "sha256:" (apply str (repeat 64 "d")))
            schema-sha (d/file-sha256 (str (fs/path pi-durable "allure-lifecycle-result.schema.json")))
            support-sha (d/file-sha256 (str (fs/path pi-durable "panel-candidate.mjs")))
            script-sha (d/file-sha256 (str (fs/path pi-durable "panel-protocol.mjs")))
            plan-sha (d/file-sha256 plan-path)
            build-attempt!
            (fn [dir {:keys [isolation attach-name cand-mount overlap]
                      :or {isolation "docker-container"
                           attach-name "Docker container execution receipt"
                           cand-mount "read-only"
                           overlap 100}}]
              (let [pdir (fs/path dir "protocol")
                    uuid "11111111-2222-4333-8444-555555555555"
                    rfile (str uuid "-result.json")
                    rec-file "aaaa1111-2222-4333-8444-555555555555-attachment.receipt.json"
                    rec-doc {"schema" "loyly.panel-vm-execution.v1"
                             "worker" "protocol"
                             "candidate_sha256" cand-sha
                             "imageDigest" img-digest
                             "worker_script_sha256" script-sha
                             "worker_support_sha256" support-sha
                             "vm_exit_code" 0
                             "isolation" isolation
                             "mounts" {"candidate" cand-mount "worker" "read-only" "output" "read-write"}}
                    rec-path (write-file! (fs/path pdir rec-file) (hjson/compact-json rec-doc))
                    res-doc {"uuid" uuid
                             "name" "protocol"
                             "status" "passed"
                             "stage" "finished"
                             "start" 1000
                             "stop" (+ 1000 overlap)
                             "statusDetails" {"message" "ok"}
                             "labels" [{"name" "lifecycle" "value" "pre-production"}
                                       {"name" "tool" "value" "Node.js"}
                                       {"name" "technique" "value" "acceptance"}
                                       {"name" "feature" "value" "Booking core"}
                                       {"name" "tag" "value" "@item-01-010"}]
                             "parameters" [{"name" "candidate_sha256" "value" cand-sha}]
                             "steps" [{"name" "run" "status" "passed" "stage" "finished" "start" 1000 "stop" (+ 1000 overlap)}]
                             "attachments" [{"name" attach-name "source" rec-file "type" "application/json"}]}
                    res-path (write-file! (fs/path pdir rfile) (hjson/compact-json res-doc))
                    rec-sha (d/file-sha256 rec-path)
                    res-sha (d/file-sha256 res-path)
                    manifest {"schema" loyly/PANEL_VM_RUN
                              "source_commit" cut-head
                              "candidate_sha256" cand-sha
                              "original_score_sha256" nil
                              "allure_schema_sha256" schema-sha
                              "plan_sha256" plan-sha
                              "image_digest" img-digest
                              "worker_support_sha256" support-sha
                              "parallel_overlap_ms" overlap
                              "original_score_unchanged" true
                              "score_state" "pre-score"
                              "producers" [{"id" "protocol"
                                            "tool" "Node.js"
                                            "item" "@item-01-010"
                                            "status" "passed"
                                            "result" rfile
                                            "started" 1000
                                            "stopped" (+ 1000 overlap)
                                            "image_digest" img-digest
                                            "execution_receipt_sha256" rec-sha
                                            "files" {rfile res-sha rec-file rec-sha}}]}]
                (write-file! (fs/path dir "manifest.json") (hjson/compact-json manifest))
                {:dir dir :receipt rec-doc :manifest manifest}))
            ok-attempt (build-attempt! (str (fs/path tmp "panel-ok")) {})
            verified (panel-vm/verify-panel-vm-run
                      {:original orig :out (:dir ok-attempt) :image-digest img-digest
                       :plan-file plan-path :pi-durable pi-durable})]
        (assert! (= "docker-container"
                    (panel-compile/specialist-runtime {"id" "protocol"}
                                                      (:receipt ok-attempt)
                                                      (:manifest ok-attempt)))
                 "panel-compile infers docker-container runtime")
        (assert! (= 100 (get-in verified [:manifest "parallel_overlap_ms"]))
                 "verify-panel-vm-run accepts valid docker-container panel receipt")
        ;; Reject mismatched attachment name vs isolation
        (let [bad1 (build-attempt! (str (fs/path tmp "panel-bad-name"))
                                   {:isolation "docker-container"
                                    :attach-name "Gondolin VM execution receipt"})]
          (assert-throws!
           #(panel-vm/verify-panel-vm-run
             {:original orig :out (:dir bad1) :image-digest img-digest
              :plan-file plan-path :pi-durable pi-durable})
           #"execution receipt changed"
           "mismatched receipt attachment name rejected"))
        ;; Reject writable candidate mount
        (let [bad2 (build-attempt! (str (fs/path tmp "panel-bad-mount"))
                                   {:cand-mount "read-write"})]
          (assert-throws!
           #(panel-vm/verify-panel-vm-run
             {:original orig :out (:dir bad2) :image-digest img-digest
              :plan-file plan-path :pi-durable pi-durable})
           #"execution receipt changed"
           "read-write candidate mount rejected"))
        ;; Reject zero overlap
        (let [bad3 (build-attempt! (str (fs/path tmp "panel-bad-overlap"))
                                   {:overlap 0})]
          (assert-throws!
           #(panel-vm/verify-panel-vm-run
             {:original orig :out (:dir bad3) :image-digest img-digest
              :plan-file plan-path :pi-durable pi-durable})
           #"overlap receipt changed"
           "zero parallel overlap rejected"))))))

(defn- check-cycle-012 [_repo]
  (assert! (= 1800 (builder-host/clamp-bash-timeout 30 1800 nil)) "below floor raised to floor")
  (assert! (nil? (builder-host/clamp-bash-timeout 2400 1800 nil)) "above floor with no ceiling unchanged")
  (assert! (= 3600 (builder-host/clamp-bash-timeout 9999 1800 3600)) "above ceiling capped")
  (assert! (= 1800 (builder-host/clamp-bash-timeout nil 1800 3600)) "nil timeout defaults to floor when ceiling set"))

(defn- check-cycle-013 [_repo]
  (assert! (= "/workspace/extra.txt" (builder-host/validate-image-additions-path "/workspace/extra.txt"))
           "valid workspace path accepted")
  (assert-throws!
   #(builder-host/validate-image-additions-path "/etc/passwd")
   #"inside /workspace"
   "outside /workspace rejected")
  (assert-throws!
   #(builder-host/validate-image-additions-path "/workspace/../escape")
   #"inside /workspace"
   "parent traversal rejected")
  (assert! (= {:memory "8G" :cpus 4}
              (builder-host/validate-vm-resources {"LOYLY_VM_MEMORY" "8G" "LOYLY_VM_CPUS" "4"}))
           "valid VM resources accepted")
  (assert-throws!
   #(builder-host/validate-vm-resources {"LOYLY_VM_MEMORY" "0G"})
   #"LOYLY_VM_MEMORY"
   "invalid VM memory rejected")
  (assert-throws!
   #(builder-host/validate-vm-resources {"LOYLY_VM_CPUS" "abc"})
   #"LOYLY_VM_CPUS"
   "invalid VM CPUs rejected")
  (assert! (= "auto" (builder-host/sandbox-backend-from-env nil))
           "unset LOYLY_SANDBOX_BACKEND defaults to auto")
  (assert! (= "docker" (builder-host/sandbox-backend-from-env "DOCKER"))
           "docker sandbox backend accepted case-insensitively")
  (assert! (= "gondolin" (builder-host/sandbox-backend-from-env "gondolin"))
           "gondolin sandbox backend accepted")
  (assert-throws!
   #(builder-host/sandbox-backend-from-env "podman")
   #"LOYLY_SANDBOX_BACKEND"
   "unknown sandbox backend rejected")
  (let [txt (builder-host/environment-text
             {:tools ["read" "write" "bash"]
              :sandbox-backend "docker"
              :docker-image "node:22-alpine"
              :docker-network "none"})]
    (assert! (str/includes? txt "isolated Linux Docker container (image node:22-alpine)")
             "Docker environment prompt describes Docker container image")
    (assert! (str/includes? txt "Network: none.")
             "Docker environment prompt reflects network none")
    (assert! (str/includes? txt "all running inside the container: read, write, bash.")
             "Docker environment prompt lists tools inside container"))
  (with-temp-dir
    (fn [tmp]
      (let [cfg-img-dir (str (fs/path tmp "img-cfg"))
            top-img-dir (str (fs/path tmp "img-top"))]
        (write-file! (fs/path cfg-img-dir "manifest.json")
                     (hjson/compact-json {"config" {"oci" {"image" "node@sha256:abc123"}}}))
        (write-file! (fs/path top-img-dir "manifest.json")
                     (hjson/compact-json {"oci" {"image" "alpine:3.21"}}))
        (assert! (= "node@sha256:abc123" (builder-host/manifest-oci-image cfg-img-dir))
                 "manifest-oci-image extracts config.oci.image")
        (assert! (= "alpine:3.21" (builder-host/manifest-oci-image top-img-dir))
                 "manifest-oci-image extracts top-level oci.image")
        (let [from-manifest (builder-host/environment-text
                             {:tools ["read" "bash"]
                              :sandbox-backend "docker"
                              :guest-dir cfg-img-dir})
              overridden (builder-host/environment-text
                          {:tools ["read" "bash"]
                           :sandbox-backend "docker"
                           :guest-dir cfg-img-dir
                           :docker-image "custom:1"})]
          (assert! (str/includes? from-manifest "image node@sha256:abc123")
                   "Docker environment prompt falls back to manifest.json oci.image")
          (assert! (str/includes? overridden "image custom:1")
                   "Explicit docker-image overrides manifest.json oci.image"))
        (let [env (launch-config/worker-environment
                   {:config {"schema" "loyly.pi-live-run.v1"
                             "run_id" "r1"
                             "source" {"commit" (apply str (repeat 40 "0"))
                                       "checklist_sha256" (apply str (repeat 64 "a"))}
                             "builder" {"command" "/c" "command_sha256" (apply str (repeat 64 "1"))
                                        "image" "/i" "image_sha256" (apply str (repeat 64 "2"))
                                        "model" "m/1" "instruction_sha256" (apply str (repeat 64 "3"))}
                             "grader" {"command" "/c" "command_sha256" (apply str (repeat 64 "1"))
                                       "image" "/i" "image_sha256" (apply str (repeat 64 "2"))
                                       "model" "m/2" "settings" "/s"
                                       "settings_sha256" (apply str (repeat 64 "4"))
                                       "instruction_sha256" (apply str (repeat 64 "5"))
                                       "schema_sha256" (apply str (repeat 64 "6"))
                                       "shards" 1}}
                    :source "/src"}
                   {"PATH" "/bin"
                    "LOYLY_SANDBOX_BACKEND" "docker"
                    "LOYLY_DOCKER_IMAGE" "untrusted:override"
                    "LOYLY_UNRELATED" "drop"})]
          (assert! (= "docker" (get env "LOYLY_SANDBOX_BACKEND"))
                   "worker-environment preserves LOYLY_SANDBOX_BACKEND")
          (assert! (not (contains? env "LOYLY_DOCKER_IMAGE"))
                   "worker-environment strips ambient LOYLY_DOCKER_IMAGE so manifest pin governs")
          (assert! (not (contains? env "LOYLY_UNRELATED"))
                   "worker-environment strips arbitrary LOYLY_* vars"))))))

(defn- check-cycle-014 [_repo]
  (with-temp-dir
    (fn [tmp]
      (let [parent-ok (builder-host/save-conversation-receipt!
                       (str (fs/path tmp "parent-ok.json"))
                       {"store" "/s1.sqlite" "conversationId" 1 "lastEntryId" 7})
            parent-incomplete (builder-host/save-conversation-receipt!
                               (str (fs/path tmp "parent-incomplete.json"))
                               {"store" "/s1.sqlite" "conversationId" 1})
            fork-ok (builder-host/save-conversation-receipt!
                     (str (fs/path tmp "fork.json"))
                     {"store" "/s1.sqlite" "conversationId" 2
                      "parentConversationId" 1 "forkEntryId" 7})]
        ;; Valid fork lineage passes
        (builder-host/validate-existing-receipt! fork-ok "/s1.sqlite" parent-ok)
        ;; Mismatched store fails
        (assert-throws!
         #(builder-host/validate-existing-receipt! fork-ok "/other.sqlite" parent-ok)
         #"another store"
         "mismatched store refused")
        ;; Fork reopened without parent fails
        (assert-throws!
         #(builder-host/validate-existing-receipt! fork-ok "/s1.sqlite" nil)
         #"without its parent"
         "fork without parent refused")
        ;; Parent with no lastEntryId fails
        (assert-throws!
         #(builder-host/validate-parent-receipt! parent-incomplete "/s1.sqlite" fork-ok)
         #"no completed fork point"
         "parent without lastEntryId refused")))))

(defn- check-cycle-015 [_repo]
  (with-temp-dir
    (fn [tmp]
      (let [dir (str (fs/path tmp "steer"))]
        (write-file! (fs/path dir "02-second.md") "second")
        (write-file! (fs/path dir "01-first.md") "first")
        (write-file! (fs/path dir "03-done.md") "done")
        (write-file! (fs/path dir "03-done.steered") "ok")
        (write-file! (fs/path dir "04-refused.md") "no")
        (write-file! (fs/path dir "04-refused.refused") "no")
        (write-file! (fs/path dir "05-ignore.txt") "txt")
        (write-file! (fs/path dir "bad name.md") "bad")
        (let [items (builder-host/pending-steer-files dir)]
          (assert! (= ["01-first" "02-second"] (mapv :name items))
                   "only sorted unprocessed valid markdown files returned"))))))

(defn- check-cycle-016 [_repo]
  (with-temp-dir
    (fn [tmp]
      (let [d1 (str (fs/path tmp "run-fixture"))
            d2 (str (fs/path tmp "run-live"))
            d3 (str (fs/path tmp "run-refusal"))]
        (doseq [d [d1 d2 d3]] (fs/create-dirs d))
        (let [r1 (replay-export/export-run
                  d1
                  [{"seq" 1 "stage" "build" "outcome" "completed" "fixture" true "path" (str d1 "/work")}])
              r2 (replay-export/export-run
                  d2
                  [{"seq" 1 "stage" "build" "outcome" "completed" "model" "m/1" "path" (str d2 "/work")}])
              r3 (replay-export/export-run
                  d3
                  [{"seq" 1 "stage" "cut" "outcome" "refused"}])]
          (assert! (= "fixture evidence" (get r1 "provenance")) "fixture provenance")
          (assert! (= "live path" (get r2 "provenance")) "live provenance")
          (assert! (= "pre-agent refusal" (get r3 "provenance")) "pre-agent refusal provenance")
          (assert! (= "<scratch>/work" (get (first (get r1 "rows")) "path")) "scratch sanitized")
          (assert! (not (str/includes? (slurp (str (fs/path d1 "audit.v1.jsonl"))) d1))
                   "audit.v1.jsonl contains no host scratch path")
          (assert! (fs/regular-file? (fs/path d1 "evidence.v1.json")) "evidence.v1.json written"))))))

(defn- check-cycle-017 [repo]
  (with-temp-dir
    (fn [tmp]
      (let [scratch (str (fs/path tmp "scored"))
            fenced (str (fs/path scratch "fenced-room"))
            groom (str (fs/path scratch "grading-room"))]
        (write-file! (fs/path fenced "impl" "app.txt") "mutated-candidate\n")
        (write-file! (fs/path groom ".grading-room.json")
                     (hjson/compact-json {"blindReview" false}))
        (write-file! (fs/path scratch "score-input.json")
                     (hjson/compact-json {"schema" "loyly.score-input.v1"
                                          "candidate_sha256" (apply str (repeat 64 "0"))}))
        (assert-throws!
         #(render-allure/render-scored-allure
           scratch
           {:pi-durable (str (fs/path repo "harness" "pi-durable"))
            :audit-rows []})
         #"candidate differs"
         "drifted candidate refuses Allure render")
        (assert! (not (fs/exists? (fs/path scratch "allure-report" "loyly-report-manifest.json")))
                 "no report manifest written on refusal")))))

(defn- check-formal-001 [_repo]
  (let [t (theory/theory)
        inv-ids (mapv :id (:invariants t))]
    (assert! (= "loyly.formal-theory.v1" (:schema t)) "formal theory schema")
    (assert! (seq (:sorts t)) "sorts exported")
    (assert! (seq (:predicates t)) "predicates exported")
    (assert! (seq (:functions t)) "functions exported")
    (assert! (= (mapv #(keyword (str "I" %)) (range 1 14)) inv-ids) "invariants I1..I13 listed")))

(defn- check-formal-002 [_repo]
  (doseq [k (keys models/Registry)]
    (let [v (models/generate k :seed 1)]
      (assert! (models/valid? k v) (str "generated value valid for sort " k)))))

(defn- check-formal-003 [_repo]
  (let [h1 (d/sha256-string "loyly-spec")
        h2 (d/sha256-string "loyly-spec")]
    (assert! (= 64 (count h1)) "sha256 length 64")
    (assert! (boolean (re-matches #"[0-9a-f]{64}" h1)) "sha256 lowercase hex")
    (assert! (= h1 h2) "sha256 deterministic")
    (assert! (not (models/valid? :sha256 "not-a-hex-digest")) "non-hex rejected")))

(defn- check-formal-004 [_repo]
  (let [res (formal-cycle/prove-cycle!)]
    (assert! (= "prepare" (:q0 res)) "q0 is prepare")
    (assert! (= ["done"] (:F res)) "F is {done}")
    (assert! (= 8 (count (:path res))) "8 canonical phases")
    (assert! (= (count formal-cycle/Q) (count (:path res))) "path length |Q|")
    (assert! (= [:C1 :C2 :C3 :C4 :C5] (:invariants res)) "C1..C5 proved")))

(defn- check-formal-005 [_repo]
  (assert! (formal-cycle/I-labels-subset-registry) "C5 holds"))

(defn- check-formal-006 [_repo]
  (assert! (contains? (formal-cycle/labels "prepare") :live-run) "L(prepare) has :live-run")
  (assert! (set/subset? #{:score-input :verdicts} (formal-cycle/labels "score"))
           "L(score) has :score-input and :verdicts")
  (assert! (contains? (formal-cycle/labels "blind-review") :blind-packet)
           "L(blind-review) has :blind-packet")
  (assert! (set/subset? #{:panel-plan :panel-report} (formal-cycle/labels "panel"))
           "L(panel) has :panel-plan and :panel-report"))

(defn- check-formal-007 [repo]
  (let [pins (trace/pin-all-json-schemas! repo)
        by-file (into {} (map (juxt :file :sha256) pins))]
    (doseq [f ["panel-plan.schema.json"
               "panel-summary.schema.json"
               "live-run.schema.json"
               "allure-lifecycle-result.schema.json"]]
      (assert! (models/valid? :sha256 (get by-file f)) (str "schema pinned with sha256: " f)))))

(defn- check-formal-008 [repo]
  (let [proof (trace/prove-booking-panel! repo)]
    (assert! (true? (:ok proof)) "default panel plan proof ok")))

(defn- check-formal-009 [repo]
  (let [out (with-out-str (formal-main/-main "--root" repo))
        lines (str/split-lines (str/trim out))
        report (hjson/read-json (first lines))]
    (assert! (= "loyly.formal-run.v1" (get report "schema")) "formal-run schema")
    (assert! (true? (get report "ok")) "formal-run ok")
    (assert! (= "prepare" (first (get-in report ["cycle" "path"]))) "path starts at prepare")
    (assert! (= "done" (last (get-in report ["cycle" "path"]))) "path ends at done")
    (assert! (= (mapv #(str "I" %) (range 1 14)) (get report "invariants")) "I1..I13 reported")
    (assert! (= ["C1" "C2" "C3" "C4" "C5"] (get-in report ["cycle" "invariants"])) "C1..C5 reported")))

(defn- check-formal-010 [repo]
  (let [cert (trace/certificate repo)
        panel-file (get-in cert [:panel :file])]
    (assert! (not (str/includes? (str panel-file) "/impl/")) "panel plan not from impl/")
    (doseq [p (:json-schema-pins cert)]
      (let [full (str (fs/path repo "harness" "pi-durable" (:file p)))]
        (assert! (fs/regular-file? full) (str "schema pin lives in controller harness/pi-durable: " (:file p)))))))

(defn- check-formal-011 [repo]
  ;; Certificate builds purely from published files in repo without any scratch/worker dir
  (let [cert (trace/certificate repo)]
    (assert! (= "loyly.formal-certificate.v1" (:schema cert)) "certificate built without worker")
    (assert! (true? (get-in cert [:panel :ok])) "panel ok without worker")))

(defn- check-formal-012 [repo]
  (let [cert (trace/certificate repo)]
    (assert! (= 4 (count (:json-schema-pins cert))) "certificate names 4 schema pins")
    (assert! (models/valid? :sha256 (get-in cert [:panel :file-sha256])) "certificate names panel sha256")
    (assert! (= #{:schema :registry-digest :models :json-schema-pins :panel :digest-roundtrips :project}
                (set (keys cert)))
             "certificate only reports formal pins/proofs, not a live worker run")))

(defn- check-formal-013 [_repo]
  (let [suite (props/run-all! :num-tests 15)
        by-name (into {} (map (juxt :name :pass?) (:results suite)))]
    (assert! (true? (:panel-selection-attempt by-name)) "I11 holds")
    (assert! (true? (:grader-shards-bounded by-name)) "I12 holds")
    (assert! (true? (:continuation-max by-name)) "I13 holds")))

(defn- check-loyly-cycle-001 [repo]
  (assert! (true? (loyly/requires-blind-handoff loyly/PROJECT_ID [{"id" loyly/BLIND_ITEM_ID}]))
           "project requires blind handoff for refusal item")
  (check-cycle-005 repo))

(defn- check-loyly-cycle-002 [_repo]
  (assert! (true? (formal-cycle/I-blind-when-loyly)) "C4 holds for loyly path")
  (check-cycle-006 nil))

(defn- check-loyly-formal-001 [repo]
  (let [proof (trace/prove-booking-panel! repo)]
    (assert! (str/ends-with? (:file proof) loyly/DEFAULT_PANEL_PLAN) "booking panel file checked")
    (assert! (true? (:ok proof)) "I6 holds")))

(defn- check-loyly-formal-002 [repo]
  (let [out (with-out-str (formal-main/-main "--root" repo))
        report (hjson/read-json (first (str/split-lines (str/trim out))))]
    (assert! (str/ends-with? (str (get report "panel-file")) loyly/DEFAULT_PANEL_PLAN)
             "formal prove names booking panel plan")
    (assert! (true? (get report "panel-ok")) "formal prove panel-ok")))

(defn- check-loyly-formal-003 [_repo]
  (let [pkt (models/generate :blind-packet :seed 7)]
    (assert! (= loyly/BLIND_ITEM_ID (get pkt "item")) "blind packet item matches BLIND_ITEM_ID")
    (assert! (models/valid? :blind-packet pkt) "blind packet valid")))

(defn- check-cycle-018 [repo]
  (with-temp-dir
    (fn [tmp]
      (let [room (str (fs/path tmp "room"))
            plan-dir (str (fs/path room "plan"))
            impl-dir (str (fs/path room "impl"))
            work-dir (str (fs/path room "work"))
            _ (doseq [d [plan-dir impl-dir work-dir]] (fs/create-dirs d))
            docker-cmd (sandbox/build-command
                        (sandbox/room-spec :grader
                                           {:backend "docker"
                                            :room room
                                            :work work-dir
                                            :image "node:22-alpine"
                                            :cmd ["node" "grade.mjs"]}))
            blind-cmd (sandbox/build-command
                       (sandbox/room-spec :blind
                                          {:backend "docker"
                                           :packet room
                                           :image "node:22-alpine"
                                           :cmd ["node" "blind.mjs"]}))
            vm-cmd (sandbox/build-command
                    {:backend "vm"
                     :room room
                     :repo repo
                     :readonly-inputs? true
                     :cmd ["serve" "--token" "abc"]})
            host-res (sandbox/exec!
                      {:backend "host"
                       :room room
                       :mounts [{:host room :guest "/workspace" :readonly? false}]
                       :cmd ["echo" "ok"]}
                      {:exec-fn (fn [plan] {:exit 0 :out (str/join " " (:cmd plan)) :err ""})})]
        ;; Docker assertions
        (assert! (some #{"--cap-drop"} (:cmd docker-cmd)) "docker drops capabilities")
        (assert! (some #{"none"} (:cmd docker-cmd)) "docker defaults to --network none")
        (assert! (some #{"--user"} (:cmd docker-cmd)) "docker maps host uid:gid for non-root bind mounts")
        (assert! (not (some #{"--cpus" "--memory"} (:cmd docker-cmd)))
                 "docker omits --cpus/--memory unless explicitly set")
        (assert! (some #(str/ends-with? % ":/workspace/impl:ro") (:cmd docker-cmd)) "docker grader impl mounted :ro")
        (assert! (some #(str/ends-with? % ":/workspace:ro") (:cmd blind-cmd)) "docker blind packet mounted :ro")
        (let [limited-cmd (sandbox/build-command
                           (sandbox/room-spec :builder
                                              {:backend "docker"
                                               :room room
                                               :image "node:22-alpine"
                                               :memory "512M"
                                               :cpus 1
                                               :user "1000:1000"
                                               :cmd ["node" "-v"]}))]
          (assert! (some #{"--memory"} (:cmd limited-cmd)) "docker includes --memory when specified")
          (assert! (some #{"--cpus"} (:cmd limited-cmd)) "docker includes --cpus when specified")
          (assert! (some #{"1000:1000"} (:cmd limited-cmd)) "docker honors explicit --user"))
        ;; VM & Host assertions
        (assert! (= "1" (get-in vm-cmd [:env "LOYLY_ROOM_READONLY_INPUTS"])) "vm propagates readonly inputs")
        (assert! (= "16G" (get-in vm-cmd [:env "LOYLY_VM_MEMORY"])) "vm defaults memory to 16G")
        (assert! (= "10" (get-in vm-cmd [:env "LOYLY_VM_CPUS"])) "vm defaults cpus to 10")
        (assert! (= 0 (:exit host-res)) "host sandbox runs cleanly")
        ;; Path traversal refused
        (assert-throws!
         #(sandbox/validate-spec {:backend "docker"
                                  :image "alpine"
                                  :mounts [{:host room :guest "/workspace/../etc"}]
                                  :cmd ["true"]})
         #"without '\.\.'"
         "guest mount traversal refused")))))

(defn- check-cycle-019 [_repo]
  (with-temp-dir
    (fn [tmp]
      (let [proj-repo (str (fs/path tmp "repo"))
            compose-file (write-file! (fs/path proj-repo "harness" "project" "demo" "compose.yml")
                                      "services:\n  app:\n    image: node:22-alpine\n")
            room (str (fs/path tmp "room"))
            work (str (fs/path tmp "work"))
            worker (str (fs/path tmp "worker"))
            out (str (fs/path tmp "out"))
            _ (doseq [d [(fs/path room "plan") (fs/path room "impl") work worker out]]
                (fs/create-dirs d))
            build-plan (sandbox/build-command
                        {"phase" "build"
                         "project" "demo"
                         "repo" proj-repo
                         "room" room
                         "cmd" ["node" "-v"]})
            grade-plan (sandbox/build-command
                        {"phase" "grade"
                         "compose" compose-file
                         "service" "grader"
                         "room" room
                         "work" work
                         "cmd" ["node" "grade.mjs"]})
            panel-plan (sandbox/build-command
                        {"phase" "panel"
                         "compose" compose-file
                         "candidate" room
                         "worker" worker
                         "out" out
                         "cmd" ["node" "probe.mjs"]})]
        ;; Convention checks: fixed path, default service 'app', explicit service override
        (assert! (= compose-file (sandbox/project-compose-path proj-repo "demo"))
                 "project compose follows harness/project/<project>/compose.yml convention")
        (assert! (= "compose" (:mode build-plan)) "build uses compose mode")
        (assert! (= "app" (:service build-plan)) "default compose service is app")
        (assert! (= "grader" (:service grade-plan)) "explicit service override honored")
        (assert! (= "app" (:service panel-plan)) "panel defaults to app service")
        ;; Pure override lockdown assertions
        (assert! (true? (get-in grade-plan [:override "networks" "default" "internal"]))
                 "default network forced internal: true")
        (assert! (= ["ALL"] (get-in grade-plan [:override "services" "grader" "cap_drop"]))
                 "target service drops all capabilities")
        (assert! (true? (get-in grade-plan [:override "services" "grader" "init"]))
                 "target service enables init")
        (assert! (some #(str/ends-with? % ":/workspace/impl:ro")
                       (get-in grade-plan [:override "services" "grader" "volumes"]))
                 "grade mounts impl :ro")
        (assert! (some #(str/ends-with? % ":/candidate:ro")
                       (get-in panel-plan [:override "services" "app" "volumes"]))
                 "panel mounts candidate :ro")
        ;; Safe config accepted; unsafe & non-conventional configs refused
        (assert! (= "app" (:service (sandbox/validate-compose-config
                                     {"services" {"app" {"image" "node:22-alpine"}
                                                  "kv" {"image" "node:22-alpine"}}})))
                 "safe app + sidecar config accepted")
        (assert-throws!
         #(sandbox/validate-compose-config {"services" {"web" {"image" "alpine"}}})
         #"service 'app' not found" "missing conventional app service refused")
        (assert-throws!
         #(sandbox/validate-compose-config {"services" {"app" {"image" "alpine" "privileged" true}}})
         #"privileged" "privileged refused")
        (assert-throws!
         #(sandbox/validate-compose-config {"services" {"app" {"image" "alpine" "network_mode" "host"}}})
         #"network_mode" "host networking refused")
        (assert-throws!
         #(sandbox/validate-compose-config {"services" {"app" {"image" "alpine" "cap_add" ["SYS_ADMIN"]}}})
         #"cap_add" "cap_add refused")
        (assert-throws!
         #(sandbox/validate-compose-config {"services" {"app" {"image" "alpine" "ports" [{"published" "8080"}]}}})
         #"ports" "host ports refused")
        (assert-throws!
         #(sandbox/validate-compose-config {"services" {"app" {"build" {"context" "."}}}})
         #"not 'build'" "compose build refused")
        (assert-throws!
         #(sandbox/validate-compose-config {"services" {"app" {"image" "alpine"
                                                               "volumes" [{"type" "bind" "source" "/etc" "target" "/x"}]}}})
         #"host bind mounts" "host bind mounts refused")
        (assert-throws!
         #(sandbox/validate-compose-config {"services" {"app" {"image" "alpine"}}
                                            "networks" {"custom" {}}})
         #"only the default network" "non-default network refused")))))

(defn- check-cycle-020 [repo]
  (let [hex40 (apply str (repeat 40 "a"))
        hex64 (apply str (repeat 64 "b"))
        df (cycle-oci/render-dockerfile
            {:base-image (str "node@sha256:" hex64)
             :user "node"
             :port 8901
             :source-url "https://github.com/ragavsathish/loyly"
             :source-commit hex40
             :cycle "02"
             :slice loyly/BOOKING_SLICE
             :score "11/11"
             :panel-outcome "not-ready"
             :candidate-sha256 hex64
             :checklist-sha256 hex64
             :scores-sha256 hex64})]
    (assert! (str/includes? df (str "FROM node@sha256:" hex64)) "digest-pinned base image")
    (assert! (str/includes? df "COPY --chown=node:node app/ /app/") "/app copied non-root")
    (assert! (str/includes? df "COPY --chown=node:node cycle/ /cycle/") "/cycle copied non-root")
    (assert! (str/includes? df "USER node") "non-root USER enforced")
    (assert! (str/includes? df (str "io.loyly.candidate-sha256=\"" hex64 "\"")) "candidate digest labeled")
    (assert! (str/includes? df (str "io.loyly.scores-sha256=\"" hex64 "\"")) "scores digest labeled")
    ;; Also verify the live committed harness/cycles/02/oci.json receipt if present
    (when (fs/regular-file? (fs/path repo "harness" "cycles" "02" "oci.json"))
      (let [verified (cycle-oci/verify-filed-receipt repo "02")]
        (assert! (= "02" (get verified "cycle")) "filed cycle 02 oci.json verified")
        (assert! (= "11/11" (get verified "score")) "filed cycle 02 score matches")))))

(defn- check-cycle-021 [_repo]
  (let [hex40 (apply str (repeat 40 "a"))
        hex64 (apply str (repeat 64 "b"))
        base-spec {:base-image (str "node@sha256:" hex64)
                   :user "node"
                   :source-url "https://github.com/ragavsathish/loyly"
                   :source-commit hex40
                   :cycle "02"
                   :slice loyly/BOOKING_SLICE
                   :score "11/11"
                   :panel-outcome "not-ready"
                   :candidate-sha256 hex64
                   :checklist-sha256 hex64
                   :scores-sha256 hex64}
        valid-receipt {"schema" cycle-oci/SCHEMA
                       "cycle" "02"
                       "slice" loyly/BOOKING_SLICE
                       "image" "ghcr.io/ragavsathish/loyly:cycle-02"
                       "image_id" (str "sha256:" hex64)
                       "source_commit" hex40
                       "candidate_sha256" hex64
                       "checklist_sha256" hex64
                       "scores_sha256" hex64
                       "score" "11/11"
                       "panel_outcome" "not-ready"
                       "pushed" false}]
    (assert-throws!
     #(cycle-oci/render-dockerfile (assoc base-spec :base-image "node:22-alpine"))
     #"digest-pinned" "unpinned base tag refused")
    (assert-throws!
     #(cycle-oci/render-dockerfile (assoc base-spec :user "root"))
     #"non-root" "root user refused")
    (assert-throws!
     #(cycle-oci/validate-receipt (assoc valid-receipt "pushed" true))
     #"requires a registry image_digest" "pushed: true without image_digest refused")
    (assert! (= true (get (cycle-oci/validate-receipt
                           (assoc valid-receipt "pushed" true "image_digest" (str "sha256:" hex64)))
                          "pushed"))
             "pushed: true with valid image_digest accepted")
    (with-temp-dir
      (fn [tmp]
        (let [fake-repo (str (fs/path tmp "repo"))
              cl (write-file! (fs/path fake-repo "harness" "cycles" "02" "checklist.json") "{\"items\":[]}\n")
              _ (write-file! (fs/path fake-repo "harness" "cycles" "02" "scores.json") "{\"items\":[]}\n")
              _ (write-file! (fs/path fake-repo "harness" "cycles" "02" "oci.json")
                             (hjson/compact-json
                              (assoc valid-receipt
                                     "checklist_sha256" (d/file-sha256 cl)
                                     "scores_sha256" (apply str (repeat 64 "0")))))]
          (assert-throws!
           #(cycle-oci/verify-filed-receipt fake-repo "02")
           #"scores_sha256 differs" "drifted scores_sha256 refused")
          (let [staged (str (fs/path tmp "staged-cycle"))]
            (write-file! (fs/path staged "checklist.json") "{\"items\":[]}\n")
            (write-file! (fs/path staged "scores.json") "{\"items\":[]}\n")
            (fs/create-dirs (fs/path staged "allure-results"))
            (assert! (some? (:scores-sha256 (cycle-oci/validate-cycle-dir staged)))
                     "raw allure-results/ staged /cycle accepted")
            (fs/create-dirs (fs/path staged "allure-report"))
            (assert-throws!
             #(cycle-oci/validate-cycle-dir staged)
             #"derived 'allure-report/' must not be packaged"
             "derived allure-report/ refused"))
          ;; OCI 1.1 provenance referrer layout with SQLite attachment + hygiene checks
          (let [layout (str (fs/path tmp "oci-prov-layout"))
                good-db (write-file! (fs/path tmp "cycle-audit.sqlite")
                                     "SQLite format 3\u0000loyly-audit-fixture-bytes")
                bad-hdr (write-file! (fs/path tmp "not-sqlite.bin")
                                     "plain text not a sqlite header at all")
                leaked-db (write-file! (fs/path tmp "leaked.sqlite")
                                       "SQLite format 3\u0000token=ghp_0123456789abcdefghijklmno")
                prov-base {:layout-dir layout
                           :cycle "02"
                           :slice loyly/BOOKING_SLICE
                           :source-commit hex40
                           :candidate-sha256 hex64
                           :checklist-sha256 hex64
                           :scores-sha256 hex64
                           :score "11/11"
                           :panel-outcome "ready-for-review"
                           :subject-digest (str "sha256:" hex64)
                           :subject-size 251807810
                           :cycle-sqlite good-db}]
            (assert-throws!
             #(cycle-oci/write-provenance-layout! (assoc prov-base :cycle-sqlite bad-hdr))
             #"SQLite format 3 header"
             "non-SQLite file refused in provenance layout")
            (assert-throws!
             #(cycle-oci/write-provenance-layout! (assoc prov-base :session-sqlite leaked-db))
             #"secret pattern"
             "SQLite blob containing credential pattern refused")
            (let [attached (cycle-oci/write-provenance-layout! prov-base)
                  verified (cycle-oci/verify-provenance-layout layout)]
              (assert! (= true (get verified "ok")) "OCI 1.1 provenance layout verifies cleanly")
              (assert! (= (get attached "provenance_manifest_digest")
                          (get verified "provenance_manifest_digest"))
                       "manifest digest matches between write and verify")
              (assert! (= (get attached "pi_audit_sqlite_sha256")
                          (get verified "pi_audit_sqlite_sha256"))
                       "SQLite audit blob digest matches")
              ;; Tampering with the SQLite blob must fail verification
              (let [blob-path (fs/path layout "blobs" "sha256" (get attached "pi_audit_sqlite_sha256"))]
                (spit (str blob-path) "SQLite format 3\u0000TAMPERED" :encoding "UTF-8")
                (assert-throws!
                 #(cycle-oci/verify-provenance-layout layout)
                 #"blob digest mismatch"
                 "tampered SQLite blob in OCI layout refused"))))
          ;; Cross-agent hook normalization (Claude Code, Codex CLI, Antigravity) & redaction
          (let [c (cycle-oci/normalize-hook-payload
                   {"session_id" "sess-1" "agent_id" "sub-7" "agent_type" "loyly-builder"
                    "agent_transcript_path" "/home/u/.claude/projects/p/sub-7.jsonl"
                    "hook_event_name" "SubagentStop" "cwd" "/repo"})
                x (cycle-oci/normalize-hook-payload
                   {"thread_id" "thr-9" "transcript_path" "/home/u/.codex/sessions/thr-9.jsonl"
                    "hook_event_name" "Stop" "cwd" "/repo"})
                a (cycle-oci/normalize-hook-payload
                   {"conversationId" "conv-42" "transcriptPath" "/home/u/.gemini/brain/conv-42/transcript.jsonl"
                    "workspacePaths" ["/repo"] "event" "SubagentStop"})
                redacted (cycle-oci/redact-transcript-text
                          "key=sk-ant-api03-abcdefghijklmno12345 path=/home/u/repo/tmp"
                          {:home-dir "/home/u" :repo-dir "/home/u/repo"})]
            (assert! (= "claude-code" (:harness c)) "Claude Code hook harness detected")
            (assert! (= "loyly-builder" (:role c)) "Claude Code subagent role preserved")
            (assert! (= "sub-7" (:session-id c)) "Claude Code agent_id preferred for subagent")
            (assert! (= "codex" (:harness x)) "Codex hook harness detected")
            (assert! (= "thr-9" (:session-id x)) "Codex thread_id extracted")
            (assert! (= "antigravity" (:harness a)) "Antigravity hook harness detected")
            (assert! (= "conv-42" (:session-id a)) "Antigravity conversationId extracted")
            (assert! (= "/repo" (:cwd a)) "Antigravity workspacePaths[0] extracted")
            (assert! (empty? (cycle-oci/scan-secret-patterns redacted)) "redacted transcript has zero raw secrets")
            (assert! (str/includes? redacted "[REDACTED_SECRET]") "secret replaced with placeholder")
            (assert! (str/includes? redacted "<repo>/tmp") "repo host path scrubbed")
            (let [cwd-dir (str (fs/path tmp "hook-cwd"))]
              (assert! (nil? (cycle-oci/resolve-active-cycle-scratch {:cwd cwd-dir :env-map {}}))
                       "no active cycle returns nil")
              (write-file! (fs/path cwd-dir cycle-oci/ACTIVE-CYCLE-FILE)
                           "{\"cycle\":\"04\",\"scratch\":\"/tmp/c04\"}\n")
              (assert! (= "/tmp/c04" (cycle-oci/resolve-active-cycle-scratch {:cwd cwd-dir :env-map {}}))
                       "active cycle marker file resolves scratch"))))))))

(defn- check-cycle-022 [_repo]
  (assert! (= ["unit" "smoke" "audit-trail"] (measure/resolve-checks {}))
           "default profile is minimal V&V (vv-minimal)")
  (assert! (= 3 (count (measure/resolve-checks {:profile "vv-minimal"})))
           "vv-minimal profile has 3 core automated checks")
  (assert! (= 10 (count (measure/resolve-checks {:profile "hardening"})))
           "hardening profile has 10 checks")
  (assert! (= 14 (count (measure/resolve-checks {:profile "ops"})))
           "ops profile has 14 checks")
  (assert! (= 4 (count (measure/resolve-checks {:profile "instrument"})))
           "instrument profile has 4 checks")
  (assert! (= 31 (reduce + (map count (vals measure/PROFILES))))
           "4 profiles partition all 31 checks cleanly")
  (assert! (= 6 (count (measure/resolve-checks {:lifecycle "deploy"})))
           "deploy lifecycle selector returns 6 checks")
  (assert! (= 2 (count (measure/resolve-checks {:lifecycle "release"})))
           "release lifecycle selector returns 2 checks")
  (assert! (= ["unit" "mutation"] (measure/resolve-checks {:techniques ["unit" "mutation"]}))
           "exact Allure techniques selector works")
  (assert! (= 22 (count (measure/resolve-checks {:suite "pre-build"})))
           "pre-build suite has 22 checks")
  (assert! (= 9 (count (measure/resolve-checks {:suite "post-build"})))
           "post-build suite has 9 checks")
  (assert! (= 31 (count (measure/resolve-checks {:suite "all"})))
           "all suite has 31 checks")
  (assert-throws!
   #(measure/resolve-checks {:profile "bogus-profile"})
   #"unknown measurement profile" "unknown profile refused")
  (assert-throws!
   #(measure/resolve-checks {:checks ["nonexistent-check"]})
   #"unknown measurement check" "unknown check ID refused")
  (assert-throws!
   #(measure/build-result {:name "Bad lifecycle" :lifecycle "invalid-phase"
                           :technique "lint" :tool "clj-kondo" :status "passed"})
   #"invalid Allure lifecycle" "unknown lifecycle refused")
  (assert-throws!
   #(measure/build-result {:name "Bad technique" :lifecycle "pre-production"
                           :technique "made-up-technique" :tool "Node.js" :status "passed"})
   #"failed formal model check" "invalid technique enum refused by formal AllureLifecycle")
  (assert-throws!
   #(measure/build-result {:name "Bad attachment" :lifecycle "deploy"
                           :technique "smoke" :tool "docker" :status "passed"
                           :attachments [{"name" "bad" "source" "not-a-uuid.json" "type" "application/json"}]})
   #"invalid canonical Allure attachment" "non-canonical attachment source refused")
  (with-temp-dir
    (fn [tmp]
      (let [out-dir (str (fs/path tmp "allure-results"))
            next-dir (str (fs/path tmp "allure-next"))]
        (doseq [[lc tech tool] [["pre-production" "service-latency" "Node.js"]
                                ["deploy" "smoke" "docker"]
                                ["release" "promotion-analysis" "loyly-clj"]
                                ["post-release" "audit-trail" "loyly-clj"]]]
          (let [res (measure/write-result!
                     out-dir
                     {:name (str "Check " lc "/" tech)
                      :lifecycle lc
                      :technique tech
                      :tool tool
                      :status "passed"
                      :message "measured ok"
                      :parameters [{"name" "observedMs" "value" "4.2"}]
                      :attachment-payloads [{:name "Evidence JSON" :body {:ok true :tech tech}}]})
                res-file (fs/path out-dir (str (get res "uuid") "-result.json"))
                att-src (get-in res ["attachments" 0 "source"])
                att-file (fs/path out-dir att-src)]
            (assert! (fs/regular-file? res-file) "result json written")
            (assert! (fs/regular-file? att-file) "canonical uuid attachment written")
            (assert! (true? (get-in res ["parameters" 0 "excluded"]))
                     "measured parameter defaults to excluded true")
            (assert! (models/valid? :allure-lifecycle res)
                     "emitted result satisfies formal AllureLifecycle model")))
        (measure/write-result!
         next-dir
         {:name "Next latency"
          :lifecycle "pre-production"
          :technique "service-latency"
          :tool "Node.js"
          :status "passed"
          :message "faster"
          :parameters [{"name" "observedMs" "value" "2.7"}]
          :attachment-payloads [{:name "Evidence JSON" :body {:ok true}}]})
        (let [s1 (measure/summarize-dirs [out-dir])
              s2 (measure/summarize-dirs [next-dir])
              diff (measure/diff-summaries s1 s2)]
          (assert! (= 4 (get s1 "total")) "summarize-dirs counted 4 results")
          (assert! (= 4 (get s1 "schema_valid")) "all 4 results schema-valid")
          (assert! (= 4 (get s1 "lifecycles_covered")) "all 4 lifecycles covered")
          (assert! (= 0 (get s1 "missing_attachments")) "0 missing attachments")
          (assert! (= -1.5 (get-in diff ["kpi_changes" "service-latency.observedMs" "delta"]))
                   "diff-summaries computed numeric KPI delta"))))))

(def ^:private scenario-checks
  {"@cycle-001" check-cycle-001
   "@cycle-002" check-cycle-002
   "@cycle-003" check-cycle-003
   "@cycle-004" check-cycle-004
   "@cycle-005" check-cycle-005
   "@cycle-006" check-cycle-006
   "@cycle-007" check-cycle-007
   "@cycle-008" check-cycle-008
   "@cycle-009" check-cycle-009
   "@cycle-010" check-cycle-010
   "@cycle-011" check-cycle-011
   "@cycle-012" check-cycle-012
   "@cycle-013" check-cycle-013
   "@cycle-014" check-cycle-014
   "@cycle-015" check-cycle-015
   "@cycle-016" check-cycle-016
   "@cycle-017" check-cycle-017
   "@cycle-018" check-cycle-018
   "@cycle-019" check-cycle-019
   "@cycle-020" check-cycle-020
   "@cycle-021" check-cycle-021
   "@cycle-022" check-cycle-022
   "@formal-001" check-formal-001
   "@formal-002" check-formal-002
   "@formal-003" check-formal-003
   "@formal-004" check-formal-004
   "@formal-005" check-formal-005
   "@formal-006" check-formal-006
   "@formal-007" check-formal-007
   "@formal-008" check-formal-008
   "@formal-009" check-formal-009
   "@formal-010" check-formal-010
   "@formal-011" check-formal-011
   "@formal-012" check-formal-012
   "@formal-013" check-formal-013
   "@loyly-cycle-001" check-loyly-cycle-001
   "@loyly-cycle-002" check-loyly-cycle-002
   "@loyly-formal-001" check-loyly-formal-001
   "@loyly-formal-002" check-loyly-formal-002
   "@loyly-formal-003" check-loyly-formal-003})

(def ^:private feature-files
  ["harness/specs/cycle.spec.feature"
   (str "harness/project/" loyly/PROJECT_ID "/cycle.spec.feature")])

(defn -main [& args]
  (let [args (vec args)
        repo (or (second (drop-while #(not= "--root" %) args))
                 (default-repo))
        scenarios (vec (mapcat #(parse-feature-scenarios repo %) feature-files))
        tags (mapv :tag scenarios)
        tag-set (set tags)
        check-set (set (keys scenario-checks))
        dupes (->> (frequencies tags) (filter #(> (val %) 1)) (map key) sort vec)
        missing (sort (set/difference tag-set check-set))
        extra (sort (set/difference check-set tag-set))]
    (when (or (seq dupes) (seq missing) (seq extra))
      (binding [*out* *err*]
        (when (seq dupes) (println "duplicate Gherkin tags:" (str/join ", " dupes)))
        (when (seq missing) (println "Gherkin scenarios missing checks:" (str/join ", " missing)))
        (when (seq extra) (println "orphan checks not in Gherkin:" (str/join ", " extra))))
      (System/exit 1))
    (let [failures (atom 0)]
      (doseq [{:keys [tag scenario file line]} scenarios]
        (let [check-fn (get scenario-checks tag)]
          (try
            (check-fn repo)
            (println (str "  ok    " tag "  " scenario))
            (catch Exception e
              (swap! failures inc)
              (binding [*out* *err*]
                (println (str "  FAIL  " tag " (" file ":" line "): " (ex-message e))))))))
      (if (pos? @failures)
        (do (binding [*out* *err*]
              (println (str @failures " / " (count scenarios) " Gherkin scenarios failed.")))
            (System/exit 1))
        (do (println (str "spec OK (" (count scenarios) "/" (count scenarios)
                          " Gherkin scenarios verified across " (count feature-files) " files)"))
            :ok)))))
