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

(declare write)

(defn- write-map [v level]
  (if (empty? v)
    "{}"
    (str "{\n"
         (str/join ",\n"
                   (for [[k val] v]
                     (str (indent (inc level))
                          (write-string (if (keyword? k) (name k) (str k)))
                          ": "
                          (write val (inc level)))))
         "\n" (indent level) "}")))

(defn- write-seq [v level]
  (if (empty? v)
    "[]"
    (str "[\n"
         (str/join ",\n" (for [x v] (str (indent (inc level)) (write x (inc level)))))
         "\n" (indent level) "]")))

(defn write
  "Render `v` as JSON text, one space of indent per level, no trailing newline."
  ([v] (write v 0))
  ([v level]
   (cond
     (nil? v)        "null"
     (boolean? v)    (if v "true" "false")
     (string? v)     (write-string v)
     (keyword? v)    (write-string (name v))
     (number? v)     (str v)
     (map? v)        (write-map v level)
     (sequential? v) (write-seq v level)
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

;; ---------------------------------------------------------------- plumbing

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
