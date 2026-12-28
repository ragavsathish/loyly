(ns loyly.posterior.math
  "Pure numeric primitives and 1D MCMC convergence diagnostics for loyly.posterior.")

(defn sigmoid ^double [^double x]
  (cond
    (>= x 35.0) 1.0
    (<= x -35.0) 0.0
    :else (/ 1.0 (+ 1.0 (Math/exp (- x))))))

(defn logit ^double [^double p]
  (let [pc (min (- 1.0 1.0e-9) (max 1.0e-9 p))]
    (Math/log (/ pc (- 1.0 pc)))))

(defn softplus ^double [^double x]
  (if (> x 30.0) x (Math/log1p (Math/exp x))))

(defn log-sum-exp ^double [^double a ^double b]
  (let [m (Math/max a b)]
    (if (Double/isInfinite m)
      m
      (+ m (Math/log (+ (Math/exp (- a m)) (Math/exp (- b m))))))))

(defn log-normal ^double [^double x ^double mu ^double sd]
  (let [z (/ (- x mu) sd)]
    (- (* -0.5 z z) (Math/log sd))))

(defn log-half-normal ^double [^double x ^double sd]
  (if (<= x 0.0)
    Double/NEGATIVE_INFINITY
    (log-normal x 0.0 sd)))

(defn log-beta ^double [^double p ^double a ^double b]
  (if (or (<= p 0.0) (>= p 1.0))
    Double/NEGATIVE_INFINITY
    (+ (* (- a 1.0) (Math/log p))
       (* (- b 1.0) (Math/log (- 1.0 p))))))

(defn log-bern ^double [^double p ^long y]
  (let [pc (min (- 1.0 1.0e-12) (max 1.0e-12 p))]
    (if (= y 1) (Math/log pc) (Math/log (- 1.0 pc)))))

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
  "Geyer initial-positive-sequence effective sample size (ESS / n_eff) for a 1D chain."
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
  "Split-chain Gelman-Rubin R-hat diagnostic by halving a post-warmup chain."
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

(defn compute-diagnostics
  "Compute ESS and split-R-hat convergence diagnostics for post-warmup MCMC draws."
  [post G]
  (let [mu-xs (mapv :mu post)
        pi-xs (mapv :pi post)
        ess-mu (ess-1d mu-xs)
        ess-pi (ess-1d pi-xs)
        rhat-mu (split-r-hat mu-xs)
        rhat-pi (split-r-hat pi-xs)
        grader-f-ess (mapv #(ess-1d (mapv (fn [st] (nth (:f-g st) %)) post)) (range G))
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
