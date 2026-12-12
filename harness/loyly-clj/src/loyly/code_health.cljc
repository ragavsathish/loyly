(ns loyly.code-health
  "Pure post-build Code Health gate receipt evaluation and validation (.cljc)."
  (:require [clojure.string :as str]))

(def SCHEMA "loyly.code-health.v1")
(def DEFAULT-MIN-SCORE 9.0)

(def ^:private sha256-re #"^[0-9a-f]{64}$")
(def ^:private cycle-re #"^[0-9]{2}$")

(defn- check!
  ([ok? msg] (check! ok? msg {}))
  ([ok? msg data] (when-not ok? (throw (ex-info msg data)))))

(defn- field [m k]
  (if (contains? m k)
    (get m k)
    (get m (keyword (str/replace k "_" "-")))))

(defn- valid-score? [x]
  (and (number? x)
       #?(:clj (Double/isFinite (double x))
          :cljs (js/Number.isFinite x))
       (>= x 1.0)
       (<= x 10.0)))

(defn- normalize-file-entry [entry]
  (check! (map? entry) "code-health file entry must be a map")
  (let [p (field entry "path")
        score (field entry "score")
        findings (or (field entry "findings") [])]
    (check! (and (string? p) (not (str/blank? p)) (not (str/includes? p "..")))
            (str "invalid code-health file path: " (pr-str p)) {:path p})
    (check! (valid-score? score)
            (str "invalid code-health score for " p ": " (pr-str score)) {:path p :score score})
    (check! (vector? findings)
            (str "code-health findings must be a vector for " p) {:path p})
    (array-map "path" p
               "score" (double score)
               "findings" (vec findings))))

(defn evaluate-code-health
  "Evaluate per-file Code Health scores against min-score (default 9.0) and emit a loyly.code-health.v1 receipt."
  [{:keys [files min-score cycle candidate-sha256]
    :or {min-score DEFAULT-MIN-SCORE}}]
  (check! (and (vector? files) (seq files)) "code-health requires a non-empty files vector")
  (check! (valid-score? min-score) "code-health min-score must be between 1.0 and 10.0" {:min-score min-score})
  (when cycle
    (check! (and (string? cycle) (some? (re-matches cycle-re cycle)))
            "code-health cycle must be two digits" {:cycle cycle}))
  (when candidate-sha256
    (check! (and (string? candidate-sha256) (some? (re-matches sha256-re candidate-sha256)))
            "code-health candidate_sha256 must be 64 hex" {:candidate-sha256 candidate-sha256}))
  (let [norm (mapv normalize-file-entry files)
        floor (double min-score)
        below (vec (filter #(< (get % "score") floor) norm))
        min-observed (apply min (map #(get % "score") norm))]
    (cond-> (array-map
             "schema" SCHEMA
             "min_score" floor
             "passed" (empty? below)
             "files_checked" (count norm)
             "passed_count" (- (count norm) (count below))
             "min_observed" min-observed
             "below_floor" (mapv #(array-map "path" (get % "path") "score" (get % "score")) below)
             "files" norm)
      cycle (assoc "cycle" cycle)
      candidate-sha256 (assoc "candidate_sha256" candidate-sha256))))

(defn validate-code-health-receipt
  "Validate an existing loyly.code-health.v1 receipt map and return it."
  [receipt]
  (check! (map? receipt) "code-health receipt must be a map")
  (check! (= SCHEMA (get receipt "schema"))
          (str "code-health receipt schema must be " SCHEMA) {:schema (get receipt "schema")})
  (let [recomputed (evaluate-code-health
                    {:files (get receipt "files")
                     :min-score (get receipt "min_score")
                     :cycle (get receipt "cycle")
                     :candidate-sha256 (get receipt "candidate_sha256")})]
    (check! (= (get receipt "passed") (get recomputed "passed"))
            "code-health receipt passed flag disagrees with file scores")
    (check! (= (get receipt "below_floor") (get recomputed "below_floor"))
            "code-health receipt below_floor disagrees with file scores")
    receipt))
