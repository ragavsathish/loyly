(ns loyly.posterior
  "Hierarchical Bayesian posterior over clean-room cycle evidence (.clj).

   Implements the generative model from docs/wow/posterior.md (Carpenter et al.
   hierarchical Dawid-Skene + IRT 3PL reduction):
     - C4 plate hierarchy: mu -> alpha_c -> beta_k -> nu_i
     - Two failure causes: spec gap g_i ~ Bern(pi) vs builder draw delta_t
       z_it ~ Bern((1 - g_i)*sigmoid(beta_{k(i)} + nu_i + delta_t) + g_i*rho)
     - Reporter reliability (s, f) with s > f by construction:
       f ~ Beta(1, 9), eta ~ Normal(4.4, 1), logit(s) = logit(f) + softplus(eta)
     - Unreached verdict === v = 0 (INV-6)
     - Instrument truth omega ~ Beta(50, 1) updated by oracle goldens o_n

   Exact marginalization over z_it and g_i + deterministic seeded adaptive
   Metropolis-within-Gibbs MCMC in pure Clojure/Babashka (zero external deps),
   with --export-data for the matching NumPyro/NUTS script."
  (:require [babashka.fs :as fs]
            [cheshire.core :as json]
            [clojure.string :as str])
  (:import [java.util Random]))

(defn- sigmoid ^double [^double x]
  (cond
    (>= x 35.0) 1.0
    (<= x -35.0) 0.0
    :else (/ 1.0 (+ 1.0 (Math/exp (- x))))))

(defn- logit ^double [^double p]
  (let [pc (min (- 1.0 1.0e-9) (max 1.0e-9 p))]
    (Math/log (/ pc (- 1.0 pc)))))

(defn- softplus ^double [^double x]
  (if (> x 30.0) x (Math/log1p (Math/exp x))))

(defn- log-sum-exp ^double [^double a ^double b]
  (let [m (Math/max a b)]
    (if (Double/isInfinite m)
      m
      (+ m (Math/log (+ (Math/exp (- a m)) (Math/exp (- b m))))))))

(defn- log-normal ^double [^double x ^double mu ^double sd]
  (let [z (/ (- x mu) sd)]
    (- (* -0.5 z z) (Math/log sd))))

(defn- log-half-normal ^double [^double x ^double sd]
  (if (<= x 0.0)
    Double/NEGATIVE_INFINITY
    (log-normal x 0.0 sd)))

(defn- log-beta ^double [^double p ^double a ^double b]
  (if (or (<= p 0.0) (>= p 1.0))
    Double/NEGATIVE_INFINITY
    (+ (* (- a 1.0) (Math/log p))
       (* (- b 1.0) (Math/log (- 1.0 p))))))

(defn- log-bern ^double [^double p ^long y]
  (let [pc (min (- 1.0 1.0e-12) (max 1.0e-12 p))]
    (if (= y 1) (Math/log pc) (Math/log (- 1.0 pc)))))

(defn- mean-d [xs]
  (if (seq xs) (/ (reduce + 0.0 xs) (double (count xs))) 0.0))

(defn- sd-d [xs]
  (let [n (count xs)]
    (if (< n 2)
      0.0
      (let [m (mean-d xs)
            ss (reduce (fn [^double acc ^double x]
                         (let [d (- x m)] (+ acc (* d d))))
                       0.0 xs)]
        (Math/sqrt (/ ss (double (dec n))))))))

(defn- quantile-d [xs ^double q]
  (let [s (vec (sort xs))
        n (count s)]
    (if (zero? n)
      0.0
      (nth s (min (dec n) (max 0 (int (Math/floor (* q (dec n))))))))))

(defn- round4 ^double [^double x]
  (/ (Math/round (* x 10000.0)) 10000.0))

(defn- load-model-plates [model-path]
  (when (and model-path (fs/regular-file? model-path))
    (json/parse-string (slurp (str model-path)))))

(defn- infer-plate-maps [item-ids model]
  (if model
    (let [containers (vec (get model "containers"))
          c-names (mapv #(get % "id") containers)
          comps (vec (for [[ci c] (map-indexed vector containers)
                           comp (get c "components")]
                       (assoc comp :c-idx ci :c-id (get c "id"))))
          k-names (mapv #(get % "id") comps)
          c-of-k (mapv :c-idx comps)
          nondet (set (mapcat #(get % "nondeterministic_items") comps))
          k-of-i (mapv (fn [iid]
                         (or (first (for [[ki comp] (map-indexed vector comps)
                                          :let [pfx (get comp "item_prefix")]
                                          :when (and pfx (str/starts-with? iid pfx))]
                                      ki))
                             0))
                       item-ids)]
      {:containers c-names
       :components k-names
       :c-of-k c-of-k
       :k-of-i k-of-i
       :nondet-items nondet})
    (let [prefixes (vec (sort (distinct (map #(first (str/split % #"-")) item-ids))))
          p-idx (into {} (map-indexed (fn [idx p] [p idx]) prefixes))]
      {:containers ["app"]
       :components (mapv #(str "slice-" %) prefixes)
       :c-of-k (vec (repeat (count prefixes) 0))
       :k-of-i (mapv #(get p-idx (first (str/split % #"-")) 0) item-ids)
       :nondet-items #{}})))

(defn- normalize-goldens [m]
  (when (map? m)
    (into {}
          (for [[k v] m
                :when (map? v)]
            [(name k)
             {:a (double (or (:a v) (get v "a") 9.0))
              :b (double (or (:b v) (get v "b") 1.0))
              :c (double (or (:c v) (get v "c") 1.0))
              :d (double (or (:d v) (get v "d") 9.0))}]))))

(defn- normalize-anchors [m]
  (when (map? m)
    (reduce-kv
     (fn [acc k v]
       (cond
         (vector? k) (assoc acc [(str (first k)) (str (second k))] (if (pos? (double v)) 1.0 0.0))
         (map? v) (reduce-kv (fn [a2 cyc z]
                               (assoc a2 [(name k) (name cyc)] (if (pos? (double z)) 1.0 0.0)))
                             acc v)
         :else (assoc acc (name k) (if (pos? (double v)) 1.0 0.0))))
     {} m)))

(defn- load-optional-json [p]
  (when (and p (fs/regular-file? p))
    (json/parse-string (slurp (str p)))))

(defn- extract-allure-tool-obs
  "Scan optional Allure *-result.json directories for cycle `t` and deduplicate
   repeated runs of the same (item, tool, cycle) into one observation (fail-closed)."
  [dirs i-index ti]
  (let [files (for [d dirs
                    :when (and d (fs/directory? d))
                    f (file-seq (fs/file d))
                    :when (and (.isFile ^java.io.File f)
                               (str/ends-with? (.getName ^java.io.File f) "-result.json"))]
                f)
        grouped
        (reduce
         (fn [acc f]
           (try
             (let [doc (json/parse-string (slurp (str f)))
                   labels (get doc "labels")
                   tool (some #(when (= "tool" (get % "name")) (get % "value")) labels)
                   tags (keep #(when (= "tag" (get % "name")) (get % "value")) labels)
                   status (str/lower-case (str (get doc "status")))
                   pass? (= "passed" status)]
               (if (and tool (seq tags))
                 (reduce
                  (fn [a2 tag]
                    (let [iid (if (str/starts-with? tag "@item-")
                                (subs tag 6)
                                (if (str/starts-with? tag "@") (subs tag 1) tag))]
                      (if-let [i (get i-index iid)]
                        (update a2 [i tool ti] (fn [prev]
                                                 (if prev
                                                   {:pass? (and (:pass? prev) pass?)
                                                    :runs (inc (:runs prev))}
                                                   {:pass? pass? :runs 1})))
                        a2)))
                  acc tags)
                 acc))
             (catch Exception _ acc)))
         {} files)]
    (for [[[i tool t] {:keys [pass? runs]}] grouped]
      {:i i :tool tool :t t :r (if pass? 1 0) :runs runs})))

(defn load-cycle-dataset
  "Read filed cycles under `cycles-dir` into the index arrays used by both the
   Clojure posterior sampler and external MCMC backends. Optionally layers
   Allure tool results (deduplicated 1 obs per item/tool/cycle), deterministic
   item anchors, and judge golden counts."
  [{:keys [cycles-dir model-path results-dir det-anchors judge-goldens
           oracle-pass oracle-total]
    :or {oracle-pass 114 oracle-total 114}}]
  (let [dirs (->> (fs/list-dir cycles-dir)
                  (filter fs/directory?)
                  (filter #(fs/regular-file? (fs/path % "scores.json")))
                  (sort-by fs/file-name))
        cycles (mapv (fn [d]
                       (let [cc (fs/file-name d)
                             scores (json/parse-string (slurp (str (fs/path d "scores.json"))))
                             oci-f (fs/path d "oci.json")
                             oci (when (fs/regular-file? oci-f)
                                   (json/parse-string (slurp (str oci-f))))]
                         {:cycle cc
                          :dir d
                          :items (get scores "items")
                          :oci oci
                          :grader (or (get-in oci ["models" "grader"])
                                      (get oci "driver")
                                      "default-grader")}))
                     dirs)
        _ (when (empty? cycles)
            (throw (ex-info (str "no scored cycles found in " cycles-dir) {:cycles-dir cycles-dir})))
        item-ids (vec (sort (distinct (for [c cycles
                                            it (:items c)]
                                        (get it "id")))))
        i-index (into {} (map-indexed (fn [idx id] [id idx]) item-ids))
        grader-ids (vec (sort (distinct (map :grader cycles))))
        g-index (into {} (map-indexed (fn [idx gid] [gid idx]) grader-ids))
        model (load-model-plates model-path)
        plates (infer-plate-maps item-ids model)
        nondet (:nondet-items plates)
        obs (vec (for [[ti c] (map-indexed vector cycles)
                       it (:items c)
                       :let [iid (get it "id")
                             ev (str (get it "evidence"))
                             unreached? (str/starts-with? (str/lower-case (str/trim ev)) "not reached:")
                             verdict (if (and (= "pass" (get it "verdict")) (not unreached?)) 1 0)]]
                   {:i (get i-index iid)
                    :t ti
                    :g (get g-index (:grader c))
                    :v verdict
                    :unreached? unreached?}))
        ;; Layered Allure tool observations (1 obs per item/tool/cycle)
        raw-tool-obs (vec (mapcat (fn [[ti c]]
                                    (let [scan-dirs (cond-> [(fs/path (:dir c) "results")
                                                             (fs/path (:dir c) "allure-results")]
                                                      results-dir (conj (fs/path results-dir (:cycle c))))]
                                      (extract-allure-tool-obs scan-dirs i-index ti)))
                                  (map-indexed vector cycles)))
        tool-ids (vec (sort (distinct (map :tool raw-tool-obs))))
        j-index (into {} (map-indexed (fn [idx tid] [tid idx]) tool-ids))
        tool-obs (mapv (fn [o]
                         (-> o (assoc :j (get j-index (:tool o))) (dissoc :tool)))
                       raw-tool-obs)
        ;; Deterministic anchors (non-nondeterministic items only)
        file-anchors (normalize-anchors (load-optional-json (fs/path cycles-dir "anchors.json")))
        merged-anchors (merge file-anchors (normalize-anchors det-anchors))
        anchor-map (into {}
                         (for [[ti c] (map-indexed vector cycles)
                               [i iid] (map-indexed vector item-ids)
                               :when (not (contains? nondet iid))
                               :let [z (or (get merged-anchors [iid (:cycle c)])
                                           (get merged-anchors iid))]
                               :when (some? z)]
                           [[i ti] (double z)]))
        ;; Optional judge golden anchors (a, b for sensitivity; c, d for false-pass)
        file-goldens (normalize-goldens (load-optional-json (fs/path cycles-dir "judge-goldens.json")))
        merged-goldens (merge file-goldens (normalize-goldens judge-goldens))
        grader-goldens (mapv #(get merged-goldens %) grader-ids)]
    {:cycles (mapv :cycle cycles)
     :item-ids item-ids
     :grader-ids grader-ids
     :tool-ids tool-ids
     :containers (:containers plates)
     :components (:components plates)
     :c-of-k (:c-of-k plates)
     :k-of-i (:k-of-i plates)
     :nondet-items nondet
     :obs obs
     :tool-obs tool-obs
     :anchor-map anchor-map
     :grader-goldens grader-goldens
     :oracle-pass oracle-pass
     :oracle-total oracle-total}))

(defn- reporter-s ^double [^double f ^double eta]
  (sigmoid (+ (logit f) (softplus eta))))

(defn- grader-s-vec [st grader-goldens]
  (mapv (fn [g f e sa]
          (if (nth grader-goldens g) sa (reporter-s f e)))
        (range (count (:f-g st)))
        (:f-g st)
        (:eta-g st)
        (:s-anchor st)))

(defn- item-log-liks
  "Compute [ll-no-gap ll-gap] for item i across grader verdicts and layered tool results."
  [i obs-by-i tool-by-i anchor-map ^double beta-k ^double nu-i deltas s-gs f-gs s-js f-js ^double rho]
  (let [[ll0 ll1]
        (loop [xs obs-by-i ll0 0.0 ll1 0.0]
          (if-let [{:keys [t g v]} (first xs)]
            (let [sg ^double (nth s-gs g)
                  fg ^double (nth f-gs g)]
              (if-let [z-det (get anchor-map [i t])]
                (let [z ^double z-det
                      p (+ (* z sg) (* (- 1.0 z) fg))
                      ll (log-bern p v)]
                  (recur (next xs) (+ ll0 ll) (+ ll1 ll)))
                (let [th (sigmoid (+ beta-k nu-i ^double (nth deltas t)))
                      p0 (+ (* th sg) (* (- 1.0 th) fg))
                      p1 (+ (* rho sg) (* (- 1.0 rho) fg))]
                  (recur (next xs) (+ ll0 (log-bern p0 v)) (+ ll1 (log-bern p1 v))))))
            [ll0 ll1]))]
    (loop [xs tool-by-i ll0 ll0 ll1 ll1]
      (if-let [{:keys [t j r]} (first xs)]
        (let [sj ^double (nth s-js j)
              fj ^double (nth f-js j)]
          (if-let [z-det (get anchor-map [i t])]
            (let [z ^double z-det
                  p (+ (* z sj) (* (- 1.0 z) fj))
                  ll (log-bern p r)]
              (recur (next xs) (+ ll0 ll) (+ ll1 ll)))
            (let [th (sigmoid (+ beta-k nu-i ^double (nth deltas t)))
                  p0 (+ (* th sj) (* (- 1.0 th) fj))
                  p1 (+ (* rho sj) (* (- 1.0 rho) fj))]
              (recur (next xs) (+ ll0 (log-bern p0 r)) (+ ll1 (log-bern p1 r))))))
        [ll0 ll1]))))

(defn- total-log-posterior
  [state obs-by-item tool-by-item anchor-map grader-goldens k-of-i c-of-k ^double rho]
  (let [{:keys [mu sC sK sI sT pi alpha beta nu delta f-g eta-g s-anchor f-j eta-j]} state
        log-pi (Math/log (max 1.0e-12 pi))
        log-1m-pi (Math/log (max 1.0e-12 (- 1.0 pi)))
        s-gs (grader-s-vec state grader-goldens)
        s-js (mapv reporter-s f-j eta-j)
        lp-graders
        (reduce
         (fn [^double acc g]
           (if-let [{:keys [a b c d]} (nth grader-goldens g)]
             (+ acc (log-beta (nth s-anchor g) a b) (log-beta (nth f-g g) c d))
             (+ acc (log-beta (nth f-g g) 1.0 9.0) (log-normal (nth eta-g g) 4.4 1.0))))
         0.0 (range (count f-g)))
        lp-tools
        (reduce
         (fn [^double acc j]
           (+ acc (log-beta (nth f-j j) 1.0 9.0) (log-normal (nth eta-j j) 4.4 1.0)))
         0.0 (range (count f-j)))
        lp-priors
        (+ (log-normal mu 0.0 1.5)
           (log-half-normal sC 1.0)
           (log-half-normal sK 1.0)
           (log-half-normal sI 1.0)
           (log-half-normal sT 1.0)
           (log-beta pi 1.0 4.0)
           (reduce + 0.0 (map #(log-normal % mu sC) alpha))
           (reduce + 0.0 (map-indexed (fn [k bk] (log-normal bk (nth alpha (nth c-of-k k)) sK)) beta))
           (reduce + 0.0 (map #(log-normal % 0.0 sI) nu))
           (reduce + 0.0 (map #(log-normal % 0.0 sT) delta))
           lp-graders
           lp-tools)
        lp-obs
        (reduce
         (fn [^double acc i]
           (let [[^double ll0 ^double ll1]
                 (item-log-liks i (nth obs-by-item i) (nth tool-by-item i) anchor-map
                                (nth beta (nth k-of-i i)) (nth nu i)
                                delta s-gs f-g s-js f-j rho)]
             (+ acc (log-sum-exp (+ log-1m-pi ll0) (+ log-pi ll1)))))
         0.0
         (range (count k-of-i)))]
    (+ lp-priors lp-obs)))

(defn- mh-step [rng state lp propose-fn log-post-fn]
  (let [[cand log-hastings] (propose-fn rng state)
        cand-lp (log-post-fn cand)]
    (if (and (Double/isFinite cand-lp)
             (< (Math/log (.nextDouble ^Random rng)) (+ (- cand-lp lp) log-hastings)))
      [cand cand-lp]
      [state lp])))

(defn- propose-normal [path ^double step]
  (fn [^Random rng st]
    [(update-in st path #(+ ^double % (* step (.nextGaussian rng)))) 0.0]))

(defn- propose-pos [path ^double step]
  (fn [^Random rng st]
    (let [cur ^double (get-in st path)
          prop (* cur (Math/exp (* step (.nextGaussian rng))))]
      [(assoc-in st path prop) (Math/log (/ prop cur))])))

(defn- propose-unit [path ^double step]
  (fn [^Random rng st]
    (let [cur ^double (get-in st path)
          z (+ (logit cur) (* step (.nextGaussian rng)))
          prop (sigmoid z)
          j-cur (* cur (- 1.0 cur))
          j-prop (* prop (- 1.0 prop))]
      [(assoc-in st path prop) (Math/log (/ (max 1.0e-12 j-prop) (max 1.0e-12 j-cur)))])))

(defn- compute-ppc
  "Posterior Predictive Check (Carpenter et al. 2405.19521): replicate observed
   verdicts from posterior draws and verify calibration."
  [post g-probs obs cycles k-of-i anchor-map grader-goldens ^double rho ^long seed]
  (let [rng (Random. (+ seed 7919))
        n-obs (double (count obs))
        obs-rate (if (pos? n-obs) (/ (double (count (filter #(= 1 (:v %)) obs))) n-obs) 0.0)
        T (count cycles)
        obs-by-t (vec (for [t (range T)] (vec (filter #(= t (:t %)) obs))))
        n-draws (count post)
        rep-rates (double-array n-draws)
        cyc-pred-sums (double-array T)]
    (doseq [di (range n-draws)
            :let [st (nth post di)
                  gp (nth g-probs di)
                  s-gs (grader-s-vec st grader-goldens)
                  f-gs (:f-g st)
                  beta (:beta st)
                  nu (:nu st)
                  delta (:delta st)]]
      (let [t-hits (int-array T)
            total-hits
            (reduce
             (fn [^long acc {:keys [i t g]}]
               (let [pz (if-let [z (get anchor-map [i t])]
                          (double z)
                          (let [th (sigmoid (+ ^double (nth beta (nth k-of-i i))
                                               ^double (nth nu i)
                                               ^double (nth delta t)))
                                pgi ^double (nth gp i)]
                            (+ (* (- 1.0 pgi) th) (* pgi rho))))
                     sg ^double (nth s-gs g)
                     fg ^double (nth f-gs g)
                     p-obs (+ (* pz sg) (* (- 1.0 pz) fg))
                     hit (if (< (.nextDouble rng) p-obs) 1 0)]
                 (when (= 1 hit) (aset t-hits t (inc (aget t-hits t))))
                 (+ acc hit)))
             0 obs)]
        (aset rep-rates di (if (pos? n-obs) (/ (double total-hits) n-obs) 0.0))
        (dotimes [t T]
          (let [cnt (count (nth obs-by-t t))]
            (when (pos? cnt)
              (aset cyc-pred-sums t (+ (aget cyc-pred-sums t) (/ (double (aget t-hits t)) (double cnt)))))))))
    (let [rr (vec rep-rates)
          pred-mean (mean-d rr)
          bayesian-p (if (seq rr) (mean-d (map #(if (>= ^double % obs-rate) 1.0 0.0) rr)) 0.5)
          by-cycle (vec (for [t (range T)
                              :let [t-obs (nth obs-by-t t)
                                    cnt (count t-obs)
                                    o-r (if (pos? cnt) (/ (double (count (filter #(= 1 (:v %)) t-obs))) (double cnt)) 0.0)
                                    p-r (if (pos? n-draws) (/ (aget cyc-pred-sums t) (double n-draws)) 0.0)
                                    err (Math/abs (- o-r p-r))]]
                          {:cycle (nth cycles t)
                           :observed (round4 o-r)
                           :predicted (round4 p-r)
                           :abs_err (round4 err)}))
          max-err (if (seq by-cycle) (apply max (map :abs_err by-cycle)) 0.0)
          ppc-ok (and (>= bayesian-p 0.05) (<= bayesian-p 0.95) (<= max-err 0.20))]
      {:observed_pass_rate (round4 obs-rate)
       :predicted_pass_rate (round4 pred-mean)
       :predicted_p05 (round4 (quantile-d rr 0.05))
       :predicted_p95 (round4 (quantile-d rr 0.95))
       :bayesian_p (round4 bayesian-p)
       :max_cycle_abs_err (round4 max-err)
       :ppc_ok ppc-ok
       :by_cycle by-cycle})))

(defn ess-1d
  "Geyer initial-positive-sequence effective sample size (ESS / n_eff) for a 1D chain."
  [xs]
  (let [v (vec xs)
        n (count v)]
    (if (< n 4)
      (double n)
      (let [m (mean-d v)
            var0 (/ (reduce (fn [^double acc ^double x]
                              (let [d (- x m)] (+ acc (* d d))))
                            0.0 v)
                    (double n))]
        (if (<= var0 1.0e-15)
          (double n)
          (let [max-lag (min (dec n) (int (/ n 2)))
                autocorr (fn [^long lag]
                           (let [lim (- n lag)]
                             (loop [i 0 acc 0.0]
                               (if (>= i lim)
                                 (/ acc (* (double n) var0))
                                 (recur (inc i)
                                        (+ acc (* (- (double (nth v i)) m)
                                                  (- (double (nth v (+ i lag))) m))))))))
                rho-sum (loop [k 1 sum 0.0]
                          (if (> (+ k 1) max-lag)
                            sum
                            (let [pair (+ (double (autocorr k))
                                          (double (autocorr (inc k))))]
                              (if (<= pair 0.0)
                                sum
                                (recur (+ k 2) (+ sum pair))))))
                tau (max 1.0 (+ 1.0 (* 2.0 rho-sum)))]
            (round4 (min (double n) (max 1.0 (/ (double n) tau))))))))))

(defn split-r-hat
  "Split-chain Gelman-Rubin R-hat diagnostic by halving a post-warmup chain."
  [xs]
  (let [v (vec xs)
        n (count v)
        half (quot n 2)]
    (if (< half 4)
      1.0
      (let [c1 (subvec v 0 half)
            c2 (subvec v half (* 2 half))
            m1 (mean-d c1)
            m2 (mean-d c2)
            v1 (let [s (sd-d c1)] (* s s))
            v2 (let [s (sd-d c2)] (* s s))
            w (* 0.5 (+ v1 v2))
            b (* (double half) 0.5 (let [dm (- m1 m2)] (* dm dm)))]
        (if (<= w 1.0e-15)
          1.0
          (let [var-hat (+ (* (/ (double (dec half)) (double half)) w)
                           (/ b (double half)))]
            (round4 (Math/sqrt (max 1.0 (/ var-hat w))))))))))

(defn- compute-diagnostics [post G]
  (let [mu-xs (mapv :mu post)
        pi-xs (mapv :pi post)
        ess-mu (ess-1d mu-xs)
        ess-pi (ess-1d pi-xs)
        rhat-mu (split-r-hat mu-xs)
        rhat-pi (split-r-hat pi-xs)
        grader-f-ess (for [g (range G)]
                       (ess-1d (mapv #(nth (:f-g %) g) post)))
        min-f-ess (if (seq grader-f-ess) (apply min grader-f-ess) (double (count post)))
        min-ess (min ess-mu ess-pi min-f-ess)
        max-rhat (max rhat-mu rhat-pi)]
    {:ess_mu ess-mu
     :ess_pi ess-pi
     :ess_min_grader_f (round4 min-f-ess)
     :ess_min (round4 min-ess)
     :split_rhat_mu rhat-mu
     :split_rhat_pi rhat-pi
     :max_split_rhat (round4 max-rhat)
     :diagnostics_ok (and (>= min-ess 20.0) (<= max-rhat 1.15))}))

(defn fit-posterior
  "Run deterministic seeded Metropolis-within-Gibbs MCMC for the hierarchical
   Bayesian harness model and return all 6 operator query summaries + PPC & MCMC diagnostics."
  [dataset & {:keys [seed warmup samples rho]
              :or {seed 0 warmup 350 samples 650 rho 0.05}}]
  (let [{:keys [cycles item-ids grader-ids tool-ids containers components c-of-k k-of-i
                obs tool-obs anchor-map grader-goldens oracle-pass oracle-total]} dataset
        tool-ids (or tool-ids [])
        tool-obs (or tool-obs [])
        anchor-map (or anchor-map {})
        grader-goldens (or grader-goldens (vec (repeat (count grader-ids) nil)))
        C (count containers)
        K (count components)
        I (count item-ids)
        T (count cycles)
        G (count grader-ids)
        J (count tool-ids)
        obs-by-item (vec (for [i (range I)] (vec (filter #(= i (:i %)) obs))))
        tool-by-item (vec (for [i (range I)] (vec (filter #(= i (:i %)) tool-obs))))
        rng (Random. (long seed))
        init {:mu 1.0 :sC 0.5 :sK 0.6 :sI 0.8 :sT 0.6 :pi 0.15
              :alpha (vec (repeat C 1.0))
              :beta (vec (repeat K 1.0))
              :nu (vec (repeat I 0.0))
              :delta (vec (repeat T 0.0))
              :f-g (mapv (fn [g]
                           (if-let [{:keys [c d]} (nth grader-goldens g)]
                             (/ c (+ c d))
                             0.08))
                         (range G))
              :eta-g (vec (repeat G 4.4))
              :s-anchor (mapv (fn [g]
                                (if-let [{:keys [a b]} (nth grader-goldens g)]
                                  (/ a (+ a b))
                                  0.92))
                              (range G))
              :f-j (vec (repeat J 0.08))
              :eta-j (vec (repeat J 4.4))}
        lp-fn #(total-log-posterior % obs-by-item tool-by-item anchor-map grader-goldens k-of-i c-of-k rho)
        propose-joint-all (fn [^Random r st]
                            (let [d (* 0.45 (.nextGaussian r))]
                              [(-> st
                                   (update :mu + d)
                                   (update :alpha #(mapv (fn [x] (+ x d)) %))
                                   (update :beta #(mapv (fn [x] (+ x d)) %)))
                               0.0]))
        propose-joint-top (fn [^Random r st]
                            (let [d (* 0.55 (.nextGaussian r))]
                              [(-> st
                                   (update :mu + d)
                                   (update :alpha #(mapv (fn [x] (+ x d)) %)))
                               0.0]))
        proposals (vec (concat
                        [propose-joint-all
                         propose-joint-top
                         (propose-normal [:mu] 0.55)
                         (propose-pos [:sC] 0.25)
                         (propose-pos [:sK] 0.25)
                         (propose-pos [:sI] 0.25)
                         (propose-pos [:sT] 0.25)
                         (propose-unit [:pi] 0.55)]
                        (for [c (range C)] (propose-normal [:alpha c] 0.45))
                        (for [k (range K)] (propose-normal [:beta k] 0.40))
                        (for [i (range I)] (propose-normal [:nu i] 0.45))
                        (for [t (range T)] (propose-normal [:delta t] 0.35))
                        (for [g (range G)] (propose-unit [:f-g g] 0.30))
                        (for [g (range G)]
                          (if (nth grader-goldens g)
                            (propose-unit [:s-anchor g] 0.25)
                            (propose-normal [:eta-g g] 0.35)))
                        (for [j (range J)] (propose-unit [:f-j j] 0.30))
                        (for [j (range J)] (propose-normal [:eta-j j] 0.35))))
        draws (transient [])]
    (loop [iter 0
           st init
           lp (lp-fn init)]
      (if (>= iter (+ warmup samples))
        nil
        (let [[st' lp'] (reduce (fn [[s l] pf] (mh-step rng s l pf lp-fn))
                                [st lp]
                                proposals)]
          (when (>= iter warmup)
            (conj! draws st'))
          (recur (inc iter) st' lp'))))
    (let [post (persistent! draws)
          comp-draws (mapv #(sigmoid (:mu %)) post)
          ;; Rao-Blackwellized P(g_i = 1 | params, obs) per draw
          g-probs (mapv (fn [st]
                          (let [log-pi (Math/log (max 1.0e-12 (:pi st)))
                                log-1m-pi (Math/log (max 1.0e-12 (- 1.0 (:pi st))))
                                s-gs (grader-s-vec st grader-goldens)
                                s-js (mapv reporter-s (:f-j st) (:eta-j st))]
                            (mapv (fn [i]
                                    (let [[^double ll0 ^double ll1]
                                          (item-log-liks i (nth obs-by-item i) (nth tool-by-item i) anchor-map
                                                         (nth (:beta st) (nth k-of-i i))
                                                         (nth (:nu st) i)
                                                         (:delta st) s-gs (:f-g st) s-js (:f-j st) rho)
                                          a (+ log-pi ll1)
                                          b (+ log-1m-pi ll0)]
                                      (Math/exp (- a (log-sum-exp a b)))))
                                  (range I))))
                        post)
          ppc (compute-ppc post g-probs obs cycles k-of-i anchor-map grader-goldens rho seed)
          diagnostics (compute-diagnostics post G)
          beta-meds (mapv #(quantile-d (:beta %) 0.5) post)
          comp-summary
          (mapv (fn [k]
                  (let [bs (mapv #(nth (:beta %) k) post)
                        rates (mapv sigmoid bs)
                        below (mean-d (map (fn [b m] (if (< b m) 1.0 0.0)) bs beta-meds))]
                    {:component (nth components k)
                     :container (nth containers (nth c-of-k k))
                     :item_count (count (filter #(= k %) k-of-i))
                     :beta_mean (round4 (mean-d bs))
                     :carry_prob_mean (round4 (mean-d rates))
                     :carry_prob_p05 (round4 (quantile-d rates 0.05))
                     :carry_prob_p95 (round4 (quantile-d rates 0.95))
                     :p_below_median (round4 below)}))
                (range K))
          item-summary
          (->> (for [i (range I)
                     :let [pgs (mapv #(nth % i) g-probs)
                           i-obs (nth obs-by-item i)
                           passes (count (filter #(= 1 (:v %)) i-obs))
                           unreached (count (filter :unreached? i-obs))
                           anchored (count (filter #(contains? anchor-map [i (:t %)]) i-obs))]]
                 {:item (nth item-ids i)
                  :component (nth components (nth k-of-i i))
                  :observed_cycles (count i-obs)
                  :observed_passes passes
                  :unreached_count unreached
                  :anchored_cells anchored
                  :p_spec_gap (round4 (mean-d pgs))
                  :p_spec_gap_p90 (round4 (quantile-d pgs 0.9))
                  :diagnosis (cond
                               (>= (mean-d pgs) 0.5) "spec-gap-or-blocked-sense"
                               (= passes (count i-obs)) "carried"
                               :else "builder-draw-or-mixed")})
               (sort-by (comp - :p_spec_gap))
               vec)
          both-directions
          (when (>= T 2)
            (let [t1 (- T 2) t2 (dec T)
                  up-probs (for [i (range I)]
                             (mean-d (map (fn [st]
                                            (let [b (nth (:beta st) (nth k-of-i i))
                                                  n (nth (:nu st) i)
                                                  th1 (sigmoid (+ b n (nth (:delta st) t1)))
                                                  th2 (sigmoid (+ b n (nth (:delta st) t2)))]
                                              (if (> th2 th1) 1.0 0.0)))
                                          post)))
                  dn-probs (for [i (range I)]
                             (mean-d (map (fn [st]
                                            (let [b (nth (:beta st) (nth k-of-i i))
                                                  n (nth (:nu st) i)
                                                  th1 (sigmoid (+ b n (nth (:delta st) t1)))
                                                  th2 (sigmoid (+ b n (nth (:delta st) t2)))]
                                              (if (< th2 th1) 1.0 0.0)))
                                          post)))]
              {:from_cycle (nth cycles t1)
               :to_cycle (nth cycles t2)
               :mean_p_improved (round4 (mean-d up-probs))
               :mean_p_regressed (round4 (mean-d dn-probs))}))
          grader-summary
          (mapv (fn [g]
                  (let [fs (mapv #(nth (:f-g %) g) post)
                        ss (mapv #(nth (grader-s-vec % grader-goldens) g) post)
                        js (mapv - ss fs)]
                    {:grader (nth grader-ids g)
                     :anchored (boolean (nth grader-goldens g))
                     :sensitivity_mean (round4 (mean-d ss))
                     :false_pass_mean (round4 (mean-d fs))
                     :youden_j (round4 (mean-d js))}))
                (range G))
          tool-summary
          (mapv (fn [j]
                  (let [fs (mapv #(nth (:f-j %) j) post)
                        ss (mapv #(reporter-s (nth (:f-j %) j) (nth (:eta-j %) j)) post)
                        js (mapv - ss fs)
                        j-obs (filter #(= j (:j %)) tool-obs)]
                    {:tool (nth tool-ids j)
                     :observations (count j-obs)
                     :collapsed_runs (reduce + 0 (map :runs j-obs))
                     :sensitivity_mean (round4 (mean-d ss))
                     :false_pass_mean (round4 (mean-d fs))
                     :youden_j (round4 (mean-d js))}))
                (range J))
          container-summary
          (mapv (fn [c]
                  (let [c-items (filter #(= c (nth c-of-k (nth k-of-i %))) (range I))
                        sds (for [i c-items]
                              (sd-d (map (fn [st]
                                           (sigmoid (+ (nth (:beta st) (nth k-of-i i))
                                                       (nth (:nu st) i)
                                                       (nth (:delta st) (dec T)))))
                                         post)))]
                    {:container (nth containers c)
                     :item_count (count c-items)
                     :mean_theta_sd (round4 (mean-d sds))}))
                (range C))
          o-fail (max 0 (- oracle-total oracle-pass))
          omega-a (+ 50.0 (double oracle-pass))
          omega-b (+ 1.0 (double o-fail))
          omega-mean (/ omega-a (+ omega-a omega-b))]
      {:schema "loyly.posterior.v1"
       :cycles cycles
       :item_count I
       :observation_count (count obs)
       :tool_observation_count (count tool-obs)
       :anchored_cell_count (count anchor-map)
       :mcmc {:seed seed :warmup warmup :samples samples :rho rho}
       :diagnostics diagnostics
       :ppc ppc
       :instrument {:omega_mean (round4 omega-mean)
                    :oracle_pass oracle-pass
                    :oracle_total oracle-total}
       :spec_completeness {:mean (round4 (mean-d comp-draws))
                           :p05 (round4 (quantile-d comp-draws 0.05))
                           :p95 (round4 (quantile-d comp-draws 0.95))}
       :components comp-summary
       :ranked_gaps item-summary
       :both_directions both-directions
       :graders grader-summary
       :tools tool-summary
       :containers container-summary})))

(defn- gap-auroc
  "Exact Mann-Whitney AUROC for separating planted spec gaps (g=1) from carried items (g=0)."
  [ranked-gaps planted-set]
  (let [pos (filterv #(contains? planted-set (:item %)) ranked-gaps)
        neg (filterv #(not (contains? planted-set (:item %))) ranked-gaps)]
    (if (or (empty? pos) (empty? neg))
      0.5
      (let [pairs (* (double (count pos)) (double (count neg)))
            wins (reduce (fn [^double acc p]
                           (let [ps (double (:p_spec_gap p))]
                             (+ acc
                                (reduce (fn [^double inner n]
                                          (let [ns (double (:p_spec_gap n))]
                                            (+ inner (cond (> ps ns) 1.0 (= ps ns) 0.5 :else 0.0))))
                                        0.0 neg))))
                         0.0 pos)]
        (/ wins pairs)))))

(defn- simulate-synthetic-dataset
  "Forward-simulate a synthetic verdict dataset on the exact plate geometry of `dataset`
   with `planted-gaps` random items set to g_i = 1 (Jiang et al. NeurIPS 2026 SBC guard)."
  [dataset ^Random rng planted-gaps rho]
  (let [{:keys [cycles item-ids grader-ids components k-of-i obs]} dataset
        I (count item-ids)
        T (count cycles)
        K (count components)
        G (count grader-ids)
        n-gaps (min (max 1 planted-gaps) (max 1 (dec I)))
        ;; Shuffle item indices deterministically with rng
        idx-pool (java.util.ArrayList. (vec (range I)))
        _ (java.util.Collections/shuffle idx-pool rng)
        gap-indices (set (take n-gaps idx-pool))
        gap-items (set (map #(nth item-ids %) gap-indices))
        ;; Ground-truth hierarchical parameters in realistic regime
        true-mu (+ 1.5 (* 0.8 (.nextGaussian rng)))
        true-beta (mapv (fn [_] (+ true-mu (* 0.5 (.nextGaussian rng)))) (range K))
        true-nu (mapv (fn [_] (* 0.4 (.nextGaussian rng))) (range I))
        true-delta (mapv (fn [_] (* 0.6 (.nextGaussian rng))) (range T))
        true-f (mapv (fn [_] (+ 0.05 (* 0.15 (.nextDouble rng)))) (range G))
        true-s (mapv (fn [_] (+ 0.88 (* 0.10 (.nextDouble rng)))) (range G))
        sim-obs (mapv (fn [{:keys [i t g]}]
                        (let [gap? (contains? gap-indices i)
                              p-z (if gap?
                                    (double rho)
                                    (sigmoid (+ (nth true-beta (nth k-of-i i))
                                                (nth true-nu i)
                                                (nth true-delta t))))
                              z (if (< (.nextDouble rng) p-z) 1 0)
                              p-v (if (= z 1) (nth true-s g) (nth true-f g))
                              v (if (< (.nextDouble rng) p-v) 1 0)]
                          {:i i :t t :g g :v v :unreached? false}))
                      obs)]
    {:dataset (assoc dataset :obs sim-obs :tool-obs [] :tool-ids [] :anchor-map {})
     :truth {:mu true-mu
             :spec_completeness (sigmoid true-mu)
             :planted_gaps gap-items
             :f_g true-f
             :s_g true-s}}))

(defn run-sbc
  "Simulation-Based Calibration (SBC) & planted-gap parameter recovery check on `dataset`'s
   exact (cycles x items) plate geometry (Jiang et al. NeurIPS 2026 small-sample IRT guard)."
  [dataset & {:keys [replicates planted-gaps seed warmup samples rho]
              :or {replicates 12 planted-gaps 3 seed 42 warmup 200 samples 350 rho 0.05}}]
  (let [rng (Random. (long seed))
        reps (mapv (fn [r]
                     (let [{:keys [dataset truth]} (simulate-synthetic-dataset dataset rng planted-gaps rho)
                           fit (fit-posterior dataset
                                              :seed (+ seed (* 997 (inc r)))
                                              :warmup warmup
                                              :samples samples
                                              :rho rho)
                           ranked (:ranked_gaps fit)
                           planted (:planted_gaps truth)
                           auroc (gap-auroc ranked planted)
                           top-k (set (map :item (take (count planted) ranked)))
                           recall (/ (double (count (filter planted top-k))) (double (count planted)))
                           p-true (mean-d (map :p_spec_gap (filter #(contains? planted (:item %)) ranked)))
                           p-false (mean-d (map :p_spec_gap (remove #(contains? planted (:item %)) ranked)))
                           sc (:spec_completeness fit)
                           true-sc (:spec_completeness truth)
                           covered (if (and (>= true-sc (:p05 sc)) (<= true-sc (:p95 sc))) 1.0 0.0)
                           s-mae (mean-d (map (fn [g ts] (Math/abs (- (double (:sensitivity_mean g)) (double ts))))
                                              (:graders fit) (:s_g truth)))
                           f-mae (mean-d (map (fn [g tf] (Math/abs (- (double (:false_pass_mean g)) (double tf))))
                                              (:graders fit) (:f_g truth)))]
                       {:replicate (inc r)
                        :gap_auroc (round4 auroc)
                        :top_k_recall (round4 recall)
                        :p_gap_true (round4 p-true)
                        :p_gap_false (round4 p-false)
                        :mu_cri90_covered (= covered 1.0)
                        :grader_s_mae (round4 s-mae)
                        :grader_f_mae (round4 f-mae)
                        :ppc_ok (get-in fit [:ppc :ppc_ok])}))
                   (range replicates))
        mean-auroc (round4 (mean-d (map :gap_auroc reps)))
        mean-recall (round4 (mean-d (map :top_k_recall reps)))
        mean-p-true (round4 (mean-d (map :p_gap_true reps)))
        mean-p-false (round4 (mean-d (map :p_gap_false reps)))
        cri-cov (round4 (mean-d (map #(if (:mu_cri90_covered %) 1.0 0.0) reps)))
        mean-s-mae (round4 (mean-d (map :grader_s_mae reps)))
        mean-f-mae (round4 (mean-d (map :grader_f_mae reps)))
        ppc-rate (round4 (mean-d (map #(if (:ppc_ok %) 1.0 0.0) reps)))
        sbc-ok (and (>= mean-auroc 0.85)
                    (> (- mean-p-true mean-p-false) 0.15))]
    {:schema "loyly.posterior-sbc.v1"
     :plate_cycles (count (:cycles dataset))
     :plate_items (count (:item-ids dataset))
     :plate_observations (count (:obs dataset))
     :replicates replicates
     :planted_gaps planted-gaps
     :mean_gap_auroc mean-auroc
     :mean_top_k_recall mean-recall
     :mean_p_gap_true mean-p-true
     :mean_p_gap_false mean-p-false
     :gap_separation (round4 (- mean-p-true mean-p-false))
     :mu_cri90_coverage cri-cov
     :grader_s_mae mean-s-mae
     :grader_f_mae mean-f-mae
     :ppc_pass_rate ppc-rate
     :sbc_ok sbc-ok
     :replicates_detail reps}))

(defn format-sbc-report [sbc]
  (str/join
   "\n"
   [(format "Simulation-Based Calibration (SBC) — %d replicates x %d planted gaps on %d cycles x %d items (%d cells)"
            (:replicates sbc) (:planted_gaps sbc)
            (:plate_cycles sbc) (:plate_items sbc) (:plate_observations sbc))
    (format "  Planted-gap AUROC     = %.4f   Top-%d recall = %.1f%%"
            (:mean_gap_auroc sbc) (:planted_gaps sbc) (* 100.0 (:mean_top_k_recall sbc)))
    (format "  P(gap) separation     = %.3f (true gap) vs %.3f (carried)  [delta=+%.3f]"
            (:mean_p_gap_true sbc) (:mean_p_gap_false sbc) (:gap_separation sbc))
    (format "  90%% CrI coverage (mu) = %.1f%%   Grader MAE: s=%.3f  f=%.3f   PPC pass=%.1f%%"
            (* 100.0 (:mu_cri90_coverage sbc)) (:grader_s_mae sbc) (:grader_f_mae sbc)
            (* 100.0 (:ppc_pass_rate sbc)))
    (format "  SBC calibration gate  = %s" (if (:sbc_ok sbc) "OK" "CHECK"))]))

(defn export-numpyro-data
  "Export exact index arrays matching Harness_Posterior.html's NumPyro model."
  [dataset]
  (let [{:keys [cycles item-ids grader-ids tool-ids containers components c-of-k k-of-i
                nondet-items obs tool-obs anchor-map grader-goldens oracle-pass oracle-total]} dataset
        det-idx (vec (for [[idx iid] (map-indexed vector item-ids)
                           :when (not (contains? nondet-items iid))]
                       idx))]
    {:cycles cycles
     :item_ids item-ids
     :grader_ids grader-ids
     :tool_ids (or tool-ids [])
     :containers containers
     :components components
     :c_of_k c-of-k
     :k_of_i k-of-i
     :det_items det-idx
     :anchored_cells (vec (for [[[i t] z] (sort anchor-map)] {:i i :t t :z_det z}))
     :grader_goldens (mapv #(or % {}) (or grader-goldens []))
     :r (mapv :r (or tool-obs []))
     :j_of_r (mapv :j (or tool-obs []))
     :i_of_r (mapv :i (or tool-obs []))
     :t_of_r (mapv :t (or tool-obs []))
     :v (mapv :v obs)
     :g_of_v (mapv :g obs)
     :i_of_v (mapv :i obs)
     :t_of_v (mapv :t obs)
     :o (vec (concat (repeat oracle-pass 1) (repeat (max 0 (- oracle-total oracle-pass)) 0)))}))

(defn format-report [res]
  (let [{:keys [cycles item_count observation_count tool_observation_count anchored_cell_count
                diagnostics ppc instrument spec_completeness components ranked_gaps both_directions
                graders tools containers]} res
        top-gaps (take 8 ranked_gaps)]
    (str/join
     "\n"
     (concat
      [(format "Hierarchical Bayesian Posterior (%d cycles: %s..%s | %d items | %d verdicts | %d tool obs | %d anchors)"
               (count cycles) (first cycles) (last cycles) item_count observation_count
               (or tool_observation_count 0) (or anchored_cell_count 0))
       (format "  MCMC diagnostics: ESS(mu)=%.1f ESS(pi)=%.1f ESS(min)=%.1f split-R-hat=%.3f (%s)"
               (double (or (:ess_mu diagnostics) 0.0))
               (double (or (:ess_pi diagnostics) 0.0))
               (double (or (:ess_min diagnostics) 0.0))
               (double (or (:max_split_rhat diagnostics) 1.0))
               (if (:diagnostics_ok diagnostics) "OK" "CHECK"))
       (format "  Instrument truth E[omega] = %.4f (%d/%d oracle goldens)"
               (:omega_mean instrument) (:oracle_pass instrument) (:oracle_total instrument))
       (format "  Spec completeness E[sigmoid(mu)] = %.1f%% (90%% CrI: %.1f%% .. %.1f%%)"
               (* 100.0 (:mean spec_completeness))
               (* 100.0 (:p05 spec_completeness))
               (* 100.0 (:p95 spec_completeness)))
       (format "  Posterior predictive check: obs=%.1f%% pred=%.1f%% [%.1f%%..%.1f%%] p=%.3f max_err=%.3f (%s)"
               (* 100.0 (:observed_pass_rate ppc))
               (* 100.0 (:predicted_pass_rate ppc))
               (* 100.0 (:predicted_p05 ppc))
               (* 100.0 (:predicted_p95 ppc))
               (:bayesian_p ppc)
               (:max_cycle_abs_err ppc)
               (if (:ppc_ok ppc) "OK" "CHECK"))
       ""
       "Components (partial pooling across regeneration units):"
       (str/join "\n"
                 (for [c components]
                   (format "  %-20s (%2d items)  carry=%.1f%% [%.1f%%..%.1f%%]  beta=%+.2f  P(<median)=%.2f"
                           (:component c) (:item_count c)
                           (* 100.0 (:carry_prob_mean c))
                           (* 100.0 (:carry_prob_p05 c))
                           (* 100.0 (:carry_prob_p95 c))
                           (:beta_mean c) (:p_below_median c))))
       ""
       "Top ranked P(spec gap | obs)  [gap vs builder draw]:"
       (str/join "\n"
                 (for [it top-gaps]
                   (format "  %-8s %-18s  pass=%2d/%-2d  unreached=%d  P(gap)=%.3f  [%s]"
                           (:item it) (:component it)
                           (:observed_passes it) (:observed_cycles it)
                           (:unreached_count it) (:p_spec_gap it) (:diagnosis it))))
       ""
       "Graders (sensitivity s, false-pass f, Youden's J):"
       (str/join "\n"
                 (for [g graders]
                   (format "  %-28s  s=%.3f  f=%.3f  J=%.3f%s"
                           (:grader g) (:sensitivity_mean g) (:false_pass_mean g) (:youden_j g)
                           (if (:anchored g) "  [golden-anchored]" ""))))]
      (when (seq tools)
        [""
         "Layered tool reporters (deduplicated 1 obs per item/tool/cycle):"
         (str/join "\n"
                   (for [tl tools]
                     (format "  %-28s  obs=%d (runs=%d)  s=%.3f  f=%.3f  J=%.3f"
                             (:tool tl) (:observations tl) (:collapsed_runs tl)
                             (:sensitivity_mean tl) (:false_pass_mean tl) (:youden_j tl))))])
      (when both_directions
        [""
         (format "Transition (%s -> %s):  P(improved)=%.3f  P(regressed)=%.3f"
                 (:from_cycle both_directions) (:to_cycle both_directions)
                 (:mean_p_improved both_directions) (:mean_p_regressed both_directions))])
      [""
       "Containers (posterior width sd(theta), whole-container rebuild signal):"
       (str/join "\n"
                 (for [c containers]
                   (format "  %-20s (%2d items)  mean_sd(theta)=%.4f"
                           (:container c) (:item_count c) (:mean_theta_sd c))))]))))

(defn- parse-args [argv]
  (loop [xs (vec argv) opts {:seed 0 :warmup 350 :samples 650 :oracle-pass 114 :oracle-total 114
                             :sbc-replicates 12 :sbc-gaps 3}]
    (if-let [a (first xs)]
      (case a
        "--root" (recur (nnext xs) (assoc opts :root (second xs)))
        "--cycles-dir" (recur (nnext xs) (assoc opts :cycles-dir (second xs)))
        "--results-dir" (recur (nnext xs) (assoc opts :results-dir (second xs)))
        "--model" (recur (nnext xs) (assoc opts :model (second xs)))
        "--seed" (recur (nnext xs) (assoc opts :seed (Long/parseLong (second xs))))
        "--warmup" (recur (nnext xs) (assoc opts :warmup (Long/parseLong (second xs))))
        "--samples" (recur (nnext xs) (assoc opts :samples (Long/parseLong (second xs))))
        "--oracle-pass" (recur (nnext xs) (assoc opts :oracle-pass (Long/parseLong (second xs))))
        "--oracle-total" (recur (nnext xs) (assoc opts :oracle-total (Long/parseLong (second xs))))
        "--export-data" (recur (nnext xs) (assoc opts :export-data (second xs)))
        "--sbc" (recur (next xs) (assoc opts :sbc? true))
        "--sbc-replicates" (recur (nnext xs) (assoc opts :sbc-replicates (Long/parseLong (second xs))))
        "--sbc-gaps" (recur (nnext xs) (assoc opts :sbc-gaps (Long/parseLong (second xs))))
        "--json" (recur (next xs) (assoc opts :json? true))
        (recur (next xs) opts))
      opts)))

(defn -main [& argv]
  (let [opts (parse-args argv)
        root (or (:root opts) ".")
        cycles-dir (or (:cycles-dir opts) (str (fs/path root "harness" "cycles")))
        repo-model (fs/path root "harness" "project" (fs/file-name (fs/absolutize root)) "model.json")
        default-model (if (fs/regular-file? repo-model)
                        (str repo-model)
                        (some-> (first (sort (fs/glob (fs/path root "harness" "project") "*/model.json")))
                                str))
        model-path (or (:model opts) default-model)
        dataset (load-cycle-dataset {:cycles-dir cycles-dir
                                     :results-dir (:results-dir opts)
                                     :model-path model-path
                                     :oracle-pass (:oracle-pass opts)
                                     :oracle-total (:oracle-total opts)})]
    (when-let [out (:export-data opts)]
      (fs/create-dirs (fs/parent (fs/absolutize out)))
      (spit out (str (json/generate-string (export-numpyro-data dataset) {:pretty true}) "\n")))
    (if (:sbc? opts)
      (let [sbc (run-sbc dataset
                         :replicates (:sbc-replicates opts)
                         :planted-gaps (:sbc-gaps opts)
                         :seed (:seed opts))]
        (if (:json? opts)
          (println (json/generate-string sbc {:pretty true}))
          (println (format-sbc-report sbc))))
      (let [res (fit-posterior dataset
                               :seed (:seed opts)
                               :warmup (:warmup opts)
                               :samples (:samples opts))]
        (if (:json? opts)
          (println (json/generate-string res {:pretty true}))
          (println (format-report res)))))))
