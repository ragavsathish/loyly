(ns loyly.oci.scanner
  "Grype-style deep OCI artifact secret/sensitive-data scanner (.clj).
   Walks image configs, manifest annotations, rootfs tar layers, JSON infra-state,
   SQLite provenance databases, and ZIP/REFI-QDA study archives."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]
            [loyly.hjson :as hjson]
            [loyly.oci.scanner-rules :as rules]
            [loyly.oci.scanner-sources :as sources]
            [loyly.oci.secrets :as sec])
  (:import [java.util.zip ZipFile]))

(def ^:private MAX-TEXT-BYTES (* 2 1024 1024))

(def ^:private BINARY-EXTS
  #{".png" ".jpg" ".jpeg" ".gif" ".webp" ".ico" ".svgz" ".pdf" ".wasm"
    ".so" ".a" ".o" ".node" ".ttf" ".otf" ".woff" ".woff2" ".eot"
    ".pyc" ".pyo" ".class" ".jar" ".gz" ".bz2" ".xz" ".zst" ".mp4" ".mp3"})

(def ^:private AUTHORED-PREFIXES
  ["app/" "cycle/" "workspace/" "srv/" "opt/" "root/" "home/" "tmp/" "var/tmp/"])

(defn- sqlite-file? [path]
  (let [bs (sources/read-head-bytes path 16)]
    (and (>= (alength bs) 16)
         (= "SQLite format 3\u0000" (String. bs "UTF-8")))))

(defn- zip-file? [path]
  (let [bs (sources/read-head-bytes path 4)]
    (and (>= (alength bs) 4)
         (== 0x50 (bit-and 0xff (aget bs 0)))
         (== 0x4b (bit-and 0xff (aget bs 1)))
         (== 0x03 (bit-and 0xff (aget bs 2)))
         (== 0x04 (bit-and 0xff (aget bs 3))))))

(defn- likely-binary? [path]
  (boolean (some zero? (sources/read-head-bytes path 512))))

(defn- binary-ext? [entry-name]
  (let [lower (str/lower-case (str entry-name))]
    (boolean (some #(str/ends-with? lower %) BINARY-EXTS))))

(defn- add-findings! [state xs]
  (when (seq xs) (swap! (:findings state) into xs)))

(defn- inc-count! [state k]
  (swap! (:counts state) update k inc))

(defn- rel-path-in-dir [extract-dir base-abs file-str]
  (if (str/starts-with? file-str base-abs)
    (str/replace (subs file-str (count base-abs)) #"^/+" "")
    (str (fs/relativize extract-dir file-str))))

(defn- gitleaks-item->finding [extract-dir base-abs ctx item]
  (let [rel (rel-path-in-dir extract-dir base-abs (str (get item "File")))
        rule (or (get item "RuleID") "gitleaks-secret")]
    (rules/make-finding
     (assoc ctx
            :severity "CRITICAL"
            :rule rule
            :scanner "gitleaks"
            :location (str (:location ctx) ":" rel)
            :message (str "Gitleaks rule '" rule "' matched in " rel " (value masked)")))))

(defn- read-json-array-file [path]
  (when (fs/regular-file? path)
    (let [txt (str/trim (slurp path :encoding "UTF-8"))]
      (when-not (or (str/blank? txt) (= "null" txt))
        (let [parsed (hjson/read-json txt)]
          (when (vector? parsed) parsed))))))

(defn- parse-gitleaks-dir-report [rep-file extract-dir ctx]
  (when-let [items (read-json-array-file rep-file)]
    (let [base-abs (str (fs/absolutize extract-dir))]
      (mapv #(gitleaks-item->finding extract-dir base-abs ctx %) items))))

(defn- gitleaks-scan-dir! [state extract-dir ctx]
  (when-let [gl (sec/find-tool "gitleaks")]
    (let [rep (str (fs/path (fs/parent extract-dir) (str "gl-" (System/nanoTime) ".json")))]
      (try
        (let [res (p/shell {:out :string :err :string :continue true}
                           gl "detect" "--no-git" "--source" extract-dir
                           "--report-format" "json" "--report-path" rep
                           "--exit-code" "0" "--no-banner")]
          (when (zero? (:exit res))
            (add-findings! state (parse-gitleaks-dir-report rep extract-dir ctx))))
        (finally (fs/delete-if-exists rep))))))

(defn- scan-json-text! [state text ctx]
  (try
    (add-findings! state (rules/scan-json-sensitive-keys (hjson/read-json text) ctx))
    (catch Exception _ nil)))

(defn- scannable-text-file? [f]
  (and (fs/regular-file? f)
       (<= (fs/size f) MAX-TEXT-BYTES)
       (not (binary-ext? (str f)))
       (not (likely-binary? f))))

(defn- scan-extracted-file! [state extract-dir f ctx]
  (when (scannable-text-file? f)
    (inc-count! state :files)
    (let [rel (str (fs/relativize extract-dir f))
          fctx (assoc ctx :location (str (:location ctx) ":" rel))
          text (slurp (str f) :encoding "UTF-8")]
      (add-findings! state (rules/scan-text-regex-only text fctx))
      (add-findings! state (rules/scan-host-path-leaks text fctx))
      (when (str/ends-with? (str/lower-case rel) ".json")
        (scan-json-text! state text fctx)))))

(defn- scan-extracted-dir! [state ext-dir ctx]
  (gitleaks-scan-dir! state ext-dir ctx)
  (doseq [f (fs/glob ext-dir "**")]
    (scan-extracted-file! state ext-dir f ctx)))

(defn- normalize-tar-entry [line]
  (str/replace (str/trim line) #"^\./" ""))

(defn- safe-tar-entry? [entry]
  (and (not (str/blank? entry))
       (not (str/ends-with? entry "/"))
       (not (str/starts-with? entry "/"))
       (not (some #{".."} (str/split entry #"/")))))

(defn- authored-tar-path? [norm]
  (and (not (str/includes? norm "node_modules/"))
       (or (not (str/includes? norm "/"))
           (some #(str/starts-with? norm %) AUTHORED-PREFIXES))))

(defn- interesting-tar-entry? [entry all-paths?]
  (let [norm (normalize-tar-entry entry)]
    (and (safe-tar-entry? norm)
         (not (binary-ext? norm))
         (or all-paths?
             (some? (rules/suspicious-file-finding norm {}))
             (authored-tar-path? norm)))))

(defn- record-suspicious-tar-entries! [state raw-entries ctx]
  (doseq [e raw-entries
          :let [norm (normalize-tar-entry e)
                loc (str (:location ctx) ":" norm)
                hit (rules/suspicious-file-finding norm (assoc ctx :location loc))]
          :when hit]
    (add-findings! state [(assoc hit "location" loc)])))

(defn- extract-and-scan-tar-entries! [state {:keys [blob ext-flag selected ctx]}]
  (let [tmp (str (fs/create-temp-dir {:prefix "loyly-tar-scan-"}))
        ext-dir (str (fs/path tmp "files"))
        list-file (str (fs/path tmp "entries.txt"))]
    (try
      (fs/create-dirs ext-dir)
      (hjson/spit-utf8 list-file (str (str/join "\n" selected) "\n"))
      (p/shell {:out :string :err :string :continue true}
               "tar" ext-flag blob "-C" ext-dir "--no-same-owner" "--no-same-permissions"
               "--no-recursion" "-T" list-file)
      (scan-extracted-dir! state ext-dir ctx)
      (finally (fs/delete-tree tmp)))))

(defn- scan-tar-layer! [state blob ctx]
  (let [gz? (sources/gzip-file? blob)
        res (p/shell {:out :string :err :string :continue true}
                     "tar" (if gz? "-tzf" "-tf") blob)]
    (when (zero? (:exit res))
      (let [raw-entries (remove str/blank? (str/split-lines (:out res)))
            all-paths? (boolean (get-in state [:opts :all-paths?]))
            selected (vec (filter #(interesting-tar-entry? % all-paths?) raw-entries))]
        (record-suspicious-tar-entries! state raw-entries ctx)
        (when (seq selected)
          (extract-and-scan-tar-entries!
           state {:blob blob :ext-flag (if gz? "-xzf" "-xf") :selected selected :ctx ctx}))))))

(defn- sqlite-dump-text [blob]
  (let [tool (or (sec/find-tool "sqlite3") "sqlite3")
        res (p/shell {:out :string :err :string :continue true} tool blob ".dump")]
    (if (and (zero? (:exit res)) (not (str/blank? (:out res))))
      (:out res)
      (String. (fs/read-all-bytes blob) "UTF-8"))))

(defn- scan-sqlite-layer! [state blob ctx]
  (inc-count! state :files)
  (let [text (sqlite-dump-text blob)]
    (add-findings! state (rules/scan-text-findings text ctx))
    (add-findings! state (rules/scan-host-path-leaks text ctx))))

(defn- extract-zip-entry! [zf entry dst]
  (fs/create-dirs (fs/parent dst))
  (with-open [in (.getInputStream zf entry)]
    (fs/copy in dst {:replace-existing true})))

(defn- process-zip-entry! [state {:keys [zf entry ext-dir ctx]}]
  (let [ename (normalize-tar-entry (.getName entry))]
    (when-let [hit (rules/suspicious-file-finding ename ctx)]
      (add-findings! state [(assoc hit "location" (str (:location ctx) ":" ename))]))
    (when (and (safe-tar-entry? ename)
               (not (binary-ext? ename))
               (<= (.getSize entry) MAX-TEXT-BYTES))
      (extract-zip-entry! zf entry (fs/path ext-dir ename)))))

(defn- scan-zip-layer! [state blob ctx]
  (let [tmp (str (fs/create-temp-dir {:prefix "loyly-zip-scan-"}))
        ext-dir (str (fs/path tmp "files"))]
    (try
      (fs/create-dirs ext-dir)
      (with-open [zf (ZipFile. (fs/file blob))]
        (doseq [entry (enumeration-seq (.entries zf)) :when (not (.isDirectory entry))]
          (process-zip-entry! state {:zf zf :entry entry :ext-dir ext-dir :ctx ctx})))
      (scan-extracted-dir! state ext-dir ctx)
      (finally (fs/delete-tree tmp)))))

(defn- scan-json-layer! [state blob ctx]
  (inc-count! state :files)
  (let [text (slurp blob :encoding "UTF-8")]
    (add-findings! state (rules/scan-text-findings text ctx))
    (add-findings! state (rules/scan-host-path-leaks text ctx))
    (scan-json-text! state text ctx)))

(defn- scan-text-layer! [state blob ctx]
  (when (and (<= (fs/size blob) MAX-TEXT-BYTES) (not (likely-binary? blob)))
    (inc-count! state :files)
    (let [text (slurp blob :encoding "UTF-8")]
      (add-findings! state (rules/scan-text-findings text ctx))
      (add-findings! state (rules/scan-host-path-leaks text ctx)))))

(defn- classify-layer [media-type title blob]
  (let [mt (str/lower-case (str media-type))
        tl (str/lower-case (str title))]
    (cond
      (or (str/includes? mt "tar") (str/ends-with? tl ".tar") (str/ends-with? tl ".tar.gz") (str/ends-with? tl ".tgz")) :tar
      (or (str/includes? mt "sqlite") (str/ends-with? tl ".sqlite") (str/ends-with? tl ".db") (sqlite-file? blob)) :sqlite
      (or (str/includes? mt "zip") (str/ends-with? tl ".zip") (str/ends-with? tl ".qdpx") (zip-file? blob)) :zip
      (or (str/includes? mt "json") (str/ends-with? tl ".json")) :json
      :else :text)))

(defn- check-layer-title! [state title ctx]
  (when-let [hit (and title (rules/suspicious-file-finding title ctx))]
    (add-findings! state [hit])))

(defn- dispatch-layer-scan! [state kind blob ctx]
  (case kind
    :tar (scan-tar-layer! state blob ctx)
    :sqlite (scan-sqlite-layer! state blob ctx)
    :zip (scan-zip-layer! state blob ctx)
    :json (scan-json-layer! state blob ctx)
    :text (scan-text-layer! state blob ctx)))

(defn- scan-layer-blob! [state blob desc artifact-type]
  (when (fs/regular-file? blob)
    (inc-count! state :layers)
    (let [digest (get desc "digest")
          mt (get desc "mediaType")
          title (get-in desc ["annotations" "org.opencontainers.image.title"])
          loc (or title (when digest (subs digest 0 (min 19 (count digest)))) "layer")
          ctx {:layer-digest digest :media-type mt :artifact-type artifact-type :location loc}]
      (check-layer-title! state title ctx)
      (dispatch-layer-scan! state (classify-layer mt title blob) blob ctx))))

(defn- scan-config-fields! [state cfg ctx]
  (let [inner (get cfg "config")
        hist (keep #(get % "created_by") (get cfg "history"))
        cctx (assoc ctx :location (str (:location ctx) " [history/cmd]"))]
    (add-findings! state (rules/scan-env-vars (get inner "Env") ctx))
    (when-let [labels (get inner "Labels")]
      (add-findings! state (rules/scan-json-sensitive-keys labels (assoc ctx :location (str (:location ctx) " [Labels]")))))
    (doseq [cmd-line (concat (get inner "Cmd") (get inner "Entrypoint") hist)]
      (add-findings! state (rules/scan-text-regex-only (str cmd-line) cctx))
      (add-findings! state (rules/scan-host-path-leaks (str cmd-line) cctx)))))

(defn- scan-config-json! [state cfg-text ctx]
  (when-not (str/blank? cfg-text)
    (inc-count! state :files)
    (add-findings! state (rules/scan-text-findings cfg-text ctx))
    (try
      (scan-config-fields! state (hjson/read-json cfg-text) ctx)
      (catch Exception _ nil))))

(defn- scan-annotations! [state annotations ctx]
  (doseq [[k v] annotations
          :let [actx (assoc ctx :location (str (:location ctx) " [annotation:" k "]"))]]
    (add-findings! state (rules/scan-text-regex-only (str v) actx))
    (add-findings! state (rules/scan-host-path-leaks (str v) actx))))

(defn- blob-path-for-digest [layout-dir digest]
  (when (and (string? digest) (str/starts-with? digest "sha256:"))
    (str (fs/path layout-dir "blobs" "sha256" (subs digest 7)))))

(defn- short-digest [digest]
  (subs digest 0 (min 19 (count digest))))

(defn- scan-manifest-config! [state layout-dir manifest atype]
  (let [cfg-digest (get-in manifest ["config" "digest"])
        cfg-blob (blob-path-for-digest layout-dir cfg-digest)]
    (when (and cfg-blob (fs/regular-file? cfg-blob) (> (fs/size cfg-blob) 2))
      (scan-config-json! state (slurp cfg-blob :encoding "UTF-8")
                         {:layer-digest cfg-digest :artifact-type atype
                          :media-type (get-in manifest ["config" "mediaType"])
                          :location (str "config:" (short-digest cfg-digest))}))))

(defn- scan-manifest-layers! [state layout-dir manifest atype]
  (doseq [layer (get manifest "layers")
          :let [b (blob-path-for-digest layout-dir (get layer "digest"))]
          :when b]
    (scan-layer-blob! state b layer atype)))

(defn- scan-oci-manifest! [state layout-dir manifest digest]
  (inc-count! state :manifests)
  (let [atype (or (get manifest "artifactType") (get-in manifest ["config" "mediaType"]))
        mctx {:layer-digest digest :artifact-type atype :location (str "manifest:" (short-digest digest))}]
    (scan-annotations! state (get manifest "annotations") mctx)
    (scan-manifest-config! state layout-dir manifest atype)
    (scan-manifest-layers! state layout-dir manifest atype)))

(declare scan-oci-descriptor!)

(defn- scan-manifest-doc! [state layout-dir doc digest]
  (if (vector? (get doc "manifests"))
    (doseq [child (get doc "manifests")]
      (scan-oci-descriptor! state layout-dir child))
    (scan-oci-manifest! state layout-dir doc digest)))

(defn- scan-oci-descriptor! [state layout-dir desc]
  (let [digest (get desc "digest")
        mpath (blob-path-for-digest layout-dir digest)]
    (when (and digest mpath (fs/regular-file? mpath) (not (contains? @(:visited state) digest)))
      (swap! (:visited state) conj digest)
      (scan-manifest-doc! state layout-dir (hjson/read-json (slurp mpath :encoding "UTF-8")) digest))))

(defn- scan-docker-save-entry! [state layout-dir entry]
  (inc-count! state :manifests)
  (when-let [cfg-rel (get entry "Config")]
    (let [cfg-path (str (fs/path layout-dir cfg-rel))]
      (when (fs/regular-file? cfg-path)
        (scan-config-json! state (slurp cfg-path :encoding "UTF-8") {:location (str "config:" cfg-rel)}))))
  (doseq [layer-rel (get entry "Layers")]
    (scan-layer-blob! state (str (fs/path layout-dir layer-rel))
                      {"mediaType" "application/vnd.oci.image.layer.v1.tar"
                       "annotations" {"org.opencontainers.image.title" layer-rel}}
                      "docker-save-layer")))

(defn- scan-docker-save-dir! [state layout-dir]
  (doseq [entry (hjson/read-json (slurp (str (fs/path layout-dir "manifest.json")) :encoding "UTF-8"))]
    (scan-docker-save-entry! state layout-dir entry)))

(defn- scan-layout-dir! [state layout-dir]
  (let [idx-path (fs/path layout-dir "index.json")
        m-path (fs/path layout-dir "manifest.json")]
    (cond
      (fs/regular-file? idx-path)
      (doseq [desc (get (hjson/read-json (slurp (str idx-path) :encoding "UTF-8")) "manifests")]
        (scan-oci-descriptor! state layout-dir desc))
      (fs/regular-file? m-path)
      (scan-docker-save-dir! state layout-dir)
      :else
      (throw (ex-info (str "directory is neither an OCI layout (index.json) nor a docker save archive (manifest.json): " layout-dir)
                      {:layout-dir layout-dir})))))

(defn scan-oci-target
  "Deep-scan an OCI dir, OCI archive, docker image, or registry ref (with referrers).
   Returns a loyly.oci-secret-scan.v1 report map with zero raw secret values."
  ([target] (scan-oci-target target {}))
  ([target {:keys [repo fail-on all-paths? include-referrers?]
            :or {fail-on "MEDIUM" all-paths? false include-referrers? true}}]
   (let [parsed (sources/parse-target target repo)
         {:keys [dirs tmp]} (sources/materialize-target! parsed {:include-referrers? include-referrers?})
         state {:counts (atom {:manifests 0 :layers 0 :files 0})
                :findings (atom [])
                :visited (atom #{})
                :opts {:all-paths? all-paths?}}]
     (try
       (doseq [d dirs] (scan-layout-dir! state d))
       (let [{:keys [manifests layers files]} @(:counts state)]
         (rules/build-scan-report
          {:target (:raw parsed)
           :manifests-scanned manifests
           :layers-scanned layers
           :files-scanned files
           :findings (rules/dedupe-findings @(:findings state))
           :fail-on fail-on}))
       (finally (when tmp (fs/delete-tree tmp)))))))
