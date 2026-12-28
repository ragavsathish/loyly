(ns loyly.measure.exec
  "Command execution, container probe runners, and declarative probe builder (.cljc)."
  (:require [clojure.string :as str]
            [loyly.hjson :as hjson]
            [loyly.platform :as plat]
            [loyly.sandbox :as sandbox]))

(defn tool-env []
  (let [env (plat/getenv)
        home (or (get env "HOME") "")
        local-bin (when-not (str/blank? home) (plat/path home ".local" "bin"))
        cur-path (or (get env "PATH") "/usr/bin:/bin")]
    (assoc env "PATH" (if (and local-bin (not (str/includes? cur-path local-bin)))
                        (str local-bin ":" cur-path)
                        cur-path))))

(defn run-cmd [cmd-vec & [dir]]
  (let [t0 (plat/now-ms)
        res (plat/exec-sync cmd-vec (cond-> {:env (tool-env)} dir (assoc :dir dir)))
        t1 (plat/now-ms)]
    (assoc res :start t0 :stop t1 :duration-ms (- t1 t0))))

(defn loyly-clj-dir [{:keys [repo]}]
  (some (fn [root]
          (when root
            (let [p (plat/path root "harness" "loyly-clj")]
              (when (plat/directory? p) (plat/absolutize p)))))
        [repo (plat/cwd)]))

(defn- use-sealed-image? [{:keys [image app-dir target-image]}]
  (and (string? image) (not (str/blank? image))
       (or target-image (not (and (string? app-dir) (plat/directory? app-dir))))))

(defn- validate-tmpfs-dir! [dir]
  (when-not (and (string? dir) (str/starts-with? dir "/") (not (str/includes? dir "..")) (not= dir "/"))
    (throw (ex-info (str "invalid tmpfs mount dir: " (pr-str dir)) {:dir dir})))
  dir)

(defn readonly-docker-args
  "Build hardened read-only Docker container arguments with non-root writable mode=1777 tmpfs mounts."
  [{:keys [image clj-dir tmpfs-dirs]}]
  (let [extra-tmpfs (mapcat (fn [d] ["--tmpfs" (str (validate-tmpfs-dir! d) ":rw,mode=1777,size=64m")])
                            (distinct (remove #(= % "/tmp") tmpfs-dirs)))]
    (cond-> ["docker" "run" "--rm" "--network" "none" "--cap-drop" "ALL"
             "--init" "--read-only" "--tmpfs" "/tmp:rw,exec,mode=1777,size=256m"]
      (seq extra-tmpfs) (into extra-tmpfs)
      clj-dir (into ["-v" (str clj-dir ":/loyly-clj:ro")
                     "-e" "NODE_PATH=/loyly-clj/node_modules"])
      image (conj image))))

(defn- run-image-sh [image clj-dir sh-script & [tmpfs-dirs]]
  (let [base (readonly-docker-args {:clj-dir clj-dir :tmpfs-dirs tmpfs-dirs})]
    (run-cmd (into base ["--entrypoint" "sh" image "-c" (str/replace sh-script "/candidate" "/app")]))))

(defn- validate-compose-inputs! [compose app-dir]
  (cond
    (not (and (string? compose) (plat/regular-file? compose)))
    (throw (ex-info (str "missing compose file (or provide sealed OCI image): " compose) {:compose compose}))
    (not (and (string? app-dir) (plat/directory? app-dir)))
    (throw (ex-info (str "missing app_dir (or provide sealed OCI image): " app-dir) {:app-dir app-dir}))))

(defn- run-sandbox-sh [{:keys [compose service app-dir]} clj-dir sh-script]
  (validate-compose-inputs! compose app-dir)
  (let [t0 (plat/now-ms)
        mounts (cond-> [{:host app-dir :guest "/candidate" :readonly? true}]
                 clj-dir (conj {:host clj-dir :guest "/loyly-clj" :readonly? true}))
        res (sandbox/exec!
             (cond-> {:backend "docker" :compose compose
                      :service (or service sandbox/DEFAULT-COMPOSE-SERVICE)
                      :network "none" :workdir "/tmp" :mounts mounts
                      :cmd ["sh" "-c" sh-script]}
               clj-dir (assoc :env {"NODE_PATH" "/loyly-clj/node_modules"})))
        t1 (plat/now-ms)]
    (assoc res :start t0 :stop t1 :duration-ms (- t1 t0))))

(defn run-compose-sh [ctx sh-script]
  (let [clj-dir (loyly-clj-dir ctx)]
    (if (use-sealed-image? ctx)
      (run-image-sh (:image ctx) clj-dir sh-script)
      (run-sandbox-sh ctx clj-dir sh-script))))

(defn run-pre-build-probe
  "Execute a ClojureScript pre-production probe (loyly.probes.pre-build) inside the isolated container."
  [ctx probe-name & [{:keys [copy? args]}]]
  (let [nbb-cmd (str "node /loyly-clj/node_modules/nbb/cli.js -cp /loyly-clj/src -m loyly.probes.pre-build "
                     probe-name
                     (when (seq args) (str " " (str/join " " (map str args)))))]
    (run-compose-sh ctx (if copy? (str "cp -R /candidate /tmp/run && " nbb-cmd) nbb-cmd))))

(defn- validate-oci-probe-inputs! [image clj-dir repo]
  (cond
    (or (not (string? image)) (str/blank? image))
    (throw (ex-info "OCI deploy/release measurement requires image in spec" {}))
    (nil? clj-dir)
    (throw (ex-info "missing harness/loyly-clj directory for OCI probe mount" {:repo repo}))))

(defn run-oci-probe
  "Execute a ClojureScript OCI deploy/release probe (loyly.probes.oci) inside the sealed OCI image."
  [{:keys [image port repo] :as ctx} probe-name]
  (let [clj-dir (loyly-clj-dir ctx)]
    (validate-oci-probe-inputs! image clj-dir repo)
    (run-cmd ["docker" "run" "--rm" "--network" "none" "--cap-drop" "ALL"
              "--init"
              "-v" (str clj-dir ":/loyly-clj:ro")
              "-e" "NODE_PATH=/loyly-clj/node_modules"
              "--entrypoint" "node" image
              "/loyly-clj/node_modules/nbb/cli.js" "-cp" "/loyly-clj/src"
              "-m" "loyly.probes.oci" probe-name (str (or port 8901))])))

(defn last-json-line [s]
  (when-let [line (->> (str/split-lines (or s "")) (map str/trim) (filter #(str/starts-with? % "{")) last)]
    (try (hjson/read-json line) (catch #?(:clj Exception :cljs :default) _ nil))))

(defn common-labels [{:keys [cycle slice]}]
  (cond-> [{"name" "suite" "value" "loyly-measurements"}]
    cycle (conj {"name" "tag" "value" (str "@cycle-" cycle)})
    slice (conj {"name" "feature" "value" slice})))

(defn params-from
  "Declarative KPI parameter projection: each entry is [param-name key-or-fn default]."
  [data specs]
  (mapv (fn [[pname k default]]
          {"name" pname
           "value" (str (cond
                          (fn? k) (k data)
                          (= :bool default) (boolean (get data k))
                          :else (let [v (get data k)] (if (nil? v) default v))))})
        specs))

(defn make-probe
  "Build a standardized Allure measurement runner from a declarative probe spec."
  [write-result! {:keys [name lifecycle technique tool run ok? ok-msg fail-msg params attachment body-fn]}]
  (fn [{:keys [out-dir] :as ctx}]
    (let [res (run ctx)
          data (last-json-line (:out res))
          passed? (boolean (and (zero? (:exit res)) (ok? res data ctx)))]
      (write-result!
       out-dir
       {:name name :lifecycle lifecycle :technique technique :tool tool
        :status (if passed? "passed" "failed")
        :message (if passed? (ok-msg res data ctx) (fail-msg res data ctx))
        :start (:start res) :stop (:stop res)
        :labels (common-labels ctx)
        :parameters (if (fn? params) (params res data ctx) (params-from data params))
        :attachment-payloads [{:name attachment
                               :body (if body-fn
                                       (body-fn res data ctx)
                                       (or data {:exit (:exit res) :out (:out res) :err (:err res)}))}]}))))
