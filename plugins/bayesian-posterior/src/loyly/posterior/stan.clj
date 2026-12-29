(ns loyly.posterior.stan
  "Scicloj cmdstan-clj (Stan NUTS/HMC) inference engine, operator summaries, PPC, and SBC."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [loyly.posterior.dataset :as ds]
            [loyly.posterior.diagnostics :as diag]
            [tablecloth.api :as tc])
  (:import [java.util ArrayList Collections Random]))

(defn- require-stan-home! []
  (let [home (System/getenv "STAN_HOME")]
    (when (or (nil? home) (not (.isDirectory (io/file home))))
      (throw (ex-info
              (str "STAN_HOME must point to an installed CmdStan directory (got: "
                   (pr-str home)
                   "). See plugins/bayesian-posterior/README.md for setup.")
              {:STAN_HOME home})))
    home))

(defn- stan-api []
  (require-stan-home!)
  {:model (requiring-resolve 'scicloj.cmdstan-clj.v1.api/model)
   :verbose-shell (requiring-resolve 'scicloj.cmdstan-clj.v1.api/verbose-shell)
   :tempfile! (requiring-resolve 'scicloj.tempfiles.api/tempfile!)
   :write-json (requiring-resolve 'charred.api/write-json)
   :->dataset (requiring-resolve 'tech.v3.dataset/->dataset)
   :add-col (requiring-resolve 'tech.v3.dataset/add-or-update-column)
   :concat-ds (requiring-resolve 'tech.v3.dataset/concat)
   :set-name (requiring-resolve 'tech.v3.dataset/set-dataset-name)})

(defn- read-chain-csv [{:keys [->dataset add-col]} samples-path chain]
  (let [path (str/replace samples-path #"\.csv$" (str "_" (inc chain) ".csv"))
        ds (->dataset path {:key-fn keyword})]
    (-> ds
        (add-col :i (range (tc/row-count ds)))
        (add-col :chain chain))))

(defn- sample-nuts [model stan-data {:keys [chains warmup samples adapt-delta]}]
  (let [{:keys [verbose-shell tempfile! write-json concat-ds set-name] :as api} (stan-api)
        data-path (:path (tempfile! ".json"))
        samples-path (:path (tempfile! ".csv"))
        _ (write-json data-path stan-data)
        args (cond-> [(str "num_chains=" chains)
                      (str "num_warmup=" warmup)
                      (str "num_samples=" samples)]
               adapt-delta (into ["adapt" (str "delta=" adapt-delta)])
               true (into ["data" (str "file=" data-path)
                           "output" (str "file=" samples-path)]))
        ret (apply verbose-shell {} (:path model) "sample" args)
        draws (apply concat-ds (map #(read-chain-csv api samples-path %) (range chains)))]
    (assoc ret :samples (set-name draws "model samples"))))

(defn load-stan-code
  "Read the declarative hierarchical Dawid-Skene + IRT 3PL Stan program from classpath."
  []
  (if-let [res (io/resource "loyly_posterior.stan")]
    (slurp res)
    (throw (ex-info "Missing loyly_posterior.stan resource on classpath" {}))))

(def ^:private compiled-model
  (memoize
   (fn [stan-code]
     (let [{:keys [model]} (stan-api)]
       (model stan-code ["STAN_THREADS=true"])))))

(defn- row-medians [beta-cols n-draws]
  (mapv (fn [d]
          (diag/quantile-d (mapv #(nth % d) beta-cols) 0.5))
        (range n-draws)))

(defn- summarize-components [samples {:keys [components containers c-of-k k-of-i]}]
  (let [k-count (count components)
        beta-cols (mapv #(diag/idx-col samples "beta" %) (range k-count))
        n-draws (tc/row-count samples)
        beta-meds (row-medians beta-cols n-draws)]
    (mapv (fn [k]
            (let [bs (nth beta-cols k)
                  rates (diag/idx-col samples "comp_carry" k)
                  below (diag/mean-d (map (fn [b med] (if (< b med) 1.0 0.0)) bs beta-meds))]
              {:component (nth components k)
               :container (nth containers (nth c-of-k k))
               :item_count (count (filter #(= k %) k-of-i))
               :beta_mean (diag/round4 (diag/mean-d bs))
               :carry_prob_mean (diag/round4 (diag/mean-d rates))
               :carry_prob_p05 (diag/round4 (diag/quantile-d rates 0.05))
               :carry_prob_p95 (diag/round4 (diag/quantile-d rates 0.95))
               :p_below_median (diag/round4 below)}))
          (range k-count))))

(defn- item-diagnosis [mean-pg passes obs-count]
  (cond
    (>= mean-pg 0.5) "spec-gap-or-blocked-sense"
    (= passes obs-count) "carried"
    :else "builder-draw-or-mixed"))

(defn- summarize-items [samples {:keys [item-ids components k-of-i obs anchor-map]}]
  (let [obs-by-item (mapv (fn [i] (filterv #(= i (:i %)) obs)) (range (count item-ids)))]
    (->> (for [i (range (count item-ids))
               :let [pgs (diag/idx-col samples "p_gap" i)
                     mean-pg (diag/mean-d pgs)
                     i-obs (nth obs-by-item i)
                     passes (count (filter #(= 1 (:v %)) i-obs))]]
           {:item (nth item-ids i)
            :component (nth components (nth k-of-i i))
            :observed_cycles (count i-obs)
            :observed_passes passes
            :unreached_count (count (filter :unreached? i-obs))
            :anchored_cells (count (filter #(contains? anchor-map [i (:t %)]) i-obs))
            :p_spec_gap (diag/round4 mean-pg)
            :p_spec_gap_p90 (diag/round4 (diag/quantile-d pgs 0.9))
            :diagnosis (item-diagnosis mean-pg passes (count i-obs))})
         (sort-by (comp - :p_spec_gap))
         vec)))

(defn- summarize-graders [samples grader-ids grader-goldens]
  (mapv (fn [g]
          (let [ss (diag/idx-col samples "s_g" g)
                fs (diag/idx-col samples "f_g" g)]
            {:grader (nth grader-ids g)
             :anchored (boolean (nth grader-goldens g))
             :sensitivity_mean (diag/round4 (diag/mean-d ss))
             :false_pass_mean (diag/round4 (diag/mean-d fs))
             :youden_j (diag/round4 (diag/mean-d (mapv - ss fs)))}))
        (range (count grader-ids))))

(defn- summarize-tools [samples tool-ids tool-obs]
  (mapv (fn [j]
          (let [ss (diag/idx-col samples "s_j" j)
                fs (diag/idx-col samples "f_j" j)
                j-obs (filter #(= j (:j %)) tool-obs)]
            {:tool (nth tool-ids j)
             :observations (count j-obs)
             :collapsed_runs (reduce + 0 (map :runs j-obs))
             :sensitivity_mean (diag/round4 (diag/mean-d ss))
             :false_pass_mean (diag/round4 (diag/mean-d fs))
             :youden_j (diag/round4 (diag/mean-d (mapv - ss fs)))}))
        (range (count tool-ids))))

(defn- summarize-containers [samples {:keys [containers c-of-k k-of-i]}]
  (let [i-count (count k-of-i)]
    (mapv (fn [c]
            (let [c-items (filter #(= c (nth c-of-k (nth k-of-i %))) (range i-count))
                  sds (map #(diag/sd-d (diag/idx-col samples "theta_last" %)) c-items)]
              {:container (nth containers c)
               :item_count (count c-items)
               :mean_theta_sd (diag/round4 (diag/mean-d sds))}))
          (range (count containers)))))

(defn- summarize-transition [samples cycles]
  (let [t-count (count cycles)]
    (when (>= t-count 2)
      {:from_cycle (nth cycles (- t-count 2))
       :to_cycle (nth cycles (dec t-count))
       :mean_p_improved (diag/round4 (diag/mean-d (diag/col-vec samples :p_improved)))
       :mean_p_regressed (diag/round4 (diag/mean-d (diag/col-vec samples :p_regressed)))})))

(defn- cycle-ppc-row [samples cycles obs t]
  (let [t-obs (filterv #(= t (:t %)) obs)
        cnt (count t-obs)
        obs-r (if (pos? cnt) (/ (double (count (filter #(= 1 (:v %)) t-obs))) (double cnt)) 0.0)
        pred-r (diag/mean-d (diag/idx-col samples "ppc_cycle_rate" t))]
    {:cycle (nth cycles t)
     :observed (diag/round4 obs-r)
     :predicted (diag/round4 pred-r)
     :abs_err (diag/round4 (Math/abs (- obs-r pred-r)))}))

(defn- summarize-ppc [samples cycles obs]
  (let [n-obs (count obs)
        obs-rate (if (pos? n-obs) (/ (double (count (filter #(= 1 (:v %)) obs))) (double n-obs)) 0.0)
        rep-rates (diag/col-vec samples :ppc_pass_rate)
        bayesian-p (if (seq rep-rates)
                     (diag/mean-d (map #(if (>= (double %) obs-rate) 1.0 0.0) rep-rates))
                     0.5)
        by-cycle (mapv #(cycle-ppc-row samples cycles obs %) (range (count cycles)))
        max-err (if (seq by-cycle) (apply max (map :abs_err by-cycle)) 0.0)]
    {:observed_pass_rate (diag/round4 obs-rate)
     :predicted_pass_rate (diag/round4 (diag/mean-d rep-rates))
     :predicted_p05 (diag/round4 (diag/quantile-d rep-rates 0.05))
     :predicted_p95 (diag/round4 (diag/quantile-d rep-rates 0.95))
     :bayesian_p (diag/round4 bayesian-p)
     :max_cycle_abs_err (diag/round4 max-err)
     :ppc_ok (and (>= bayesian-p 0.05) (<= bayesian-p 0.95) (<= max-err 0.20))
     :by_cycle by-cycle}))

(defn- summarize-instrument [samples oracle-pass oracle-total]
  (let [omegas (diag/col-vec samples :omega)]
    {:omega_mean (diag/round4 (diag/mean-d omegas))
     :omega_sd (diag/round4 (diag/sd-d omegas))
     :oracle_pass oracle-pass
     :oracle_total oracle-total}))

(defn- build-datasets [{:keys [samples comp-rows gap-rows grader-rows ppc]}]
  {:samples samples
   :components (tc/dataset comp-rows {:dataset-name "Components"})
   :gaps (tc/dataset gap-rows {:dataset-name "Ranked Spec Gaps"})
   :graders (tc/dataset grader-rows {:dataset-name "Graders"})
   :ppc (tc/dataset (:by_cycle ppc) {:dataset-name "Posterior Predictive Check"})})

(defn fit-posterior
  "Fit the hierarchical Bayesian harness model via Scicloj cmdstan-clj (Stan NUTS/HMC)
   and return all 6 operator query summaries, PPC, HiBayES diagnostics, and Tablecloth datasets."
  [dataset & {:keys [chains warmup samples rho adapt-delta]
              :or {chains 4 warmup 300 samples 400 rho 0.05 adapt-delta 0.95}}]
  (let [{:keys [cycles item-ids grader-ids tool-ids obs tool-obs anchor-map
                grader-goldens oracle-pass oracle-total]} dataset
        stan-data (ds/export-stan-data dataset :rho rho)
        model (compiled-model (load-stan-code))
        sampling (sample-nuts model stan-data {:chains chains
                                               :warmup warmup
                                               :samples samples
                                               :adapt-delta adapt-delta})
        draws (:samples sampling)
        comp-draws (diag/col-vec draws :spec_completeness)
        ppc (summarize-ppc draws cycles obs)
        comp-rows (summarize-components draws dataset)
        gap-rows (summarize-items draws dataset)
        grader-rows (summarize-graders draws grader-ids grader-goldens)]
    {:schema "loyly.posterior.v1"
     :engine "scicloj/cmdstan-clj+stan-nuts"
     :cycles cycles
     :item_count (count item-ids)
     :observation_count (count obs)
     :tool_observation_count (count (or tool-obs []))
     :anchored_cell_count (count (or anchor-map {}))
     :mcmc {:chains chains :warmup warmup :samples samples
            :adapt_delta adapt-delta :total_draws (tc/row-count draws) :rho rho}
     :diagnostics (diag/compute-stan-diagnostics draws (count grader-ids))
     :ppc ppc
     :instrument (summarize-instrument draws oracle-pass oracle-total)
     :spec_completeness {:mean (diag/round4 (diag/mean-d comp-draws))
                         :p05 (diag/round4 (diag/quantile-d comp-draws 0.05))
                         :p95 (diag/round4 (diag/quantile-d comp-draws 0.95))}
     :components comp-rows
     :ranked_gaps gap-rows
     :both_directions (summarize-transition draws cycles)
     :graders grader-rows
     :tools (summarize-tools draws (or tool-ids []) (or tool-obs []))
     :containers (summarize-containers draws dataset)
     :datasets (build-datasets {:samples draws :comp-rows comp-rows
                                :gap-rows gap-rows :grader-rows grader-rows :ppc ppc})}))

(defn- simulate-cell [^Random rng {:keys [gap-indices true-beta true-nu true-delta true-f true-s k-of-i rho]}
                      {:keys [i t g]}]
  (let [p-z (if (contains? gap-indices i)
              (double rho)
              (diag/sigmoid (+ (nth true-beta (nth k-of-i i)) (nth true-nu i) (nth true-delta t))))
        z (if (< (.nextDouble rng) p-z) 1 0)
        p-v (if (= z 1) (nth true-s g) (nth true-f g))]
    {:i i :t t :g g :v (if (< (.nextDouble rng) p-v) 1 0) :unreached? false}))

(defn- simulate-synthetic-dataset [dataset ^Random rng planted-gaps rho]
  (let [{:keys [cycles item-ids grader-ids components k-of-i obs]} dataset
        i-count (count item-ids)
        idx-pool (ArrayList. (vec (range i-count)))
        _ (Collections/shuffle idx-pool rng)
        gap-indices (set (take (min (max 1 planted-gaps) (max 1 (dec i-count))) idx-pool))
        true-mu (+ 1.5 (* 0.8 (.nextGaussian rng)))
        sim-ctx {:gap-indices gap-indices :k-of-i k-of-i :rho rho
                 :true-beta (mapv (fn [_] (+ true-mu (* 0.5 (.nextGaussian rng)))) (range (count components)))
                 :true-nu (mapv (fn [_] (* 0.4 (.nextGaussian rng))) (range i-count))
                 :true-delta (mapv (fn [_] (* 0.6 (.nextGaussian rng))) (range (count cycles)))
                 :true-f (mapv (fn [_] (+ 0.05 (* 0.15 (.nextDouble rng)))) (range (count grader-ids)))
                 :true-s (mapv (fn [_] (+ 0.88 (* 0.10 (.nextDouble rng)))) (range (count grader-ids)))}]
    {:dataset (assoc dataset :obs (mapv #(simulate-cell rng sim-ctx %) obs)
                     :tool-obs [] :tool-ids [] :anchor-map {})
     :truth {:mu true-mu :spec_completeness (diag/sigmoid true-mu)
             :planted_gaps (set (map #(nth item-ids %) gap-indices))
             :f_g (:true-f sim-ctx) :s_g (:true-s sim-ctx)}}))

(defn- grader-param-mae [graders truth-vals k]
  (diag/mean-d (map (fn [g tv] (Math/abs (- (double (get g k)) (double tv)))) graders truth-vals)))

(defn- run-sbc-replicate [{:keys [dataset rng planted-gaps chains warmup samples rho adapt-delta]} r]
  (let [{sim-ds :dataset :keys [truth]} (simulate-synthetic-dataset dataset rng planted-gaps rho)
        fit (fit-posterior sim-ds :chains chains :warmup warmup :samples samples
                           :rho rho :adapt-delta adapt-delta)
        ranked (:ranked_gaps fit)
        planted (:planted_gaps truth)
        top-k (set (map :item (take (count planted) ranked)))
        sc (:spec_completeness fit)
        true-sc (:spec_completeness truth)]
    {:replicate (inc r)
     :gap_auroc (diag/round4 (diag/gap-auroc ranked planted))
     :top_k_recall (diag/round4 (/ (double (count (filter planted top-k))) (double (count planted))))
     :p_gap_true (diag/round4 (diag/mean-d (map :p_spec_gap (filter #(contains? planted (:item %)) ranked))))
     :p_gap_false (diag/round4 (diag/mean-d (map :p_spec_gap (remove #(contains? planted (:item %)) ranked))))
     :mu_cri90_covered (and (>= true-sc (:p05 sc)) (<= true-sc (:p95 sc)))
     :grader_s_mae (diag/round4 (grader-param-mae (:graders fit) (:s_g truth) :sensitivity_mean))
     :grader_f_mae (diag/round4 (grader-param-mae (:graders fit) (:f_g truth) :false_pass_mean))
     :ppc_ok (get-in fit [:ppc :ppc_ok])}))

(defn- bool-rate [reps k]
  (diag/round4 (diag/mean-d (map #(if (get % k) 1.0 0.0) reps))))

(defn run-sbc
  "Simulation-Based Calibration (SBC) & planted-gap recovery via Scicloj cmdstan-clj NUTS."
  [dataset & {:keys [replicates planted-gaps seed chains warmup samples rho adapt-delta]
              :or {replicates 6 planted-gaps 3 seed 42 chains 2 warmup 200 samples 250 rho 0.05 adapt-delta 0.95}}]
  (let [ctx {:dataset dataset :rng (Random. (long seed)) :planted-gaps planted-gaps
             :chains chains :warmup warmup :samples samples :rho rho :adapt-delta adapt-delta}
        reps (mapv #(run-sbc-replicate ctx %) (range replicates))
        mean-auroc (diag/round4 (diag/mean-d (map :gap_auroc reps)))
        mean-p-true (diag/round4 (diag/mean-d (map :p_gap_true reps)))
        mean-p-false (diag/round4 (diag/mean-d (map :p_gap_false reps)))]
    {:schema "loyly.posterior-sbc.v1"
     :engine "scicloj/cmdstan-clj+stan-nuts"
     :plate_cycles (count (:cycles dataset))
     :plate_items (count (:item-ids dataset))
     :plate_observations (count (:obs dataset))
     :replicates replicates
     :planted_gaps planted-gaps
     :mean_gap_auroc mean-auroc
     :mean_top_k_recall (diag/round4 (diag/mean-d (map :top_k_recall reps)))
     :mean_p_gap_true mean-p-true
     :mean_p_gap_false mean-p-false
     :gap_separation (diag/round4 (- mean-p-true mean-p-false))
     :mu_cri90_coverage (bool-rate reps :mu_cri90_covered)
     :grader_s_mae (diag/round4 (diag/mean-d (map :grader_s_mae reps)))
     :grader_f_mae (diag/round4 (diag/mean-d (map :grader_f_mae reps)))
     :ppc_pass_rate (bool-rate reps :ppc_ok)
     :sbc_ok (and (>= mean-auroc 0.85) (> (- mean-p-true mean-p-false) 0.15))
     :replicates_detail reps}))
