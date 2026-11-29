(ns loyly.hjson
  "JSON + plumbing for loyly-clj (.cljc).

  Pretty write stays hand-rolled: checklist/score byte shape (@harness-012) and
  1-space indent are contracts default JSON serializers do not honour.
  JSON parsing delegates to cheshire.core (:clj) / JSON.parse (:cljs) via
  loyly.platform/parse-json-strict."
  (:require [clojure.string :as str]
            [loyly.platform :as plat]))

;; ---------------------------------------------------------------- writing

(defn- write-string [s]
  (plat/compact-json (str s)))

(defn- indent [n] (str/join (repeat n " ")))

(defn write
  "Render `v` as JSON text, one space of indent per level, no trailing newline."
  ([v] (write v 0))
  ([v level]
   (cond
     (nil? v)     "null"
     (true? v)    "true"
     (false? v)   "false"
     (string? v)  (write-string v)
     (keyword? v) (write-string (name v))
     (number? v)  (str v)
     (map? v)     (if (empty? v)
                    "{}"
                    (str "{\n"
                         (str/join ",\n"
                                   (for [[k val] v]
                                     (str (indent (inc level))
                                          (write-string (if (keyword? k) (name k) (str k)))
                                          ": "
                                          (write val (inc level)))))
                         "\n" (indent level) "}"))
     (sequential? v) (if (empty? v)
                       "[]"
                       (str "[\n"
                            (str/join ",\n"
                                      (for [x v]
                                        (str (indent (inc level)) (write x (inc level)))))
                            "\n" (indent level) "]"))
     :else (throw (ex-info (str "cannot render " (pr-str v) " as JSON") {})))))

;; ---------------------------------------------------------------- reading

(defn read-json
  "Parse JSON text strictly via cheshire.core (:clj) / JSON.parse (:cljs).
  Throws ex-info carrying :json/detail on malformed, empty, or trailing input."
  [s]
  (plat/parse-json-strict s))

(defn compact-json
  "Compact JSON preserving map key order."
  [v]
  (plat/compact-json v))

(defn detail
  "The parser's own words about a failure, for the one message that carries them."
  [e]
  (or (:json/detail (ex-data e)) (ex-message e)))

(defn type-name
  "The Python type names, which @harness-035 fixes as contract."
  [v]
  (cond (map? v) "dict" (string? v) "str" (nil? v) "NoneType"
        (or (true? v) (false? v)) "bool" (number? v) "int" :else "list"))

;; ---------------------------------------------------------------- plumbing

(defn rel
  "`f` as a path relative to `root`, with forward slashes."
  [root f]
  (plat/relativize root f))

(defn spec-files
  "Every docs/plan/[0-9]*/spec.feature under `root`, sorted by path as text."
  [root]
  (->> (plat/list-dir (plat/path root "docs" "plan"))
       (filter plat/directory?)
       (filter #(re-find #"^[0-9]" (plat/file-name %)))
       (map #(plat/path % "spec.feature"))
       (filter plat/regular-file?)
       (sort-by #(rel root %))))

(defn plan-dir [root] (plat/path root "docs" "plan"))

(defn out [s] (plat/out s))
(defn err [s] (plat/err s))

(defn refuse
  "A refusal: the message to stderr with one trailing newline, then exit 1."
  [msg]
  (err (str msg "\n"))
  (plat/exit! 1))

(defn spit-utf8
  "Write `text` to `f`, creating missing parent directories."
  [f text]
  (plat/write-text f text))

(defn ralign [s w]
  (let [s (str s)]
    (str (str/join (repeat (max 0 (- w (count s))) " ")) s)))
