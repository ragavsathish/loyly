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
            [loyly.grading-room :as gr]
            [loyly.hjson :as hjson]
            [loyly.live-contract :as live]
            [loyly.sandbox :as sandbox]))

(def PI-ACTIONS
  ["--check" "--run"])

(def SANDBOX-ACTIONS
  ["detect" "validate-compose" "plan" "run"])

(def GRADING-ROOM-ACTIONS
  ["prepare" "verify"])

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
     :usage "loyly-clj cycle pi --check <live-run.json>
  loyly-clj cycle pi --run <live-run.json>
  loyly-clj panel-reassess --check|--run <reassess.json>"}
    {:id "adapter"
     :kind "skill-adapter"
     :skill "skills/loyly-cycle/SKILL.md"
     :backend "loyly-clj"
     :sandboxes sandbox/BACKENDS
     :cljc-actions adapters/ACTIONS
     :cljs-node-actions []
     :actions adapters/ACTIONS
     :usage "loyly-clj adapter candidate|decide|evidence|panel <input.json>
  loyly-clj sandbox detect|plan|run [<spec.json>]"}]})

(defn- die!
  [msg]
  (binding [*out* *err*]
    (println msg))
  (System/exit 2))

(defn- resolve-repo
  [root]
  (let [root (str (fs/absolutize (or root ".")))]
    (cond
      (fs/directory? (fs/path root "harness" "pi-durable")) root
      (fs/directory? (fs/path root ".." ".." "harness" "pi-durable"))
      (str (fs/absolutize (fs/path root ".." "..")))
      :else (die! (str "not a Löyly repo root (missing harness/pi-durable): " root)))))

(defn- resolve-nbb
  [repo]
  (let [local (fs/path repo "harness" "loyly-clj" "node_modules" ".bin" "nbb")]
    (cond
      (fs/regular-file? local) (str local)
      (fs/which "nbb") (str (fs/which "nbb"))
      :else nil)))

(defn- run-cljs-node!
  "Delegate to ClojureScript Node wrapper (nbb -m loyly.node.cli ...)."
  [{:keys [repo args]}]
  (let [nbb (resolve-nbb repo)
        pkg-dir (str (fs/path repo "harness" "loyly-clj"))
        cmd (if nbb
              (into [nbb "-m" "loyly.node.cli"] args)
              (into ["npx" "--yes" "nbb" "-m" "loyly.node.cli"] args))
        result @(p/process cmd
                           {:dir pkg-dir
                            :env (into {} (System/getenv))
                            :in :inherit
                            :out :inherit
                            :err :inherit})]
    (:exit result)))

(defn- invoke-pi-check-cljc!
  "Validate a pinned live-run via shared .cljc check-live-run."
  [{:keys [repo contract]}]
  (when-not (fs/regular-file? contract)
    (die! (str "missing live-run contract: " contract)))
  (try
    (live/check-live-run
     (hjson/read-json (slurp (str (fs/absolutize contract)) :encoding "UTF-8"))
     :root repo
     :pi-durable (str (fs/path repo "harness" "pi-durable")))
    (println "pinned cycle contract verified")
    0
    (catch Exception e
      (binding [*out* *err*]
        (println (or (ex-message e) (str e))))
      1)))

(defn- invoke-adapter-cljc!
  [{:keys [action input]}]
  (when-not (fs/regular-file? input)
    (die! (str "missing input JSON: " input)))
  (try
    (let [report (adapters/dispatch action (str (fs/absolutize input)))]
      (println (hjson/compact-json report))
      0)
    (catch Exception e
      (binding [*out* *err*]
        (println (or (ex-message e) (str e))))
      1)))

(defn- invoke-sandbox-cljc!
  [{:keys [repo action args]}]
  (let [[input service] args]
    (try
      (case action
        "detect"
        (do (println (hjson/compact-json (sandbox/detect-backends)))
            0)

        "validate-compose"
        (do (when-not (and input (fs/regular-file? input))
              (die! "usage: loyly-clj sandbox validate-compose <compose.yml> [<service>]"))
            (println (hjson/compact-json (sandbox/inspect-compose input service)))
            0)

        "plan"
        (do (when-not (and input (fs/regular-file? input))
              (die! "usage: loyly-clj sandbox plan <spec.json>"))
            (let [spec (merge {"repo" repo}
                              (hjson/read-json (slurp (str (fs/absolutize input)) :encoding "UTF-8")))]
              (println (hjson/compact-json (sandbox/build-command spec)))
              0))

        "run"
        (do (when-not (and input (fs/regular-file? input))
              (die! "usage: loyly-clj sandbox run <spec.json>"))
            (let [spec (merge {"repo" repo}
                              (hjson/read-json (slurp (str (fs/absolutize input)) :encoding "UTF-8")))
                  res (sandbox/exec! spec)]
              (when (seq (:out res)) (print (:out res)) (flush))
              (when (seq (:err res))
                (binding [*out* *err*] (print (:err res)) (flush)))
              (:exit res)))

        (die! (str "sandbox actions: " (str/join "|" SANDBOX-ACTIONS))))
      (catch Exception e
        (binding [*out* *err*]
          (println (or (ex-message e) (str e))))
        1))))

(defn- invoke-grading-room-cljc!
  [{:keys [repo action args]}]
  (try
    (case action
      "prepare"
      (let [[cand-room checklist-file out-dir source-room] args]
        (when-not (and cand-room checklist-file out-dir)
          (die! "usage: loyly-clj grading-room prepare <candidate-room> <checklist.json> <out-dir> [<source-room>]"))
        (let [cand-abs (str (fs/absolutize cand-room))
              src-abs (str (fs/absolutize (or source-room cand-room)))
              cl-abs (str (fs/absolutize checklist-file))
              out-abs (str (fs/absolutize out-dir))
              schema-abs (str (fs/path repo "harness" "pi-durable" "allure-lifecycle-result.schema.json"))
              receipt (gr/prepare-grading-room
                       {:source-room src-abs
                        :candidate-room cand-abs
                        :checklist-file cl-abs
                        :schema-file schema-abs
                        :out out-abs
                        :candidate-sha256 (gr/candidate-digest cand-abs)
                        :checklist-sha256 (d/file-sha256 cl-abs)
                        :schema-sha256 (d/file-sha256 schema-abs)})]
          (println (hjson/compact-json receipt))
          0))

      "verify"
      (let [[room-dir] args]
        (when-not room-dir
          (die! "usage: loyly-clj grading-room verify <grading-room>"))
        (let [room-abs (str (fs/absolutize room-dir))
              receipt (hjson/read-json (slurp (str (fs/path room-abs ".grading-room.json")) :encoding "UTF-8"))
              verified (gr/verify-grading-room
                        {:out room-abs
                         :candidate-sha256 (get receipt "candidateSha256")
                         :checklist-sha256 (get receipt "checklistSha256")
                         :schema-sha256 (get receipt "schemaSha256")
                         :project (or (get receipt "project") "loyly")
                         :blind-review (if (contains? receipt "blindReview")
                                         (get receipt "blindReview")
                                         true)})]
          (println (hjson/compact-json verified))
          0))

      (die! (str "grading-room actions: " (str/join "|" GRADING-ROOM-ACTIONS))))
    (catch Exception e
      (binding [*out* *err*]
        (println (or (ex-message e) (str e))))
      1)))

(defn invoke!
  "Dispatch to pi, adapter, sandbox, or grading-room. Returns process exit code."
  [{:keys [driver action args root] :as opts}]
  (let [repo (resolve-repo root)
        opts (assoc opts :repo repo)]
    (case (keyword driver)
      :pi
      (let [[contract] args]
        (when-not contract
          (die! "usage: loyly-clj cycle pi --check|--run <live-run.json>"))
        (case action
          "--check" (invoke-pi-check-cljc! (assoc opts :contract contract))
          "--run" (run-cljs-node!
                   {:repo repo
                    :args ["cycle" "pi" "--run" (str (fs/absolutize contract)) "--root" repo]})
          (die! (str "pi actions: " (str/join "|" PI-ACTIONS)))))

      :adapter
      (let [[input] args]
        (when-not (some #{action} adapters/ACTIONS)
          (die! (str "adapter actions: " (str/join "|" adapters/ACTIONS))))
        (when-not input
          (die! "usage: loyly-clj adapter candidate|decide|evidence|panel <input.json>"))
        (invoke-adapter-cljc! {:action action :input input}))

      :sandbox
      (invoke-sandbox-cljc! {:repo repo :action action :args args})

      :grading-room
      (invoke-grading-room-cljc! {:repo repo :action action :args args})

      (die! (str "unknown driver: " driver " (expected pi|adapter|sandbox|grading-room)")))))

(defn- print-help []
  (binding [*out* *err*]
    (println "usage:")
    (println "  loyly-clj cycle list")
    (println "  loyly-clj cycle pi --check|--run <live-run.json>")
    (println "  loyly-clj adapter candidate|decide|evidence|panel <input.json>")
    (println "  loyly-clj grading-room prepare|verify <args...>")
    (println "  loyly-clj sandbox detect|validate-compose|plan|run [<file>]")
    (println)
    (println "All core/adapter/sandbox logic runs in shared .cljc; Pi --run delegates to loyly.node.cli (.cljs).")
    (println "Agent-agnostic cycle workflow: skills/loyly-cycle/SKILL.md")
    (println "Options: --root <repo>")))

(defn- parse-opts
  [args]
  (loop [args (vec args) acc {:args []}]
    (if-let [a (first args)]
      (cond
        (= a "--root")
        (recur (nnext args) (assoc acc :root (second args)))
        (#{"-h" "--help" "help"} a)
        (assoc acc :help true)
        :else
        (recur (next args) (update acc :args conj a)))
      acc)))

(defn -main
  [& argv]
  (let [{:keys [args root help]} (parse-opts argv)]
    (when (or help (empty? args))
      (print-help)
      (System/exit (if help 0 2)))
    (let [[driver & more] args]
      (when (= driver "list")
        (println (hjson/compact-json (catalog)))
        (System/exit 0))
      (when-not (#{"pi" "adapter" "sandbox" "grading-room"} driver)
        (print-help)
        (die! (str "unknown driver: " driver)))
      (when (empty? more)
        (print-help)
        (System/exit 2))
      (let [[action & rest] more
            code (invoke! {:driver driver
                           :action action
                           :args (vec rest)
                           :root root})]
        (System/exit (or code 1))))))
