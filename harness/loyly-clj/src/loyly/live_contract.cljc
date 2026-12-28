(ns loyly.live-contract
  "PoC port of pure helpers from harness/pi-durable/live-contract.ts.
  Full Ajv schema compile is deferred; callers pass already-shaped maps."
  (:require [clojure.string :as str]
            [loyly.contracts :as contracts]
            [loyly.digest :as d]
            [loyly.evidence.validate-schema :as schema]
            [loyly.gen-checklist :as checklist]
            [loyly.hjson :as hjson]
            [loyly.panel-selection :as panel]
            [loyly.panel-vm :as panel-vm]
            [loyly.platform :as plat]))

(def SPEC-PATH-RE #"^docs/plan/\d\d-[a-z][a-z0-9-]*/spec\.feature$")

(defn- check!
  ([ok? msg] (check! ok? msg {}))
  ([ok? msg data] (when-not ok? (throw (ex-info msg data)))))

(defn- require-hash [path expected]
  (let [actual (d/file-sha256 path)]
    (check! (= actual expected)
            (str "digest changed: " path " (" actual ")")
            {:path path :actual actual :expected expected})))

(defn- path-in-source [repo relative]
  (check! (and (not (plat/absolute? (plat/path relative)))
               (not (some #{".."} (str/split relative #"[\\/]"))))
          "spec_file must stay inside the pinned source cut" {:relative relative})
  (plat/path repo relative))

(defn- checklist-item-spec-file [item]
  (let [m (re-matches #"^(docs/plan/\d\d-[a-z][a-z0-9-]*/spec\.feature):\d+$"
                      (or (get item "source") ""))]
    (check! (some? m)
            (str "checklist item has no numbered product spec source: " (get item "id"))
            {:id (get item "id")})
    (second m)))

(defn- verify-checklist-spec-coverage! [paths checklist]
  (let [actual (->> (get checklist "items") (map checklist-item-spec-file) set sort vec)
        expected (->> paths sort vec)]
    (check! (= (hjson/compact-json expected) (hjson/compact-json actual))
            "approved spec files do not exactly cover the derived checklist")))

(defn verify-selected-specs
  "Port of verifySelectedSpecs(repo, source, checklist?)."
  ([repo source] (verify-selected-specs repo source nil))
  ([repo source checklist]
   (let [selected (or (get source "specs")
                      [{"file" (get source "spec_file")
                        "sha256" (get source "spec_sha256")}])
         paths (mapv #(get % "file") selected)]
     (check! (and (= (count (set paths)) (count paths))
                  (every? #(some? (re-matches SPEC-PATH-RE %)) paths))
             "approved specs must uniquely name numbered product plans")
     (doseq [spec selected]
       (require-hash (path-in-source repo (get spec "file")) (get spec "sha256")))
     (when checklist
       (verify-checklist-spec-coverage! paths checklist))
     selected)))

(defn- verify-image
  "Port of verifyImage(image, expectedManifestSha256)."
  [image expected-manifest-sha256]
  (let [manifest-file (plat/path image "manifest.json")]
    (require-hash manifest-file expected-manifest-sha256)
    (let [manifest (hjson/read-json (plat/read-text manifest-file))
          assets (or (get manifest "assets") {})
          checksums (or (get manifest "checksums") {})]
      (doseq [[kind name] assets
              :let [expected (get checksums kind)]]
        (check! (and (string? expected) (some? (re-matches #"[0-9a-f]{64}" expected)))
                (str "image asset " kind " has no checksum") {:kind kind})
        (require-hash (plat/path image name) expected)))))

(defn- ensure-checklist-file! [source checklist-path]
  (when-not (plat/regular-file? checklist-path)
    (try
      (checklist/generate {:root source :out (str checklist-path)})
      (catch #?(:clj Exception :cljs :default) e
        (throw (ex-info (str "checklist derivation failed: " (ex-message e))
                        {:cause e}))))))

(defn- v2-blind-handoff-conflict? [config selected require-blind-items]
  (let [required (set (or require-blind-items (get config "blind_required_items")))
        selected-ids (set (map #(get % "id") (get selected "items")))]
    (and (seq required)
         (some required selected-ids)
         (or (= (get config "schema") "harness.pi-live-run.v2")
             (nil? (get config "blind"))))))

(defn derive-approved-checklist
  "Port of deriveApprovedChecklist without panel VM worker probe."
  [{:keys [config source scratch require-blind-items]}]
  (plat/create-dirs scratch)
  (let [checklist-path (plat/path scratch "approved-checklist.json")]
    (ensure-checklist-file! source checklist-path)
    (require-hash checklist-path (get-in config ["source" "checklist_sha256"]))
    (let [selected (hjson/read-json (plat/read-text checklist-path))]
      (check! (not (v2-blind-handoff-conflict? config selected require-blind-items))
              "selected refusal item requires the v1 blind-review contract with a blind agent pin")
      (verify-selected-specs source (get config "source") selected)
      selected)))

(defn verify-pinned-image
  "Public pin check for a builder/grader/panel image tree."
  [image expected-manifest-sha256]
  (verify-image image expected-manifest-sha256))

(defn- git-at [path & args]
  (let [{:keys [exit out err]}
        (plat/exec-sync (into ["git" "-C" (str path)] args))]
    (check! (not (pos? exit)) (str "git failed at " path) {:err err :exit exit})
    (str/trim out)))

(defn- v1-disallowed-instruction? [config]
  (and (= (get config "schema") "loyly.pi-live-run.v1")
       (or (get-in config ["builder" "instruction_file"])
           (get-in config ["blind" "instruction_file"]))))

(defn- agent-pin-entries [config]
  (cond-> [[(get config "builder") "builder-instruction.md"]
           [(get config "grader") (or (get-in config ["grader" "instruction_file"])
                                      "grader-instruction-01.md")]]
    (get config "blind")
    (conj [(get config "blind")
           (or (get-in config ["blind" "instruction_file"])
               "blind-agent-instruction.md")])))

(defn- verify-single-agent-pin! [contract-opts checked-images [agent instruction]]
  (require-hash (plat/path (get agent "command")) (get agent "command_sha256"))
  (let [image (str (plat/absolutize (get agent "image")))
        image-key (str image ":" (get agent "image_sha256"))]
    (when-not (contains? @checked-images image-key)
      (verify-image image (get agent "image_sha256"))
      (swap! checked-images conj image-key)))
  (require-hash (contracts/instruction-file instruction contract-opts) (get agent "instruction_sha256"))
  (when-let [settings (get agent "settings")]
    (require-hash (plat/path settings) (get agent "settings_sha256"))))

(defn- verify-panel-pins! [contract-opts config]
  (when-let [panel-cfg (get config "panel")]
    (let [plan-name (get panel-cfg "plan_file")]
      (check! (and (string? plan-name) (not (str/blank? plan-name)))
              "panel config requires explicit plan_file")
      (require-hash (contracts/instruction-file plan-name contract-opts)
                    (get panel-cfg "plan_sha256")))
    (verify-image (get panel-cfg "image") (get panel-cfg "image_sha256"))))

(defn verify-pinned-agents
  "Pin-check builder/grader/blind commands, images and instructions."
  [config & {:keys [schemas-dir instructions-dir pi-durable]}]
  (check! (not (v1-disallowed-instruction? config))
          "only the grader selects a separate instruction file in v1")
  (let [contract-opts {:schemas-dir schemas-dir :instructions-dir instructions-dir :pi-durable pi-durable}
        checked-images (atom #{})]
    (doseq [entry (agent-pin-entries config)]
      (verify-single-agent-pin! contract-opts checked-images entry))
    (check! (not= (get-in config ["builder" "model"]) (get-in config ["grader" "model"]))
            "builder and black-box grader must use different models")
    (require-hash (contracts/schema-file "allure-lifecycle-result.schema.json" contract-opts)
                  (get-in config ["grader" "schema_sha256"]))
    (verify-panel-pins! contract-opts config)))

(defn- v2-panel-project-mismatch? [config plan]
  (and (= (get config "schema") "harness.pi-live-run.v2")
       (or (not= (get plan "schema") "harness.grading-panel-plan.v2")
           (not= (get plan "project") (get config "project")))))

(defn- derive-approved-checklist-full
  [{:keys [config source scratch schemas-dir instructions-dir pi-durable require-blind-items]}]
  (let [selected (derive-approved-checklist {:config config :source source :scratch scratch
                                             :require-blind-items require-blind-items})
        contract-opts {:schemas-dir schemas-dir :instructions-dir instructions-dir :pi-durable pi-durable}]
    (when-let [panel-cfg (get config "panel")]
      (let [plan-path (contracts/instruction-file (get panel-cfg "plan_file") contract-opts)
            plan (hjson/read-json (plat/read-text plan-path))]
        (check! (not (v2-panel-project-mismatch? config plan))
                "panel plan project differs from the live contract")
        (panel/validate-panel-selection plan selected)
        (panel-vm/specialist-workers plan (or pi-durable instructions-dir "harness/instructions"))))
    selected))

(def GENERATION-MODES #{"clean-room" "incremental-slice"})
(def ^:private cycle-re #"^[0-9]{2}$")
(def ^:private commit40-re #"^[0-9a-f]{40}$")
(def ^:private sha256-re #"^[0-9a-f]{64}$")
(def ^:private sha256-prefixed-re #"^sha256:[0-9a-f]{64}$")

(defn- validate-baseline-seed! [seed score-cycle]
  (check! (map? seed) "incremental-slice requires a baseline_seed map")
  (let [{:strs [cycle source_commit candidate_sha256 image_digest]} seed]
    (check! (and (string? cycle) (some? (re-matches cycle-re cycle)))
            "baseline_seed.cycle must be two digits" {:cycle cycle})
    (check! (and (string? source_commit) (some? (re-matches commit40-re source_commit)))
            "baseline_seed.source_commit must be 40 hex" {:source_commit source_commit})
    (check! (and (string? candidate_sha256) (some? (re-matches sha256-re candidate_sha256)))
            "baseline_seed.candidate_sha256 must be 64 hex" {:candidate_sha256 candidate_sha256})
    (when (some? image_digest)
      (check! (and (string? image_digest) (some? (re-matches sha256-prefixed-re image_digest)))
              "baseline_seed.image_digest must be sha256:<64-hex>" {:image_digest image_digest}))
    (when score-cycle
      (check! (not= cycle score-cycle)
              (str "baseline_seed.cycle (" cycle ") must differ from score_cycle (" score-cycle ")")
              {:cycle cycle :score_cycle score-cycle}))))

(defn validate-generation-mode!
  "Validate clean-room vs incremental-slice generation mode and baseline_seed invariants."
  [config]
  (let [mode (or (get config "generation_mode") "clean-room")
        seed (get config "baseline_seed")
        score-cycle (get config "score_cycle")]
    (check! (contains? GENERATION-MODES mode)
            (str "invalid generation_mode: " mode " (expected clean-room|incremental-slice)")
            {:generation_mode mode})
    (if (= mode "incremental-slice")
      (validate-baseline-seed! seed score-cycle)
      (check! (nil? seed)
              "clean-room generation_mode forbids baseline_seed"
              {:generation_mode mode}))
    {:generation_mode mode :baseline_seed seed}))

(defn- roots-separate? [source repo-root scratch]
  (and (not= source repo-root)
       (not= scratch source)
       (not (str/starts-with? scratch (str source "/")))))

(defn- clean-pinned-repo? [repo expected-commit]
  (and (= (git-at repo "rev-parse" "HEAD") expected-commit)
       (str/blank? (git-at repo "status" "--porcelain"))))

(defn check-live-run
  "Structural live-run validation without Ajv compile (injectable `:root` for git pins)."
  [input & {:keys [make-checklist root schemas-dir instructions-dir pi-durable require-blind-items]
            :or {make-checklist true
                 root "."}}]
  ((schema/compile-schema :live-run nil) input "live run")
  (validate-generation-mode! input)
  (let [source (str (plat/absolutize (get-in input ["source" "repo"])))
        scratch (str (plat/absolutize (get input "scratch")))
        repo-root (str (plat/absolutize root))
        s-dir (or schemas-dir (contracts/repo-schemas-dir repo-root))
        i-dir (or instructions-dir (contracts/repo-instructions-dir repo-root))]
    (check! (roots-separate? source repo-root scratch)
            "source, controller and output must be separate")
    (check! (and (clean-pinned-repo? repo-root (get input "controller_commit"))
                 (clean-pinned-repo? source (get-in input ["source" "commit"])))
            "controller or source is dirty or differs from the approved commit")
    (verify-selected-specs source (get input "source"))
    (verify-pinned-agents input :schemas-dir s-dir :instructions-dir i-dir :pi-durable pi-durable)
    (when make-checklist
      (derive-approved-checklist-full {:config input :source source :scratch scratch
                                       :schemas-dir s-dir :instructions-dir i-dir
                                       :pi-durable pi-durable :require-blind-items require-blind-items}))
    {:source source :scratch scratch :config input}))
