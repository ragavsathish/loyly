(ns loyly.drivers
  "Unified production cycle CLI: Pi durable live driver + minimal adapter core.

  Pure/local actions (Pi --check, driver-agnostic adapter candidate|decide|evidence|panel)
  run via shared .cljc modules (loyly.live-contract, loyly.adapters).
  Node async & @earendil-works/pi-durable actions delegate through loyly.node.cli via nbb.
  Agent-specific orchestration (Codex, Cursor, etc.) lives in skills/loyly-cycle/SKILL.md."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]
            [loyly.adapters :as adapters]
            [loyly.digest :as d]
            [loyly.drivers.cli-util :as u]
            [loyly.drivers.cycle-oci :as oci-cli]
            [loyly.drivers.measure :as measure-cli]
            [loyly.grading-room :as gr]
            [loyly.hjson :as hjson]
            [loyly.live-contract :as live]
            [loyly.sandbox :as sandbox]))

(def PI-ACTIONS ["--check" "--run"])
(def SANDBOX-ACTIONS ["detect" "validate-compose" "plan" "run"])
(def GRADING-ROOM-ACTIONS ["prepare" "verify"])
(def CYCLE-OCI-ACTIONS oci-cli/ACTIONS)
(def MEASURE-ACTIONS measure-cli/ACTIONS)

(defn catalog
  "Closed description of the cycle driver and minimal skill-adapter surface."
  []
  {:schema "loyly.cycle-drivers.v1"
   :backend "loyly-clj"
   :runtime "cljc+cljs-node"
   :drivers
   [{:id "pi"
     :kind "durable-live"
     :backend "loyly-clj"
     :extension "harness/pi-durable/pi-extension.ts"
     :cljc-actions ["--check"]
     :cljs-node-actions ["--run" "panel-reassess" "worker" "builder-host" "export-replay" "render-allure" "blind-review"]
     :actions PI-ACTIONS
     :usage "loyly-clj cycle pi --check <live-run.json>\n  loyly-clj cycle pi --run <live-run.json>\n  loyly-clj panel-reassess --check|--run <reassess.json>"}
    {:id "adapter"
     :kind "skill-adapter"
     :skill "skills/loyly-cycle/SKILL.md"
     :backend "loyly-clj"
     :sandboxes sandbox/BACKENDS
     :cljc-actions adapters/ACTIONS
     :cljs-node-actions []
     :actions adapters/ACTIONS
     :usage "loyly-clj adapter candidate|decide|evidence|panel <input.json>\n  loyly-clj sandbox detect|plan|run [<spec.json>]"}]})

(defn- resolve-repo [root]
  (let [root (str (fs/absolutize (or root ".")))]
    (cond
      (and (fs/directory? (fs/path root "harness" "schemas"))
           (fs/regular-file? (fs/path root "harness" "modules.sh"))) root
      (and (fs/directory? (fs/path root ".." ".." "harness" "schemas"))
           (fs/regular-file? (fs/path root ".." ".." "harness" "modules.sh")))
      (str (fs/absolutize (fs/path root ".." "..")))
      :else (u/die! (str "not a Löyly repo root (missing harness/schemas): " root)))))

(defn- run-cljs-node! [{:keys [repo args]}]
  (:exit @(p/process (u/nbb-cmd repo "loyly.node.cli" args)
                     {:dir (str (fs/path repo "harness" "loyly-clj"))
                      :env (into {} (System/getenv))
                      :in :inherit :out :inherit :err :inherit})))

(defn- invoke-sandbox-cljc! [{:keys [repo action args]}]
  (let [[input service] args]
    (u/with-cli-errors
      #(case action
         "detect" (u/emit-json! (sandbox/detect-backends))
         "validate-compose"
         (u/emit-json! (sandbox/inspect-compose
                        (u/require-file! input "usage: loyly-clj sandbox validate-compose <compose.yml> [<service>]")
                        service))
         "plan"
         (u/emit-json! (sandbox/build-command
                        (merge {"repo" repo} (u/read-json-file input "usage: loyly-clj sandbox plan <spec.json>"))))
         "run"
         (let [res (sandbox/exec! (merge {"repo" repo} (u/read-json-file input "usage: loyly-clj sandbox run <spec.json>")))]
           (when (seq (:out res)) (print (:out res)) (flush))
           (when (seq (:err res)) (binding [*out* *err*] (print (:err res)) (flush)))
           (:exit res))
         (u/die! (str "sandbox actions: " (str/join "|" SANDBOX-ACTIONS)))))))

(defn- prepare-grading-room! [repo [cand-room checklist-file out-dir source-room]]
  (when-not (and cand-room checklist-file out-dir)
    (u/die! "usage: loyly-clj grading-room prepare <candidate-room> <checklist.json> <out-dir> [<source-room>]"))
  (let [cand-abs (str (fs/absolutize cand-room))
        cl-abs (str (fs/absolutize checklist-file))
        schema-abs (str (fs/path repo "harness" "schemas" "allure-lifecycle-result.schema.json"))]
    (u/emit-json! (gr/prepare-grading-room
                   {:source-room (str (fs/absolutize (or source-room cand-room)))
                    :candidate-room cand-abs :checklist-file cl-abs :schema-file schema-abs
                    :out (str (fs/absolutize out-dir))
                    :candidate-sha256 (gr/candidate-digest cand-abs)
                    :checklist-sha256 (d/file-sha256 cl-abs)
                    :schema-sha256 (d/file-sha256 schema-abs)}))))

(defn- verify-grading-room! [[room-dir]]
  (when-not room-dir (u/die! "usage: loyly-clj grading-room verify <grading-room>"))
  (let [room-abs (str (fs/absolutize room-dir))
        rcpt (hjson/read-json (slurp (str (fs/path room-abs ".grading-room.json")) :encoding "UTF-8"))]
    (u/emit-json! (gr/verify-grading-room
                   {:out room-abs
                    :candidate-sha256 (get rcpt "candidateSha256")
                    :checklist-sha256 (get rcpt "checklistSha256")
                    :schema-sha256 (get rcpt "schemaSha256")
                    :project (or (get rcpt "project") "generic")
                    :blind-review (if (contains? rcpt "blindReview") (get rcpt "blindReview") false)}))))

(defn- invoke-grading-room-cljc! [{:keys [repo action args]}]
  (u/with-cli-errors
    #(case action
       "prepare" (prepare-grading-room! repo args)
       "verify" (verify-grading-room! args)
       (u/die! (str "grading-room actions: " (str/join "|" GRADING-ROOM-ACTIONS))))))

(defn- invoke-pi! [{:keys [repo action args]}]
  (let [[contract] args]
    (when-not contract (u/die! "usage: loyly-clj cycle pi --check|--run <live-run.json>"))
    (case action
      "--check" (u/with-cli-errors
                  #(do (live/check-live-run (u/read-json-file contract (str "missing live-run contract: " contract))
                                            :root repo
                                            :schemas-dir (str (fs/path repo "harness" "schemas"))
                                            :instructions-dir (str (fs/path repo "harness" "instructions")))
                       (println "pinned cycle contract verified")
                       0))
      "--run" (run-cljs-node! {:repo repo :args ["cycle" "pi" "--run" (str (fs/absolutize contract)) "--root" repo]})
      (u/die! (str "pi actions: " (str/join "|" PI-ACTIONS))))))

(defn- invoke-adapter! [{:keys [action args]}]
  (let [[input] args]
    (when-not (some #{action} adapters/ACTIONS)
      (u/die! (str "adapter actions: " (str/join "|" adapters/ACTIONS))))
    (when-not input (u/die! "usage: loyly-clj adapter candidate|decide|evidence|panel <input.json>"))
    (u/with-cli-errors
      #(u/emit-json! (adapters/dispatch action (u/require-file! input (str "missing input JSON: " input)))))))

(def ^:private DRIVER-DISPATCH
  {:pi invoke-pi!
   :adapter invoke-adapter!
   :sandbox invoke-sandbox-cljc!
   :grading-room invoke-grading-room-cljc!
   :cycle-oci oci-cli/invoke!
   :measure measure-cli/invoke!})

(defn invoke!
  "Dispatch to pi, adapter, sandbox, grading-room, cycle-oci, or measure. Returns process exit code."
  [{:keys [driver action args root]}]
  (let [repo (resolve-repo root)]
    (if-let [handler (get DRIVER-DISPATCH (keyword driver))]
      (handler {:repo repo :action action :args args})
      (u/die! (str "unknown driver: " driver " (expected pi|adapter|sandbox|grading-room|cycle-oci|measure)")))))

(defn- print-help []
  (binding [*out* *err*]
    (println (str "usage:\n"
                  "  loyly-clj cycle list\n"
                  "  loyly-clj cycle pi --check|--run <live-run.json>\n"
                  "  loyly-clj adapter candidate|decide|evidence|panel <input.json>\n"
                  "  loyly-clj grading-room prepare|verify <args...>\n"
                  "  loyly-clj cycle-oci plan|build|verify|push|deploy|attach-provenance|verify-provenance|attach-infra-state|verify-infra-state|capture-transcript <arg>\n"
                  "  loyly-clj measure list|run|summary|diff|pack|unpack|gate|render [<args...>]\n"
                  "  loyly-clj sandbox detect|validate-compose|plan|run [<file>]\n\n"
                  "All core/adapter/sandbox logic runs in shared .cljc; Pi --run delegates to loyly.node.cli (.cljs).\n"
                  "Agent-agnostic cycle workflow: skills/loyly-cycle/SKILL.md\n"
                  "Options: --root <repo>"))))

(defn- split-root-step [xs state]
  (let [a (first xs)]
    (cond
      (= a "--root") [(nnext xs) (assoc state :root (second xs))]
      (and (empty? (:args state)) (#{"-h" "--help" "help"} a)) [(next xs) (assoc state :help true)]
      :else [(next xs) (update state :args conj a)])))

(defn- split-root-opts [argv]
  (loop [xs (vec argv) state {:args [] :root nil :help false}]
    (if (seq xs)
      (let [[xs' state'] (split-root-step xs state)]
        (recur xs' state'))
      state)))

(defn- dispatch-driver! [driver more root]
  (cond
    (= driver "list") (do (u/emit-json! (catalog)) 0)
    (not (contains? DRIVER-DISPATCH (keyword driver)))
    (do (print-help) (u/die! (str "unknown driver: " driver)))
    (empty? more) (do (print-help) 2)
    :else (or (invoke! {:driver driver :action (first more) :args (vec (rest more)) :root root}) 1)))

(defn -main [& argv]
  (let [{:keys [args root help]} (split-root-opts argv)]
    (if (or help (empty? args))
      (do (print-help) (System/exit (if help 0 2)))
      (System/exit (dispatch-driver! (first args) (rest args) root)))))
