(ns loyly.builder-host
  "Builder/grader Gondolin VM policy, prompt builder, bash timeout bounds,
   conversation/fork receipt validation, and steer inbox scanning (.cljc).

   Primary cross-platform core formerly in .pi/harness/builder-host/{policy,host}.ts."
  (:require [clojure.string :as str]
            [loyly.hjson :as hjson]
            [loyly.platform :as plat]))

(def GUEST_WORKSPACE "/workspace")

(def ALLOWED_HOSTS
  ["registry.npmjs.org"
   "repo1.maven.org"
   "repo.clojars.org"
   "github.com"
   "codeload.github.com"
   "objects.githubusercontent.com"
   "dl-cdn.alpinelinux.org"])

(def IMAGE_ADDITIONS
  (str GUEST_WORKSPACE "/.builder/image-additions.txt"))

(def GUEST_USER "root")

(def DEFAULT_PROMPT "Build it now, as the attached instruction says.")

(def DEFAULT_MODEL
  {:provider "openai-codex" :model-id "gpt-6.1-sol"})

(def BASH_TIMEOUT_FLOOR 1800)

(def DEFAULT_DOCKER_IMAGE "node:22-alpine")

(defn- check!
  ([ok? msg] (check! ok? msg {}))
  ([ok? msg data] (when-not ok? (throw (ex-info msg data)))))

(defn- trimmed-non-blank [v]
  (let [t (some-> v str/trim)]
    (when-not (str/blank? t) t)))

(defn model-from-env
  "Parse LOYLY_PI_MODEL (provider/modelId) or return DEFAULT_MODEL."
  [value]
  (if-let [trimmed (trimmed-non-blank value)]
    (let [slash (str/index-of trimmed "/")]
      (check! (and slash (pos? slash) (< slash (dec (count trimmed))))
              (str "LOYLY_PI_MODEL=" trimmed ": expected provider/modelId")
              {:value trimmed})
      {:provider (subs trimmed 0 slash) :model-id (subs trimmed (inc slash))})
    DEFAULT_MODEL))

(defn- try-parse-num [parse-fn s]
  (try (parse-fn s) (catch #?(:clj Exception :cljs :default) _ nil)))

(defn timeout-floor-from-env
  "Parse LOYLY_BASH_TIMEOUT_FLOOR_SECONDS (positive number) or return BASH_TIMEOUT_FLOOR."
  [value]
  (if-let [trimmed (trimmed-non-blank value)]
    (let [n (try-parse-num plat/parse-double-strict trimmed)]
      (check! (and n (pos? n))
              (str "LOYLY_BASH_TIMEOUT_FLOOR_SECONDS=" trimmed ": expected a positive number of seconds")
              {:value trimmed})
      (if (== n (long n)) (long n) n))
    BASH_TIMEOUT_FLOOR))

(defn timeout-ceiling-from-env
  "Parse optional LOYLY_BASH_TIMEOUT_CEILING_SECONDS (integer >= floor)."
  [floor value]
  (when-let [trimmed (trimmed-non-blank value)]
    (let [n (try-parse-num plat/parse-long-strict trimmed)]
      (check! (and n (>= n floor))
              (str "LOYLY_BASH_TIMEOUT_CEILING_SECONDS=" trimmed ": expected integer >= floor " floor)
              {:value trimmed :floor floor})
      n)))

(defn- finite-number? [x]
  (and (number? x)
       #?(:clj (Double/isFinite (double x))
          :cljs (js/Number.isFinite x))))

(defn clamp-bash-timeout
  "Compute bounded timeout for a bash tool call given floor, optional ceiling, and requested timeout.
   Returns nil when no rewrite is needed; clamps non-finite or below-floor values safely to floor."
  [requested floor ceiling]
  (let [valid? (finite-number? requested)]
    (if (nil? ceiling)
      (cond
        (nil? requested) nil
        (not valid?) floor
        (< requested floor) floor
        :else nil)
      (let [base (if valid? (max requested floor) floor)]
        (min base ceiling)))))

(defn validate-image-additions-path
  "Ensure optional LOYLY_IMAGE_ADDITIONS_PATH stays inside /workspace without '..'."
  [value]
  (when-let [trimmed (trimmed-non-blank value)]
    (check! (and (str/starts-with? trimmed (str GUEST_WORKSPACE "/"))
                 (not (some #(= ".." %) (str/split trimmed #"/"))))
            "LOYLY_IMAGE_ADDITIONS_PATH must be inside /workspace"
            {:value trimmed})
    trimmed))

(defn validate-vm-resources
  "Validate LOYLY_VM_MEMORY and LOYLY_VM_CPUS with Gondolin defaults (16G, 10)."
  [env-map]
  (let [mem (or (trimmed-non-blank (get env-map "LOYLY_VM_MEMORY")) "16G")
        cpus (or (trimmed-non-blank (get env-map "LOYLY_VM_CPUS")) "10")]
    (check! (re-matches (plat/re-flags "i" "^[1-9]\\d*[KMGT]?$") mem)
            (str "vm-daemon: LOYLY_VM_MEMORY=" mem ": expected a positive integer with an optional K/M/G/T suffix")
            {:memory mem})
    (check! (re-matches #"^[1-9]\d*$" cpus)
            (str "vm-daemon: LOYLY_VM_CPUS=" cpus ": expected a positive integer")
            {:cpus cpus})
    {:memory mem :cpus (plat/parse-long-strict cpus)}))

(defn- read-manifest-doc [guest-dir]
  (when-let [gd (trimmed-non-blank (str guest-dir))]
    (let [manifest (plat/path gd "manifest.json")]
      (when (plat/regular-file? manifest)
        (hjson/read-json (plat/read-text manifest))))))

(defn image-config
  "Read Gondolin's build config from <guest-dir>/manifest.json, or nil."
  [guest-dir]
  (some-> (read-manifest-doc guest-dir) (get "config")))

(defn manifest-oci-image
  "Read pinned OCI image ref (config.oci.image or oci.image) from <guest-dir>/manifest.json, or nil."
  [guest-dir]
  (when-let [doc (read-manifest-doc guest-dir)]
    (trimmed-non-blank (or (get-in doc ["config" "oci" "image"])
                           (get-in doc ["oci" "image"])))))

(defn- format-minutes [seconds]
  (if (zero? (mod seconds 60))
    (str (quot seconds 60) " minutes")
    (str seconds " seconds")))

(defn sandbox-backend-from-env
  "Parse LOYLY_SANDBOX_BACKEND (docker | gondolin | auto), defaulting to auto."
  [value]
  (let [trimmed (some-> value str/trim str/lower-case)]
    (cond
      (str/blank? trimmed) "auto"
      (#{"docker" "gondolin" "auto"} trimmed) trimmed
      :else (throw (ex-info (str "LOYLY_SANDBOX_BACKEND=" trimmed ": expected docker, gondolin, or auto")
                            {:value trimmed})))))

(defn- image-description [docker? docker-image guest-dir cfg]
  (cond
    docker? (str "an isolated Linux Docker container (image "
                 (or (trimmed-non-blank (str docker-image)) (manifest-oci-image guest-dir) DEFAULT_DOCKER_IMAGE)
                 ")")
    (not cfg) "an isolated Linux VM"
    :else (let [base (or (get-in cfg ["oci" "image"])
                         (str/trim (str (or (get cfg "distro") "linux") " " (or (get-in cfg ["alpine" "version"]) ""))))]
            (str "an isolated Linux VM (image " base ", " (get cfg "arch") ")"))))

(defn- root-user-spec? [u]
  (or (= u "root") (= u "0") (str/starts-with? u "0:")))

(defn- user-description [docker? guest-user]
  (let [u (trimmed-non-blank guest-user)]
    (cond
      (not docker?) (str GUEST_USER " (superuser)")
      (nil? u) "the unprivileged host user (uid:gid)"
      (root-user-spec? u) (str GUEST_USER " (superuser)")
      :else (str "user " u))))

(defn- network-description [docker? docker-network]
  (if docker?
    (let [net (or (trimmed-non-blank (str docker-network)) (if (empty? ALLOWED_HOSTS) "none" "bridge"))]
      (if (= "none" net)
        "Network: none. Every outbound connection from the container is disabled; work with what the image already has."
        (str "Network: Docker " net " mode.")))
    (if (empty? ALLOWED_HOSTS)
      "Network: none. Every outbound connection from the VM is refused; nothing can be downloaded, so work with what the image already has."
      (str "Network: HTTPS and HTTP only to " (str/join ", " ALLOWED_HOSTS)
           "; every other outbound connection is refused, and there is no SSH."))))

(defn- bash-timeout-line [timeout-floor timeout-ceiling]
  (if (nil? timeout-ceiling)
    (str "A bash command may run up to " (format-minutes timeout-floor)
         ": whatever timeout you pass is raised to at least that.")
    (str "Every bash command has a " (format-minutes timeout-ceiling)
         " timeout, including commands without an explicit timeout.")))

(defn environment-text
  "Build the environment system prompt section from sandbox policy, guest image config, and tool list."
  [{:keys [tools room-label timeout-floor image-additions-path timeout-ceiling
           readonly-inputs? guest-dir sandbox-backend docker-image docker-network guest-user]
    :or {room-label "the builder room"
         timeout-floor BASH_TIMEOUT_FLOOR
         image-additions-path IMAGE_ADDITIONS}}]
  (let [docker? (= "docker" sandbox-backend)
        cfg (when-not docker? (image-config guest-dir))
        runtime-noun (if docker? "container" "VM")
        install-cmd (when (and (not docker?) (= "alpine" (get cfg "distro"))) "apk add")
        lines (cond-> [(str "You run as " (user-description docker? guest-user)
                            " in " (image-description docker? docker-image guest-dir cfg) ".")
                       (network-description docker? docker-network)
                       (str "Your working directory is " GUEST_WORKSPACE ": " room-label
                            ", and the only host directory the " runtime-noun " can see.")
                       (if readonly-inputs?
                         "The plan and impl directories are mounted read-only; put every writable runtime copy and observation under /workspace/work."
                         "The room is read-write.")
                       "The image already carries the toolchain; use it first."]
                install-cmd
                (conj (str "If something you need is missing, install it with `" install-cmd
                           "` as " GUEST_USER ", and append the exact install command to "
                           image-additions-path " (outside the candidate scope) so the image's Dockerfile can be updated."))
                true
                (conj (str "Your tools, all running inside the " runtime-noun ": " (str/join ", " tools) "."))
                (some #{"bash"} tools)
                (conj (bash-timeout-line timeout-floor timeout-ceiling)))]
    (str/join "\n" lines)))

(defn- valid-entry-id? [id]
  (and (integer? id) (>= id 1)))

(defn read-conversation-receipt
  "Read and validate a builder conversation receipt JSON file."
  [path]
  (let [v (hjson/read-json (plat/read-text path))
        cid (get v "conversationId")
        lid (get v "lastEntryId")]
    (check! (and (not (str/blank? (str (get v "store"))))
                 (valid-entry-id? cid)
                 (or (nil? lid) (valid-entry-id? lid)))
            (str "invalid Pi conversation receipt: " path) {:path path})
    v))

(defn save-conversation-receipt!
  "Atomically write a conversation receipt JSON file."
  [path receipt-map]
  (let [tmp (str path ".tmp." (plat/now-ms) "." (plat/random-uuid-str))]
    (hjson/spit-utf8 tmp (str (hjson/compact-json receipt-map) "\n"))
    (plat/move tmp path)
    path))

(defn validate-existing-receipt!
  "Verify an existing conversation receipt matches store and optional parent receipt."
  [receipt-path store parent-receipt-path]
  (let [lineage (read-conversation-receipt receipt-path)]
    (check! (= (get lineage "store") store) "Pi conversation receipt names another store" {:path receipt-path})
    (if parent-receipt-path
      (let [parent (read-conversation-receipt parent-receipt-path)]
        (check! (and (= (get parent "store") store)
                     (= (get lineage "parentConversationId") (get parent "conversationId"))
                     (= (get lineage "forkEntryId") (get parent "lastEntryId")))
                "Pi fork receipt differs from prior completed session"
                {:path receipt-path :parent parent-receipt-path}))
      (check! (nil? (get lineage "parentConversationId"))
              "Pi fork receipt reopened without its parent" {:path receipt-path}))
    lineage))

(defn validate-parent-receipt!
  "Verify a parent receipt is eligible to fork from in `store`."
  [parent-receipt-path store conversation-receipt-path]
  (check! conversation-receipt-path "fork requires a conversation receipt path")
  (let [parent (read-conversation-receipt parent-receipt-path)]
    (check! (and (= (get parent "store") store) (some? (get parent "lastEntryId")))
            "prior Pi session has no completed fork point in this store"
            {:parent parent-receipt-path})
    parent))

(defn pending-steer-files
  "Return sorted pending steer inbox items in `dir` (<name>.md without .steered/.refused)."
  [dir]
  (if-not (plat/directory? dir)
    []
    (->> (plat/list-dir dir)
         (map plat/file-name)
         (filter #(str/ends-with? % ".md"))
         sort
         (keep (fn [file]
                 (let [n (subs file 0 (- (count file) 3))
                       base (plat/path dir n)]
                   (when (and (re-matches #"[A-Za-z0-9._-]+" n)
                              (not (plat/exists? (str base ".steered")))
                              (not (plat/exists? (str base ".refused"))))
                     {:name n :base base :request-id (str "steer-" n)
                      :content (plat/read-text (plat/path dir file))}))))
         vec)))

(defn parse-builder-host-config
  "Parse and validate CLI arguments + environment variables for builder-host."
  [argv env-map]
  (let [[room instruction store request-id pi-settings] argv
        _ (check! (and room instruction store request-id pi-settings)
                  "usage: builder-host <builder-room> <instruction-file> <session.sqlite> <request-id> <pi-settings.json>")
        floor (timeout-floor-from-env (get env-map "LOYLY_BASH_TIMEOUT_FLOOR_SECONDS"))]
    {:room room :instruction instruction :store store :request-id request-id :pi-settings pi-settings
     :model (model-from-env (get env-map "LOYLY_PI_MODEL"))
     :timeout-floor floor
     :timeout-ceiling (timeout-ceiling-from-env floor (get env-map "LOYLY_BASH_TIMEOUT_CEILING_SECONDS"))
     :room-label (or (trimmed-non-blank (get env-map "LOYLY_ROOM_LABEL")) "the builder room")
     :image-additions-path (or (validate-image-additions-path (get env-map "LOYLY_IMAGE_ADDITIONS_PATH")) IMAGE_ADDITIONS)
     :prompt (or (trimmed-non-blank (get env-map "LOYLY_PI_PROMPT")) DEFAULT_PROMPT)
     :steer-dir (trimmed-non-blank (get env-map "LOYLY_STEER_DIR"))
     :guest-dir (get env-map "GONDOLIN_GUEST_DIR")
     :sandbox-backend (sandbox-backend-from-env (get env-map "LOYLY_SANDBOX_BACKEND"))
     :docker-image (trimmed-non-blank (get env-map "LOYLY_DOCKER_IMAGE"))
     :docker-network (trimmed-non-blank (get env-map "LOYLY_DOCKER_NETWORK"))
     :readonly-inputs? (= "1" (get env-map "LOYLY_ROOM_READONLY_INPUTS"))
     :conversation-receipt (get env-map "LOYLY_PI_CONVERSATION_RECEIPT")
     :parent-conversation-receipt (get env-map "LOYLY_PI_PARENT_RECEIPT")}))
