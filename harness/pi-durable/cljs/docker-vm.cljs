(ns docker-vm
  "Minimal Docker + @earendil-works/pi-env container daemon shim.
   Drop-in sibling of gondolin-vm.ts speaking the exact same `serve --token <hex>`
   stdio framing protocol so @earendil-works/pi-env Connection + RemoteExecutionEnv
   route every Pi tool call into a hardened Linux Docker container.
   Authored in Clojure and compiled with squint-cljs to docker-vm.mjs."
  (:require ["@earendil-works/pi-env" :refer [packagedDaemon]]
            ["./docker-common.mjs" :refer [dockerHardeningArgs
                                           parseDockerCapAdd
                                           parseDockerResources
                                           readManifestOciImage
                                           resolveGuestUser
                                           safeContainerTag]]
            ["node:child_process" :refer [spawn spawnSync]]
            ["node:crypto" :refer [randomBytes]]
            ["node:fs" :refer [existsSync]]
            ["node:path" :refer [basename join resolve]]))

(defn- fail!
  ([msg] (fail! msg 2))
  ([msg code]
   (.write (.-stderr js/process) (str msg "\n"))
   (.exit js/process code)))

(defn- trimmed [v]
  (if (string? v) (.trim v) ""))

(defn- non-empty? [v]
  (pos? (.-length (trimmed v))))

(def ^:private env (.-env js/process))
(def ^:private GUEST_DAEMON "/opt/pi-env/pi-env")
(def ^:private GUEST_WORKSPACE (if (non-empty? (.-LOYLY_GUEST_WORKSPACE env))
                                 (.-LOYLY_GUEST_WORKSPACE env)
                                 "/workspace"))
(def ^:private GUEST_USER (resolveGuestUser (.-LOYLY_GUEST_USER env)))
(def ^:private DOCKER_IMAGE
  (let [explicit (trimmed (.-LOYLY_DOCKER_IMAGE env))
        manifest-dir (if (non-empty? (.-LOYLY_DOCKER_MANIFEST_DIR env))
                       (.-LOYLY_DOCKER_MANIFEST_DIR env)
                       (.-GONDOLIN_GUEST_DIR env))
        from-manifest (readManifestOciImage manifest-dir)]
    (cond
      (pos? (.-length explicit)) explicit
      (non-empty? from-manifest) from-manifest
      :else "node:22-alpine")))

(def ^:private argv (.slice (.-argv js/process) 2))
(def ^:private room-arg (aget argv 0))
(def ^:private daemon-args (.slice argv 1))

(when (or (not (non-empty? room-arg))
          (not= "serve" (aget daemon-args 0)))
  (fail! "usage: docker-vm.mjs <room> serve --token <hex>"))

(def ^:private room (resolve room-arg))
(when-not (existsSync room)
  (fail! (str "docker-vm: room directory does not exist: " room)))

(def ^:private readonly-inputs? (= "1" (.-LOYLY_ROOM_READONLY_INPUTS env)))
(when readonly-inputs?
  (doseq [sub ["impl" "plan"]]
    (let [sub-path (join room sub)]
      (when-not (existsSync sub-path)
        (fail! (str "docker-vm: missing readonly input directory: " sub-path))))))

(def ^:private allowed-list
  (if (non-empty? (.-LOYLY_ALLOWED_HOSTS env))
    (js/JSON.parse (.-LOYLY_ALLOWED_HOSTS env))
    []))

(def ^:private docker-network
  (let [net-in (trimmed (.-LOYLY_DOCKER_NETWORK env))]
    (if (pos? (.-length net-in))
      net-in
      (if (zero? (.-length allowed-list)) "none" "bridge"))))

(def ^:private resources
  (try
    (parseDockerResources
     {:prefix "docker-vm"
      :memory (.-LOYLY_VM_MEMORY env)
      :cpus (.-LOYLY_VM_CPUS env)
      :pidsLimit (.-LOYLY_DOCKER_PIDS_LIMIT env)
      :defaultMemory "4G"
      :defaultCpus 4})
    (catch :default e
      (fail! (if (instance? js/Error e) (.-message e) (str e))))))

(def ^:private cap-add
  (try
    (parseDockerCapAdd (.-LOYLY_DOCKER_CAP_ADD env))
    (catch :default e
      (fail! (if (instance? js/Error e) (.-message e) (str e))))))

(def ^:private daemon-path
  (packagedDaemon {:platform "linux"
                   :arch (if (= "arm64" (.-arch js/process)) "arm64" "x64")}))

(def ^:private container-name
  (str "loyly-pienv-"
       (safeContainerTag (basename room) 28 "room")
       "-"
       (.toString (randomBytes 4) "hex")))

(def ^:private cap-drop
  (if (some? (.-LOYLY_DOCKER_CAP_DROP env))
    (.trim (.-LOYLY_DOCKER_CAP_DROP env))
    "ALL"))

(def ^:private docker-args
  (let [base (dockerHardeningArgs
              {:containerName container-name
               :network docker-network
               :memory (.-memory resources)
               :cpus (.-cpus resources)
               :pidsLimit (.-pidsLimit resources)
               :user GUEST_USER
               :interactive true
               :workdir GUEST_WORKSPACE
               :capDrop cap-drop
               :capAdd cap-add
               :readOnlyRoot (= "1" (.-LOYLY_DOCKER_READ_ONLY env))})]
    (.push base "-v" (str room ":" GUEST_WORKSPACE ":rw"))
    (when readonly-inputs?
      (.push base
             "-v" (str (join room "impl") ":" GUEST_WORKSPACE "/impl:ro")
             "-v" (str (join room "plan") ":" GUEST_WORKSPACE "/plan:ro")))
    (.push base "-v" (str daemon-path ":" GUEST_DAEMON ":ro")
           DOCKER_IMAGE
           GUEST_DAEMON)
    (doseq [a daemon-args]
      (.push base a))
    base))

(def ^:private child
  (spawn "docker" docker-args {:stdio ["inherit" "inherit" "inherit"]}))

(def ^:private cleaning (atom false))

(defn- force-remove-container! []
  (when-not @cleaning
    (reset! cleaning true)
    (spawnSync "docker" ["rm" "-f" container-name] {:stdio "ignore"})))

(defn- shutdown! [code]
  (.kill child "SIGTERM")
  (force-remove-container!)
  (.exit js/process code))

(.once js/process "SIGTERM" (fn [] (shutdown! 143)))
(.once js/process "SIGINT" (fn [] (shutdown! 130)))

(.on child "error"
     (fn [error]
       (force-remove-container!)
       (fail! (str "docker-vm: " (.-message error)) 1)))

(.on child "exit"
     (fn [code signal]
       (if signal
         (do (force-remove-container!)
             (.exit js/process 128))
         (.exit js/process (if (some? code) code 1)))))
