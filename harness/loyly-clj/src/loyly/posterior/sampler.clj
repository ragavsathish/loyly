(ns loyly.posterior.sampler
  "Deterministic seeded Metropolis-within-Gibbs MCMC sampler and SBC calibration."
  (:require [loyly.posterior.math :as m]
            [loyly.posterior.model :as mdl])
  (:import [java.util ArrayList Collections Random]))

(defn- initial-state [{:keys [C K I T G J grader-goldens]}]
  {:mu 1.0 :sC 0.5 :sK 0.6 :sI 0.8 :sT 0.6 :pi 0.15
   :alpha (vec (repeat C 1.0))
   :beta (vec (repeat K 1.0))
   :nu (vec (repeat I 0.0))
   :delta (vec (repeat T 0.0))
   :f-g (mapv #(if-let [{:keys [c d]} (nth grader-goldens %)] (/ c (+ c d)) 0.08) (range G))
   :eta-g (vec (repeat G 4.4))
   :s-anchor (mapv #(if-let [{:keys [a b]} (nth grader-goldens %)] (/ a (+ a b)) 0.92) (range G))
   :f-j (vec (repeat J 0.08))
   :eta-j (vec (repeat J 4.4))})

(defn- propose-joint-all [^Random r st]
  (let [d (* 0.45 (.nextGaussian r))]
    [(-> st (update :mu + d) (update :alpha #(mapv (fn [x] (+ x d)) %))
         (update :beta #(mapv (fn [x] (+ x d)) %)))
     0.0]))

(defn- propose-joint-top [^Random r st]
  (let [d (* 0.55 (.nextGaussian r))]
    [(-> st (update :mu + d) (update :alpha #(mapv (fn [x] (+ x d)) %)))
     0.0]))

(defn- scalar-proposals []
  [propose-joint-all propose-joint-top
   (mdl/propose-normal [:mu] 0.55)
   (mdl/propose-pos [:sC] 0.25)
   (mdl/propose-pos [:sK] 0.25)
   (mdl/propose-pos [:sI] 0.25)
   (mdl/propose-pos [:sT] 0.25)
   (mdl/propose-unit [:pi] 0.55)])

(defn- plate-proposals [{:keys [C K I T]}]
  (concat
   (map #(mdl/propose-normal [:alpha %] 0.45) (range C))
   (map #(mdl/propose-normal [:beta %] 0.40) (range K))
   (map #(mdl/propose-normal [:nu %] 0.45) (range I))
   (map #(mdl/propose-normal [:delta %] 0.35) (range T))))

(defn- grader-sens-proposal [grader-goldens g]
  (if (nth grader-goldens g)
    (mdl/propose-unit [:s-anchor g] 0.25)
    (mdl/propose-normal [:eta-g g] 0.35)))

(defn- reporter-proposals [{:keys [G J grader-goldens]}]
  (concat
   (map #(mdl/propose-unit [:f-g %] 0.30) (range G))
   (map #(grader-sens-proposal grader-goldens %) (range G))
   (map #(mdl/propose-unit [:f-j %] 0.30) (range J))
   (map #(mdl/propose-normal [:eta-j %] 0.35) (range J))))

(defn- build-proposals [dims]
  (vec (concat (scalar-proposals) (plate-proposals dims) (reporter-proposals dims))))

(defn- run-mcmc-chain [{:keys [rng init proposals lp-fn warmup samples]}]
  (let [draws (transient [])
        total (+ warmup samples)]
    (loop [iter 0 st init lp (lp-fn init)]
      (if (>= iter total)
        (persistent! draws)
        (let [[st' lp'] (reduce (fn [[s l] pf]
                                  (mdl/mh-step {:rng rng :state s :lp l :propose-fn pf :log-post-fn lp-fn}))
                                [st lp] proposals)]
          (when (>= iter warmup) (conj! draws st'))
          (recur (inc iter) st' lp'))))))

(defn- draw-item-g-probs [st {:keys [obs-by-item tool-by-item anchor-map grader-goldens k-of-i rho I]}]
  (let [log-pi (Math/log (max 1.0e-12 (:pi st)))
        log-1m-pi (Math/log (max 1.0e-12 (- 1.0 (:pi st))))
        rep-vecs {:s-gs (mdl/grader-s-vec st grader-goldens)
                  :f-gs (:f-g st)
                  :s-js (mapv mdl/reporter-s (:f-j st) (:eta-j st))
                  :f-js (:f-j st)}]
    (mapv (fn [i]
            (let [item-ctx {:anchor-map anchor-map :i i
                            :beta-k (nth (:beta st) (nth k-of-i i))
                            :nu-i (nth (:nu st) i) :deltas (:delta st) :rho rho}
                  [^double ll0 ^double ll1]
                  (mdl/item-log-liks item-ctx (assoc rep-vecs
                                                     :obs-by-i (nth obs-by-item i)
                                                     :tool-by-i (nth tool-by-item i)))
                  a (+ log-pi ll1)
                  b (+ log-1m-pi ll0)]
              (Math/exp (- a (m/log-sum-exp a b)))))
          (range I))))

(defn- summarize-components [post {:keys [components containers c-of-k k-of-i]}]
  (let [beta-meds (mapv #(m/quantile-d (:beta %) 0.5) post)]
    (mapv (fn [k]
            (let [bs (mapv #(nth (:beta %) k) post)
                  rates (mapv m/sigmoid bs)
                  below (m/mean-d (map (fn [b med] (if (< b med) 1.0 0.0)) bs beta-meds))]
              {:component (nth components k)
               :container (nth containers (nth c-of-k k))
               :item_count (count (filter #(= k %) k-of-i))
               :beta_mean (m/round4 (m/mean-d bs))
               :carry_prob_mean (m/round4 (m/mean-d rates))
               :carry_prob_p05 (m/round4 (m/quantile-d rates 0.05))
               :carry_prob_p95 (m/round4 (m/quantile-d rates 0.95))
               :p_below_median (m/round4 below)}))
          (range (count components)))))

(defn- item-diagnosis [mean-pg passes obs-count]
  (cond
    (>= mean-pg 0.5) "spec-gap-or-blocked-sense"
    (= passes obs-count) "carried"
    :else "builder-draw-or-mixed"))

(defn- summarize-items [g-probs {:keys [item-ids components k-of-i obs-by-item anchor-map]}]
  (->> (for [i (range (count item-ids))
             :let [pgs (mapv #(nth % i) g-probs)
                   mean-pg (m/mean-d pgs)
                   i-obs (nth obs-by-item i)
                   passes (count (filter #(= 1 (:v %)) i-obs))]]
         {:item (nth item-ids i)
          :component (nth components (nth k-of-i i))
          :observed_cycles (count i-obs)
          :observed_passes passes
          :unreached_count (count (filter :unreached? i-obs))
          :anchored_cells (count (filter #(contains? anchor-map [i (:t %)]) i-obs))
          :p_spec_gap (m/round4 mean-pg)
          :p_spec_gap_p90 (m/round4 (m/quantile-d pgs 0.9))
          :diagnosis (item-diagnosis mean-pg passes (count i-obs))})
       (sort-by (comp - :p_spec_gap))
       vec))

(defn- transition-prob [{:keys [post k-of-i t1 t2]} cmp-fn]
  (m/mean-d
   (for [i (range (count k-of-i))]
     (m/mean-d
      (map (fn [st]
             (let [b (nth (:beta st) (nth k-of-i i))
                   n (nth (:nu st) i)
                   th1 (m/sigmoid (+ b n (nth (:delta st) t1)))
                   th2 (m/sigmoid (+ b n (nth (:delta st) t2)))]
               (if (cmp-fn th2 th1) 1.0 0.0)))
           post)))))

(defn- summarize-transition [post cycles k-of-i]
  (let [T (count cycles)]
    (when (>= T 2)
      (let [t1 (- T 2) t2 (dec T)
            ctx {:post post :k-of-i k-of-i :t1 t1 :t2 t2}]
        {:from_cycle (nth cycles t1)
         :to_cycle (nth cycles t2)
         :mean_p_improved (m/round4 (transition-prob ctx >))
         :mean_p_regressed (m/round4 (transition-prob ctx <))}))))

(defn- summarize-graders [post grader-ids grader-goldens]
  (mapv (fn [g]
          (let [fs (mapv #(nth (:f-g %) g) post)
                ss (mapv #(nth (mdl/grader-s-vec % grader-goldens) g) post)]
            {:grader (nth grader-ids g)
             :anchored (boolean (nth grader-goldens g))
             :sensitivity_mean (m/round4 (m/mean-d ss))
             :false_pass_mean (m/round4 (m/mean-d fs))
             :youden_j (m/round4 (m/mean-d (mapv - ss fs)))}))
        (range (count grader-ids))))

(defn- summarize-tools [post tool-ids tool-obs]
  (mapv (fn [j]
          (let [fs (mapv #(nth (:f-j %) j) post)
                ss (mapv #(mdl/reporter-s (nth (:f-j %) j) (nth (:eta-j %) j)) post)
                j-obs (filter #(= j (:j %)) tool-obs)]
            {:tool (nth tool-ids j)
             :observations (count j-obs)
             :collapsed_runs (reduce + 0 (map :runs j-obs))
             :sensitivity_mean (m/round4 (m/mean-d ss))
             :false_pass_mean (m/round4 (m/mean-d fs))
             :youden_j (m/round4 (m/mean-d (mapv - ss fs)))}))
        (range (count tool-ids))))

(defn- summarize-containers [post {:keys [containers c-of-k k-of-i T]}]
  (let [I (count k-of-i)]
    (mapv (fn [c]
            (let [c-items (filter #(= c (nth c-of-k (nth k-of-i %))) (range I))
                  sds (for [i c-items]
                        (m/sd-d (map (fn [st]
                                       (m/sigmoid (+ (nth (:beta st) (nth k-of-i i))
                                                     (nth (:nu st) i)
                                                     (nth (:delta st) (dec T)))))
                                     post)))]
              {:container (nth containers c)
               :item_count (count c-items)
               :mean_theta_sd (m/round4 (m/mean-d sds))}))
          (range (count containers)))))

(defn- instrument-summary [oracle-pass oracle-total]
  (let [omega-a (+ 50.0 (double oracle-pass))
        omega-b (+ 1.0 (double (max 0 (- oracle-total oracle-pass))))]
    {:omega_mean (m/round4 (/ omega-a (+ omega-a omega-b)))
     :oracle_pass oracle-pass
     :oracle_total oracle-total}))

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
        dims {:C (count containers) :K (count components) :I (count item-ids)
              :T (count cycles) :G (count grader-ids) :J (count tool-ids)
              :grader-goldens grader-goldens}
        obs-by-item (mapv (fn [i] (filterv #(= i (:i %)) obs)) (range (:I dims)))
        tool-by-item (mapv (fn [i] (filterv #(= i (:i %)) tool-obs)) (range (:I dims)))
        model-ctx {:obs-by-item obs-by-item :tool-by-item tool-by-item
                   :anchor-map anchor-map :grader-goldens grader-goldens
                   :k-of-i k-of-i :c-of-k c-of-k :rho rho :I (:I dims)}
        post (run-mcmc-chain {:rng (Random. (long seed))
                              :init (initial-state dims)
                              :proposals (build-proposals dims)
                              :lp-fn #(mdl/total-log-posterior % model-ctx)
                              :warmup warmup :samples samples})
        comp-draws (mapv #(m/sigmoid (:mu %)) post)
        g-probs (mapv #(draw-item-g-probs % model-ctx) post)]
    {:schema "loyly.posterior.v1"
     :cycles cycles
     :item_count (:I dims)
     :observation_count (count obs)
     :tool_observation_count (count tool-obs)
     :anchored_cell_count (count anchor-map)
     :mcmc {:seed seed :warmup warmup :samples samples :rho rho}
     :diagnostics (m/compute-diagnostics post (:G dims))
     :ppc (mdl/compute-ppc {:post post :g-probs g-probs :obs obs :cycles cycles
                            :k-of-i k-of-i :anchor-map anchor-map
                            :grader-goldens grader-goldens :rho rho :seed seed})
     :instrument (instrument-summary oracle-pass oracle-total)
     :spec_completeness {:mean (m/round4 (m/mean-d comp-draws))
                         :p05 (m/round4 (m/quantile-d comp-draws 0.05))
                         :p95 (m/round4 (m/quantile-d comp-draws 0.95))}
     :components (summarize-components post dataset)
     :ranked_gaps (summarize-items g-probs (assoc dataset :obs-by-item obs-by-item :anchor-map anchor-map))
     :both_directions (summarize-transition post cycles k-of-i)
     :graders (summarize-graders post grader-ids grader-goldens)
     :tools (summarize-tools post tool-ids tool-obs)
     :containers (summarize-containers post (assoc dataset :T (:T dims)))}))

(defn- pair-win-score ^double [^double ps ^double ns]
  (cond (> ps ns) 1.0 (= ps ns) 0.5 :else 0.0))

(defn- gap-auroc [ranked-gaps planted-set]
  (let [pos (filterv #(contains? planted-set (:item %)) ranked-gaps)
        neg (filterv #(not (contains? planted-set (:item %))) ranked-gaps)]
    (if (or (empty? pos) (empty? neg))
      0.5
      (let [wins (reduce (fn [^double acc p]
                           (+ acc (reduce (fn [^double inner n]
                                            (+ inner (pair-win-score (:p_spec_gap p) (:p_spec_gap n))))
                                          0.0 neg)))
                         0.0 pos)]
        (/ wins (* (double (count pos)) (double (count neg))))))))

(defn- simulate-cell [^Random rng {:keys [gap-indices true-beta true-nu true-delta true-f true-s k-of-i rho]}
                      {:keys [i t g]}]
  (let [p-z (if (contains? gap-indices i)
              (double rho)
              (m/sigmoid (+ (nth true-beta (nth k-of-i i)) (nth true-nu i) (nth true-delta t))))
        z (if (< (.nextDouble rng) p-z) 1 0)
        p-v (if (= z 1) (nth true-s g) (nth true-f g))]
    {:i i :t t :g g :v (if (< (.nextDouble rng) p-v) 1 0) :unreached? false}))

(defn- simulate-synthetic-dataset [dataset ^Random rng planted-gaps rho]
  (let [{:keys [cycles item-ids grader-ids components k-of-i obs]} dataset
        I (count item-ids)
        idx-pool (ArrayList. (vec (range I)))
        _ (Collections/shuffle idx-pool rng)
        gap-indices (set (take (min (max 1 planted-gaps) (max 1 (dec I))) idx-pool))
        true-mu (+ 1.5 (* 0.8 (.nextGaussian rng)))
        sim-ctx {:gap-indices gap-indices :k-of-i k-of-i :rho rho
                 :true-beta (mapv (fn [_] (+ true-mu (* 0.5 (.nextGaussian rng)))) (range (count components)))
                 :true-nu (mapv (fn [_] (* 0.4 (.nextGaussian rng))) (range I))
                 :true-delta (mapv (fn [_] (* 0.6 (.nextGaussian rng))) (range (count cycles)))
                 :true-f (mapv (fn [_] (+ 0.05 (* 0.15 (.nextDouble rng)))) (range (count grader-ids)))
                 :true-s (mapv (fn [_] (+ 0.88 (* 0.10 (.nextDouble rng)))) (range (count grader-ids)))}]
    {:dataset (assoc dataset :obs (mapv #(simulate-cell rng sim-ctx %) obs)
                     :tool-obs [] :tool-ids [] :anchor-map {})
     :truth {:mu true-mu :spec_completeness (m/sigmoid true-mu)
             :planted_gaps (set (map #(nth item-ids %) gap-indices))
             :f_g (:true-f sim-ctx) :s_g (:true-s sim-ctx)}}))

(defn- grader-param-mae [graders truth-vals k]
  (m/mean-d (map (fn [g tv] (Math/abs (- (double (get g k)) (double tv)))) graders truth-vals)))

(defn- run-sbc-replicate [{:keys [dataset rng planted-gaps seed warmup samples rho]} r]
  (let [{sim-ds :dataset :keys [truth]} (simulate-synthetic-dataset dataset rng planted-gaps rho)
        fit (fit-posterior sim-ds :seed (+ seed (* 997 (inc r))) :warmup warmup :samples samples :rho rho)
        ranked (:ranked_gaps fit)
        planted (:planted_gaps truth)
        top-k (set (map :item (take (count planted) ranked)))
        sc (:spec_completeness fit)
        true-sc (:spec_completeness truth)]
    {:replicate (inc r)
     :gap_auroc (m/round4 (gap-auroc ranked planted))
     :top_k_recall (m/round4 (/ (double (count (filter planted top-k))) (double (count planted))))
     :p_gap_true (m/round4 (m/mean-d (map :p_spec_gap (filter #(contains? planted (:item %)) ranked))))
     :p_gap_false (m/round4 (m/mean-d (map :p_spec_gap (remove #(contains? planted (:item %)) ranked))))
     :mu_cri90_covered (and (>= true-sc (:p05 sc)) (<= true-sc (:p95 sc)))
     :grader_s_mae (m/round4 (grader-param-mae (:graders fit) (:s_g truth) :sensitivity_mean))
     :grader_f_mae (m/round4 (grader-param-mae (:graders fit) (:f_g truth) :false_pass_mean))
     :ppc_ok (get-in fit [:ppc :ppc_ok])}))

(defn- bool-rate [reps k]
  (m/round4 (m/mean-d (map #(if (get % k) 1.0 0.0) reps))))

(defn run-sbc
  "Simulation-Based Calibration (SBC) & planted-gap parameter recovery check on `dataset`'s
   exact (cycles x items) plate geometry (Jiang et al. NeurIPS 2026 small-sample IRT guard)."
  [dataset & {:keys [replicates planted-gaps seed warmup samples rho]
              :or {replicates 12 planted-gaps 3 seed 42 warmup 200 samples 350 rho 0.05}}]
  (let [ctx {:dataset dataset :rng (Random. (long seed)) :planted-gaps planted-gaps
             :seed seed :warmup warmup :samples samples :rho rho}
        reps (mapv #(run-sbc-replicate ctx %) (range replicates))
        mean-auroc (m/round4 (m/mean-d (map :gap_auroc reps)))
        mean-p-true (m/round4 (m/mean-d (map :p_gap_true reps)))
        mean-p-false (m/round4 (m/mean-d (map :p_gap_false reps)))]
    {:schema "loyly.posterior-sbc.v1"
     :plate_cycles (count (:cycles dataset))
     :plate_items (count (:item-ids dataset))
     :plate_observations (count (:obs dataset))
     :replicates replicates
     :planted_gaps planted-gaps
     :mean_gap_auroc mean-auroc
     :mean_top_k_recall (m/round4 (m/mean-d (map :top_k_recall reps)))
     :mean_p_gap_true mean-p-true
     :mean_p_gap_false mean-p-false
     :gap_separation (m/round4 (- mean-p-true mean-p-false))
     :mu_cri90_coverage (bool-rate reps :mu_cri90_covered)
     :grader_s_mae (m/round4 (m/mean-d (map :grader_s_mae reps)))
     :grader_f_mae (m/round4 (m/mean-d (map :grader_f_mae reps)))
     :ppc_pass_rate (bool-rate reps :ppc_ok)
     :sbc_ok (and (>= mean-auroc 0.85) (> (- mean-p-true mean-p-false) 0.15))
     :replicates_detail reps}))
