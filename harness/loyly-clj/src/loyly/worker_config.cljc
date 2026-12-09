(ns loyly.worker-config
  "PoC port of harness/pi-durable/worker-config.ts"
  (:require [loyly.platform :as plat]
            [loyly.project.loyly :as loyly]))

(def ^:private HASH64 #"[0-9a-f]{64}")
(def ^:private HASH40 #"[0-9a-f]{40}")

(defn- check!
  ([ok? msg] (check! ok? msg {}))
  ([ok? msg data] (when-not ok? (throw (ex-info msg data)))))

(defn- all-hash64? [values]
  (every? #(some? (re-matches HASH64 (str %))) values))

(defn- require-digests [values message]
  (check! (all-hash64? values) message))

(defn- env [environment k]
  (or (get environment k) (get environment (keyword k))))

(defn- builder-valid? [environment builder]
  (and (some? (env environment "LOYLY_APPROVED_COMMIT"))
       (some? (env environment "LOYLY_BUILDER_IMAGE"))
       (some? (:model builder))
       (all-hash64? [(:command-sha256 builder) (:image-sha256 builder) (:instruction-sha256 builder)])))

(defn- parse-builder [root environment live?]
  (when live?
    (let [builder {:command (str (plat/absolutize
                                  (or (env environment "LOYLY_BUILDER_COMMAND")
                                      (plat/path root ".pi/harness/bin/builder.sh"))))
                   :image (str (plat/absolutize (or (env environment "LOYLY_BUILDER_IMAGE") "")))
                   :model (env environment "LOYLY_BUILDER_MODEL")
                   :command-sha256 (env environment "LOYLY_BUILDER_COMMAND_SHA256")
                   :image-sha256 (env environment "LOYLY_BUILDER_IMAGE_SHA256")
                   :instruction-sha256 (env environment "LOYLY_BUILDER_INSTRUCTION_SHA256")
                   :instruction-file (or (env environment "LOYLY_BUILDER_INSTRUCTION_FILE")
                                         "builder-instruction.md")}]
      (check! (builder-valid? environment builder)
              "live build needs approved cut/checklist, model, command, image, and three SHA-256 values")
      builder)))

(defn- grader-valid? [builder grader]
  (and (not= (:model grader) (:model builder))
       (some? (re-matches #"[A-Za-z0-9._-]+\.md" (:instruction-file grader)))
       (all-hash64? [(:command-sha256 grader) (:image-sha256 grader)
                     (:settings-sha256 grader) (:instruction-sha256 grader)
                     (:schema-sha256 grader)])))

(defn- parse-sub-agent [{:keys [root environment builder prefix default-settings default-instruction]}]
  (let [k #(str prefix "_" %)]
    {:command (str (plat/absolutize (or (env environment (k "COMMAND")) (:command builder))))
     :image (str (plat/absolutize (or (env environment (k "IMAGE")) (:image builder))))
     :settings (str (plat/absolutize (or (env environment (k "SETTINGS"))
                                         (plat/path root ".pi/harness/config" default-settings))))
     :model (env environment (k "MODEL"))
     :command-sha256 (env environment (k "COMMAND_SHA256"))
     :image-sha256 (env environment (k "IMAGE_SHA256"))
     :settings-sha256 (env environment (k "SETTINGS_SHA256"))
     :instruction-sha256 (env environment (k "INSTRUCTION_SHA256"))
     :instruction-file (or (env environment (k "INSTRUCTION_FILE")) default-instruction)}))

(defn- parse-grader [root environment live? builder]
  (when (and live? (env environment "LOYLY_GRADER_MODEL"))
    (let [grader (assoc (parse-sub-agent
                         {:root root :environment environment :builder builder
                          :prefix "LOYLY_GRADER"
                          :default-settings "pi.grader.settings.json"
                          :default-instruction "grader-instruction-01.md"})
                        :schema-sha256 (env environment "LOYLY_GRADER_SCHEMA_SHA256"))]
      (check! (grader-valid? builder grader)
              "independent grader needs another model and approved command, image, settings, schema and instruction digests")
      grader)))

(defn- parse-blind [root environment live? builder]
  (when (and live? (env environment "LOYLY_BLIND_AGENT_MODEL"))
    (let [blind (parse-sub-agent
                 {:root root :environment environment :builder builder
                  :prefix "LOYLY_BLIND_AGENT"
                  :default-settings "pi.blind-review.settings.json"
                  :default-instruction "blind-agent-instruction.md"})]
      (require-digests
       [(:command-sha256 blind) (:image-sha256 blind)
        (:settings-sha256 blind) (:instruction-sha256 blind)]
       "blind agent needs approved command, image, settings and instruction digests")
      blind)))

(defn- validate-panel! [panel]
  (when panel
    (require-digests
     [(:plan-sha256 panel) (:image-sha256 panel)]
     "grading panel needs approved plan and image manifest digests")
    (check! (some? (re-matches #"[a-z][a-z0-9-]*\.panel\.json" (:plan-file panel)))
            "grading panel plan file must be a local named plan"))
  panel)

(defn- parse-panel [environment live?]
  (let [panel (when (and live? (env environment "LOYLY_PANEL_IMAGE"))
                {:image (str (plat/absolutize (env environment "LOYLY_PANEL_IMAGE")))
                 :plan-file (or (env environment "LOYLY_PANEL_PLAN_FILE") loyly/DEFAULT_PANEL_PLAN)
                 :plan-sha256 (env environment "LOYLY_PANEL_PLAN_SHA256")
                 :image-sha256 (env environment "LOYLY_PANEL_IMAGE_SHA256")})]
    (check! (not (and live? (= (env environment "LOYLY_PANEL_REQUIRED") "1") (nil? panel)))
            "production live cycle requires the approved grading panel")
    (validate-panel! panel)))

(defn- parse-approved-pins [environment]
  (let [commit (env environment "LOYLY_APPROVED_COMMIT")
        checklist (env environment "LOYLY_APPROVED_CHECKLIST_SHA256")]
    (check! (or (nil? commit) (some? (re-matches HASH40 commit)))
            "LOYLY_APPROVED_COMMIT must be a full 40-character commit ID")
    (check! (or (nil? commit) (some? (re-matches HASH64 (str checklist))))
            "a pinned cut needs LOYLY_APPROVED_CHECKLIST_SHA256")
    {:approved-commit commit :approved-checklist-sha256 checklist}))

(defn- parse-grader-shards [environment live?]
  (let [n (plat/parse-long-strict (str (or (env environment "LOYLY_GRADER_SHARDS") "3")))]
    (check! (or (not live?) (and (integer? n) (<= 1 n 16)))
            "LOYLY_GRADER_SHARDS must be an integer from 1 to 16")
    n))

(defn- parse-project-id [environment]
  (let [project (or (env environment "HARNESS_PROJECT_ID") loyly/PROJECT_ID)]
    (check! (some? (re-matches #"[a-z][a-z0-9-]*" project)) "invalid harness project")
    project))

(defn parse-worker-config
  [root scratch mode-arg environment]
  (let [{:keys [approved-commit approved-checklist-sha256]} (parse-approved-pins environment)
        cut (str (plat/path scratch "cut"))
        source-root (if approved-commit (str (plat/path cut "project")) (str root))
        approved-source (if-let [repo (env environment "LOYLY_SOURCE_REPO")]
                          (str (plat/absolutize repo))
                          (str root))
        mode (or mode-arg "repair")
        live? (= mode "live")
        builder (parse-builder root environment live?)]
    {:approved-commit approved-commit
     :approved-checklist-sha256 approved-checklist-sha256
     :cut cut
     :source-root source-root
     :approved-source-repo approved-source
     :mode mode
     :live live?
     :builder builder
     :grader (parse-grader root environment live? builder)
     :grader-shard-count (parse-grader-shards environment live?)
     :blind-agent (parse-blind root environment live? builder)
     :blind-required (and live? (not= (env environment "LOYLY_BLIND_REQUIRED") "0"))
     :project (parse-project-id environment)
     :panel (parse-panel environment live?)}))
