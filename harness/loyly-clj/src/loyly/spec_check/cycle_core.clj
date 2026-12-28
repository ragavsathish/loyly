(ns loyly.spec-check.cycle-core
  "Executable Gherkin checks for @cycle-001 .. @cycle-015."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [loyly.builder-host :as builder-host]
            [loyly.contracts :as contracts]
            [loyly.digest :as d]
            [loyly.formal.cycle :as formal-cycle]
            [loyly.formal.models :as models]
            [loyly.hjson :as hjson]
            [loyly.launch-config :as launch-config]
            [loyly.live-contract :as live]
            [loyly.panel-compile :as panel-compile]
            [loyly.panel-vm :as panel-vm]
            [loyly.reassess-panel :as reassess]
            [loyly.score :as score]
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

(defn check-cycle-007 [_repo]
  (s/with-temp-dir
    (fn [tmp]
      (let [verdicts-file (s/write-file! (fs/path tmp "final-verdicts.json")
                                         (hjson/compact-json [{"id" "01-001" "verdict" "pass" "evidence" "ok"}]))
            before-sha (d/file-sha256 verdicts-file)
            summary (panel-compile/build-panel-summary-shape
                     {:candidate-sha256 (d/sha256-string "cand") :plan-sha256 (d/sha256-string "plan")
                      :original-score-sha256 before-sha
                      :evaluation {:panel-outcome "not-ready" :gaps ["runtime-gap"]
                                   :checks [{"id" "check-1"}] :items ["01-001"]}})
            report (models/generate :panel-report :seed 1)]
        (s/assert-all! [[(= "not-ready" (get summary "panel_outcome")) "not-ready outcome recorded"]
                        [(= before-sha (get summary "original_score_sha256")) "summary binds original score digest"]
                        [(true? (get report "original_score_unchanged")) "panel report records original_score_unchanged=true"]
                        [(= before-sha (d/file-sha256 verdicts-file)) "filed verdicts unchanged on disk"]])))))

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
            (s/assert-throws! #(score/score-cycle {:root instrument :cycle "02" :verdicts-path bad-v})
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

(defn check-cycle-010 [repo]
  (s/with-temp-dir
    (fn [tmp]
      (let [hex40 (s/hex 40 "a") hex64 (s/hex 64 "b")
            outside-cfg {"schema" "loyly.pi-panel-reassessment.v1"
                         "controller_commit" hex40 "source_commit" hex40
                         "candidate_sha256" hex64 "score_sha256" hex64
                         "plan_sha256" hex64 "image_sha256" hex64
                         "original" (str (fs/path tmp "orig"))
                         "out" (str (fs/path tmp "outside"))
                         "image" (str (fs/path tmp "image"))}]
        (s/assert-throws-all!
         [[#(reassess/check-reassessment {"schema" "loyly.pi-panel-reassessment.v1"} {:root repo})
           #"fully pinned" "unpinned reassessment contract refused"]
          [#(reassess/check-reassessment outside-cfg {:root repo})
           #"private directory in the original scratch" "output outside original scratch refused"]])))))

(defn- build-panel-attempt! [{:keys [dir cut-head cand-sha img-digest script-sha support-sha schema-sha plan-sha]}
                             {:keys [isolation attach-name cand-mount overlap]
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
        rec-path (s/write-file! (fs/path pdir rec-file) (hjson/compact-json rec-doc))
        res-doc {"uuid" uuid "name" "protocol" "status" "passed" "stage" "finished"
                 "start" 1000 "stop" (+ 1000 overlap) "statusDetails" {"message" "ok"}
                 "labels" [{"name" "lifecycle" "value" "pre-production"} {"name" "tool" "value" "Node.js"}
                           {"name" "technique" "value" "acceptance"} {"name" "feature" "value" "Booking core"}
                           {"name" "tag" "value" "@item-01-010"}]
                 "parameters" [{"name" "candidate_sha256" "value" cand-sha}]
                 "steps" [{"name" "run" "status" "passed" "stage" "finished" "start" 1000 "stop" (+ 1000 overlap)}]
                 "attachments" [{"name" attach-name "source" rec-file "type" "application/json"}]}
        res-path (s/write-file! (fs/path pdir rfile) (hjson/compact-json res-doc))
        rec-sha (d/file-sha256 rec-path)
        manifest {"schema" contracts/PANEL_VM_RUN "source_commit" cut-head "candidate_sha256" cand-sha
                  "original_score_sha256" nil "allure_schema_sha256" schema-sha "plan_sha256" plan-sha
                  "image_digest" img-digest "worker_support_sha256" support-sha
                  "parallel_overlap_ms" overlap "original_score_unchanged" true "score_state" "pre-score"
                  "producers" [{"id" "protocol" "tool" "Node.js" "item" "@item-01-010" "status" "passed"
                                "result" rfile "started" 1000 "stopped" (+ 1000 overlap)
                                "image_digest" img-digest "execution_receipt_sha256" rec-sha
                                "files" {rfile (d/file-sha256 res-path) rec-file rec-sha}}]}]
    (s/write-file! (fs/path dir "manifest.json") (hjson/compact-json manifest))
    {:dir dir :receipt rec-doc :manifest manifest}))

(defn- check-panel-docker-receipts! [tmp repo]
  (let [schemas-dir (str (fs/path repo "harness" "schemas"))
        pi-durable (str (fs/path repo "harness" "pi-durable"))
        orig (str (fs/path tmp "panel-orig"))
        cut-head (s/init-git-repo! (str (fs/path orig "cut" "project")) {"README.md" "cut\n"})
        _ (s/write-file! (fs/path orig "fenced-room" "impl" "start.sh") "#!/bin/sh\nexit 0\n")
        cand-sha (d/tree-digest (str (fs/path orig "fenced-room" "impl")) "impl")
        plan-path (s/write-file! (fs/path tmp "docker-only.panel.json")
                                 (hjson/compact-json
                                  {"schema" contracts/LEGACY_PANEL_PLAN "project" "01-booking-core" "feature" "Booking core"
                                   "checks" [{"id" "protocol" "source" "specialist" "role" "corroborating"
                                              "tool" "Node.js" "technique" "acceptance" "items" ["01-010"]
                                              "criterion" "races" "failure" "fails" "target_runtime" "docker-container"}]}))
        img-digest (str "sha256:" (s/hex 64 "d"))
        loyly-panel (fs/path repo "plugins" "senses-allure" "src" "loyly" "panel")
        ctx {:cut-head cut-head :cand-sha cand-sha :img-digest img-digest
             :schema-sha (d/file-sha256 (str (fs/path schemas-dir "allure-lifecycle-result.schema.json")))
             :support-sha (d/file-sha256 (str (fs/path loyly-panel "candidate.cljs")))
             :script-sha (d/file-sha256 (str (fs/path loyly-panel "protocol.cljs")))
             :plan-sha (d/file-sha256 plan-path)}
        verify! #(panel-vm/verify-panel-vm-run
                  {:original orig :out % :image-digest img-digest :plan-file plan-path :pi-durable pi-durable})
        ok-attempt (build-panel-attempt! (assoc ctx :dir (str (fs/path tmp "panel-ok"))) {})
        verified (verify! (:dir ok-attempt))]
    (s/assert-all!
     [[(= "docker-container" (panel-compile/specialist-runtime {"id" "protocol"} (:receipt ok-attempt) (:manifest ok-attempt)))
       "panel-compile infers docker-container runtime"]
      [(= 100 (get-in verified [:manifest "parallel_overlap_ms"]))
       "verify-panel-vm-run accepts valid docker-container panel receipt"]])
    (doseq [[sub opts pat msg]
            [["panel-bad-name" {:isolation "docker-container" :attach-name "Gondolin VM execution receipt"}
              #"execution receipt changed" "mismatched receipt attachment name rejected"]
             ["panel-bad-mount" {:cand-mount "read-write"} #"execution receipt changed" "read-write candidate mount rejected"]
             ["panel-bad-overlap" {:overlap 0} #"overlap receipt changed" "zero parallel overlap rejected"]]]
      (let [bad (build-panel-attempt! (assoc ctx :dir (str (fs/path tmp sub))) opts)]
        (s/assert-throws! #(verify! (:dir bad)) pat msg)))))

(defn check-cycle-011 [repo]
  (s/with-temp-dir
    (fn [tmp]
      (let [out (str (fs/path tmp "reassess"))
            vm-dir (str (fs/path tmp "vm"))
            report-dir (str (fs/path tmp "report"))
            _ (do (fs/create-dirs out)
                  (s/write-file! (fs/path vm-dir "manifest.json") "{\"ok\":true}\n")
                  (s/write-file! (fs/path report-dir "panel-manifest.json") "{\"ok\":true}\n"))
            hex40 (s/hex 40 "a") hex64 (s/hex 64 "b")
            base {:config {"controller_commit" hex40 "source_commit" hex40
                           "candidate_sha256" hex64 "plan_sha256" hex64}
                  :out out :score {:score-sha256 hex64 :score "10/11"}
                  :input {"panel_manifest_sha256" hex64} :vm-dir vm-dir :vm-attempt 1
                  :report-dir report-dir :report-attempt 1 :panel-outcome "ready" :allure-cases 12}
            r (reassess/finalize-reassessment-receipt base)]
        (s/assert-all! [[(true? (get r "original_cycle_unchanged")) "original_cycle_unchanged is true"]
                        [(= "loyly.pi-panel-reassessment-result.v1" (get r "schema")) "receipt schema"]])
        (reassess/finalize-reassessment-receipt base)
        (s/assert-throws! #(reassess/finalize-reassessment-receipt (assoc base :panel-outcome "not-ready"))
                          #"receipt changed" "conflicting receipt rewrite refused"))
      (check-panel-docker-receipts! tmp repo))))

(defn check-cycle-012 [_repo]
  (s/assert-all!
   [[(= 1800 (builder-host/clamp-bash-timeout 30 1800 nil)) "below floor raised to floor"]
    [(nil? (builder-host/clamp-bash-timeout 2400 1800 nil)) "above floor with no ceiling unchanged"]
    [(= 3600 (builder-host/clamp-bash-timeout 9999 1800 3600)) "above ceiling capped"]
    [(= 1800 (builder-host/clamp-bash-timeout nil 1800 3600)) "nil timeout defaults to floor when ceiling set"]]))

(defn- check-manifest-oci-env! [tmp]
  (let [cfg-img-dir (str (fs/path tmp "img-cfg"))
        top-img-dir (str (fs/path tmp "img-top"))]
    (s/write-file! (fs/path cfg-img-dir "manifest.json") (hjson/compact-json {"config" {"oci" {"image" "node@sha256:abc123"}}}))
    (s/write-file! (fs/path top-img-dir "manifest.json") (hjson/compact-json {"oci" {"image" "alpine:3.21"}}))
    (let [from-manifest (builder-host/environment-text {:tools ["read" "bash"] :sandbox-backend "docker" :guest-dir cfg-img-dir})
          overridden (builder-host/environment-text {:tools ["read" "bash"] :sandbox-backend "docker" :guest-dir cfg-img-dir :docker-image "custom:1"})
          env (launch-config/worker-environment
               {:config {"schema" "loyly.pi-live-run.v1" "run_id" "r1"
                         "source" {"commit" (s/hex 40 "0") "checklist_sha256" (s/hex 64 "a")}
                         "builder" {"command" "/c" "command_sha256" (s/hex 64 "1") "image" "/i"
                                    "image_sha256" (s/hex 64 "2") "model" "m/1" "instruction_sha256" (s/hex 64 "3")}
                         "grader" {"command" "/c" "command_sha256" (s/hex 64 "1") "image" "/i"
                                   "image_sha256" (s/hex 64 "2") "model" "m/2" "settings" "/s"
                                   "settings_sha256" (s/hex 64 "4") "instruction_sha256" (s/hex 64 "5")
                                   "schema_sha256" (s/hex 64 "6") "shards" 1}}
                :source "/src"}
               {"PATH" "/bin" "LOYLY_SANDBOX_BACKEND" "docker" "LOYLY_DOCKER_IMAGE" "untrusted:override" "LOYLY_UNRELATED" "drop"})]
      (s/assert-all!
       [[(= "node@sha256:abc123" (builder-host/manifest-oci-image cfg-img-dir)) "manifest-oci-image extracts config.oci.image"]
        [(= "alpine:3.21" (builder-host/manifest-oci-image top-img-dir)) "manifest-oci-image extracts top-level oci.image"]
        [(str/includes? from-manifest "image node@sha256:abc123") "Docker environment prompt falls back to manifest.json oci.image"]
        [(str/includes? overridden "image custom:1") "Explicit docker-image overrides manifest.json oci.image"]
        [(= "docker" (get env "LOYLY_SANDBOX_BACKEND")) "worker-environment preserves LOYLY_SANDBOX_BACKEND"]
        [(not (contains? env "LOYLY_DOCKER_IMAGE")) "worker-environment strips ambient LOYLY_DOCKER_IMAGE so manifest pin governs"]
        [(not (contains? env "LOYLY_UNRELATED")) "worker-environment strips arbitrary LOYLY_* vars"]]))))

(defn check-cycle-013 [_repo]
  (s/assert-all!
   [[(= "/workspace/extra.txt" (builder-host/validate-image-additions-path "/workspace/extra.txt")) "valid workspace path accepted"]
    [(= {:memory "8G" :cpus 4} (builder-host/validate-vm-resources {"LOYLY_VM_MEMORY" "8G" "LOYLY_VM_CPUS" "4"})) "valid VM resources accepted"]
    [(= "auto" (builder-host/sandbox-backend-from-env nil)) "unset LOYLY_SANDBOX_BACKEND defaults to auto"]
    [(= "docker" (builder-host/sandbox-backend-from-env "DOCKER")) "docker sandbox backend accepted case-insensitively"]
    [(= "gondolin" (builder-host/sandbox-backend-from-env "gondolin")) "gondolin sandbox backend accepted"]])
  (s/assert-throws-all!
   [[#(builder-host/validate-image-additions-path "/etc/passwd") #"inside /workspace" "outside /workspace rejected"]
    [#(builder-host/validate-image-additions-path "/workspace/../escape") #"inside /workspace" "parent traversal rejected"]
    [#(builder-host/validate-vm-resources {"LOYLY_VM_MEMORY" "0G"}) #"LOYLY_VM_MEMORY" "invalid VM memory rejected"]
    [#(builder-host/validate-vm-resources {"LOYLY_VM_CPUS" "abc"}) #"LOYLY_VM_CPUS" "invalid VM CPUs rejected"]
    [#(builder-host/sandbox-backend-from-env "podman") #"LOYLY_SANDBOX_BACKEND" "unknown sandbox backend rejected"]])
  (let [txt (builder-host/environment-text {:tools ["read" "write" "bash"] :sandbox-backend "docker"
                                            :docker-image "node:22-alpine" :docker-network "none"})
        root-txt (builder-host/environment-text {:tools ["read" "bash"] :sandbox-backend "docker"
                                                 :docker-image "node:22-alpine" :guest-user "root"})]
    (s/assert-all!
     [[(str/includes? txt "isolated Linux Docker container (image node:22-alpine)") "Docker environment prompt describes Docker container image"]
      [(str/includes? txt "Network: none.") "Docker environment prompt reflects network none"]
      [(str/includes? txt "all running inside the container: read, write, bash.") "Docker environment prompt lists tools inside container"]
      [(str/includes? txt "the unprivileged host user (uid:gid)") "Docker default environment prompt describes unprivileged host user"]
      [(str/includes? root-txt "root (superuser)") "Explicit guest-user root reflected in environment prompt"]]))
  (s/with-temp-dir check-manifest-oci-env!))

(defn check-cycle-014 [_repo]
  (s/with-temp-dir
    (fn [tmp]
      (let [parent-ok (builder-host/save-conversation-receipt! (str (fs/path tmp "parent-ok.json"))
                                                               {"store" "/s1.sqlite" "conversationId" 1 "lastEntryId" 7})
            parent-inc (builder-host/save-conversation-receipt! (str (fs/path tmp "parent-incomplete.json"))
                                                                {"store" "/s1.sqlite" "conversationId" 1})
            fork-ok (builder-host/save-conversation-receipt! (str (fs/path tmp "fork.json"))
                                                             {"store" "/s1.sqlite" "conversationId" 2
                                                              "parentConversationId" 1 "forkEntryId" 7})]
        (builder-host/validate-existing-receipt! fork-ok "/s1.sqlite" parent-ok)
        (s/assert-throws-all!
         [[#(builder-host/validate-existing-receipt! fork-ok "/other.sqlite" parent-ok) #"another store" "mismatched store refused"]
          [#(builder-host/validate-existing-receipt! fork-ok "/s1.sqlite" nil) #"without its parent" "fork without parent refused"]
          [#(builder-host/validate-parent-receipt! parent-inc "/s1.sqlite" fork-ok) #"no completed fork point" "parent without lastEntryId refused"]])))))

(defn check-cycle-015 [_repo]
  (s/with-temp-dir
    (fn [tmp]
      (let [dir (str (fs/path tmp "steer"))]
        (doseq [[f body] [["02-second.md" "second"] ["01-first.md" "first"] ["03-done.md" "done"]
                          ["03-done.steered" "ok"] ["04-refused.md" "no"] ["04-refused.refused" "no"]
                          ["05-ignore.txt" "txt"] ["bad name.md" "bad"]]]
          (s/write-file! (fs/path dir f) body))
        (s/assert! (= ["01-first" "02-second"] (mapv :name (builder-host/pending-steer-files dir)))
                   "only sorted unprocessed valid markdown files returned")))))
