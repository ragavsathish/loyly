(ns loyly.oci.scanner-sources
  "Grype-style OCI target parsing and materialization (.clj):
   oci-dir:, oci-archive:, docker:, and registry: (with OCI 1.1 referrers via ORAS)."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]
            [loyly.hjson :as hjson]
            [loyly.oci.secrets :as sec])
  (:import [java.io FileInputStream]))

(defn read-head-bytes
  "Read up to `n` leading bytes from `path`."
  [path n]
  (let [buf (byte-array n)]
    (with-open [in (FileInputStream. (fs/file path))]
      (let [got (.read in buf)]
        (if (pos? got) (java.util.Arrays/copyOf buf got) (byte-array 0))))))

(defn gzip-file?
  "Return true when `path` begins with gzip magic bytes (0x1f 0x8b)."
  [path]
  (let [bs (read-head-bytes path 2)]
    (and (>= (alength bs) 2)
         (== 0x1f (bit-and 0xff (aget bs 0)))
         (== 0x8b (bit-and 0xff (aget bs 1))))))

(defn- strip-tag-suffix [ref]
  (let [slash (or (str/last-index-of ref "/") -1)
        colon (or (str/last-index-of ref ":") -1)]
    (if (> colon slash) (subs ref 0 colon) ref)))

(defn- strip-repo-tag [ref]
  (if (str/includes? ref "@")
    (first (str/split ref #"@" 2))
    (strip-tag-suffix ref)))

(defn- resolve-local-path [p repo]
  (let [base (or (sec/non-blank (System/getenv "LOYLY_CALLER_CWD")) repo)]
    (cond
      (fs/exists? p) (str (fs/absolutize p))
      (and base (fs/exists? (fs/path base p))) (str (fs/absolutize (fs/path base p)))
      :else (str (fs/absolutize p)))))

(defn- parse-bare-target [t repo]
  (let [resolved (resolve-local-path t repo)]
    (cond
      (fs/directory? resolved) {:scheme :oci-dir :ref resolved :raw t}
      (fs/regular-file? resolved) {:scheme :oci-archive :ref resolved :raw t}
      :else (throw (ex-info (str "unrecognized or missing scan target: " t
                                 " (use oci-dir:, oci-archive:, docker:, or registry:)")
                            {:target t})))))

(defn parse-target
  "Parse Grype-style target string into {:scheme :ref :raw}."
  ([raw-target] (parse-target raw-target nil))
  ([raw-target repo]
   (let [t (str/trim (str raw-target))]
     (cond
       (str/starts-with? t "oci-dir:") {:scheme :oci-dir :ref (resolve-local-path (subs t 8) repo) :raw t}
       (str/starts-with? t "oci-archive:") {:scheme :oci-archive :ref (resolve-local-path (subs t 12) repo) :raw t}
       (str/starts-with? t "docker:") {:scheme :docker :ref (subs t 7) :raw t}
       (str/starts-with? t "registry:") {:scheme :registry :ref (subs t 9) :raw t}
       :else (parse-bare-target t repo)))))

(defn- run-cmd! [cmd]
  (let [res (apply p/shell {:out :string :err :string :continue true} cmd)]
    (when-not (zero? (:exit res))
      (throw (ex-info (str (first cmd) " failed: " (str/trim (str (:err res) " " (:out res))))
                      {:cmd cmd :exit (:exit res)})))
    (:out res)))

(defn- discover-referrer-digests [oras ref]
  (let [res (p/shell {:out :string :err :string :continue true} oras "discover" "--format" "json" ref)]
    (when (zero? (:exit res))
      (try
        (let [doc (hjson/read-json (str/trim (:out res)))
              items (or (get doc "manifests") (get doc "referrers") [])]
          (vec (keep #(get % "digest") items)))
        (catch Exception _ [])))))

(defn- fetch-referrer-blob! [oras repo-ref blob-dir desc]
  (let [dg (get desc "digest")
        sz (or (get desc "size") 0)]
    (when (and (string? dg) (str/starts-with? dg "sha256:") (> sz 2))
      (let [dst (str (fs/path blob-dir (subs dg 7)))]
        (run-cmd! [oras "blob" "fetch" "--output" dst (str repo-ref "@" dg)])))))

(defn- fetch-referrer-to-layout! [oras repo-ref dg out-dir]
  (let [blob-dir (str (fs/path out-dir "blobs" "sha256"))
        raw-manifest (run-cmd! [oras "manifest" "fetch" (str repo-ref "@" dg)])
        manifest (hjson/read-json raw-manifest)
        m-hex (subs dg 7)]
    (fs/create-dirs blob-dir)
    (hjson/spit-utf8 (str (fs/path out-dir "oci-layout")) "{\"imageLayoutVersion\":\"1.0.0\"}\n")
    (hjson/spit-utf8 (str (fs/path blob-dir m-hex)) raw-manifest)
    (hjson/spit-utf8 (str (fs/path out-dir "index.json"))
                     (hjson/compact-json
                      {"schemaVersion" 2
                       "manifests" [{"mediaType" (or (get manifest "mediaType") "application/vnd.oci.image.manifest.v1+json")
                                     "digest" dg "size" (count (.getBytes raw-manifest "UTF-8"))}]}))
    (doseq [desc (cons (get manifest "config") (get manifest "layers"))]
      (fetch-referrer-blob! oras repo-ref blob-dir desc))
    out-dir))

(defn- pull-registry-to-layouts! [ref include-referrers?]
  (let [oras (or (sec/find-tool "oras") (throw (ex-info "oras CLI is required to scan registry: targets" {})))
        tmp (str (fs/create-temp-dir {:prefix "loyly-oci-reg-"}))
        main-dir (str (fs/path tmp "main"))]
    (run-cmd! [oras "copy" "--to-oci-layout" ref main-dir])
    (let [repo-ref (strip-repo-tag ref)
          ref-digests (if include-referrers? (discover-referrer-digests oras ref) [])
          ref-dirs (vec (map-indexed
                         #(fetch-referrer-to-layout! oras repo-ref %2 (str (fs/path tmp (str "ref-" %1))))
                         ref-digests))]
      {:dirs (into [main-dir] ref-dirs) :tmp tmp})))

(defn- extract-archive-to-tmp! [tar-path]
  (let [tmp (str (fs/create-temp-dir {:prefix "loyly-oci-arc-"}))
        out-dir (str (fs/path tmp "archive"))]
    (fs/create-dirs out-dir)
    (run-cmd! ["tar" (if (gzip-file? tar-path) "-xzf" "-xf") tar-path "-C" out-dir])
    {:dirs [out-dir] :tmp tmp}))

(defn- materialize-docker-target! [ref]
  (let [tmp (str (fs/create-temp-dir {:prefix "loyly-oci-dkr-"}))
        tar-file (str (fs/path tmp "image.tar"))
        out-dir (str (fs/path tmp "archive"))]
    (fs/create-dirs out-dir)
    (run-cmd! ["docker" "save" ref "-o" tar-file])
    (run-cmd! ["tar" "-xf" tar-file "-C" out-dir])
    {:dirs [out-dir] :tmp tmp}))

(defn materialize-target!
  "Materialize a parsed target into {:dirs [layout-dir ...] :tmp temp-root-or-nil}."
  [{:keys [scheme ref]} {:keys [include-referrers?] :or {include-referrers? true}}]
  (case scheme
    :oci-dir {:dirs [ref] :tmp nil}
    :oci-archive (extract-archive-to-tmp! ref)
    :docker (materialize-docker-target! ref)
    :registry (pull-registry-to-layouts! ref include-referrers?)))
