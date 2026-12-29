(ns loyly.posterior.diagnostics
  "Pure statistical summaries, MCMC convergence diagnostics, and SBC metrics."
  (:require [tablecloth.api :as tc]))

(defn sigmoid ^double [^double x]
  (cond
    (>= x 35.0) 1.0
    (<= x -35.0) 0.0
    :else (/ 1.0 (+ 1.0 (Math/exp (- x))))))

(defn mean-d ^double [xs]
  (if (seq xs)
    (/ (double (reduce + 0.0 xs)) (double (count xs)))
    0.0))

(defn sum-sq-dev ^double [xs ^double m]
  (reduce (fn [^double acc ^double x]
            (let [d (- x m)] (+ acc (* d d))))
          0.0 xs))

(defn sd-d ^double [xs]
  (let [n (count xs)]
    (if (< n 2)
      0.0
      (Math/sqrt (/ (sum-sq-dev xs (mean-d xs)) (double (dec n)))))))

(defn quantile-d ^double [xs ^double q]
  (let [s (vec (sort xs))
        n (count s)]
    (if (zero? n)
      0.0
      (double (nth s (min (dec n) (max 0 (int (Math/floor (* q (dec n)))))))))))

(defn round4 ^double [^double x]
  (/ (Math/round (* x 10000.0)) 10000.0))

(defn- lag-autocorr ^double [v ^double m ^double denom ^long lag]
  (let [lim (- (count v) lag)]
    (loop [i 0 acc 0.0]
      (if (>= i lim)
        (/ acc denom)
        (recur (inc i)
               (+ acc (* (- (double (nth v i)) m)
                         (- (double (nth v (+ i lag))) m))))))))

(defn- geyer-pair-sum ^double [v ^double m ^double denom ^long max-lag]
  (->> (range 1 max-lag 2)
       (map #(+ (lag-autocorr v m denom %) (lag-autocorr v m denom (inc %))))
       (take-while pos?)
       (reduce + 0.0)))

(defn ess-1d
  "Geyer initial-positive-sequence effective sample size (ESS / n_eff) for a 1D draw vector."
  [xs]
  (let [v (vec xs)
        n (count v)]
    (if (< n 4)
      (double n)
      (let [m (mean-d v)
            var0 (/ (sum-sq-dev v m) (double n))]
        (if (<= var0 1.0e-15)
          (double n)
          (let [max-lag (min (dec n) (int (/ n 2)))
                rho-sum (geyer-pair-sum v m (* (double n) var0) max-lag)
                tau (max 1.0 (+ 1.0 (* 2.0 rho-sum)))]
            (round4 (min (double n) (max 1.0 (/ (double n) tau))))))))))

(defn- chain-variance ^double [xs]
  (let [s (sd-d xs)] (* s s)))

(defn split-r-hat
  "Split-chain Gelman-Rubin R-hat diagnostic over a draw sequence."
  [xs]
  (let [v (vec xs)
        half (quot (count v) 2)]
    (if (< half 4)
      1.0
      (let [c1 (subvec v 0 half)
            c2 (subvec v half (* 2 half))
            w (* 0.5 (+ (chain-variance c1) (chain-variance c2)))]
        (if (<= w 1.0e-15)
          1.0
          (let [dm (- (mean-d c1) (mean-d c2))
                b (* (double half) 0.5 dm dm)
                var-hat (+ (* (/ (double (dec half)) (double half)) w)
                           (/ b (double half)))]
            (round4 (Math/sqrt (max 1.0 (/ var-hat w))))))))))

(defn col-vec
  "Extract a numeric column from a Tablecloth / tech.v3.dataset as a vector of doubles."
  [ds col-kw]
  (if-let [col (get ds col-kw)]
    (mapv double col)
    []))

(defn idx-col
  "Extract a 1-indexed Stan vector parameter column `prefix.<idx>` as doubles."
  [ds prefix idx]
  (col-vec ds (keyword (str prefix "." (inc idx)))))

(defn compute-stan-diagnostics
  "Compute HiBayES-grade NUTS/HMC convergence diagnostics from CmdStan draw dataset."
  [samples g-count]
  (let [mu-xs (col-vec samples :mu)
        pi-xs (col-vec samples :pi)
        ess-mu (ess-1d mu-xs)
        ess-pi (ess-1d pi-xs)
        rhat-mu (split-r-hat mu-xs)
        rhat-pi (split-r-hat pi-xs)
        f-ess (mapv #(ess-1d (idx-col samples "f_g" %)) (range g-count))
        min-f-ess (if (seq f-ess) (apply min f-ess) (double (tc/row-count samples)))
        min-ess (min ess-mu ess-pi min-f-ess)
        max-rhat (max rhat-mu rhat-pi)
        divs (count (filter #(>= (double %) 1.0) (col-vec samples :divergent__)))]
    {:ess_mu ess-mu
     :ess_pi ess-pi
     :ess_min_grader_f (round4 min-f-ess)
     :ess_min (round4 min-ess)
     :split_rhat_mu rhat-mu
     :split_rhat_pi rhat-pi
     :max_split_rhat (round4 max-rhat)
     :divergences divs
     :diagnostics_ok (and (>= min-ess 20.0) (<= max-rhat 1.15) (zero? divs))}))

(defn- pair-win-score ^double [^double ps ^double ns]
  (cond (> ps ns) 1.0 (= ps ns) 0.5 :else 0.0))

(defn gap-auroc
  "Compute AUROC of ranked P(spec gap) predictions against a planted-gap item set."
  [ranked-gaps planted-set]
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
