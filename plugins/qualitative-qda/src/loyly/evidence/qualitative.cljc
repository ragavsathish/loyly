(ns loyly.evidence.qualitative
  "Pure dual-coder qualitative coding ICR & Local Practice Rules (1-6) gate (.cljc)."
  (:require [clojure.string :as str]))

(def SCHEMA "loyly.qualitative-icr.v1")
(def DEFAULT-MIN-KAPPA 0.61)

(defn- check!
  ([ok? msg] (check! ok? msg {}))
  ([ok? msg data] (when-not ok? (throw (ex-info msg data)))))

(defn- non-blank [v]
  (when (and (string? v) (not (str/blank? v))) (str/trim v)))

(defn- valid-kappa? [x]
  (and (number? x)
       #?(:clj (Double/isFinite (double x))
          :cljs (js/Number.isFinite x))
       (>= x -1.0)
       (<= x 1.0)))

(defn- validate-coders! [coder-a coder-b]
  (let [a (non-blank coder-a)
        b (non-blank coder-b)]
    (check! (and a b) "qualitative study requires non-blank coder_a and coder_b")
    (check! (not= (str/lower-case a) (str/lower-case b))
            (str "dual-coder independence violated: coder_a and coder_b must differ (" a ")")
            {:coder-a a :coder-b b})
    [a b]))

(defn- check-code-kappa [min-kappa entry]
  (check! (map? entry) "code ICR entry must be a map")
  (let [code (non-blank (or (get entry "code") (:code entry)))
        kappa (or (get entry "kappa") (:kappa entry))]
    (check! (some? code) "code ICR entry requires non-blank code")
    (check! (valid-kappa? kappa) (str "invalid kappa for " code ": " (pr-str kappa)) {:code code :kappa kappa})
    (when (< (double kappa) (double min-kappa))
      (array-map "code" code "kappa" (double kappa) "min_kappa" (double min-kappa)))))

(defn- check-claim-verdict [people-count entry]
  (check! (map? entry) "claim entry must be a map")
  (let [claim (non-blank (or (get entry "claim") (:claim entry)))
        verdict (str/lower-case (str (or (get entry "verdict") (:verdict entry) "")))
        author-authored? (boolean (if (contains? entry "author_authored")
                                    (get entry "author_authored")
                                    (get entry :author-authored true)))]
    (check! (some? claim) "claim entry requires non-blank claim id")
    (when (and (= 1 people-count) author-authored? (= "supported" verdict))
      (array-map "claim" claim
                 "reason" "single-operator author claim cannot be marked supported (Rule 3: use record only or no evidence)"))))

(defn evaluate-icr-gate
  "Evaluate dual-coder independence, per-code Cohen kappa floor, and Rule 1/3 single-operator claim discipline."
  [{:keys [study-id coder-a coder-b people-count excerpt-count codes claims min-kappa]
    :or {claims [] min-kappa DEFAULT-MIN-KAPPA}}]
  (check! (some? (non-blank study-id)) "qualitative study requires non-blank study-id")
  (let [[a b] (validate-coders! coder-a coder-b)]
    (check! (and (integer? people-count) (pos? people-count)) "people-count must be a positive integer")
    (check! (and (integer? excerpt-count) (pos? excerpt-count)) "excerpt-count must be a positive integer")
    (check! (and (vector? codes) (seq codes)) "codes must be a non-empty vector")
    (check! (valid-kappa? min-kappa) "min-kappa must be in [-1.0, 1.0]")
    (let [low-kappa (vec (keep #(check-code-kappa min-kappa %) codes))
          rule3-violations (vec (keep #(check-claim-verdict people-count %) claims))
          passed? (and (empty? low-kappa) (empty? rule3-violations))]
      (array-map
       "schema" SCHEMA
       "study_id" (non-blank study-id)
       "coder_a" a
       "coder_b" b
       "coders_independent" true
       "people_count" people-count
       "excerpt_count" excerpt-count
       "min_kappa" (double min-kappa)
       "codes_checked" (count codes)
       "passed" passed?
       "codes_below_kappa" low-kappa
       "rule3_violations" rule3-violations))))
