(ns oracle-lib.cli
  (:require [babashka.fs :as fs]
            [babashka.process :as proc]
            [cheshire.core :as json]
            [clojure.string :as str])
  (:import [java.net URLDecoder]))

(def ^:private flag-specs
  {"--repo"             {:key :repo :arity 1}
   "--out-dir"          {:key :out-dir :arity 1}
   "--bundle"           {:key :out-dir :arity 1}
   "--record"           {:key :mode :arity 0 :val :record}
   "--generate"         {:key :mode :arity 0 :val :record}
   "--reproduce-stored" {:key :mode :arity 0 :val :reproduce}
   "--verify"           {:key :mode :arity 0 :val :verify}})

(defn- apply-flag [opts xs]
  (let [flag (first xs)
        spec (or (get flag-specs flag)
                 (throw (ex-info (str "Unknown option: " flag) {:arg flag})))]
    (if (zero? (:arity spec))
      [(assoc opts (:key spec) (:val spec)) (next xs)]
      [(assoc opts (:key spec) (second xs)) (nnext xs)])))

(defn parse-args [argv]
  (loop [xs (seq argv) opts {:mode :verify}]
    (if-not xs
      opts
      (let [[next-opts rest-xs] (apply-flag opts xs)]
        (recur rest-xs next-opts)))))

(defn- shell-quote [s]
  (str "'" (str/replace (str s) "'" "'\\''") "'"))

(defn run-cmd [cmd opts]
  (proc/shell (merge {:out :string :err :string :continue true} opts)
              (str/join " " (map shell-quote cmd))))

(defn run-lane-generate [repo out-dir]
  (run-cmd ["bb" (str (fs/path repo "plugins/docs-site/impl/generate.clj"))
            "--repo" (str repo) "--out" (str out-dir)]
           {:dir (str repo)}))

(defn read-if-exists [p]
  (when (fs/regular-file? p) (slurp (str p))))

(defn read-json-if-exists [p]
  (some-> (read-if-exists p) (json/parse-string true)))

(defn token-hex-set [repo]
  (let [doc (read-json-if-exists (fs/path repo "docs/plan/tokens.json"))]
    (->> (vals (:color doc))
         (keep #(some-> (get-in % [:$value :hex]) str/lower-case))
         set)))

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

(defn broken-local-links [bundle]
  (->> (fs/glob bundle "**.html")
       (sort-by str)
       (mapcat #(page-broken-links bundle %))
       vec))
