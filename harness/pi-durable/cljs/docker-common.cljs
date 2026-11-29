(ns docker-common
  "Shared Docker sandbox primitives and @earendil-works/pi-env remote tool ops.
   Authored in Clojure and compiled with squint-cljs to docker-common.mjs.
   Used by docker-vm.mjs, docker-panel-run.mjs, pi-builder-extension.ts, and
   pi-docker-extension.ts."
  (:require ["@earendil-works/pi-coding-agent" :refer [DEFAULT_MAX_BYTES
                                                       formatSize
                                                       truncateHead
                                                       truncateLine]]
            ["node:fs" :refer [existsSync readFileSync]]
            ["node:os" :refer [availableParallelism]]
            ["node:path" :as path]))

(defn- trimmed [v]
  (if (string? v) (.trim v) ""))

(defn- non-empty? [v]
  (pos? (.-length (trimmed v))))

;; ---- Manifest & Docker container helpers -----------------------------------

(defn inspectGuestManifest [manifest-dir]
  (let [dir (trimmed manifest-dir)]
    (if-not (pos? (.-length dir))
      {:hasOciImage false :hasGondolinAssets false}
      (let [manifest-path (path/join dir "manifest.json")]
        (if-not (existsSync manifest-path)
          {:hasOciImage false :hasGondolinAssets false}
          (try
            (let [parsed (js/JSON.parse (readFileSync manifest-path "utf8"))
                  cfg-img (when (and parsed (.-config parsed) (.-oci (.-config parsed)))
                            (trimmed (.-image (.-oci (.-config parsed)))))
                  top-img (when (and parsed (.-oci parsed))
                            (trimmed (.-image (.-oci parsed))))
                  img (cond
                        (and cfg-img (pos? (.-length cfg-img))) cfg-img
                        (and top-img (pos? (.-length top-img))) top-img
                        :else "")
                  assets (when parsed (.-assets parsed))
                  has-assets? (boolean (and assets
                                            (= "object" (js/typeof assets))
                                            (pos? (.-length (js/Object.keys assets)))))
                  out {:hasOciImage (pos? (.-length img))
                       :hasGondolinAssets has-assets?}]
              (when (pos? (.-length img))
                (aset out "ociImage" img))
              out)
            (catch :default _
              {:hasOciImage false :hasGondolinAssets false})))))))

(defn readManifestOciImage [manifest-dir]
  (.-ociImage (inspectGuestManifest manifest-dir)))

(defn resolveGuestUser [explicit]
  (let [t (trimmed explicit)]
    (if (pos? (.-length t))
      t
      (if (and (= "function" (js/typeof (.-getuid js/process)))
               (= "function" (js/typeof (.-getgid js/process))))
        (str (.getuid js/process) ":" (.getgid js/process))
        "root"))))

(defn isRootUser [user]
  (or (= "root" user) (= "0" user) (.startsWith (str user) "0:")))

(def ^:private tag-non-alnum-re (js/RegExp. "[^a-z0-9_.-]+" "g"))
(def ^:private tag-edge-re (js/RegExp. "^[^a-z0-9]+|[^a-z0-9]+$" "g"))

(defn safeContainerTag [raw max-len fallback]
  (let [clean (-> (str raw)
                  (.toLowerCase)
                  (.replace tag-non-alnum-re "-")
                  (.replace tag-edge-re "")
                  (.slice 0 max-len))]
    (if (pos? (.-length clean)) clean fallback)))

(def ^:private mem-re (js/RegExp. "^[1-9]\\d*[KMGT]?$" "i"))
(def ^:private mem-parse-re (js/RegExp. "^([1-9]\\d*)([kmgt])?$" "i"))
(def ^:private pos-int-re #"^[1-9]\d*$")
(def ^:private cap-re #"^[A-Z][A-Z0-9_]*$")

(defn parseDockerResources [opts]
  (let [host-cpus (js/Math.max 1 (availableParallelism))
        prefix (.-prefix opts)
        mem-in (trimmed (.-memory opts))
        memory (if (pos? (.-length mem-in)) mem-in (.-defaultMemory opts))
        cpus-in (trimmed (.-cpus opts))
        cpus-raw (if (pos? (.-length cpus-in))
                   cpus-in
                   (str (js/Math.min (.-defaultCpus opts) host-cpus)))
        pids-in (trimmed (.-pidsLimit opts))
        pids-limit (if (pos? (.-length pids-in)) pids-in "512")]
    (when-not (.test mem-re memory)
      (throw (js/Error. (str prefix ": invalid memory limit " memory))))
    (when-not (.test pos-int-re cpus-raw)
      (throw (js/Error. (str prefix ": invalid CPU limit " cpus-raw))))
    (when-not (.test pos-int-re pids-limit)
      (throw (js/Error. (str prefix ": invalid pids limit " pids-limit))))
    {:memory (.toLowerCase memory)
     :cpus (str (js/Math.min (js/Number cpus-raw) host-cpus))
     :pidsLimit pids-limit}))

(def ^:private mem-units
  {"k" 1024
   "m" (* 1024 1024)
   "g" (* 1024 1024 1024)
   "t" (* 1024 1024 1024 1024)})

(defn parseMemoryBytes [spec]
  (let [m (.exec mem-parse-re (trimmed spec))]
    (when-not m
      (throw (js/Error. (str "invalid memory limit: " spec))))
    (let [unit (aget m 2)
          mult (if unit (or (aget mem-units (.toLowerCase unit)) 1) 1)]
      (* (js/Number (aget m 1)) mult))))

(defn parseDockerCapAdd [raw]
  (let [t (trimmed raw)]
    (if-not (pos? (.-length t))
      []
      (let [out []]
        (doseq [part (.split t ",")]
          (let [c (.toUpperCase (.trim part))]
            (when (pos? (.-length c))
              (when-not (.test cap-re c)
                (throw (js/Error. (str "docker: invalid capability name: " c))))
              (.push out c))))
        out))))

(defn dockerHardeningArgs [opts]
  (let [cap-drop (if (some? (.-capDrop opts)) (.-capDrop opts) "ALL")
        root? (isRootUser (.-user opts))
        extra-caps (js/Set. (or (.-capAdd opts) []))]
    (when (and root? (non-empty? cap-drop) (= "ALL" (.toUpperCase cap-drop)))
      (.add extra-caps "DAC_OVERRIDE")
      (.add extra-caps "FOWNER")
      (.add extra-caps "CHOWN"))
    (let [args ["run" "--rm"]]
      (when (.-interactive opts) (.push args "-i"))
      (.push args "--init"
             "--name" (.-containerName opts)
             "--network" (.-network opts)
             "--memory" (.-memory opts)
             "--cpus" (.-cpus opts)
             "--pids-limit" (.-pidsLimit opts)
             "--security-opt" "no-new-privileges:true"
             "--user" (.-user opts))
      (when (non-empty? (.-workdir opts))
        (.push args "--workdir" (.-workdir opts)))
      (when (and (non-empty? cap-drop) (not= "none" (.toLowerCase cap-drop)))
        (.push args "--cap-drop" cap-drop))
      (doseq [cap extra-caps]
        (.push args "--cap-add" cap))
      (when (.-readOnlyRoot opts)
        (.push args "--read-only" "--tmpfs" "/tmp:rw,exec,size=256m"))
      args)))

;; ---- Shared Pi remote ExecutionEnv tool operations -------------------------

(defn must [result fallback-msg]
  (when-not (.-ok result)
    (let [err (.-error result)
          msg (when err (.-message err))]
      (throw (js/Error. (if (some? msg) msg (or fallback-msg "env error"))))))
  (.-value result))

(defn matchesToolGlob [relative-path pattern]
  (if (.includes pattern "/")
    (or (.matchesGlob (.-posix path) relative-path pattern)
        (.matchesGlob (.-posix path) relative-path (str "**/" pattern)))
    (.matchesGlob (.-posix path) (.basename (.-posix path) relative-path) pattern)))

(defn ^:async listRemoteFiles [env root context exclude]
  (when-not (.-listFiles env)
    (throw (js/Error. "the environment cannot list files")))
  (let [ex (or exclude ["node_modules"])
        listing (must (await (.listFiles env root {:exclude ex} context)) "listFiles failed")
        out []]
    (doseq [entry (.-entries listing)]
      (when (= "file" (.-kind entry))
        (.push out (.-path entry))))
    out))

(defn createRemoteLsOps [env context resolve-path]
  (let [res-fn (or resolve-path (fn [p] p))]
    {:exists (^:async fn [p]
              (must (await (.exists env (res-fn p) context)) "exists failed"))
     :stat (^:async fn [p]
            (let [info (must (await (.fileInfo env (res-fn p) context)) "fileInfo failed")]
              {:isDirectory (fn [] (= "directory" (.-kind info)))}))
     :readdir (^:async fn [p]
               (let [entries (must (await (.listDir env (res-fn p) context)) "listDir failed")]
                 (.map entries (fn [entry] (.-name entry)))))}))

(defn createRemoteFindOps [env context resolve-path exclude]
  (let [res-fn (or resolve-path (fn [p] p))
        ex (or exclude ["node_modules"])
        ls (createRemoteLsOps env context res-fn)]
    {:exists (.-exists ls)
     :glob (^:async fn [pattern cwd options]
            (let [guest-cwd (res-fn cwd)
                  results []
                  files (await (listRemoteFiles env guest-cwd context ex))
                  lim (.-limit options)]
              (doseq [relative files]
                (when (and (< (.-length results) lim)
                           (matchesToolGlob relative pattern))
                  (.push results (.join (.-posix path) guest-cwd relative))))
              results))}))

(def ^:private crlf-re (js/RegExp. "\\r\\n" "g"))
(def ^:private cr-re (js/RegExp. "\\r" "g"))

(defn ^:async executeRemoteGrep [env root params context exclude]
  (let [ex (or exclude ["node_modules"])
        info (must (await (.fileInfo env root context)) "fileInfo failed")
        root-is-dir? (= "directory" (.-kind info))
        files (if root-is-dir?
                (await (listRemoteFiles env root context ex))
                [(.basename (.-posix path) root)])
        base (if root-is-dir? root (.dirname (.-posix path) root))
        ignore-case? (boolean (.-ignoreCase params))
        pattern (.-pattern params)
        needle (if ignore-case? (.toLowerCase pattern) pattern)
        regex (when-not (.-literal params)
                (if ignore-case? (js/RegExp. pattern "i") (js/RegExp. pattern)))
        matches-line? (fn [line]
                        (if regex
                          (.test regex line)
                          (.includes (if ignore-case? (.toLowerCase line) line) needle)))
        ctx-lines (if (and (.-context params) (pos? (.-context params))) (.-context params) 0)
        limit (js/Math.max 1 (if (some? (.-limit params)) (.-limit params) 100))
        out []
        details {}
        state {:matches 0 :limit-reached false :lines-truncated false}]
    (doseq [relative files]
      (when (and (< (.-matches state) limit)
                 (or (not (non-empty? (.-glob params)))
                     (matchesToolGlob relative (.-glob params))))
        (let [text (await (.readTextFile env (.join (.-posix path) base relative) context))]
          (when (.-ok text)
            (let [lines (-> (.-value text)
                            (.replace crlf-re "\n")
                            (.replace cr-re "\n")
                            (.split "\n"))
                  n (.-length lines)]
              (loop [i 0]
                (when (and (< i n) (< (.-matches state) limit))
                  (let [sig (when context (.-abortSignal context))]
                    (when (and sig (.-aborted sig))
                      (throw (js/Error. "Operation aborted"))))
                  (let [cur (or (aget lines i) "")]
                    (when (matches-line? cur)
                      (aset state "matches" (inc (.-matches state)))
                      (let [start-idx (js/Math.max 0 (- i ctx-lines))
                            end-idx (js/Math.min (dec n) (+ i ctx-lines))]
                        (loop [j start-idx]
                          (when (<= j end-idx)
                            (let [raw-line (.replace (or (aget lines j) "") cr-re "")
                                  tr (truncateLine raw-line)
                                  sep (if (= j i) ":" "-")]
                              (when (.-wasTruncated tr)
                                (aset state "lines-truncated" true))
                              (.push out (str relative sep (inc j) sep " " (.-text tr))))
                            (recur (inc j)))))
                      (when (>= (.-matches state) limit)
                        (aset state "limit-reached" true))))
                  (recur (inc i)))))))))
    (if (zero? (.-matches state))
      {:content [{:type "text" :text "No matches found"}] :details nil}
      (let [truncation (truncateHead (.join out "\n") {:maxLines js/Number.MAX_SAFE_INTEGER})
            notices []]
        (when (.-limit-reached state)
          (aset details "matchLimitReached" limit)
          (.push notices (str limit " matches limit reached")))
        (when (.-lines-truncated state)
          (aset details "linesTruncated" true)
          (.push notices "long lines truncated"))
        (when (.-truncated truncation)
          (aset details "truncation" truncation)
          (.push notices (str (formatSize DEFAULT_MAX_BYTES) " limit reached")))
        (let [body (if (pos? (.-length notices))
                     (str (.-content truncation) "\n\n[" (.join notices ". ") "]")
                     (.-content truncation))]
          {:content [{:type "text" :text body}]
           :details (when (pos? (.-length (js/Object.keys details))) details)})))))
