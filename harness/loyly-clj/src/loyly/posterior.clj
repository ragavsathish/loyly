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

(defn load-cycle-dataset
  "Read filed cycles under `cycles-dir` into the index arrays used by both the
   Clojure posterior sampler and the NumPyro script."
  [{:keys [cycles-dir model-path oracle-pass oracle-total]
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
                    :unreached? unreached?}))]
    {:cycles (mapv :cycle cycles)
     :item-ids item-ids
     :grader-ids grader-ids
     :containers (:containers plates)
     :components (:components plates)
     :c-of-k (:c-of-k plates)
     :k-of-i (:k-of-i plates)
     :nondet-items (:nondet-items plates)
     :obs obs
     :oracle-pass oracle-pass
     :oracle-total oracle-total}))

(defn- reporter-s ^double [^double f ^double eta]
  (sigmoid (+ (logit f) (softplus eta))))

(defn- item-log-liks
  "Compute [ll-no-gap ll-gap] for item i across all cycles given parameters."
  [obs-by-i ^double beta-k ^double nu-i deltas s-gs f-gs ^double rho]
  (loop [xs obs-by-i
         ll0 0.0
         ll1 0.0]
    (if-let [{:keys [t g v]} (first xs)]
      (let [th (sigmoid (+ beta-k nu-i ^double (nth deltas t)))
            sg ^double (nth s-gs g)
            fg ^double (nth f-gs g)
            p0 (+ (* th sg) (* (- 1.0 th) fg))
            p1 (+ (* rho sg) (* (- 1.0 rho) fg))]
        (recur (next xs)
               (+ ll0 (log-bern p0 v))
               (+ ll1 (log-bern p1 v))))
      [ll0 ll1])))

(defn- total-log-posterior
  [state obs-by-item k-of-i c-of-k ^double rho]
  (let [{:keys [mu sC sK sI sT pi alpha beta nu delta f-g eta-g]} state
        log-pi (Math/log (max 1.0e-12 pi))
        log-1m-pi (Math/log (max 1.0e-12 (- 1.0 pi)))
        s-gs (mapv (fn [f e] (reporter-s f e)) f-g eta-g)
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
           (reduce + 0.0 (map #(log-beta % 1.0 9.0) f-g))
           (reduce + 0.0 (map #(log-normal % 4.4 1.0) eta-g)))
        lp-obs
        (reduce
         (fn [^double acc i]
           (let [[^double ll0 ^double ll1]
                 (item-log-liks (nth obs-by-item i)
                                (nth beta (nth k-of-i i))
                                (nth nu i)
                                delta s-gs f-g rho)]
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

(defn fit-posterior
  "Run deterministic seeded Metropolis-within-Gibbs MCMC for the hierarchical
   Bayesian harness model and return all 6 operator query summaries."
  [dataset & {:keys [seed warmup samples rho]
              :or {seed 0 warmup 350 samples 650 rho 0.05}}]
  (let [{:keys [cycles item-ids grader-ids containers components c-of-k k-of-i obs
                oracle-pass oracle-total]} dataset
        C (count containers)
        K (count components)
        I (count item-ids)
        T (count cycles)
        G (count grader-ids)
        obs-by-item (vec (for [i (range I)] (vec (filter #(= i (:i %)) obs))))
        rng (Random. (long seed))
        init {:mu 1.0 :sC 0.5 :sK 0.6 :sI 0.8 :sT 0.6 :pi 0.15
              :alpha (vec (repeat C 1.0))
              :beta (vec (repeat K 1.0))
              :nu (vec (repeat I 0.0))
              :delta (vec (repeat T 0.0))
              :f-g (vec (repeat G 0.08))
              :eta-g (vec (repeat G 4.4))}
        lp-fn #(total-log-posterior % obs-by-item k-of-i c-of-k rho)
        proposals (vec (concat
                        [(propose-normal [:mu] 0.35)
                         (propose-pos [:sC] 0.25)
                         (propose-pos [:sK] 0.25)
                         (propose-pos [:sI] 0.25)
                         (propose-pos [:sT] 0.25)
                         (propose-unit [:pi] 0.35)]
                        (for [c (range C)] (propose-normal [:alpha c] 0.35))
                        (for [k (range K)] (propose-normal [:beta k] 0.35))
                        (for [i (range I)] (propose-normal [:nu i] 0.45))
                        (for [t (range T)] (propose-normal [:delta t] 0.35))
                        (for [g (range G)] (propose-unit [:f-g g] 0.30))
                        (for [g (range G)] (propose-normal [:eta-g g] 0.35))))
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
                                s-gs (mapv reporter-s (:f-g st) (:eta-g st))]
                            (mapv (fn [i]
                                    (let [[^double ll0 ^double ll1]
                                          (item-log-liks (nth obs-by-item i)
                                                         (nth (:beta st) (nth k-of-i i))
                                                         (nth (:nu st) i)
                                                         (:delta st) s-gs (:f-g st) rho)
                                          a (+ log-pi ll1)
                                          b (+ log-1m-pi ll0)]
                                      (Math/exp (- a (log-sum-exp a b)))))
                                  (range I))))
                        post)
          ;; Beta_k summaries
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
          ;; Ranked spec gaps P(g_i = 1 | obs)
          item-summary
          (->> (for [i (range I)
                     :let [pgs (mapv #(nth % i) g-probs)
                           i-obs (nth obs-by-item i)
                           passes (count (filter #(= 1 (:v %)) i-obs))
                           unreached (count (filter :unreached? i-obs))]]
                 {:item (nth item-ids i)
                  :component (nth components (nth k-of-i i))
                  :observed_cycles (count i-obs)
                  :observed_passes passes
                  :unreached_count unreached
                  :p_spec_gap (round4 (mean-d pgs))
                  :p_spec_gap_p90 (round4 (quantile-d pgs 0.9))
                  :diagnosis (cond
                               (>= (mean-d pgs) 0.5) "spec-gap-or-blocked-sense"
                               (= passes (count i-obs)) "carried"
                               :else "builder-draw-or-mixed")})
               (sort-by (comp - :p_spec_gap))
               vec)
          ;; Both directions on last two cycles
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
          ;; Grader reliability (s, f, Youden's J)
          grader-summary
          (mapv (fn [g]
                  (let [fs (mapv #(nth (:f-g %) g) post)
                        ss (mapv #(reporter-s (nth (:f-g %) g) (nth (:eta-g %) g)) post)
                        js (mapv - ss fs)]
                    {:grader (nth grader-ids g)
                     :sensitivity_mean (round4 (mean-d ss))
                     :false_pass_mean (round4 (mean-d fs))
                     :youden_j (round4 (mean-d js))}))
                (range G))
          ;; Container posterior width (whole-container regeneration trigger)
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
          ;; Instrument truth omega ~ Beta(50 + pass, 1 + fail)
          o-fail (max 0 (- oracle-total oracle-pass))
          omega-a (+ 50.0 (double oracle-pass))
          omega-b (+ 1.0 (double o-fail))
          omega-mean (/ omega-a (+ omega-a omega-b))]
      {:schema "loyly.posterior.v1"
       :cycles cycles
       :item_count I
       :observation_count (count obs)
       :mcmc {:seed seed :warmup warmup :samples samples :rho rho}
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
       :containers container-summary})))

(defn export-numpyro-data
  "Export exact index arrays matching docs/wow/posterior.md's NumPyro model."
  [dataset]
  (let [{:keys [cycles item-ids grader-ids containers components c-of-k k-of-i
                nondet-items obs oracle-pass oracle-total]} dataset
        det-idx (vec (for [[idx iid] (map-indexed vector item-ids)
                           :when (not (contains? nondet-items iid))]
                       idx))]
    {:cycles cycles
     :item_ids item-ids
     :grader_ids grader-ids
     :containers containers
     :components components
     :c_of_k c-of-k
     :k_of_i k-of-i
     :det_items det-idx
     :v (mapv :v obs)
     :g_of_v (mapv :g obs)
     :i_of_v (mapv :i obs)
     :t_of_v (mapv :t obs)
     :o (vec (concat (repeat oracle-pass 1) (repeat (max 0 (- oracle-total oracle-pass)) 0)))}))

(defn format-report [res]
  (let [{:keys [cycles item_count observation_count instrument spec_completeness
                components ranked_gaps both_directions graders containers]} res
        top-gaps (take 8 ranked_gaps)]
    (str/join
     "\n"
     (concat
      [(format "Hierarchical Bayesian Posterior (%d cycles: %s..%s | %d items | %d verdicts)"
               (count cycles) (first cycles) (last cycles) item_count observation_count)
       (format "  Instrument truth E[omega] = %.4f (%d/%d oracle goldens)"
               (:omega_mean instrument) (:oracle_pass instrument) (:oracle_total instrument))
       (format "  Spec completeness E[sigmoid(mu)] = %.1f%% (90%% CrI: %.1f%% .. %.1f%%)"
               (* 100.0 (:mean spec_completeness))
               (* 100.0 (:p05 spec_completeness))
               (* 100.0 (:p95 spec_completeness)))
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
                   (format "  %-28s  s=%.3f  f=%.3f  J=%.3f"
                           (:grader g) (:sensitivity_mean g) (:false_pass_mean g) (:youden_j g))))]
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
  (loop [xs (vec argv) opts {:seed 0 :warmup 350 :samples 650 :oracle-pass 114 :oracle-total 114}]
    (if-let [a (first xs)]
      (case a
        "--root" (recur (nnext xs) (assoc opts :root (second xs)))
        "--cycles-dir" (recur (nnext xs) (assoc opts :cycles-dir (second xs)))
        "--model" (recur (nnext xs) (assoc opts :model (second xs)))
        "--seed" (recur (nnext xs) (assoc opts :seed (Long/parseLong (second xs))))
        "--warmup" (recur (nnext xs) (assoc opts :warmup (Long/parseLong (second xs))))
        "--samples" (recur (nnext xs) (assoc opts :samples (Long/parseLong (second xs))))
        "--oracle-pass" (recur (nnext xs) (assoc opts :oracle-pass (Long/parseLong (second xs))))
        "--oracle-total" (recur (nnext xs) (assoc opts :oracle-total (Long/parseLong (second xs))))
        "--export-data" (recur (nnext xs) (assoc opts :export-data (second xs)))
        "--json" (recur (next xs) (assoc opts :json? true))
        (recur (next xs) opts))
      opts)))

(defn -main [& argv]
  (let [opts (parse-args argv)
        root (or (:root opts) ".")
        cycles-dir (or (:cycles-dir opts) (str (fs/path root "harness" "cycles")))
        default-model (some-> (first (sort (fs/glob (fs/path root "harness" "project") "*/model.json")))
                              str)
        model-path (or (:model opts) default-model)
        dataset (load-cycle-dataset {:cycles-dir cycles-dir
                                     :model-path model-path
                                     :oracle-pass (:oracle-pass opts)
                                     :oracle-total (:oracle-total opts)})]
    (when-let [out (:export-data opts)]
      (fs/create-dirs (fs/parent (fs/absolutize out)))
      (spit out (str (json/generate-string (export-numpyro-data dataset) {:pretty true}) "\n")))
    (let [res (fit-posterior dataset
                             :seed (:seed opts)
                             :warmup (:warmup opts)
                             :samples (:samples opts))]
      (if (:json? opts)
        (println (json/generate-string res {:pretty true}))
        (println (format-report res))))))
