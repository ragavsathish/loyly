(ns gate-checks.support
  (:require [babashka.fs :as fs]
            [babashka.process :as proc]
            [cheshire.core :as json]
            [clojure.string :as str])
  (:import [java.net URLDecoder]
           [java.security MessageDigest]))

(def site-pages
  ["index.html" "adopt.html" "architecture.html" "cycles.html"
   "plugins.html" "method.html" "from-prototype.html"])

(def ^:private flag-specs
  {"--repo" {:key :repo :arity 1}})

(defn- apply-flag [opts xs]
  (let [flag (first xs)
        spec (or (get flag-specs flag)
                 (throw (ex-info (str "Unknown option: " flag) {:arg flag})))]
    [(assoc opts (:key spec) (second xs)) (nnext xs)]))

(defn parse-args [argv]
  (loop [xs (seq argv) opts {}]
    (if-not xs
      opts
      (let [[next-opts rest-xs] (apply-flag opts xs)]
        (recur rest-xs next-opts)))))

(defn sha256-file [path]
  (let [md (MessageDigest/getInstance "SHA-256")]
    (.update md (fs/read-all-bytes path))
    (apply str (map #(format "%02x" (bit-and % 0xff)) (.digest md)))))

(defn- shell-quote [s]
  (str "'" (str/replace (str s) "'" "'\\''") "'"))

(defn run-cmd [cmd opts]
  (proc/shell (merge {:out :string :err :string :continue true} opts)
              (str/join " " (map shell-quote cmd))))

(defn run-generator
  ([repo out-dir] (run-generator repo out-dir nil))
  ([repo out-dir allure-dir]
   (let [gen (str (fs/path repo "plugins/docs-site/impl/generate.clj"))
         args (cond-> ["bb" gen "--repo" (str repo) "--out" (str out-dir)]
                allure-dir (into ["--allure-dir" (str allure-dir)]))]
     (if-not (fs/regular-file? gen)
       {:exit 127 :out "" :err (str "missing generator: " gen)}
       (run-cmd args {:dir (str repo)})))))

(defn read-file [base rel]
  (slurp (str (fs/path base rel))))

(defn read-json [path]
  (json/parse-string (slurp (str path)) true))

(defn count-feature-scenarios [feature-path]
  (count (re-seq #"(?m)^\s*Scenario(?: Outline)?:" (slurp (str feature-path)))))

(defn count-cycle-scenarios [repo]
  (+ (count-feature-scenarios (fs/path repo "harness/specs/cycle.spec.feature"))
     (count-feature-scenarios (fs/path repo "harness/project/loyly/cycle.spec.feature"))))

(defn load-plugins [repo]
  (->> (fs/glob (fs/path repo "plugins") "*/plugin.json")
       (sort-by str)
       (mapv read-json)))

(defn- summarize-cycle-dir [d]
  (let [items (:items (read-json (fs/path d "scores.json")))
        passed (count (filter #(= "pass" (:verdict %)) items))]
    {:cycle (fs/file-name d) :total (count items) :passed passed :failed (- (count items) passed)}))

(defn load-repo-cycles [repo]
  (->> (fs/list-dir (fs/path repo "harness/cycles"))
       (filter #(and (fs/directory? %) (fs/regular-file? (fs/path % "scores.json"))))
       (sort-by fs/file-name)
       (mapv summarize-cycle-dir)))

(defn token-hex-set [tokens-path]
  (->> (vals (:color (read-json tokens-path)))
       (keep #(some-> (get-in % [:$value :hex]) str/lower-case))
       set))

(defn all-site-html [out-dir]
  (str/join "\n" (map #(read-file out-dir %) site-pages)))

(def ^:private external-prefixes ["http://" "https://" "#" "mailto:" "data:" "${"])

(defn- local-ref? [raw-val]
  (not (some #(str/starts-with? raw-val %) external-prefixes)))

(defn- broken-ref [bundle hf raw-val]
  (let [clean (-> raw-val (str/split #"[#?]" 2) first)
        target (fs/normalize (fs/path (fs/parent hf) (URLDecoder/decode clean "UTF-8")))]
    (when (and (not (str/blank? clean)) (not (fs/exists? target)))
      {:page (str (fs/relativize bundle hf)) :ref raw-val})))

(defn- page-broken-links [bundle hf]
  (->> (re-seq #"(href|src)=\"([^\"]+)\"" (slurp (str hf)))
       (map #(nth % 2))
       (filter local-ref?)
       (keep #(broken-ref bundle hf %))))

(defn check-local-links [bundle-dir]
  (->> (fs/glob bundle-dir "**.html")
       (sort-by str)
       (mapcat #(page-broken-links bundle-dir %))
       vec))

(defn esc-html [s]
  (-> (str s)
      (str/replace "&" "&amp;")
      (str/replace "<" "&lt;")
      (str/replace ">" "&gt;")
      (str/replace "\"" "&quot;")))

(defn unescape-apos [s]
  (-> (str s) (str/replace "&#39;" "'") (str/replace "&apos;" "'")))

(defn require-true! [pred msg data]
  (when-not pred (throw (ex-info msg data))))

(defn require-contains! [haystack needle msg]
  (require-true! (str/includes? haystack needle) msg {:needle needle}))

(defn require-all-contains! [haystack needles prefix]
  (doseq [n needles]
    (require-contains! haystack n (str prefix n))))

(defn list-matching-files [dir pred]
  (->> (fs/list-dir dir) (map fs/file-name) (filter pred) sort vec))
