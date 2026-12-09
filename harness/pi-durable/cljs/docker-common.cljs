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

(defn- assert! [ok? msg]
  (when-not ok? (throw (js/Error. msg))))

;; ---- Manifest & Docker container helpers -----------------------------------

(def ^:private empty-manifest-info {:hasOciImage false :hasGondolinAssets false})

(defn- extract-manifest-image [parsed]
  (let [cfg-img (when (and parsed (.-config parsed) (.-oci (.-config parsed)))
                  (trimmed (.-image (.-oci (.-config parsed)))))
        top-img (when (and parsed (.-oci parsed))
                  (trimmed (.-image (.-oci parsed))))]
    (cond
      (non-empty? cfg-img) cfg-img
      (non-empty? top-img) top-img
      :else "")))

(defn- manifest-has-assets? [parsed]
  (let [assets (when parsed (.-assets parsed))]
    (boolean (and assets
                  (= "object" (js/typeof assets))
                  (pos? (.-length (js/Object.keys assets)))))))

(defn- parse-manifest-file [manifest-path]
  (try
    (let [parsed (js/JSON.parse (readFileSync manifest-path "utf8"))
          img (extract-manifest-image parsed)
          out {:hasOciImage (non-empty? img)
               :hasGondolinAssets (manifest-has-assets? parsed)}]
      (when (non-empty? img) (aset out "ociImage" img))
      out)
    (catch :default _ empty-manifest-info)))

(defn inspectGuestManifest [manifest-dir]
  (let [dir (trimmed manifest-dir)
        manifest-path (when (pos? (.-length dir)) (path/join dir "manifest.json"))]
    (if (and manifest-path (existsSync manifest-path))
      (parse-manifest-file manifest-path)
      empty-manifest-info)))

(defn readManifestOciImage [manifest-dir]
  (.-ociImage (inspectGuestManifest manifest-dir)))

(defn resolveGuestUser [explicit]
  (let [t (trimmed explicit)]
    (cond
      (pos? (.-length t)) t
      (and (= "function" (js/typeof (.-getuid js/process)))
           (= "function" (js/typeof (.-getgid js/process))))
      (str (.getuid js/process) ":" (.getgid js/process))
      :else "root")))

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

(defn- trimmed-or [v fallback]
  (let [t (trimmed v)]
    (if (pos? (.-length t)) t fallback)))

(defn parseDockerResources [opts]
  (let [host-cpus (js/Math.max 1 (availableParallelism))
        prefix (.-prefix opts)
        memory (trimmed-or (.-memory opts) (.-defaultMemory opts))
        cpus-raw (trimmed-or (.-cpus opts) (str (js/Math.min (.-defaultCpus opts) host-cpus)))
        pids-limit (trimmed-or (.-pidsLimit opts) "512")]
    (assert! (.test mem-re memory) (str prefix ": invalid memory limit " memory))
    (assert! (.test pos-int-re cpus-raw) (str prefix ": invalid CPU limit " cpus-raw))
    (assert! (.test pos-int-re pids-limit) (str prefix ": invalid pids limit " pids-limit))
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
    (assert! (some? m) (str "invalid memory limit: " spec))
    (let [unit (aget m 2)
          mult (if unit (or (aget mem-units (.toLowerCase unit)) 1) 1)]
      (* (js/Number (aget m 1)) mult))))

(defn- parse-cap-token [part]
  (let [c (.toUpperCase (.trim part))]
    (when (pos? (.-length c))
      (assert! (.test cap-re c) (str "docker: invalid capability name: " c))
      c)))

(defn parseDockerCapAdd [raw]
  (let [t (trimmed raw)]
    (if-not (pos? (.-length t))
      []
      (-> (.split t ",")
          (.map parse-cap-token)
          (.filter some?)))))

(defn- resolve-extra-caps [opts cap-drop]
  (let [extra-caps (js/Set. (or (.-capAdd opts) []))]
    (when (and (isRootUser (.-user opts)) (non-empty? cap-drop) (= "ALL" (.toUpperCase cap-drop)))
      (.add extra-caps "DAC_OVERRIDE")
      (.add extra-caps "FOWNER")
      (.add extra-caps "CHOWN"))
    extra-caps))

(defn- append-cap-args! [args opts]
  (let [cap-drop (if (some? (.-capDrop opts)) (.-capDrop opts) "ALL")]
    (when (and (non-empty? cap-drop) (not= "none" (.toLowerCase cap-drop)))
      (.push args "--cap-drop" cap-drop))
    (doseq [cap (resolve-extra-caps opts cap-drop)]
      (.push args "--cap-add" cap))))

(defn dockerHardeningArgs [opts]
  (let [args ["run" "--rm"]]
    (when (.-interactive opts) (.push args "-i"))
    (.push args "--init" "--name" (.-containerName opts) "--network" (.-network opts)
           "--memory" (.-memory opts) "--cpus" (.-cpus opts) "--pids-limit" (.-pidsLimit opts)
           "--security-opt" "no-new-privileges:true" "--user" (.-user opts))
    (when (non-empty? (.-workdir opts)) (.push args "--workdir" (.-workdir opts)))
    (append-cap-args! args opts)
    (when (.-readOnlyRoot opts) (.push args "--read-only" "--tmpfs" "/tmp:rw,exec,size=256m"))
    args))

;; ---- Shared Pi remote ExecutionEnv tool operations -------------------------

(defn must [result fallback-msg]
  (let [err (.-error result)
        msg (when err (.-message err))]
    (assert! (.-ok result) (if (some? msg) msg (or fallback-msg "env error")))
    (.-value result)))

(defn matchesToolGlob [relative-path pattern]
  (if (.includes pattern "/")
    (or (.matchesGlob (.-posix path) relative-path pattern)
        (.matchesGlob (.-posix path) relative-path (str "**/" pattern)))
    (.matchesGlob (.-posix path) (.basename (.-posix path) relative-path) pattern)))

(defn ^:async listRemoteFiles [env root context exclude]
  (assert! (.-listFiles env) "the environment cannot list files")
  (let [ex (or exclude ["node_modules"])
        listing (must (await (.listFiles env root {:exclude ex} context)) "listFiles failed")]
    (-> (.-entries listing)
        (.filter (fn [entry] (= "file" (.-kind entry))))
        (.map (fn [entry] (.-path entry))))))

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

(defn- build-literal-matcher [pattern ignore-case?]
  (if ignore-case?
    (let [needle (.toLowerCase pattern)]
      (fn [line] (.includes (.toLowerCase line) needle)))
    (fn [line] (.includes line pattern))))

(defn- build-regex-matcher [pattern ignore-case?]
  (let [regex (js/RegExp. pattern (if ignore-case? "i" ""))]
    (fn [line] (.test regex line))))

(defn- build-line-matcher [params]
  (let [ignore-case? (boolean (.-ignoreCase params))
        pattern (.-pattern params)]
    (if (.-literal params)
      (build-literal-matcher pattern ignore-case?)
      (build-regex-matcher pattern ignore-case?))))

(defn- emit-context-window! [ctx relative lines match-idx]
  (let [{:keys [ctx-lines out state]} ctx
        n (.-length lines)
        start-idx (js/Math.max 0 (- match-idx ctx-lines))
        end-idx (js/Math.min (dec n) (+ match-idx ctx-lines))]
    (loop [j start-idx]
      (when (<= j end-idx)
        (let [raw-line (.replace (or (aget lines j) "") cr-re "")
              tr (truncateLine raw-line)
              sep (if (= j match-idx) ":" "-")]
          (when (.-wasTruncated tr) (aset state "lines-truncated" true))
          (.push out (str relative sep (inc j) sep " " (.-text tr))))
        (recur (inc j))))))

(defn- check-aborted! [context]
  (let [sig (when context (.-abortSignal context))]
    (assert! (not (and sig (.-aborted sig))) "Operation aborted")))

(defn- record-line-match! [ctx relative lines i]
  (let [{:keys [limit state]} ctx
        next-matches (inc (.-matches state))]
    (aset state "matches" next-matches)
    (emit-context-window! ctx relative lines i)
    (when (>= next-matches limit)
      (aset state "limit-reached" true))))

(defn- scan-file-lines! [ctx relative content]
  (let [{:keys [context matches-line? limit state]} ctx
        lines (-> content (.replace crlf-re "\n") (.replace cr-re "\n") (.split "\n"))
        n (.-length lines)]
    (loop [i 0]
      (when (and (< i n) (< (.-matches state) limit))
        (check-aborted! context)
        (when (matches-line? (or (aget lines i) ""))
          (record-line-match! ctx relative lines i))
        (recur (inc i))))))

(defn- file-matches-glob? [glob-pat relative]
  (or (not (non-empty? glob-pat)) (matchesToolGlob relative glob-pat)))

(defn- format-grep-response [out state limit]
  (if (zero? (.-matches state))
    {:content [{:type "text" :text "No matches found"}] :details nil}
    (let [truncation (truncateHead (.join out "\n") {:maxLines js/Number.MAX_SAFE_INTEGER})
          details {}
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
         :details (when (pos? (.-length (js/Object.keys details))) details)}))))

(defn- ^:async resolve-grep-target [env root context exclude]
  (let [info (must (await (.fileInfo env root context)) "fileInfo failed")]
    (if (= "directory" (.-kind info))
      {:files (await (listRemoteFiles env root context (or exclude ["node_modules"])))
       :base root}
      {:files [(.basename (.-posix path) root)]
       :base (.dirname (.-posix path) root)})))

(defn- ^:async grep-files! [{:keys [env base files glob-pat scan-ctx]}]
  (let [{:keys [context limit state]} scan-ctx]
    (doseq [relative files
            :when (and (< (.-matches state) limit) (file-matches-glob? glob-pat relative))]
      (let [text (await (.readTextFile env (.join (.-posix path) base relative) context))]
        (when (.-ok text)
          (scan-file-lines! scan-ctx relative (.-value text)))))))

(defn ^:async executeRemoteGrep [env root params & [context exclude]]
  (let [{:keys [files base]} (await (resolve-grep-target env root context exclude))
        ctx-lines (if (pos? (or (.-context params) 0)) (.-context params) 0)
        limit (js/Math.max 1 (if (some? (.-limit params)) (.-limit params) 100))
        out []
        state {:matches 0 :limit-reached false :lines-truncated false}
        scan-ctx {:context context :matches-line? (build-line-matcher params)
                  :ctx-lines ctx-lines :limit limit :out out :state state}]
    (await (grep-files! {:env env :base base :files files
                         :glob-pat (.-glob params) :scan-ctx scan-ctx}))
    (format-grep-response out state limit)))
