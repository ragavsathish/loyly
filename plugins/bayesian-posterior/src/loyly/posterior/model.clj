(ns loyly.posterior.model
  "Hierarchical Dawid-Skene + IRT 3PL log-posterior, MH kernels, and Posterior Predictive Check."
  (:require [loyly.posterior.math :as m])
  (:import [java.util Random]))

(defn reporter-s ^double [^double f ^double eta]
  (m/sigmoid (+ (m/logit f) (m/softplus eta))))

(defn grader-s-vec [st grader-goldens]
  (mapv (fn [g f e sa]
          (if (nth grader-goldens g) sa (reporter-s f e)))
        (range (count (:f-g st)))
        (:f-g st)
        (:eta-g st)
        (:s-anchor st)))

(defn- cell-log-liks [{:keys [anchor-map i t ^double beta-k ^double nu-i deltas ^double rho]}
                      ^double s ^double f ^long y]
  (if-let [z-det (get anchor-map [i t])]
    (let [z (double z-det)
          ll (m/log-bern (+ (* z s) (* (- 1.0 z) f)) y)]
      [ll ll])
    (let [th (m/sigmoid (+ beta-k nu-i (double (nth deltas t))))
          p0 (+ (* th s) (* (- 1.0 th) f))
          p1 (+ (* rho s) (* (- 1.0 rho) f))]
      [(m/log-bern p0 y) (m/log-bern p1 y)])))

(defn- accumulate-obs-liks [init-ll obs-xs item-ctx {:keys [s-vec f-vec rep-key val-key]}]
  (reduce
   (fn [[^double ll0 ^double ll1] o]
     (let [rep (get o rep-key)
           [^double d0 ^double d1]
           (cell-log-liks (assoc item-ctx :t (:t o))
                          (double (nth s-vec rep))
                          (double (nth f-vec rep))
                          (long (get o val-key)))]
       [(+ ll0 d0) (+ ll1 d1)]))
   init-ll
   obs-xs))

(defn item-log-liks
  "Compute [ll-no-gap ll-gap] for item i across grader verdicts and layered tool results."
  [item-ctx {:keys [obs-by-i tool-by-i s-gs f-gs s-js f-js]}]
  (-> [0.0 0.0]
      (accumulate-obs-liks obs-by-i item-ctx {:s-vec s-gs :f-vec f-gs :rep-key :g :val-key :v})
      (accumulate-obs-liks tool-by-i item-ctx {:s-vec s-js :f-vec f-js :rep-key :j :val-key :r})))

(defn- log-prior-graders [{:keys [f-g eta-g s-anchor]} grader-goldens]
  (reduce
   (fn [^double acc g]
     (if-let [{:keys [a b c d]} (nth grader-goldens g)]
       (+ acc (m/log-beta (nth s-anchor g) a b) (m/log-beta (nth f-g g) c d))
       (+ acc (m/log-beta (nth f-g g) 1.0 9.0) (m/log-normal (nth eta-g g) 4.4 1.0))))
   0.0 (range (count f-g))))

(defn- log-prior-tools [{:keys [f-j eta-j]}]
  (reduce
   (fn [^double acc j]
     (+ acc (m/log-beta (nth f-j j) 1.0 9.0) (m/log-normal (nth eta-j j) 4.4 1.0)))
   0.0 (range (count f-j))))

(defn- log-prior-hierarchy [{:keys [mu sC sK sI sT pi alpha beta nu delta]} c-of-k]
  (+ (m/log-normal mu 0.0 1.5)
     (m/log-half-normal sC 1.0)
     (m/log-half-normal sK 1.0)
     (m/log-half-normal sI 1.0)
     (m/log-half-normal sT 1.0)
     (m/log-beta pi 1.0 4.0)
     (double (reduce + 0.0 (map #(m/log-normal % mu sC) alpha)))
     (double (reduce + 0.0 (map-indexed (fn [k bk] (m/log-normal bk (nth alpha (nth c-of-k k)) sK)) beta)))
     (double (reduce + 0.0 (map #(m/log-normal % 0.0 sI) nu)))
     (double (reduce + 0.0 (map #(m/log-normal % 0.0 sT) delta)))))

(defn total-log-posterior
  "Evaluate total unnormalized log-posterior for `state` given pre-indexed `model-ctx`."
  [state {:keys [obs-by-item tool-by-item anchor-map grader-goldens k-of-i c-of-k rho]}]
  (let [{:keys [pi beta nu delta f-g f-j eta-j]} state
        log-pi (Math/log (max 1.0e-12 pi))
        log-1m-pi (Math/log (max 1.0e-12 (- 1.0 pi)))
        rep-vecs {:s-gs (grader-s-vec state grader-goldens)
                  :f-gs f-g
                  :s-js (mapv reporter-s f-j eta-j)
                  :f-js f-j}
        lp-priors (+ (log-prior-hierarchy state c-of-k)
                     (log-prior-graders state grader-goldens)
                     (log-prior-tools state))
        lp-obs (reduce
                (fn [^double acc i]
                  (let [item-ctx {:anchor-map anchor-map :i i
                                  :beta-k (nth beta (nth k-of-i i))
                                  :nu-i (nth nu i) :deltas delta :rho rho}
                        obs-spec (assoc rep-vecs
                                        :obs-by-i (nth obs-by-item i)
                                        :tool-by-i (nth tool-by-item i))
                        [^double ll0 ^double ll1] (item-log-liks item-ctx obs-spec)]
                    (+ acc (m/log-sum-exp (+ log-1m-pi ll0) (+ log-pi ll1)))))
                0.0 (range (count k-of-i)))]
    (+ lp-priors lp-obs)))

(defn mh-step
  "Single Metropolis-Hastings transition step."
  [{:keys [rng state lp propose-fn log-post-fn]}]
  (let [[cand log-hastings] (propose-fn rng state)
        cand-lp (log-post-fn cand)]
    (if (and (Double/isFinite cand-lp)
             (< (Math/log (.nextDouble ^Random rng)) (+ (- cand-lp lp) log-hastings)))
      [cand cand-lp]
      [state lp])))

(defn propose-normal [path ^double step]
  (fn [^Random rng st]
    [(update-in st path #(+ ^double % (* step (.nextGaussian rng)))) 0.0]))

(defn propose-pos [path ^double step]
  (fn [^Random rng st]
    (let [cur (double (get-in st path))
          prop (* cur (Math/exp (* step (.nextGaussian rng))))]
      [(assoc-in st path prop) (Math/log (/ prop cur))])))

(defn propose-unit [path ^double step]
  (fn [^Random rng st]
    (let [cur (double (get-in st path))
          prop (m/sigmoid (+ (m/logit cur) (* step (.nextGaussian rng))))
          j-cur (* cur (- 1.0 cur))
          j-prop (* prop (- 1.0 prop))]
      [(assoc-in st path prop) (Math/log (/ (max 1.0e-12 j-prop) (max 1.0e-12 j-cur)))])))

(defn- cell-pass-prob [{:keys [st gp k-of-i anchor-map rho]} {:keys [i t]}]
  (if-let [z (get anchor-map [i t])]
    (double z)
    (let [th (m/sigmoid (+ (double (nth (:beta st) (nth k-of-i i)))
                           (double (nth (:nu st) i))
                           (double (nth (:delta st) t))))
          pgi (double (nth gp i))]
      (+ (* (- 1.0 pgi) th) (* pgi (double rho))))))

(defn- simulate-draw-hits [^Random rng draw-ctx obs T]
  (let [{:keys [s-gs f-gs]} draw-ctx
        t-hits (int-array T)
        total-hits (reduce
                    (fn [^long acc o]
                      (let [pz (cell-pass-prob draw-ctx o)
                            sg (double (nth s-gs (:g o)))
                            fg (double (nth f-gs (:g o)))
                            p-obs (+ (* pz sg) (* (- 1.0 pz) fg))
                            hit (if (< (.nextDouble rng) p-obs) 1 0)]
                        (when (= 1 hit) (aset t-hits (:t o) (inc (aget t-hits (:t o)))))
                        (+ acc hit)))
                    0 obs)]
    {:total-hits total-hits :t-hits t-hits}))

(defn- cycle-ppc-row [{:keys [cycles obs-by-t cyc-pred-sums n-draws]} t]
  (let [t-obs (nth obs-by-t t)
        cnt (count t-obs)
        o-r (if (pos? cnt) (/ (double (count (filter #(= 1 (:v %)) t-obs))) (double cnt)) 0.0)
        p-r (if (pos? n-draws) (/ (aget ^doubles cyc-pred-sums t) (double n-draws)) 0.0)]
    {:cycle (nth cycles t)
     :observed (m/round4 o-r)
     :predicted (m/round4 p-r)
     :abs_err (m/round4 (Math/abs (- o-r p-r)))}))

(defn- add-cycle-pred-rates! [^doubles cyc-pred-sums ^ints t-hits obs-by-t]
  (dotimes [t (count obs-by-t)]
    (let [cnt (count (nth obs-by-t t))]
      (when (pos? cnt)
        (aset cyc-pred-sums t (+ (aget cyc-pred-sums t)
                                 (/ (double (aget t-hits t)) (double cnt))))))))

(defn- run-ppc-draws [{:keys [post g-probs obs k-of-i anchor-map grader-goldens rho seed]} obs-by-t]
  (let [rng (Random. (+ (long seed) 7919))
        n-obs (double (count obs))
        T (count obs-by-t)
        n-draws (count post)
        rep-rates (double-array n-draws)
        cyc-pred-sums (double-array T)]
    (doseq [di (range n-draws)
            :let [st (nth post di)
                  draw-ctx {:st st :gp (nth g-probs di) :k-of-i k-of-i
                            :anchor-map anchor-map :rho rho
                            :s-gs (grader-s-vec st grader-goldens) :f-gs (:f-g st)}
                  {:keys [total-hits t-hits]} (simulate-draw-hits rng draw-ctx obs T)]]
      (aset rep-rates di (if (pos? n-obs) (/ (double total-hits) n-obs) 0.0))
      (add-cycle-pred-rates! cyc-pred-sums t-hits obs-by-t))
    {:rep-rates (vec rep-rates) :cyc-pred-sums cyc-pred-sums}))

(defn- observed-pass-rate [obs]
  (let [n (count obs)]
    (if (pos? n) (/ (double (count (filter #(= 1 (:v %)) obs))) (double n)) 0.0)))

(defn compute-ppc
  "Posterior Predictive Check (Carpenter et al. 2405.19521): replicate observed
   verdicts from posterior draws and verify calibration."
  [{:keys [post obs cycles] :as ppc-ctx}]
  (let [obs-rate (observed-pass-rate obs)
        T (count cycles)
        obs-by-t (mapv (fn [t] (filterv #(= t (:t %)) obs)) (range T))
        {:keys [rep-rates cyc-pred-sums]} (run-ppc-draws ppc-ctx obs-by-t)
        bayesian-p (if (seq rep-rates) (m/mean-d (map #(if (>= (double %) obs-rate) 1.0 0.0) rep-rates)) 0.5)
        by-cycle (mapv #(cycle-ppc-row {:cycles cycles :obs-by-t obs-by-t
                                        :cyc-pred-sums cyc-pred-sums :n-draws (count post)} %)
                       (range T))
        max-err (if (seq by-cycle) (apply max (map :abs_err by-cycle)) 0.0)]
    {:observed_pass_rate (m/round4 obs-rate)
     :predicted_pass_rate (m/round4 (m/mean-d rep-rates))
     :predicted_p05 (m/round4 (m/quantile-d rep-rates 0.05))
     :predicted_p95 (m/round4 (m/quantile-d rep-rates 0.95))
     :bayesian_p (m/round4 bayesian-p)
     :max_cycle_abs_err (m/round4 max-err)
     :ppc_ok (and (>= bayesian-p 0.05) (<= bayesian-p 0.95) (<= max-err 0.20))
     :by_cycle by-cycle}))
