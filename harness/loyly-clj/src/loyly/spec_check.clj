(ns loyly.spec-check
  "Executable Gherkin spec runner for harness/specs/cycle.spec.feature and
   harness/project/loyly/cycle.spec.feature.

   Enforces strict 1-to-1 bidirectional tag coverage and executes every
   @cycle-*, @formal-*, @loyly-cycle-*, and @loyly-formal-* scenario against
   the real loyly.* and loyly.formal.* modules."
  (:require [babashka.cli :as cli]
            [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.set :as set]
            [clojure.string :as str]
            [loyly.affordances :as aff]
            [loyly.allure :as allure]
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
            [loyly.posterior :as post]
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
    (str (fs/absolutize (if (fs/directory? (fs/path candidate "harness"))
                          candidate
                          (fs/path cwd ".." ".." ".."))))))

(defn- parse-feature-scenarios
  "Extract tagged scenarios from a Gherkin .feature file."
  [repo rel-path]
  (let [full (fs/path repo rel-path)
        _ (when-not (fs/regular-file? full)
            (throw (ex-info (str "missing feature file: " rel-path) {:path (str full)})))
        lines (str/split-lines (slurp (str full) :encoding "UTF-8"))]
    (loop [idx 0 pending [] acc []]
      (if (>= idx (count lines))
        acc
        (let [line (nth lines idx)
              trimmed (str/trim line)]
          (cond
            (str/starts-with? trimmed "@")
            (recur (inc idx) (into pending (filter #(re-matches TAG-RE %) (str/split trimmed #"\s+"))) acc)

            (re-matches SCENARIO-RE line)
            (let [title (second (re-matches SCENARIO-RE line))]
              (when (empty? pending)
                (throw (ex-info (str "unstamped scenario in " rel-path ":" (inc idx) ": " title)
                                {:file rel-path :line (inc idx)})))
              (recur (inc idx) [] (into acc (map #(hash-map :tag % :scenario title :file rel-path :line (inc idx)) pending))))

            (or (str/blank? trimmed) (str/starts-with? trimmed "#"))
            (recur (inc idx) pending acc)

            :else (recur (inc idx) [] acc)))))))

;; ---- Assertion & fixture primitives ----------------------------------------

(defn- hex [n ch] (apply str (repeat n ch)))

(defn- with-temp-dir [f]
  (let [tmp (fs/create-temp-dir {:prefix "loyly-spec-"})]
    (try (f (str tmp)) (finally (fs/delete-tree tmp)))))

(defn- git! [dir & args]
  (let [{:keys [exit out err]} @(p/process (into ["git" "-C" (str dir)] args) {:out :string :err :string})]
    (when-not (zero? exit)
      (throw (ex-info (str "git failed: " (str/join " " args) " -> " err) {:dir dir :args args :exit exit :err err})))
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
  (doseq [[rel content] files-map] (write-file! (fs/path dir rel) content))
  (git! dir "add" "-A")
  (git! dir "commit" "-q" "-m" "fixture")
  (git! dir "rev-parse" "HEAD"))

(defn- assert! [pred msg]
  (when-not pred (throw (ex-info (str "assertion failed: " msg) {}))))

(defn- assert-all! [checks]
  (doseq [[pred msg] checks] (assert! pred msg)))

(defn- assert-throws! [f pattern msg]
  (let [thrown (try (f) nil (catch Exception e e))]
    (when-not thrown (throw (ex-info (str "expected failure (" msg ") but succeeded") {})))
    (let [m (or (ex-message thrown) (str thrown))]
      (when (and pattern (not (re-find pattern m)))
        (throw (ex-info (str "unexpected error message for " msg ": " m) {:expected pattern :actual m}))))
    thrown))

(defn- assert-throws-all! [cases]
  (doseq [[f pattern msg] cases] (assert-throws! f pattern msg)))

(defn- make-pinned-live-fixture!
  "Build isolated clean controller + source git repos and a valid live-run v1 contract."
  [tmp repo]
  (let [pi-durable (str (fs/path repo "harness" "pi-durable"))
        spec-rel (str "docs/plan/" loyly/BOOKING_SLICE "/spec.feature")
        controller (str (fs/path tmp "controller"))
        source (str (fs/path tmp "source"))
        scratch (str (fs/path tmp "scratch"))
        image (str (fs/path tmp "image"))
        wrapper (write-file! (fs/path tmp "bin" "wrapper.sh") "#!/bin/sh\nexit 0\n")
        settings (write-file! (fs/path tmp "settings.json") "{}\n")
        kernel (write-file! (fs/path image "vmlinux") "dummy-kernel\n")
        manifest (write-file! (fs/path image "manifest.json")
                              (str (hjson/compact-json {"assets" {"kernel" "vmlinux"}
                                                        "checksums" {"kernel" (d/file-sha256 kernel)}}) "\n"))
        controller-head (init-git-repo! controller {"README.md" "controller\n"})
        source-head (init-git-repo! source {spec-rel (slurp (str (fs/path repo spec-rel)) :encoding "UTF-8")})
        checklist-tmp (str (fs/path tmp "derived-checklist.json"))
        _ (checklist/generate {:root source :out checklist-tmp})
        w-sha (d/file-sha256 wrapper)
        s-sha (d/file-sha256 settings)
        i-sha (d/file-sha256 manifest)
        pi-sha #(d/file-sha256 (str (fs/path pi-durable %)))
        agent-base {"command" wrapper "command_sha256" w-sha "image" image "image_sha256" i-sha}
        config {"schema" "loyly.pi-live-run.v1" "run_id" "spec-check-01" "score_cycle" "02"
                "controller_commit" controller-head "scratch" scratch
                "source" {"repo" source "commit" source-head
                          "checklist_sha256" (d/file-sha256 checklist-tmp)
                          "specs" [{"file" spec-rel "sha256" (d/file-sha256 (str (fs/path source spec-rel)))}]}
                "builder" (assoc agent-base "model" "openai-codex/builder-test"
                                 "instruction_sha256" (pi-sha "builder-instruction.md"))
                "grader" (assoc agent-base "model" "anthropic/grader-test"
                                "instruction_sha256" (pi-sha "grader-instruction-01.md")
                                "settings" settings "settings_sha256" s-sha
                                "schema_sha256" (pi-sha "allure-lifecycle-result.schema.json") "shards" 2)
                "blind" (assoc agent-base "model" "anthropic/blind-test"
                               "instruction_sha256" (pi-sha "blind-agent-instruction.md")
                               "settings" settings "settings_sha256" s-sha)
                "panel" {"image" image "image_sha256" i-sha
                         "plan_file" loyly/DEFAULT_PANEL_PLAN
                         "plan_sha256" (pi-sha loyly/DEFAULT_PANEL_PLAN)}}]
    {:controller controller :source source :scratch scratch :pi-durable pi-durable :config config}))

(defn- with-live-fixture [repo f]
  (with-temp-dir #(f (make-pinned-live-fixture! % repo))))

(defn- oci-base-spec [hex40 hex64]
  {:base-image (str "node@sha256:" hex64) :user "node" :port 8901
   :source-url "https://github.com/ragavsathish/loyly" :source-commit hex40
   :cycle "02" :slice loyly/BOOKING_SLICE :score "11/11" :panel-outcome "not-ready"
   :candidate-sha256 hex64 :checklist-sha256 hex64 :scores-sha256 hex64})

;;; --- Executable scenario checks --------------------------------------------

(defn- check-cycle-001 [repo]
  (with-live-fixture repo
    (fn [{:keys [controller pi-durable config]}]
      (assert! (= (:config (live/check-live-run config :root controller :pi-durable pi-durable)) config)
               "check-live-run returns verified config"))))

(defn- check-cycle-002 [repo]
  (with-live-fixture repo
    (fn [{:keys [controller pi-durable config]}]
      (assert-throws! #(live/check-live-run (assoc config "controller_commit" (hex 40 "0"))
                                            :root controller :pi-durable pi-durable)
                      #"dirty or differs" "mismatched controller commit")
      (write-file! (fs/path controller "dirty.txt") "uncommitted\n")
      (assert-throws! #(live/check-live-run config :root controller :pi-durable pi-durable)
                      #"dirty or differs" "dirty controller working tree"))))

(defn- check-cycle-003 [repo]
  (with-live-fixture repo
    (fn [{:keys [controller source pi-durable config]}]
      (assert-throws-all!
       [[#(live/check-live-run (assoc config "scratch" (str (fs/path source "nested-scratch")))
                               :root controller :pi-durable pi-durable) #"separate" "scratch inside source"]
        [#(live/check-live-run (assoc-in config ["source" "repo"] controller)
                               :root controller :pi-durable pi-durable) #"separate" "source equals controller root"]]))))

(defn- check-cycle-004 [repo]
  (with-live-fixture repo
    (fn [{:keys [controller pi-durable config]}]
      (assert-throws!
       #(live/check-live-run (assoc-in config ["grader" "model"] (get-in config ["builder" "model"]))
                             :root controller :pi-durable pi-durable)
       #"different models" "builder and grader share model"))))

(defn- check-cycle-005 [repo]
  (with-live-fixture repo
    (fn [{:keys [controller pi-durable config]}]
      (let [v2 (-> config (dissoc "blind" "panel")
                   (assoc "schema" "harness.pi-live-run.v2" "project" loyly/PROJECT_ID))]
        (assert-throws! #(live/check-live-run v2 :root controller :pi-durable pi-durable)
                        #"blind-review contract"
                        "v2 contract missing blind agent for project requiring blind handoff")))))

(defn- check-cycle-006 [_repo]
  (let [p (formal-cycle/path)
        i-blind (.indexOf p "blind-review")
        i-score (.indexOf p "score")
        i-panel (.indexOf p "panel")]
    (assert-all! [[(and (>= i-blind 0) (< i-blind i-score)) "blind-review precedes score"]
                  [(and (>= i-panel 0) (< i-score i-panel)) "panel follows score"]
                  [(= #{"done"} formal-cycle/F) "done is the only terminal phase"]])))

(defn- check-cycle-007 [_repo]
  (with-temp-dir
    (fn [tmp]
      (let [verdicts-file (write-file! (fs/path tmp "final-verdicts.json")
                                       (hjson/compact-json [{"id" "01-001" "verdict" "pass" "evidence" "ok"}]))
            before-sha (d/file-sha256 verdicts-file)
            summary (panel-compile/build-panel-summary-shape
                     {:candidate-sha256 (d/sha256-string "cand") :plan-sha256 (d/sha256-string "plan")
                      :original-score-sha256 before-sha
                      :evaluation {:panel-outcome "not-ready" :gaps ["runtime-gap"]
                                   :checks [{"id" "check-1"}] :items ["01-001"]}})
            report (models/generate :panel-report :seed 1)]
        (assert-all! [[(= "not-ready" (get summary "panel_outcome")) "not-ready outcome recorded"]
                      [(= before-sha (get summary "original_score_sha256")) "summary binds original score digest"]
                      [(true? (get report "original_score_unchanged")) "panel report records original_score_unchanged=true"]
                      [(= before-sha (d/file-sha256 verdicts-file)) "filed verdicts unchanged on disk"]])))))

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
            inst-cl (write-file! (fs/path instrument "harness" "cycles" "02" "checklist.json") (slurp cl-path))
            v-path (write-file! (fs/path scratch "verdicts.json")
                                (hjson/compact-json [{"id" "01-001" "verdict" "pass" "evidence" "ok"}]))
            _ (write-file! (fs/path scratch "score-input.json")
                           (hjson/compact-json {"schema" "loyly.score-input.v1" "source_commit" head
                                                "candidate_sha256" (d/sha256-string "cand")
                                                "checklist_sha256" (d/sha256-string "wrong-checklist")
                                                "verdicts_sha256" (d/file-sha256 v-path)}))
            scores-path (fs/path instrument "harness" "cycles" "02" "scores.json")]
        (assert! (fs/regular-file? inst-cl) "instrument checklist present")
        (assert-throws! #(receipt/verify-scored-cycle {:scratch scratch :instrument instrument :verdicts-file v-path :cycle "02"})
                        #"differ from the bound" "mismatched checklist digest refuses")
        (assert! (not (fs/exists? scores-path)) "no score record written on refusal")
        (let [bad-v (write-file! (fs/path scratch "bad-verdicts.json")
                                 (hjson/compact-json [{"id" "99-999" "verdict" "pass" "evidence" "x"}]))]
          (with-redefs [hjson/refuse (fn [msg] (throw (ex-info msg {:refused true})))]
            (assert-throws! #(score/score-cycle {:root instrument :cycle "02" :verdicts-path bad-v})
                            #"not on the checklist" "score refuses unknown id"))
          (assert! (not (fs/exists? scores-path)) "no scores.json created on refusal"))))))

(defn- check-cycle-009 [repo]
  (with-live-fixture repo
    (fn [{:keys [controller scratch pi-durable config]}]
      (live/check-live-run config :root controller :pi-durable pi-durable :make-checklist false)
      (assert-all! [[(not (fs/exists? (fs/path scratch "pi-audit.sqlite"))) "no worker audit db created"]
                    [(not (fs/exists? (fs/path scratch "score-input.json"))) "no score input written"]]))))

(defn- check-cycle-010 [repo]
  (with-temp-dir
    (fn [tmp]
      (let [hex40 (hex 40 "a") hex64 (hex 64 "b")
            outside-cfg {"schema" "loyly.pi-panel-reassessment.v1"
                         "controller_commit" hex40 "source_commit" hex40
                         "candidate_sha256" hex64 "score_sha256" hex64
                         "plan_sha256" hex64 "image_sha256" hex64
                         "original" (str (fs/path tmp "orig"))
                         "out" (str (fs/path tmp "outside"))
                         "image" (str (fs/path tmp "image"))}]
        (assert-throws-all!
         [[#(reassess/check-reassessment {"schema" "loyly.pi-panel-reassessment.v1"} {:root repo})
           #"fully pinned" "unpinned reassessment contract refused"]
          [#(reassess/check-reassessment outside-cfg {:root repo})
           #"private directory in the original scratch" "output outside original scratch refused"]])))))

(defn- check-cycle-011 [repo]
  (with-temp-dir
    (fn [tmp]
      (let [out (str (fs/path tmp "reassess"))
            vm-dir (str (fs/path tmp "vm"))
            report-dir (str (fs/path tmp "report"))
            _ (do (fs/create-dirs out)
                  (write-file! (fs/path vm-dir "manifest.json") "{\"ok\":true}\n")
                  (write-file! (fs/path report-dir "panel-manifest.json") "{\"ok\":true}\n"))
            hex40 (hex 40 "a") hex64 (hex 64 "b")
            base {:config {"controller_commit" hex40 "source_commit" hex40
                           "candidate_sha256" hex64 "plan_sha256" hex64}
                  :out out :score {:score-sha256 hex64 :score "10/11"}
                  :input {"panel_manifest_sha256" hex64} :vm-dir vm-dir :vm-attempt 1
                  :report-dir report-dir :report-attempt 1 :panel-outcome "ready" :allure-cases 12}
            r (reassess/finalize-reassessment-receipt base)]
        (assert-all! [[(true? (get r "original_cycle_unchanged")) "original_cycle_unchanged is true"]
                      [(= "loyly.pi-panel-reassessment-result.v1" (get r "schema")) "receipt schema"]])
        (reassess/finalize-reassessment-receipt base)
        (assert-throws! #(reassess/finalize-reassessment-receipt (assoc base :panel-outcome "not-ready"))
                        #"receipt changed" "conflicting receipt rewrite refused"))
      ;; Verify panel-vm accepts hardened docker-container receipts and rejects tampered ones
      (let [pi-durable (str (fs/path repo "harness" "pi-durable"))
            orig (str (fs/path tmp "panel-orig"))
            cut-head (init-git-repo! (str (fs/path orig "cut" "project")) {"README.md" "cut\n"})
            _ (write-file! (fs/path orig "fenced-room" "impl" "start.sh") "#!/bin/sh\nexit 0\n")
            cand-sha (d/tree-digest (str (fs/path orig "fenced-room" "impl")) "impl")
            plan-path (write-file! (fs/path tmp "docker-only.panel.json")
                                   (hjson/compact-json
                                    {"schema" loyly/LEGACY_PANEL_PLAN "project" loyly/BOOKING_SLICE
                                     "feature" "Booking core"
                                     "checks" [{"id" "protocol" "source" "specialist" "role" "corroborating"
                                                "tool" "Node.js" "technique" "acceptance" "items" ["01-010"]
                                                "criterion" "races" "failure" "fails"
                                                "target_runtime" "docker-container"}]}))
            img-digest (str "sha256:" (hex 64 "d"))
            schema-sha (d/file-sha256 (str (fs/path pi-durable "allure-lifecycle-result.schema.json")))
            loyly-panel (fs/path repo "harness" "loyly-clj" "src" "loyly" "panel")
            support-sha (d/file-sha256 (str (fs/path loyly-panel "candidate.cljs")))
            script-sha (d/file-sha256 (str (fs/path loyly-panel "protocol.cljs")))
            plan-sha (d/file-sha256 plan-path)
            build-attempt!
            (fn [dir {:keys [isolation attach-name cand-mount overlap]
                      :or {isolation "docker-container" attach-name "Docker container execution receipt"
                           cand-mount "read-only" overlap 100}}]
              (let [pdir (fs/path dir "protocol")
                    uuid "11111111-2222-4333-8444-555555555555"
                    rfile (str uuid "-result.json")
                    rec-file "aaaa1111-2222-4333-8444-555555555555-attachment.receipt.json"
                    rec-doc {"schema" "loyly.panel-vm-execution.v1" "worker" "protocol"
                             "candidate_sha256" cand-sha "imageDigest" img-digest
                             "worker_script_sha256" script-sha "worker_support_sha256" support-sha
                             "vm_exit_code" 0 "isolation" isolation
                             "mounts" {"candidate" cand-mount "worker" "read-only" "output" "read-write"}}
                    rec-path (write-file! (fs/path pdir rec-file) (hjson/compact-json rec-doc))
                    res-doc {"uuid" uuid "name" "protocol" "status" "passed" "stage" "finished"
                             "start" 1000 "stop" (+ 1000 overlap) "statusDetails" {"message" "ok"}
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
                    manifest {"schema" loyly/PANEL_VM_RUN "source_commit" cut-head
                              "candidate_sha256" cand-sha "original_score_sha256" nil
                              "allure_schema_sha256" schema-sha "plan_sha256" plan-sha
                              "image_digest" img-digest "worker_support_sha256" support-sha
                              "parallel_overlap_ms" overlap "original_score_unchanged" true
                              "score_state" "pre-score"
                              "producers" [{"id" "protocol" "tool" "Node.js" "item" "@item-01-010"
                                            "status" "passed" "result" rfile "started" 1000
                                            "stopped" (+ 1000 overlap) "image_digest" img-digest
                                            "execution_receipt_sha256" rec-sha
                                            "files" {rfile res-sha rec-file rec-sha}}]}]
                (write-file! (fs/path dir "manifest.json") (hjson/compact-json manifest))
                {:dir dir :receipt rec-doc :manifest manifest}))
            verify! #(panel-vm/verify-panel-vm-run
                      {:original orig :out % :image-digest img-digest :plan-file plan-path :pi-durable pi-durable})
            ok-attempt (build-attempt! (str (fs/path tmp "panel-ok")) {})
            verified (verify! (:dir ok-attempt))]
        (assert-all!
         [[(= "docker-container" (panel-compile/specialist-runtime {"id" "protocol"} (:receipt ok-attempt) (:manifest ok-attempt)))
           "panel-compile infers docker-container runtime"]
          [(= 100 (get-in verified [:manifest "parallel_overlap_ms"]))
           "verify-panel-vm-run accepts valid docker-container panel receipt"]])
        (doseq [[sub opts pat msg]
                [["panel-bad-name" {:isolation "docker-container" :attach-name "Gondolin VM execution receipt"}
                  #"execution receipt changed" "mismatched receipt attachment name rejected"]
                 ["panel-bad-mount" {:cand-mount "read-write"} #"execution receipt changed" "read-write candidate mount rejected"]
                 ["panel-bad-overlap" {:overlap 0} #"overlap receipt changed" "zero parallel overlap rejected"]]]
          (let [bad (build-attempt! (str (fs/path tmp sub)) opts)]
            (assert-throws! #(verify! (:dir bad)) pat msg)))))))

(defn- check-cycle-012 [_repo]
  (assert-all!
   [[(= 1800 (builder-host/clamp-bash-timeout 30 1800 nil)) "below floor raised to floor"]
    [(nil? (builder-host/clamp-bash-timeout 2400 1800 nil)) "above floor with no ceiling unchanged"]
    [(= 3600 (builder-host/clamp-bash-timeout 9999 1800 3600)) "above ceiling capped"]
    [(= 1800 (builder-host/clamp-bash-timeout nil 1800 3600)) "nil timeout defaults to floor when ceiling set"]]))

(defn- check-cycle-013 [_repo]
  (assert-all!
   [[(= "/workspace/extra.txt" (builder-host/validate-image-additions-path "/workspace/extra.txt")) "valid workspace path accepted"]
    [(= {:memory "8G" :cpus 4} (builder-host/validate-vm-resources {"LOYLY_VM_MEMORY" "8G" "LOYLY_VM_CPUS" "4"})) "valid VM resources accepted"]
    [(= "auto" (builder-host/sandbox-backend-from-env nil)) "unset LOYLY_SANDBOX_BACKEND defaults to auto"]
    [(= "docker" (builder-host/sandbox-backend-from-env "DOCKER")) "docker sandbox backend accepted case-insensitively"]
    [(= "gondolin" (builder-host/sandbox-backend-from-env "gondolin")) "gondolin sandbox backend accepted"]])
  (assert-throws-all!
   [[#(builder-host/validate-image-additions-path "/etc/passwd") #"inside /workspace" "outside /workspace rejected"]
    [#(builder-host/validate-image-additions-path "/workspace/../escape") #"inside /workspace" "parent traversal rejected"]
    [#(builder-host/validate-vm-resources {"LOYLY_VM_MEMORY" "0G"}) #"LOYLY_VM_MEMORY" "invalid VM memory rejected"]
    [#(builder-host/validate-vm-resources {"LOYLY_VM_CPUS" "abc"}) #"LOYLY_VM_CPUS" "invalid VM CPUs rejected"]
    [#(builder-host/sandbox-backend-from-env "podman") #"LOYLY_SANDBOX_BACKEND" "unknown sandbox backend rejected"]])
  (let [txt (builder-host/environment-text {:tools ["read" "write" "bash"] :sandbox-backend "docker"
                                            :docker-image "node:22-alpine" :docker-network "none"})
        root-txt (builder-host/environment-text {:tools ["read" "bash"] :sandbox-backend "docker"
                                                 :docker-image "node:22-alpine" :guest-user "root"})]
    (assert-all!
     [[(str/includes? txt "isolated Linux Docker container (image node:22-alpine)") "Docker environment prompt describes Docker container image"]
      [(str/includes? txt "Network: none.") "Docker environment prompt reflects network none"]
      [(str/includes? txt "all running inside the container: read, write, bash.") "Docker environment prompt lists tools inside container"]
      [(str/includes? txt "the unprivileged host user (uid:gid)") "Docker default environment prompt describes unprivileged host user"]
      [(str/includes? root-txt "root (superuser)") "Explicit guest-user root reflected in environment prompt"]]))
  (with-temp-dir
    (fn [tmp]
      (let [cfg-img-dir (str (fs/path tmp "img-cfg"))
            top-img-dir (str (fs/path tmp "img-top"))]
        (write-file! (fs/path cfg-img-dir "manifest.json") (hjson/compact-json {"config" {"oci" {"image" "node@sha256:abc123"}}}))
        (write-file! (fs/path top-img-dir "manifest.json") (hjson/compact-json {"oci" {"image" "alpine:3.21"}}))
        (let [from-manifest (builder-host/environment-text {:tools ["read" "bash"] :sandbox-backend "docker" :guest-dir cfg-img-dir})
              overridden (builder-host/environment-text {:tools ["read" "bash"] :sandbox-backend "docker" :guest-dir cfg-img-dir :docker-image "custom:1"})
              env (launch-config/worker-environment
                   {:config {"schema" "loyly.pi-live-run.v1" "run_id" "r1"
                             "source" {"commit" (hex 40 "0") "checklist_sha256" (hex 64 "a")}
                             "builder" {"command" "/c" "command_sha256" (hex 64 "1") "image" "/i"
                                        "image_sha256" (hex 64 "2") "model" "m/1" "instruction_sha256" (hex 64 "3")}
                             "grader" {"command" "/c" "command_sha256" (hex 64 "1") "image" "/i"
                                       "image_sha256" (hex 64 "2") "model" "m/2" "settings" "/s"
                                       "settings_sha256" (hex 64 "4") "instruction_sha256" (hex 64 "5")
                                       "schema_sha256" (hex 64 "6") "shards" 1}}
                    :source "/src"}
                   {"PATH" "/bin" "LOYLY_SANDBOX_BACKEND" "docker" "LOYLY_DOCKER_IMAGE" "untrusted:override" "LOYLY_UNRELATED" "drop"})]
          (assert-all!
           [[(= "node@sha256:abc123" (builder-host/manifest-oci-image cfg-img-dir)) "manifest-oci-image extracts config.oci.image"]
            [(= "alpine:3.21" (builder-host/manifest-oci-image top-img-dir)) "manifest-oci-image extracts top-level oci.image"]
            [(str/includes? from-manifest "image node@sha256:abc123") "Docker environment prompt falls back to manifest.json oci.image"]
            [(str/includes? overridden "image custom:1") "Explicit docker-image overrides manifest.json oci.image"]
            [(= "docker" (get env "LOYLY_SANDBOX_BACKEND")) "worker-environment preserves LOYLY_SANDBOX_BACKEND"]
            [(not (contains? env "LOYLY_DOCKER_IMAGE")) "worker-environment strips ambient LOYLY_DOCKER_IMAGE so manifest pin governs"]
            [(not (contains? env "LOYLY_UNRELATED")) "worker-environment strips arbitrary LOYLY_* vars"]]))))))

(defn- check-cycle-014 [_repo]
  (with-temp-dir
    (fn [tmp]
      (let [parent-ok (builder-host/save-conversation-receipt! (str (fs/path tmp "parent-ok.json"))
                                                               {"store" "/s1.sqlite" "conversationId" 1 "lastEntryId" 7})
            parent-inc (builder-host/save-conversation-receipt! (str (fs/path tmp "parent-incomplete.json"))
                                                                {"store" "/s1.sqlite" "conversationId" 1})
            fork-ok (builder-host/save-conversation-receipt! (str (fs/path tmp "fork.json"))
                                                             {"store" "/s1.sqlite" "conversationId" 2
                                                              "parentConversationId" 1 "forkEntryId" 7})]
        (builder-host/validate-existing-receipt! fork-ok "/s1.sqlite" parent-ok)
        (assert-throws-all!
         [[#(builder-host/validate-existing-receipt! fork-ok "/other.sqlite" parent-ok) #"another store" "mismatched store refused"]
          [#(builder-host/validate-existing-receipt! fork-ok "/s1.sqlite" nil) #"without its parent" "fork without parent refused"]
          [#(builder-host/validate-parent-receipt! parent-inc "/s1.sqlite" fork-ok) #"no completed fork point" "parent without lastEntryId refused"]])))))

(defn- check-cycle-015 [_repo]
  (with-temp-dir
    (fn [tmp]
      (let [dir (str (fs/path tmp "steer"))]
        (doseq [[f body] [["02-second.md" "second"] ["01-first.md" "first"] ["03-done.md" "done"]
                          ["03-done.steered" "ok"] ["04-refused.md" "no"] ["04-refused.refused" "no"]
                          ["05-ignore.txt" "txt"] ["bad name.md" "bad"]]]
          (write-file! (fs/path dir f) body))
        (assert! (= ["01-first" "02-second"] (mapv :name (builder-host/pending-steer-files dir)))
                 "only sorted unprocessed valid markdown files returned")))))

(defn- check-cycle-016 [_repo]
  (with-temp-dir
    (fn [tmp]
      (let [[d1 d2 d3] (mapv #(str (fs/path tmp %)) ["run-fixture" "run-live" "run-refusal"])
            _ (doseq [d [d1 d2 d3]] (fs/create-dirs d))
            r1 (replay-export/export-run d1 [{"seq" 1 "stage" "build" "outcome" "completed" "fixture" true "path" (str d1 "/work")}])
            r2 (replay-export/export-run d2 [{"seq" 1 "stage" "build" "outcome" "completed" "model" "m/1" "path" (str d2 "/work")}])
            r3 (replay-export/export-run d3 [{"seq" 1 "stage" "cut" "outcome" "refused"}])]
        (assert-all!
         [[(= "fixture evidence" (get r1 "provenance")) "fixture provenance"]
          [(= "live path" (get r2 "provenance")) "live provenance"]
          [(= "pre-agent refusal" (get r3 "provenance")) "pre-agent refusal provenance"]
          [(= "<scratch>/work" (get (first (get r1 "rows")) "path")) "scratch sanitized"]
          [(not (str/includes? (slurp (str (fs/path d1 "audit.v1.jsonl"))) d1)) "audit.v1.jsonl contains no host scratch path"]
          [(fs/regular-file? (fs/path d1 "evidence.v1.json")) "evidence.v1.json written"]])))))

(defn- check-cycle-017 [repo]
  (with-temp-dir
    (fn [tmp]
      (let [scratch (str (fs/path tmp "scored"))]
        (write-file! (fs/path scratch "fenced-room" "impl" "app.txt") "mutated-candidate\n")
        (write-file! (fs/path scratch "grading-room" ".grading-room.json") (hjson/compact-json {"blindReview" false}))
        (write-file! (fs/path scratch "score-input.json")
                     (hjson/compact-json {"schema" "loyly.score-input.v1" "candidate_sha256" (hex 64 "0")}))
        (assert-throws!
         #(render-allure/render-scored-allure scratch {:pi-durable (str (fs/path repo "harness" "pi-durable")) :audit-rows []})
         #"candidate differs" "drifted candidate refuses Allure render")
        (assert! (not (fs/exists? (fs/path scratch "allure-report" "loyly-report-manifest.json")))
                 "no report manifest written on refusal")))))

(defn- check-cycle-018 [repo]
  (with-temp-dir
    (fn [tmp]
      (let [room (str (fs/path tmp "room"))
            work-dir (str (fs/path room "work"))
            _ (doseq [d [(fs/path room "plan") (fs/path room "impl") work-dir]] (fs/create-dirs d))
            docker-cmd (sandbox/build-command (sandbox/room-spec :grader {:backend "docker" :room room :work work-dir
                                                                          :image "node:22-alpine" :cmd ["node" "grade.mjs"]}))
            blind-cmd (sandbox/build-command (sandbox/room-spec :blind {:backend "docker" :packet room
                                                                        :image "node:22-alpine" :cmd ["node" "blind.mjs"]}))
            limited-cmd (sandbox/build-command (sandbox/room-spec :builder {:backend "docker" :room room :image "node:22-alpine"
                                                                            :memory "512M" :cpus 1 :user "1000:1000" :cmd ["node" "-v"]}))
            vm-cmd (sandbox/build-command {:backend "vm" :room room :repo repo :readonly-inputs? true :cmd ["serve" "--token" "abc"]})
            host-res (sandbox/exec! {:backend "host" :room room :mounts [{:host room :guest "/workspace" :readonly? false}] :cmd ["echo" "ok"]}
                                    {:exec-fn (fn [plan] {:exit 0 :out (str/join " " (:cmd plan)) :err ""})})]
        (assert-all!
         [[(some #{"--cap-drop"} (:cmd docker-cmd)) "docker drops capabilities"]
          [(some #{"none"} (:cmd docker-cmd)) "docker defaults to --network none"]
          [(some #{"--user"} (:cmd docker-cmd)) "docker maps host uid:gid for non-root bind mounts"]
          [(not (some #{"--cpus" "--memory"} (:cmd docker-cmd))) "docker omits --cpus/--memory unless explicitly set"]
          [(some #(str/ends-with? % ":/workspace/impl:ro") (:cmd docker-cmd)) "docker grader impl mounted :ro"]
          [(some #(str/ends-with? % ":/workspace:ro") (:cmd blind-cmd)) "docker blind packet mounted :ro"]
          [(some #{"--memory"} (:cmd limited-cmd)) "docker includes --memory when specified"]
          [(some #{"--cpus"} (:cmd limited-cmd)) "docker includes --cpus when specified"]
          [(some #{"1000:1000"} (:cmd limited-cmd)) "docker honors explicit --user"]
          [(= "1" (get-in vm-cmd [:env "LOYLY_ROOM_READONLY_INPUTS"])) "vm propagates readonly inputs"]
          [(= "16G" (get-in vm-cmd [:env "LOYLY_VM_MEMORY"])) "vm defaults memory to 16G"]
          [(= "10" (get-in vm-cmd [:env "LOYLY_VM_CPUS"])) "vm defaults cpus to 10"]
          [(= 0 (:exit host-res)) "host sandbox runs cleanly"]])
        (assert-throws! #(sandbox/validate-spec {:backend "docker" :image "alpine"
                                                 :mounts [{:host room :guest "/workspace/../etc"}] :cmd ["true"]})
                        #"without '\.\.'" "guest mount traversal refused")))))

(defn- check-cycle-019 [_repo]
  (with-temp-dir
    (fn [tmp]
      (let [proj-repo (str (fs/path tmp "repo"))
            compose-file (write-file! (fs/path proj-repo "harness" "project" "demo" "compose.yml")
                                      "services:\n  app:\n    image: node:22-alpine\n")
            [room work worker out] (mapv #(str (fs/path tmp %)) ["room" "work" "worker" "out"])
            _ (doseq [d [(fs/path room "plan") (fs/path room "impl") work worker out]] (fs/create-dirs d))
            build-plan (sandbox/build-command {"phase" "build" "project" "demo" "repo" proj-repo "room" room "cmd" ["node" "-v"]})
            grade-plan (sandbox/build-command {"phase" "grade" "compose" compose-file "service" "grader" "room" room "work" work "cmd" ["node" "grade.mjs"]})
            panel-plan (sandbox/build-command {"phase" "panel" "compose" compose-file "candidate" room "worker" worker "out" out "cmd" ["node" "probe.mjs"]})]
        (assert-all!
         [[(= compose-file (sandbox/project-compose-path proj-repo "demo")) "project compose follows harness/project/<project>/compose.yml convention"]
          [(= "compose" (:mode build-plan)) "build uses compose mode"]
          [(= "app" (:service build-plan)) "default compose service is app"]
          [(= "grader" (:service grade-plan)) "explicit service override honored"]
          [(= "app" (:service panel-plan)) "panel defaults to app service"]
          [(true? (get-in grade-plan [:override "networks" "default" "internal"])) "default network forced internal: true"]
          [(= ["ALL"] (get-in grade-plan [:override "services" "grader" "cap_drop"])) "target service drops all capabilities"]
          [(true? (get-in grade-plan [:override "services" "grader" "init"])) "target service enables init"]
          [(some #(str/ends-with? % ":/workspace/impl:ro") (get-in grade-plan [:override "services" "grader" "volumes"])) "grade mounts impl :ro"]
          [(some #(str/ends-with? % ":/candidate:ro") (get-in panel-plan [:override "services" "app" "volumes"])) "panel mounts candidate :ro"]
          [(= "app" (:service (sandbox/validate-compose-config {"services" {"app" {"image" "node:22-alpine"} "kv" {"image" "node:22-alpine"}}})))
           "safe app + sidecar config accepted"]])
        (assert-throws-all!
         (mapv (fn [[cfg pat msg]] [#(sandbox/validate-compose-config cfg) pat msg])
               [[{"services" {"web" {"image" "alpine"}}} #"service 'app' not found" "missing conventional app service refused"]
                [{"services" {"app" {"image" "alpine" "privileged" true}}} #"privileged" "privileged refused"]
                [{"services" {"app" {"image" "alpine" "network_mode" "host"}}} #"network_mode" "host networking refused"]
                [{"services" {"app" {"image" "alpine" "cap_add" ["SYS_ADMIN"]}}} #"cap_add" "cap_add refused"]
                [{"services" {"app" {"image" "alpine" "ports" [{"published" "8080"}]}}} #"ports" "host ports refused"]
                [{"services" {"app" {"build" {"context" "."}}}} #"not 'build'" "compose build refused"]
                [{"services" {"app" {"image" "alpine" "volumes" [{"type" "bind" "source" "/etc" "target" "/x"}]}}} #"host bind mounts" "host bind mounts refused"]
                [{"services" {"app" {"image" "alpine"}} "networks" {"custom" {}}} #"only the default network" "non-default network refused"]]))))))

(defn- check-cycle-020 [repo]
  (let [hex64 (hex 64 "b")
        df (cycle-oci/render-dockerfile (oci-base-spec (hex 40 "a") hex64))]
    (assert-all!
     [[(str/includes? df (str "FROM node@sha256:" hex64)) "digest-pinned base image"]
      [(str/includes? df "COPY --chown=node:node app/ /app/") "/app copied non-root"]
      [(str/includes? df "COPY --chown=node:node cycle/ /cycle/") "/cycle copied non-root"]
      [(str/includes? df "USER node") "non-root USER enforced"]
      [(str/includes? df (str "io.loyly.candidate-sha256=\"" hex64 "\"")) "candidate digest labeled"]
      [(str/includes? df (str "io.loyly.scores-sha256=\"" hex64 "\"")) "scores digest labeled"]])
    (when (fs/regular-file? (fs/path repo "harness" "cycles" "02" "oci.json"))
      (let [verified (cycle-oci/verify-filed-receipt repo "02")]
        (assert-all! [[(= "02" (get verified "cycle")) "filed cycle 02 oci.json verified"]
                      [(= "11/11" (get verified "score")) "filed cycle 02 score matches"]])))))

(defn- check-cycle-021 [_repo]
  (let [hex40 (hex 40 "a") hex64 (hex 64 "b")
        base-spec (oci-base-spec hex40 hex64)
        valid-receipt {"schema" cycle-oci/SCHEMA "cycle" "02" "slice" loyly/BOOKING_SLICE
                       "image" "ghcr.io/ragavsathish/loyly:cycle-02" "image_id" (str "sha256:" hex64)
                       "source_commit" hex40 "candidate_sha256" hex64 "checklist_sha256" hex64
                       "scores_sha256" hex64 "score" "11/11" "panel_outcome" "not-ready" "pushed" false}]
    (assert-throws-all!
     [[#(cycle-oci/render-dockerfile (assoc base-spec :base-image "node:22-alpine")) #"digest-pinned" "unpinned base tag refused"]
      [#(cycle-oci/render-dockerfile (assoc base-spec :user "root")) #"non-root" "root user refused"]
      [#(cycle-oci/validate-receipt (assoc valid-receipt "pushed" true)) #"requires a registry image_digest" "pushed: true without image_digest refused"]])
    (assert! (= true (get (cycle-oci/validate-receipt (assoc valid-receipt "pushed" true "image_digest" (str "sha256:" hex64))) "pushed"))
             "pushed: true with valid image_digest accepted")
    (with-temp-dir
      (fn [tmp]
        (let [fake-repo (str (fs/path tmp "repo"))
              cl (write-file! (fs/path fake-repo "harness" "cycles" "02" "checklist.json") "{\"items\":[]}\n")
              _ (write-file! (fs/path fake-repo "harness" "cycles" "02" "scores.json") "{\"items\":[]}\n")
              _ (write-file! (fs/path fake-repo "harness" "cycles" "02" "oci.json")
                             (hjson/compact-json (assoc valid-receipt "checklist_sha256" (d/file-sha256 cl)
                                                        "scores_sha256" (hex 64 "0"))))
              staged (str (fs/path tmp "staged-cycle"))
              layout (str (fs/path tmp "oci-prov-layout"))
              good-db (write-file! (fs/path tmp "cycle-audit.sqlite") "SQLite format 3\u0000loyly-audit-fixture-bytes")
              good-sess-db (write-file! (fs/path tmp "session-lineage.sqlite") "SQLite format 3\u0000loyly-session-fixture-bytes")
              bad-hdr (write-file! (fs/path tmp "not-sqlite.bin") "plain text not a sqlite header at all")
              leaked-db (write-file! (fs/path tmp "leaked.sqlite") "SQLite format 3\u0000token=ghp_0123456789abcdefghijklmno")
              prov-base (assoc (dissoc base-spec :base-image :user :port :source-url)
                               :layout-dir layout :panel-outcome "ready-for-review"
                               :subject-digest (str "sha256:" hex64) :subject-size 251807810
                               :cycle-sqlite good-db :session-sqlite good-sess-db)]
          (assert-throws! #(cycle-oci/verify-filed-receipt fake-repo "02") #"scores_sha256 differs" "drifted scores_sha256 refused")
          (write-file! (fs/path staged "checklist.json") "{\"items\":[]}\n")
          (write-file! (fs/path staged "scores.json") "{\"items\":[]}\n")
          (fs/create-dirs (fs/path staged "allure-results"))
          (assert! (some? (:scores-sha256 (cycle-oci/validate-cycle-dir staged))) "raw allure-results/ staged /cycle accepted")
          (fs/create-dirs (fs/path staged "allure-report"))
          (assert-throws-all!
           [[#(cycle-oci/validate-cycle-dir staged) #"derived 'allure-report/' must not be packaged" "derived allure-report/ refused"]
            [#(cycle-oci/write-provenance-layout! (assoc prov-base :cycle-sqlite bad-hdr)) #"SQLite format 3 header" "non-SQLite file refused in provenance layout"]
            [#(cycle-oci/write-provenance-layout! (assoc prov-base :session-sqlite leaked-db)) #"secret pattern" "SQLite blob containing credential pattern refused"]])
          (let [attached (cycle-oci/write-provenance-layout! prov-base)
                verified (cycle-oci/verify-provenance-layout layout {:require-sessions? true})]
            (assert-all! [[(= true (get verified "ok")) "OCI 1.1 provenance layout verifies cleanly"]
                          [(= true (get verified "has_session_lineage")) "3-layer provenance reports has_session_lineage true"]
                          [(= (get attached "provenance_manifest_digest") (get verified "provenance_manifest_digest"))
                           "manifest digest matches between write and verify"]
                          [(= (get attached "pi_audit_sqlite_sha256") (get verified "pi_audit_sqlite_sha256"))
                           "SQLite audit blob digest matches"]])
            (spit (str (fs/path layout "blobs" "sha256" (get attached "pi_audit_sqlite_sha256")))
                  "SQLite format 3\u0000TAMPERED" :encoding "UTF-8")
            (assert-throws! #(cycle-oci/verify-provenance-layout layout) #"blob digest mismatch"
                            "tampered SQLite blob in OCI layout refused"))
          (let [layout-2layer (str (fs/path tmp "oci-layout-2layer"))
                _ (cycle-oci/write-provenance-layout! (assoc (dissoc prov-base :session-sqlite) :layout-dir layout-2layer))
                v2 (cycle-oci/verify-provenance-layout layout-2layer)]
            (assert! (= false (get v2 "has_session_lineage")) "2-layer provenance reports has_session_lineage false")
            (assert-throws! #(cycle-oci/verify-provenance-layout layout-2layer {:require-sessions? true})
                            #"missing required session-lineage\.sqlite"
                            "--require-sessions refuses 2-layer provenance without session-lineage.sqlite"))
          ;; Cross-agent hook normalization & redaction
          (let [c (cycle-oci/normalize-hook-payload {"session_id" "sess-1" "agent_id" "sub-7" "agent_type" "loyly-builder"
                                                     "agent_transcript_path" "/home/u/.claude/projects/p/sub-7.jsonl"
                                                     "hook_event_name" "SubagentStop" "cwd" "/repo"})
                x (cycle-oci/normalize-hook-payload {"thread_id" "thr-9" "transcript_path" "/home/u/.codex/sessions/thr-9.jsonl"
                                                     "hook_event_name" "Stop" "cwd" "/repo"})
                a (cycle-oci/normalize-hook-payload {"conversationId" "conv-42" "transcriptPath" "/home/u/.gemini/brain/conv-42/transcript.jsonl"
                                                     "workspacePaths" ["/repo"] "event" "SubagentStop"})
                redacted (cycle-oci/redact-transcript-text "key=sk-ant-api03-abcdefghijklmno12345 path=/home/u/repo/tmp"
                                                           {:home-dir "/home/u" :repo-dir "/home/u/repo"})
                cwd-dir (str (fs/path tmp "hook-cwd"))]
            (assert-all!
             [[(= "claude-code" (:harness c)) "Claude Code hook harness detected"]
              [(= "loyly-builder" (:role c)) "Claude Code subagent role preserved"]
              [(= "sub-7" (:session-id c)) "Claude Code agent_id preferred for subagent"]
              [(= "codex" (:harness x)) "Codex hook harness detected"]
              [(= "thr-9" (:session-id x)) "Codex thread_id extracted"]
              [(= "antigravity" (:harness a)) "Antigravity hook harness detected"]
              [(= "conv-42" (:session-id a)) "Antigravity conversationId extracted"]
              [(= "/repo" (:cwd a)) "Antigravity workspacePaths[0] extracted"]
              [(empty? (cycle-oci/scan-secret-patterns redacted)) "redacted transcript has zero raw secrets"]
              [(str/includes? redacted "[REDACTED_SECRET]") "secret replaced with placeholder"]
              [(str/includes? redacted "<repo>/tmp") "repo host path scrubbed"]
              [(nil? (cycle-oci/resolve-active-cycle-scratch {:cwd cwd-dir :env-map {}})) "no active cycle returns nil"]])
            (write-file! (fs/path cwd-dir cycle-oci/ACTIVE-CYCLE-FILE) "{\"cycle\":\"04\",\"scratch\":\"/tmp/c04\"}\n")
            (assert! (= "/tmp/c04" (cycle-oci/resolve-active-cycle-scratch {:cwd cwd-dir :env-map {}}))
                     "active cycle marker file resolves scratch"))
          ;; Infra state OCI 1.1 referrer layers (Pulumi, Terraform, K8s SQLite, K8s etcd, AWS CDK) + Allure binding
          (let [subj (str "sha256:" hex64)
                redacted-tf (cycle-oci/redact-infra-state-json
                             {"version" 4 "resources" [{"name" "db" "password" "hunter2" "api_token" "ghp_0123456789abcdefghijklmno"}]})
                allure-infra-dir (str (fs/path tmp "allure-infra"))]
            (assert-all!
             [[(= "[REDACTED_SECRET]" (get-in redacted-tf ["resources" 0 "password"])) "redact-infra-state-json scrubs password key"]
              [(= "[REDACTED_SECRET]" (get-in redacted-tf ["resources" 0 "api_token"])) "redact-infra-state-json scrubs api_token key"]
              [(empty? (cycle-oci/scan-secret-patterns (hjson/compact-json redacted-tf))) "redacted tfstate has zero secret patterns"]])
            (doseq [[eng fname body]
                    [["pulumi" "pulumi.json" "{\"version\":3,\"deployment\":{\"resources\":[]}}\n"]
                     ["terraform" "terraform.tfstate" (str (hjson/compact-json redacted-tf) "\n")]
                     ["kubernetes-sqlite" "kine.sqlite" "SQLite format 3\u0000k8s-kine-state-fixture"]
                     ["kubernetes-etcd" "etcd.db" "ETCD-SNAPSHOT-BYTES-v3.5"]
                     ["aws-cdk" "cdk-state.json" "{\"version\":\"36.0.0\",\"Stacks\":[{\"StackName\":\"LoylyStack\"}]}\n"]]]
              (let [st-file (write-file! (fs/path tmp "infra-inputs" fname) body)
                    ldir (str (fs/path tmp "infra-layout" eng))
                    attached (cycle-oci/write-infra-state-layout!
                              {:layout-dir ldir :engine eng :stack (str "stk-" eng) :cycle "02"
                               :slice loyly/BOOKING_SLICE :subject-digest subj :subject-size 4096
                               :state-file st-file :redacted (= eng "terraform")})
                    verified (cycle-oci/verify-infra-state-layout ldir)
                    al-res (measure/emit-infra-state-allure! allure-infra-dir {:cycle "02" :slice loyly/BOOKING_SLICE :attached attached})]
                (assert-all!
                 [[(= true (get verified "ok")) (str eng " OCI 1.1 infra-state layout verifies")]
                  [(= (get attached "infra_state_digest") (get verified "infra_state_digest")) (str eng " state blob digest matches")]
                  [(models/valid? :allure-lifecycle al-res) (str eng " Allure infra-state evidence satisfies AllureLifecycle")]
                  [(fs/regular-file? (fs/path allure-infra-dir (get-in al-res ["attachments" 0 "source"])))
                   (str eng " Allure canonical attachment written")]])))
            ;; Refusals: unknown engine, leaked secret in state, non-SQLite k8s-sqlite, tampered blob
            (let [leaked-tf (write-file! (fs/path tmp "infra-inputs" "leaked.tfstate")
                                         "{\"version\":4,\"secret\":\"ghp_0123456789abcdefghijklmno\"}\n")
                  bad-k8s (write-file! (fs/path tmp "infra-inputs" "bad-k8s.db") "not-a-sqlite-header-bytes")
                  tamper-dir (str (fs/path tmp "infra-layout" "pulumi"))
                  tamper-v (cycle-oci/verify-infra-state-layout tamper-dir)]
              (assert-throws-all!
               [[#(cycle-oci/write-infra-state-layout! {:layout-dir (str (fs/path tmp "bad-eng")) :engine "ansible"
                                                        :subject-digest subj :subject-size 1 :state-file leaked-tf})
                 #"unsupported infra_engine" "unknown infra engine refused"]
                [#(cycle-oci/write-infra-state-layout! {:layout-dir (str (fs/path tmp "bad-sec")) :engine "terraform"
                                                        :subject-digest subj :subject-size 1 :state-file leaked-tf})
                 #"secret pattern" "unredacted secret in terraform state refused"]
                [#(cycle-oci/write-infra-state-layout! {:layout-dir (str (fs/path tmp "bad-sql")) :engine "kubernetes-sqlite"
                                                        :subject-digest subj :subject-size 1 :state-file bad-k8s})
                 #"SQLite format 3 header" "non-SQLite file refused for kubernetes-sqlite"]])
              (spit (str (fs/path tamper-dir "blobs" "sha256" (get tamper-v "infra_state_sha256")))
                    "{\"tampered\":true}\n" :encoding "UTF-8")
              (assert-throws! #(cycle-oci/verify-infra-state-layout tamper-dir) #"blob digest mismatch"
                              "tampered infra-state OCI blob refused"))))))))

(defn- check-cycle-022 [repo]
  (assert-all!
   [[(= ["unit" "smoke" "audit-trail"] (measure/resolve-checks {})) "default profile is minimal V&V (vv-minimal)"]
    [(= 3 (count (measure/resolve-checks {:profile "vv-minimal"}))) "vv-minimal profile has 3 core automated checks"]
    [(= 10 (count (measure/resolve-checks {:profile "hardening"}))) "hardening profile has 10 checks"]
    [(= 14 (count (measure/resolve-checks {:profile "ops"}))) "ops profile has 14 checks"]
    [(= 4 (count (measure/resolve-checks {:profile "instrument"}))) "instrument profile has 4 checks"]
    [(= 31 (reduce + (map count (vals measure/PROFILES)))) "4 profiles partition all 31 checks cleanly"]
    [(= 6 (count (measure/resolve-checks {:lifecycle "deploy"}))) "deploy lifecycle selector returns 6 checks"]
    [(= 2 (count (measure/resolve-checks {:lifecycle "release"}))) "release lifecycle selector returns 2 checks"]
    [(= ["unit" "mutation"] (measure/resolve-checks {:techniques ["unit" "mutation"]})) "exact Allure techniques selector works"]
    [(= 22 (count (measure/resolve-checks {:suite "pre-build"}))) "pre-build suite has 22 checks"]
    [(= 9 (count (measure/resolve-checks {:suite "post-build"}))) "post-build suite has 9 checks"]
    [(= 31 (count (measure/resolve-checks {:suite "all"}))) "all suite has 31 checks"]])
  (assert-throws-all!
   [[#(measure/resolve-checks {:profile "bogus-profile"}) #"unknown measurement profile" "unknown profile refused"]
    [#(measure/resolve-checks {:checks ["nonexistent-check"]}) #"unknown measurement check" "unknown check ID refused"]
    [#(measure/build-result {:name "Bad lifecycle" :lifecycle "invalid-phase" :technique "lint" :tool "clj-kondo" :status "passed"})
     #"invalid Allure lifecycle" "unknown lifecycle refused"]
    [#(measure/build-result {:name "Bad technique" :lifecycle "pre-production" :technique "made-up-technique" :tool "Node.js" :status "passed"})
     #"failed formal model check" "invalid technique enum refused by formal AllureLifecycle"]
    [#(measure/build-result {:name "Bad attachment" :lifecycle "deploy" :technique "smoke" :tool "docker" :status "passed"
                             :attachments [{"name" "bad" "source" "not-a-uuid.json" "type" "application/json"}]})
     #"invalid canonical Allure attachment" "non-canonical attachment source refused"]])
  (with-temp-dir
    (fn [tmp]
      (let [out-dir (str (fs/path tmp "allure-results"))
            next-dir (str (fs/path tmp "allure-next"))
            fail-dir (str (fs/path tmp "allure-fail"))
            receipt-dir (str (fs/path tmp "receipts"))
            packed-zip (str (fs/path tmp "bundle.zip"))
            unpacked-dir (str (fs/path tmp "unpacked"))
            report-dir (str (fs/path tmp "report"))
            pi-durable (str (fs/path repo "harness" "pi-durable"))]
        (doseq [[lc tech tool] [["pre-production" "service-latency" "Node.js"]
                                ["deploy" "smoke" "docker"]
                                ["release" "promotion-analysis" "loyly-clj"]
                                ["post-release" "audit-trail" "loyly-clj"]]]
          (let [res (measure/write-result! out-dir
                                           {:name (str "Check " lc "/" tech) :lifecycle lc :technique tech
                                            :tool tool :status "passed" :message "measured ok"
                                            :parameters [{"name" "observedMs" "value" "4.2"}]
                                            :attachment-payloads [{:name "Evidence JSON" :body {:ok true :tech tech}}]})]
            (assert-all!
             [[(fs/regular-file? (fs/path out-dir (str (get res "uuid") "-result.json"))) "result json written"]
              [(fs/regular-file? (fs/path out-dir (get-in res ["attachments" 0 "source"]))) "canonical uuid attachment written"]
              [(true? (get-in res ["parameters" 0 "excluded"])) "measured parameter defaults to excluded true"]
              [(models/valid? :allure-lifecycle res) "emitted result satisfies formal AllureLifecycle model"]])))
        (measure/write-result! next-dir {:name "Next latency" :lifecycle "pre-production" :technique "service-latency"
                                         :tool "Node.js" :status "passed" :message "faster"
                                         :parameters [{"name" "observedMs" "value" "2.7"}]
                                         :attachment-payloads [{:name "Evidence JSON" :body {:ok true}}]})
        (measure/write-result! fail-dir {:name "Broken smoke" :lifecycle "deploy" :technique "smoke"
                                         :tool "docker" :status "failed" :message "simulated failure"
                                         :attachment-payloads [{:name "Failure JSON" :body {:ok false}}]})
        (write-file! (fs/path receipt-dir "oci.json")
                     (hjson/compact-json {"cycle" "99" "candidate_sha256" (hex 64 "a")
                                          "provenance_manifest_digest" (str "sha256:" (hex 64 "b"))
                                          "infra_state_manifest_digest" (str "sha256:" (hex 64 "c"))}))
        (let [s1 (measure/summarize-dirs [out-dir])
              diff (measure/diff-summaries s1 (measure/summarize-dirs [next-dir]))
              packed (allure/pack-results! {:pi-durable pi-durable :results-dir out-dir :out-zip packed-zip})
              unpacked (allure/unpack-results! {:pi-durable pi-durable :archives [packed-zip] :out-dir unpacked-dir})
              rendered (allure/generate-report! {:pi-durable pi-durable :result-dirs [unpacked-dir]
                                                 :out report-dir :receipt-dir receipt-dir})
              receipt-doc (hjson/read-json (slurp (:receipt-file rendered) :encoding "UTF-8"))
              gate-ok (allure/run-quality-gate! {:pi-durable pi-durable :result-dirs [out-dir]
                                                 :max-failures 0 :min-tests-count 4 :success-rate 1.0})
              gate-fail (allure/run-quality-gate! {:pi-durable pi-durable :result-dirs [fail-dir]
                                                   :max-failures 0 :min-tests-count 1 :success-rate 1.0})]
          (assert-all! [[(= 4 (get s1 "total")) "summarize-dirs counted 4 results"]
                        [(= 4 (get s1 "schema_valid")) "all 4 results schema-valid"]
                        [(= 4 (get s1 "lifecycles_covered")) "all 4 lifecycles covered"]
                        [(= 0 (get s1 "missing_attachments")) "0 missing attachments"]
                        [(= -1.5 (get-in diff ["kpi_changes" "service-latency.observedMs" "delta"]))
                         "diff-summaries computed numeric KPI delta"]
                        [(pos? (get packed "size_bytes")) "allure results pack produced non-empty zip"]
                        [(= 4 (get unpacked "result_count")) "allure results unpack restored all 4 results"]
                        [(= 4 (get-in rendered [:stats "total"])) "allure generate summary reports 4 results"]
                        [(fs/regular-file? (fs/path report-dir "dashboard" "index.html")) "allure dashboard plugin rendered"]
                        [(fs/regular-file? (fs/path (:agent-dir rendered) "index.md")) "allure plugin-agent index.md rendered"]
                        [(fs/regular-file? (fs/path (:agent-dir rendered) "manifest" "run.json")) "allure plugin-agent manifest written"]
                        [(true? (get receipt-doc "receipt_bound")) "LoylyReceiptPlugin bound receipt into report"]
                        [(= (hex 64 "a") (get receipt-doc "candidate_sha256")) "LoylyReceiptPlugin preserved candidate digest"]
                        [(true? (get gate-ok "passed")) "allure quality-gate passes clean suite"]
                        [(false? (get gate-fail "passed")) "allure quality-gate rejects failing suite"]]))))))

;; ---- Formal & project-specific checks --------------------------------------

(defn- check-formal-001 [_repo]
  (let [t (theory/theory)]
    (assert-all! [[(= "loyly.formal-theory.v1" (:schema t)) "formal theory schema"]
                  [(seq (:sorts t)) "sorts exported"]
                  [(seq (:predicates t)) "predicates exported"]
                  [(seq (:functions t)) "functions exported"]
                  [(= (mapv #(keyword (str "I" %)) (range 1 14)) (mapv :id (:invariants t))) "invariants I1..I13 listed"]])))

(defn- check-formal-002 [_repo]
  (doseq [k (keys models/Registry)]
    (assert! (models/valid? k (models/generate k :seed 1)) (str "generated value valid for sort " k))))

(defn- check-formal-003 [_repo]
  (let [h1 (d/sha256-string "loyly-spec")]
    (assert-all! [[(= 64 (count h1)) "sha256 length 64"]
                  [(boolean (re-matches #"[0-9a-f]{64}" h1)) "sha256 lowercase hex"]
                  [(= h1 (d/sha256-string "loyly-spec")) "sha256 deterministic"]
                  [(not (models/valid? :sha256 "not-a-hex-digest")) "non-hex rejected"]])))

(defn- check-formal-004 [_repo]
  (let [res (formal-cycle/prove-cycle!)]
    (assert-all! [[(= "prepare" (:q0 res)) "q0 is prepare"]
                  [(= ["done"] (:F res)) "F is {done}"]
                  [(= 8 (count (:path res))) "8 canonical phases"]
                  [(= (count formal-cycle/Q) (count (:path res))) "path length |Q|"]
                  [(= [:C1 :C2 :C3 :C4 :C5] (:invariants res)) "C1..C5 proved"]])))

(defn- check-formal-005 [_repo]
  (assert! (formal-cycle/I-labels-subset-registry) "C5 holds"))

(defn- check-formal-006 [_repo]
  (assert-all! [[(contains? (formal-cycle/labels "prepare") :live-run) "L(prepare) has :live-run"]
                [(set/subset? #{:score-input :verdicts} (formal-cycle/labels "score")) "L(score) has :score-input and :verdicts"]
                [(contains? (formal-cycle/labels "blind-review") :blind-packet) "L(blind-review) has :blind-packet"]
                [(set/subset? #{:panel-plan :panel-report} (formal-cycle/labels "panel")) "L(panel) has :panel-plan and :panel-report"]]))

(defn- check-formal-007 [repo]
  (let [by-file (into {} (map (juxt :file :sha256) (trace/pin-all-json-schemas! repo)))]
    (doseq [f ["panel-plan.schema.json" "panel-summary.schema.json"
               "live-run.schema.json" "allure-lifecycle-result.schema.json"]]
      (assert! (models/valid? :sha256 (get by-file f)) (str "schema pinned with sha256: " f)))))

(defn- check-formal-008 [repo]
  (assert! (true? (:ok (trace/prove-booking-panel! repo))) "default panel plan proof ok"))

(defn- check-formal-009 [repo]
  (let [report (hjson/read-json (first (str/split-lines (str/trim (with-out-str (formal-main/-main "--root" repo))))))]
    (assert-all! [[(= "loyly.formal-run.v1" (get report "schema")) "formal-run schema"]
                  [(true? (get report "ok")) "formal-run ok"]
                  [(= "prepare" (first (get-in report ["cycle" "path"]))) "path starts at prepare"]
                  [(= "done" (last (get-in report ["cycle" "path"]))) "path ends at done"]
                  [(= (mapv #(str "I" %) (range 1 14)) (get report "invariants")) "I1..I13 reported"]
                  [(= ["C1" "C2" "C3" "C4" "C5"] (get-in report ["cycle" "invariants"])) "C1..C5 reported"]])))

(defn- check-formal-010 [repo]
  (let [cert (trace/certificate repo)]
    (assert! (not (str/includes? (str (get-in cert [:panel :file])) "/impl/")) "panel plan not from impl/")
    (doseq [p (:json-schema-pins cert)]
      (assert! (fs/regular-file? (str (fs/path repo "harness" "pi-durable" (:file p))))
               (str "schema pin lives in controller harness/pi-durable: " (:file p))))))

(defn- check-formal-011 [repo]
  (let [cert (trace/certificate repo)]
    (assert-all! [[(= "loyly.formal-certificate.v1" (:schema cert)) "certificate built without worker"]
                  [(true? (get-in cert [:panel :ok])) "panel ok without worker"]])))

(defn- check-formal-012 [repo]
  (let [cert (trace/certificate repo)]
    (assert-all! [[(= 4 (count (:json-schema-pins cert))) "certificate names 4 schema pins"]
                  [(models/valid? :sha256 (get-in cert [:panel :file-sha256])) "certificate names panel sha256"]
                  [(= #{:schema :registry-digest :models :json-schema-pins :panel :digest-roundtrips :project}
                      (set (keys cert))) "certificate only reports formal pins/proofs, not a live worker run"]])))

(defn- check-formal-013 [_repo]
  (let [by-name (into {} (map (juxt :name :pass?) (:results (props/run-all! :num-tests 15))))]
    (assert-all! [[(true? (:panel-selection-attempt by-name)) "I11 holds"]
                  [(true? (:grader-shards-bounded by-name)) "I12 holds"]
                  [(true? (:continuation-max by-name)) "I13 holds"]])))

(defn- check-loyly-cycle-001 [repo]
  (assert! (true? (loyly/requires-blind-handoff loyly/PROJECT_ID [{"id" loyly/BLIND_ITEM_ID}]))
           "project requires blind handoff for refusal item")
  (check-cycle-005 repo))

(defn- check-loyly-cycle-002 [_repo]
  (assert! (true? (formal-cycle/I-blind-when-loyly)) "C4 holds for loyly path")
  (check-cycle-006 nil))

(defn- check-loyly-formal-001 [repo]
  (let [proof (trace/prove-booking-panel! repo)]
    (assert-all! [[(str/ends-with? (:file proof) loyly/DEFAULT_PANEL_PLAN) "booking panel file checked"]
                  [(true? (:ok proof)) "I6 holds"]])))

(defn- check-loyly-formal-002 [repo]
  (let [report (hjson/read-json (first (str/split-lines (str/trim (with-out-str (formal-main/-main "--root" repo))))))]
    (assert-all! [[(str/ends-with? (str (get report "panel-file")) loyly/DEFAULT_PANEL_PLAN) "formal prove names booking panel plan"]
                  [(true? (get report "panel-ok")) "formal prove panel-ok"]])))

(defn- check-loyly-formal-003 [_repo]
  (let [pkt (models/generate :blind-packet :seed 7)]
    (assert-all! [[(= loyly/BLIND_ITEM_ID (get pkt "item")) "blind packet item matches BLIND_ITEM_ID"]
                  [(models/valid? :blind-packet pkt) "blind packet valid"]])))

(defn- check-cycle-023 [_repo]
  (let [tmp (fs/create-temp-dir {:prefix "loyly-spec-aff-"})]
    (try
      (let [tok (str (fs/path tmp "tokens.json"))
            base (str (fs/path tmp "base.yaml"))
            child (str (fs/path tmp "child.yaml"))
            bnd (str (fs/path tmp "binding.yaml"))
            bad-bnd (str (fs/path tmp "bad-binding.yaml"))]
        (spit tok (str (hjson/compact-json
                        {"$schema" "https://www.designtokens.org/schemas/2025.10/format.json"
                         "color" {"primary" {"$type" "color" "$value" {"hex" "#112233"}}}}) "\n"))
        (spit base (str "slice: s1\nversion: 1\naudience:\n  user: person\n"
                        "actions:\n  ActA:\n    intent: Do A\n    submit: Go\n    audience: [user]\n"
                        "    input:\n      who: {component: textbox, type: string, label: Who}\n"
                        "    call: {method: POST, path: /api/a, body: {who: \"{who}\"}}\n"
                        "    tool: {name: actA}\n"
                        "screens:\n  Home:\n    path: /\n    offers: [ActA]\n    links: {Next: Sub}\n"
                        "ui:\n  action: card\n  submit: button\n  outcome: alert\n  refusal: alert\n  link: link\n  tokens: tokens.json\n"
                        "conformance:\n  - every action is offered\nsteps:\n  \"user does A\": ActA\n"))
        (spit child (str "slice: s2\nextends: base.yaml\nversion: 1\n"
                         "actions:\n  ActB:\n    intent: Do B\n    submit: Go B\n    audience: [user]\n"
                         "    input:\n      choice: {component: select, type: string, label: Choice}\n"
                         "    call: {method: POST, path: \"/api/b/{choice}\", body: {choice: \"{choice}\"}}\n"
                         "    tool: {name: actB}\n"
                         "screens:\n  Sub:\n    path: /sub\n    reachedFrom: Home\n    offers: [ActB]\n    links: {Back: Home}\n"
                         "steps:\n  \"user does B\": ActB\n"))
        (spit bnd (str "system: TestDS\nrecognise:\n  card: .c\n  textbox: input\n  select: select\n"
                       "  button: button\n  alert: .a\n  link: a\n"))
        (spit bad-bnd "system: BrokenDS\nrecognise:\n  card: .c\n")
        (let [loaded (aff/load-contract child)
              ok-res (aff/validate-contract loaded :tokens-path tok :binding-path bnd)
              call (aff/resolve-action-call loaded "actB" {"choice" "x"})
              bad-b (aff/validate-contract loaded :tokens-path tok :binding-path bad-bnd)
              unreach (aff/validate-contract (assoc-in loaded ["screens" "Orphan"] {"path" "/orphan" "offers" ["ActA"]}))
              dup-tool (aff/validate-contract (assoc-in loaded ["actions" "ActB" "tool" "name"] "actA"))]
          (assert-all! [[(true? (:ok ok-res)) "valid composed affordances pass"]
                        [(= 2 (get-in ok-res [:counts :actions])) "composed actions count = 2"]
                        [(= "/api/b/x" (:path call)) "resolved action call path interpolated"]
                        [(= {"choice" "x"} (:body call)) "resolved action call body interpolated"]
                        [(false? (:ok bad-b)) "missing binding selectors refused"]
                        [(false? (:ok unreach)) "unreachable screen refused"]
                        [(false? (:ok dup-tool)) "duplicate tool.name refused"]])))
      (finally (fs/delete-tree tmp)))))

(defn- check-cycle-024 [_repo]
  (let [tmp (fs/create-temp-dir {:prefix "loyly-spec-post-"})]
    (try
      (let [mk-cycle (fn [cc items]
                       (let [d (fs/path tmp cc)]
                         (fs/create-dirs d)
                         (spit (str (fs/path d "scores.json"))
                               (str (hjson/compact-json {"cycle" cc "items" items}) "\n"))))
            _ (doseq [[cc gap-ok? flaky-ok?] [["01" false true]
                                              ["02" false false]
                                              ["03" false true]
                                              ["04" false true]]]
                (mk-cycle cc [{"id" "01-001" "verdict" "pass" "evidence" "ok"}
                              {"id" "01-002" "verdict" (if flaky-ok? "pass" "fail") "evidence" "observed"}
                              {"id" "02-001" "verdict" (if gap-ok? "pass" "fail")
                               "evidence" (if gap-ok? "ok" "not reached: no clock")}]))
            ds (post/load-cycle-dataset {:cycles-dir (str tmp) :oracle-pass 114 :oracle-total 114})
            res (post/fit-posterior ds :seed 7 :warmup 120 :samples 240)
            ds-low-o (post/load-cycle-dataset {:cycles-dir (str tmp) :oracle-pass 20 :oracle-total 114})
            res-low-o (post/fit-posterior ds-low-o :seed 7 :warmup 60 :samples 100)
            by-id (into {} (map (juxt :item identity) (:ranked_gaps res)))
            top-item (:item (first (:ranked_gaps res)))
            g0 (first (:graders res))
            exported (post/export-numpyro-data ds)]
        (assert-all! [[(= "loyly.posterior.v1" (:schema res)) "posterior schema matches"]
                      [(= "02-001" top-item) "persistent unreached item ranked #1 gap"]
                      [(= 4 (:unreached_count (get by-id "02-001"))) "unreached count recorded under INV-6"]
                      [(> (:p_spec_gap (get by-id "02-001")) (:p_spec_gap (get by-id "01-002"))) "gap > one-off miss"]
                      [(> (:sensitivity_mean g0) (:false_pass_mean g0)) "s > f enforced"]
                      [(> (:youden_j g0) 0.0) "Youden's J > 0"]
                      [(> (get-in res [:instrument :omega_mean])
                          (get-in res-low-o [:instrument :omega_mean])) "omega moves with oracle goldens"]
                      [(= (count (:v exported)) (count (:i_of_v exported)) (count (:t_of_v exported))) "exported arrays aligned"]]))
      (finally (fs/delete-tree tmp)))))

(defn- check-cycle-025 [_repo]
  (let [tmp (fs/create-temp-dir {:prefix "loyly-spec-post-lit-"})]
    (try
      (let [mk-cycle (fn [cc items]
                       (let [d (fs/path tmp cc)]
                         (fs/create-dirs d)
                         (spit (str (fs/path d "scores.json"))
                               (str (hjson/compact-json {"cycle" cc "items" items}) "\n"))))
            _ (doseq [cc ["01" "02" "03"]]
                (mk-cycle cc [{"id" "01-001" "verdict" "pass" "evidence" "ok"}
                              {"id" "01-002" "verdict" "pass" "evidence" "ok"}
                              {"id" "02-001" "verdict" "fail" "evidence" "not reached: no clock"}]))
            ;; Repeat runs of Playwright on 01-001 in cycle 01 (1 pass + 1 fail -> 1 fail-closed obs)
            rdir (fs/path tmp "01" "results")
            _ (fs/create-dirs rdir)
            _ (spit (str (fs/path rdir "a-result.json"))
                    (hjson/compact-json {"status" "passed"
                                         "labels" [{"name" "tool" "value" "Playwright"}
                                                   {"name" "tag" "value" "@item-01-001"}]}))
            _ (spit (str (fs/path rdir "b-result.json"))
                    (hjson/compact-json {"status" "failed"
                                         "labels" [{"name" "tool" "value" "Playwright"}
                                                   {"name" "tag" "value" "@item-01-001"}]}))
            _ (spit (str (fs/path tmp "anchors.json"))
                    (hjson/compact-json {"01-001" 1}))
            ds-strict (post/load-cycle-dataset
                       {:cycles-dir (str tmp)
                        :judge-goldens {"default-grader" {:a 49 :b 1 :c 1 :d 49}}})
            res-strict (post/fit-posterior ds-strict :seed 11 :warmup 120 :samples 240)
            ds-noisy (post/load-cycle-dataset
                      {:cycles-dir (str tmp)
                       :judge-goldens {"default-grader" {:a 10 :b 10 :c 10 :d 10}}})
            res-noisy (post/fit-posterior ds-noisy :seed 11 :warmup 120 :samples 240)
            pw-tool (first (:tools res-strict))
            g-strict (first (:graders res-strict))
            g-noisy (first (:graders res-noisy))
            ppc (:ppc res-strict)
            exported (post/export-numpyro-data ds-strict)]
        (assert-all! [[(= 1 (:tool_observation_count res-strict)) "repeat suite runs collapsed to 1 tool observation"]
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
                      [(true? (:ppc_ok ppc)) "well-specified synthetic fit passes PPC gate"]]))
      (finally (fs/delete-tree tmp)))))

(defn- check-cycle-026 [repo]
  (let [cycles-dir (str (fs/path repo "harness" "cycles"))
        model-path (str (fs/path repo "harness" "project" loyly/PROJECT_ID "model.json"))
        ds (post/load-cycle-dataset {:cycles-dir cycles-dir :model-path model-path})
        fit (post/fit-posterior ds :seed 7 :warmup 120 :samples 240)
        diag (:diagnostics fit)
        sbc (post/run-sbc ds :replicates 4 :planted-gaps 3 :seed 7 :warmup 120 :samples 200)]
    (assert-all! [[(pos? (:ess_mu diag)) "ESS(mu) is positive"]
                  [(pos? (:ess_pi diag)) "ESS(pi) is positive"]
                  [(>= (:split_rhat_mu diag) 1.0) "split-R-hat(mu) >= 1.0"]
                  [(boolean? (:diagnostics_ok diag)) "diagnostics_ok boolean emitted"]
                  [(= "loyly.posterior-sbc.v1" (:schema sbc)) "SBC schema emitted"]
                  [(= 4 (:replicates sbc)) "SBC ran requested replicate count"]
                  [(>= (:mean_gap_auroc sbc) 0.85) "SBC planted-gap AUROC >= 0.85"]
                  [(> (:gap_separation sbc) 0.15) "SBC separates true gaps from carried items"]
                  [(true? (:sbc_ok sbc)) "SBC calibration gate passes on real plate geometry"]])))

(defn- check-loyly-cycle-003 [repo]
  (let [s1 (str (fs/path repo "docs" "plan" loyly/BOOKING_SLICE "affordances.yaml"))
        s2 (str (fs/path repo "docs" "plan" "02-slot-lifecycle" "affordances.yaml"))
        bc (str (fs/path repo "harness" "project" loyly/PROJECT_ID "bindings" "basecoat.yaml"))
        sh (str (fs/path repo "harness" "project" loyly/PROJECT_ID "bindings" "shadcn.yaml"))
        c1 (aff/load-contract s1)
        c2 (aff/load-contract s2)
        r1-bc (aff/validate-contract c1 :binding-path bc)
        r2-bc (aff/validate-contract c2 :binding-path bc)
        r2-sh (aff/validate-contract c2 :binding-path sh)
        call (aff/resolve-action-call c2 "requestStandingSlot"
                                      {"household" "12" "dressingRoom" "pukuhuone 8"
                                       "weekday" "tuesday" "start" "17:00"})]
    (assert-all! [[(true? (:ok r1-bc)) "Slice 01 affordances valid against Basecoat"]
                  [(true? (:ok r2-bc)) "Slice 02 composed affordances valid against Basecoat"]
                  [(true? (:ok r2-sh)) "Slice 02 composed affordances valid against shadcn"]
                  [(> (get-in r2-bc [:counts :actions]) (get-in r1-bc [:counts :actions])) "Slice 02 extends Slice 01 actions"]
                  [(= "/api/standing-slots" (:path call)) "requestStandingSlot resolves expected call"]])))

(defn- check-loyly-cycle-004 [repo]
  (let [model (str (fs/path repo "harness" "project" loyly/PROJECT_ID "model.json"))
        cycles (str (fs/path repo "harness" "cycles"))
        ds (post/load-cycle-dataset {:cycles-dir cycles :model-path model})
        res (post/fit-posterior ds :seed 0 :warmup 80 :samples 160)
        comp-ids (set (map :component (:components res)))]
    (assert-all! [[(= "loyly.posterior.v1" (:schema res)) "Löyly posterior schema valid"]
                  [(contains? comp-ids loyly/BOOKING_SLICE) "booking-core C4 plate present"]
                  [(contains? comp-ids "02-slot-lifecycle") "slot-lifecycle C4 plate present"]
                  [(> (get-in res [:instrument :omega_mean]) 0.95) "instrument omega > 0.95"]])))

(defn- check-loyly-cycle-005 [repo]
  (let [dockerfile (slurp (str (fs/path repo "harness" "project" loyly/PROJECT_ID "Dockerfile.senses")))
        builder-md (slurp (str (fs/path repo "harness" "pi-durable" "builder-instruction.md")))
        grader-md (slurp (str (fs/path repo "harness" "pi-durable" "grader-instruction-product.md")))
        otel-cljs (slurp (str (fs/path repo "harness" "pi-durable" "cljs" "panel-otel-instrumentation.cljs")))]
    (assert-all! [[(boolean (re-find #"FROM\s+node@sha256:[0-9a-f]{64}" dockerfile)) "Dockerfile.senses pins node by sha256 digest"]
                  [(str/includes? dockerfile "PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH=/usr/bin/chromium-browser") "Dockerfile.senses sets PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH"]
                  [(str/includes? dockerfile "LOYLY_LIBFAKETIME=/usr/local/lib/libfaketime.so.1") "Dockerfile.senses sets LOYLY_LIBFAKETIME"]
                  [(and (str/includes? builder-md "affordances.yaml") (str/includes? builder-md "tokens.json")) "builder-instruction.md wires affordances.yaml and tokens.json"]
                  [(str/includes? grader-md "FAKETIME_TIMESTAMP_FILE") "grader-instruction-product.md documents userspace FAKETIME_TIMESTAMP_FILE"]
                  [(and (str/includes? otel-cljs "bookings") (str/includes? otel-cljs "standing-slots")) "panel-otel-instrumentation.cljs matches bookings and standing-slots"]])))

(def ^:private scenario-checks
  {"@cycle-001" check-cycle-001 "@cycle-002" check-cycle-002 "@cycle-003" check-cycle-003
   "@cycle-004" check-cycle-004 "@cycle-005" check-cycle-005 "@cycle-006" check-cycle-006
   "@cycle-007" check-cycle-007 "@cycle-008" check-cycle-008 "@cycle-009" check-cycle-009
   "@cycle-010" check-cycle-010 "@cycle-011" check-cycle-011 "@cycle-012" check-cycle-012
   "@cycle-013" check-cycle-013 "@cycle-014" check-cycle-014 "@cycle-015" check-cycle-015
   "@cycle-016" check-cycle-016 "@cycle-017" check-cycle-017 "@cycle-018" check-cycle-018
   "@cycle-019" check-cycle-019 "@cycle-020" check-cycle-020 "@cycle-021" check-cycle-021
   "@cycle-022" check-cycle-022 "@cycle-023" check-cycle-023 "@cycle-024" check-cycle-024
   "@cycle-025" check-cycle-025 "@cycle-026" check-cycle-026
   "@formal-001" check-formal-001 "@formal-002" check-formal-002 "@formal-003" check-formal-003
   "@formal-004" check-formal-004 "@formal-005" check-formal-005 "@formal-006" check-formal-006
   "@formal-007" check-formal-007 "@formal-008" check-formal-008 "@formal-009" check-formal-009
   "@formal-010" check-formal-010 "@formal-011" check-formal-011 "@formal-012" check-formal-012
   "@formal-013" check-formal-013
   "@loyly-cycle-001" check-loyly-cycle-001 "@loyly-cycle-002" check-loyly-cycle-002
   "@loyly-cycle-003" check-loyly-cycle-003 "@loyly-cycle-004" check-loyly-cycle-004
   "@loyly-cycle-005" check-loyly-cycle-005
   "@loyly-formal-001" check-loyly-formal-001 "@loyly-formal-002" check-loyly-formal-002
   "@loyly-formal-003" check-loyly-formal-003})

(def ^:private feature-files
  ["harness/specs/cycle.spec.feature"
   (str "harness/project/" loyly/PROJECT_ID "/cycle.spec.feature")])

(defn -main [& args]
  (let [repo (or (:root (cli/parse-opts args)) (default-repo))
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
        (try
          ((get scenario-checks tag) repo)
          (println (str "  ok    " tag "  " scenario))
          (catch Exception e
            (swap! failures inc)
            (binding [*out* *err*]
              (println (str "  FAIL  " tag " (" file ":" line "): " (ex-message e)))))))
      (if (pos? @failures)
        (do (binding [*out* *err*] (println (str @failures " / " (count scenarios) " Gherkin scenarios failed.")))
            (System/exit 1))
        (do (println (str "spec OK (" (count scenarios) "/" (count scenarios)
                          " Gherkin scenarios verified across " (count feature-files) " files)"))
            :ok)))))
