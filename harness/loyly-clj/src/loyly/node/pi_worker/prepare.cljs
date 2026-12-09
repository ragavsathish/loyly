(ns loyly.node.pi-worker.prepare
  "Prepare pipeline steps (cut, self-check, fence, checklist, render) for loyly.node.pi-worker."
  (:require [loyly.cycle-effects :as fx]
            [loyly.digest :as d]
            [loyly.gen-checklist :as checklist]
            [loyly.hjson :as hjson]
            [loyly.node.pi-worker.util :as u]
            [loyly.platform :as plat]
            [loyly.project.loyly :as loyly]))

(defn- clone-and-pin-cut! [{:keys [approved-commit approved-source-repo cut source-root]}
                           {:keys [repo command prove-cut git-at]}]
  (when (plat/exists? cut)
    (throw (ex-info "incomplete or changed original-source cut" {})))
  (plat/create-dirs cut)
  (let [r1 (command "cut-clone" "git"
                    ["clone" "-q" "--no-local" "--no-checkout" approved-source-repo source-root]
                    :cwd repo)
        r2 (if (zero? (:code r1))
             (command "cut-checkout" "git" ["checkout" "-q" "--detach" approved-commit] :cwd source-root)
             r1)]
    (when (and (zero? (:code r2))
               (= (git-at source-root "rev-parse" "HEAD") approved-commit)
               (= (git-at source-root "status" "--porcelain") ""))
      (hjson/spit-utf8
       (plat/path cut "cut.json")
       (hjson/compact-json
        (array-map "commit" approved-commit "project" source-root "source_repo" approved-source-repo))))
    (if (prove-cut) r2 (assoc r2 :code 1))))

(defn- cut-step [{:keys [approved-commit source-root] :as cfg} {:keys [prove-cut] :as env}]
  (let [r (if (or (nil? approved-commit) (prove-cut))
            {:code 0 :sha256 (fx/hash-value "original source: no cut requested")}
            (clone-and-pin-cut! cfg env))
        ok? (zero? (:code r))]
    {:ok? ok?
     :entry ["cut" (if ok? "pinned" "failed")
             {:approved_commit approved-commit :source_root source-root
              :log_sha256 (:sha256 r)}]}))

(defn- self-check-step [{:keys [command]}]
  (let [r (command "preflight" "bash" ["harness/check.sh" "--local"])
        ok? (zero? (:code r))]
    {:ok? ok?
     :entry ["self-check" (if ok? "passed" "failed") {:log_sha256 (:sha256 r)}]}))

(defn- fence-step [{:keys [room-dir command proof-of-fence]}]
  (let [r (if (proof-of-fence)
            {:code 0 :output "fence OK: reconciled"
             :sha256 (fx/hash-value "fence OK: reconciled")}
            (command "fence" "bash" ["harness/fence.sh" room-dir]))
        ok? (zero? (:code r))]
    {:ok? ok?
     :entry ["fence" (if ok? "passed" "failed")
             {:room room-dir :log_sha256 (:sha256 r)}]}))

(defn- checklist-step [{:keys [approved-commit approved-checklist-sha256 source-root]}
                       {:keys [scratch measure-log]}]
  (let [out (plat/path scratch "checklist.json")
        r (measure-log "checklist"
                       #(do (checklist/generate {:root source-root :out out})
                            {:stdout "checklist derived\n" :stderr ""}))
        zero-exit? (zero? (:code r))
        n (if zero-exit? (count (get (hjson/read-json (plat/read-text out)) "items")) 0)
        actual (when zero-exit? (d/file-sha256 out))
        ok? (and zero-exit? (or (nil? approved-commit) (= actual approved-checklist-sha256)))]
    {:ok? ok?
     :entry ["checklist" (if ok? "derived" "refused")
             {:item_count n :checklist_sha256 actual
              :approved_sha256 approved-checklist-sha256 :log_sha256 (:sha256 r)}]}))

(defn- read-render-instruction [{:keys [source-root live builder]} pi-dir]
  (if live
    (plat/read-text (plat/path pi-dir (:instruction-file builder)))
    (str (plat/read-text (plat/path source-root "harness" "README.md"))
         "\n\n"
         (plat/read-text (plat/path source-root "docs" "plan" loyly/BOOKING_SLICE "spec.feature")))))

(defn- optional-file-sha [p]
  (when (and p (plat/exists? p)) (d/file-sha256 p)))

(defn- render-step [{:keys [live builder] :as cfg} {:keys [scratch pi-dir]}]
  (let [instruction (read-render-instruction cfg pi-dir)
        cmd-sha (when live (optional-file-sha (:command builder)))
        img-sha (when live (optional-file-sha (plat/path (:image builder) "manifest.json")))
        instr-sha (fx/hash-value instruction)
        ok? (or (not live)
                (and (= instr-sha (:instruction-sha256 builder))
                     (= cmd-sha (:command-sha256 builder))
                     (= img-sha (:image-sha256 builder))))]
    (when ok? (plat/write-text (plat/path scratch "prompt.txt") instruction))
    {:ok? ok?
     :entry ["render" (if ok? "completed" "refused")
             {:instruction_sha256 instr-sha
              :approved_instruction_sha256 (:instruction-sha256 builder)
              :builder_command_sha256 cmd-sha
              :approved_command_sha256 (:command-sha256 builder)
              :builder_image_sha256 img-sha
              :approved_image_sha256 (:image-sha256 builder)
              :model (:model builder)}]}))

(defn run-prepare-steps [cfg env]
  (u/run-audited-pipeline
   [["cut" #(cut-step cfg env)]
    ["self-check" #(self-check-step env)]
    ["fence" #(fence-step env)]
    ["checklist" #(checklist-step cfg env)]
    ["render" #(render-step cfg env)]]))
