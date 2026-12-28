(ns loyly.platform
  "Pure Babashka runtime primitives for Löyly Core and plugins (zero Node/CLJS shims)."
  (:require [babashka.cli :as cli]
            [babashka.fs :as fs]
            [babashka.process :as p]
            [cheshire.core :as json]
            [clj-commons.digest :as digest]
            [clojure.string :as str])
  (:import [java.io OutputStream StringReader]
           [java.math BigDecimal RoundingMode]
           [java.net URLDecoder URLEncoder]
           [java.nio.file Files LinkOption]
           [java.nio.file.attribute BasicFileAttributes]
           [java.security MessageDigest]
           [java.util Arrays UUID]))

(defn re-flags [flags pattern] (re-pattern (str "(?" flags ")" pattern)))

(defn pad-left-zero [n width]
  (let [s (str n)]
    (str (str/join (repeat (max 0 (- width (count s))) "0")) s)))

(defn parse-long-strict [s]
  (let [s (str s)]
    (when-not (re-matches #"-?\d+" s)
      (throw (ex-info (str "invalid integer: " (pr-str s)) {:value s})))
    (Long/parseLong s)))

(defn parse-double-strict [s] (Double/parseDouble (str s)))

(defn round-half-even-1 [n d]
  (-> (BigDecimal. (double (/ (* 100.0 n) d)))
      (.setScale 1 RoundingMode/HALF_EVEN)
      (.toPlainString)))

(defn url-encode [s] (URLEncoder/encode (str s) "UTF-8"))
(defn url-decode [s] (URLDecoder/decode (str s) "UTF-8"))
(defn random-uuid-str [] (str (UUID/randomUUID)))
(defn now-ms [] (System/currentTimeMillis))
(defn sleep-ms [ms] (Thread/sleep (long ms)))

(defn path [& parts] (str (apply fs/path (map str parts))))
(defn absolutize [p] (str (fs/absolutize (str p))))
(defn real-path [p] (str (fs/real-path (str p))))
(defn absolute? [p] (fs/absolute? (str p)))
(defn parent [p] (some-> (fs/parent (str p)) str))
(defn file-name [p] (fs/file-name (str p)))
(defn relativize [base target]
  (-> (fs/relativize (fs/path (str base)) (fs/path (str target))) str (str/replace "\\" "/")))
(defn cwd [] (str (fs/cwd)))
(defn temp-dir [] (str (fs/temp-dir)))
(defn exists? [p] (fs/exists? (str p)))
(defn regular-file? [p] (fs/regular-file? (str p)))
(defn directory? [p] (fs/directory? (str p)))
(defn list-dir [dir] (mapv str (fs/list-dir (str dir))))
(defn size [p] (fs/size (str p)))

(defn lstat-kind [p]
  (let [attrs (Files/readAttributes (fs/path (str p)) BasicFileAttributes
                                    (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))]
    (cond (.isDirectory attrs) :dir (.isRegularFile attrs) :file :else :other)))

(defn unix-mode [p]
  (try
    (bit-and (int (Files/getAttribute (fs/path (str p)) "unix:mode"
                                      (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])))
             0777)
    (catch Exception _ 0644)))

(defn create-dirs [dir] (when dir (fs/create-dirs (str dir))) dir)
(defn copy [src dst]
  (when-let [d (parent dst)] (create-dirs d))
  (fs/copy (str src) (str dst) {:replace-existing true})
  dst)
(defn copy-tree [src dst] (fs/copy-tree (str src) (str dst)) dst)
(defn move [src dst] (fs/move (str src) (str dst) {:replace-existing true}) dst)
(defn delete-tree [p] (fs/delete-tree (str p)) nil)
(defn set-executable! [p] (fs/set-posix-file-permissions (str p) "rwxr-xr-x") p)
(defn read-text [p] (slurp (str p) :encoding "UTF-8"))
(defn write-text [p text]
  (when-let [d (parent p)] (create-dirs d))
  (spit (str p) (str text) :encoding "UTF-8")
  p)
(defn read-bytes [p] (fs/read-all-bytes (str p)))
(defn bytes->utf8 [bs] (String. ^bytes bs "UTF-8"))
(defn byte-length [bs] (alength ^bytes bs))
(defn bytes-equal? [a b] (Arrays/equals ^bytes a ^bytes b))

(defn- hex-bytes [^bytes bs] (str/join (map #(format "%02x" (bit-and % 0xff)) bs)))
(defn sha256-string [s] (digest/sha-256 (str s)))
(defn file-sha256 [p] (digest/sha-256 (fs/file (str p))))

(defn- update-str! [^MessageDigest h s] (.update h (.getBytes (str s) "UTF-8")))
(defn- update-nul! [^MessageDigest h] (.update h (byte-array [0])))

(defn digest-files [dir expected-files]
  (let [h (MessageDigest/getInstance "SHA-256")]
    (doseq [nm (sort (map file-name (list-dir dir)))]
      (when (or (not (contains? expected-files nm)) (not (regular-file? (path dir nm))))
        (throw (ex-info (str "unexpected Allure result entry: " nm) {:name nm})))
      (update-str! h nm) (update-nul! h)
      (.update h ^bytes (read-bytes (path dir nm))) (update-nul! h))
    (hex-bytes (.digest h))))

(defn- walk-tree-digest! [^MessageDigest h dir prefix]
  (doseq [nm (sort (map file-name (list-dir dir)))]
    (let [rel (str prefix "/" nm) f (path dir nm)]
      (case (lstat-kind f)
        :dir (walk-tree-digest! h f rel)
        :file (do (update-str! h rel) (update-nul! h)
                  (update-str! h (str (unix-mode f))) (update-nul! h)
                  (.update h ^bytes (read-bytes f)) (update-nul! h))
        (throw (ex-info (str "candidate has a symlink or special file: " rel) {:path rel}))))))

(defn tree-digest [root prefix]
  (let [h (MessageDigest/getInstance "SHA-256")]
    (walk-tree-digest! h root prefix)
    (hex-bytes (.digest h))))

(defn compact-json [v] (json/generate-string v))
(defn parse-json-native [s] (json/parse-string s))

(defn- single-json-value [xs]
  (cond
    (empty? xs) (throw (ex-info "unexpected end of input" {:json/detail "unexpected end of input"}))
    (> (count xs) 1) (throw (ex-info "trailing data" {:json/detail "trailing data"}))
    :else (first xs)))

(defn parse-json-strict [s]
  (try
    (single-json-value (doall (json/parsed-seq (StringReader. (str s)))))
    (catch Exception e
      (if (:json/detail (ex-data e))
        (throw e)
        (let [msg (or (ex-message e) (str e))]
          (throw (ex-info msg {:json/detail msg} e)))))))

(defn parse-cli-args [args spec]
  (let [alias-map (into {} (keep (fn [[k {:keys [short]}]] (when short [(keyword short) k])) spec))
        coerce-map (into {} (map (fn [[k {:keys [type]}]] [k (if (= type :boolean) :boolean :string)]) spec))
        res (cli/parse-args (vec (map str (or args []))) {:alias alias-map :coerce coerce-map})]
    {:opts (:opts res) :args (vec (:args res))}))

(defn exec-sync
  ([cmd-vec] (exec-sync cmd-vec {}))
  ([cmd-vec {:keys [dir env in]}]
   (let [opts (cond-> {:out :string :err :string}
                dir (assoc :dir (str dir))
                env (assoc :env env)
                in (assoc :in in))
         res @(p/process (vec cmd-vec) opts)]
     {:exit (:exit res) :out (:out res) :err (:err res)})))

(defn getenv
  ([] (into {} (System/getenv)))
  ([k] (System/getenv (str k))))

(defn out [s]
  (let [b (.getBytes (str s) "UTF-8")]
    (.write ^OutputStream System/out b 0 (alength b))
    (.flush ^OutputStream System/out)))

(defn err [s]
  (let [b (.getBytes (str s) "UTF-8")]
    (.write ^OutputStream System/err b 0 (alength b))
    (.flush ^OutputStream System/err)))

(defn exit! [code] (System/exit (int code)))
