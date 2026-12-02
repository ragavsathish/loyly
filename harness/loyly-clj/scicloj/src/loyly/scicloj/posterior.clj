(ns loyly.scicloj.posterior
  "Scicloj (Noj + Fastmath + Tablecloth + Tableplot + Clay) hierarchical
   Bayesian posterior over clean-room cycle evidence.

   Implements the generative model from docs/wow/architecture.md and
   Harness_Posterior.md (Carpenter et al. hierarchical Dawid-Skene + IRT 3PL):
     - C4 plates: mu -> alpha_c -> beta_k -> nu_i
     - Spec gap g_i ~ Bern(pi) vs cycle/builder draw delta_t
     - Reporter reliability (s, f) with s > f via softplus(eta)
     - Unreached verdict === v = 0 (INV-6)
     - Instrument truth omega ~ Beta(50, 1) updated by oracle goldens o_n

   Runs multi-chain MCMC on JVM Clojure using Fastmath distributions and
   Mersenne Twister RNGs, builds Tablecloth datasets, computes Gelman-Rubin
   R-hat diagnostics, and optionally renders a standalone Clay/Plotly notebook."
  (:require [cheshire.core :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [fastmath.core :as m]
            [fastmath.random :as fr]
            [fastmath.stats :as stats]
            [scicloj.kindly.v4.kind :as kind]
            [scicloj.tableplot.v1.plotly :as plotly]
            [tablecloth.api :as tc]))

;; ---------------------------------------------------------------------------
;; Mathematical helpers via Fastmath
;; ---------------------------------------------------------------------------

(def ^:private d-mu (fr/distribution :normal {:mu 0.0 :sd 1.5}))
(def ^:private d-half-n (fr/distribution :normal {:mu 0.0 :sd 1.0}))
(def ^:private d-pi (fr/distribution :beta {:alpha 1.0 :beta 4.0}))
(def ^:private d-f (fr/distribution :beta {:alpha 1.0 :beta 9.0}))
(def ^:private d-eta (fr/distribution :normal {:mu 4.4 :sd 1.0}))

(defn- clamped-sigmoid ^double [^double x]
  (cond
    (>= x 35.0) 1.0
    (<= x -35.0) 0.0
    :else (m/sigmoid x)))

(defn- clamped-logit ^double [^double p]
  (m/logit (min (- 1.0 1.0e-9) (max 1.0e-9 p))))

(defn- softplus ^double [^double x]
  (if (> x 30.0) x (m/log1p (m/exp x))))

(defn- log-sum-exp ^double [^double a ^double b]
  (let [mx (max a b)]
    (if (Double/isInfinite mx)
      mx
      (+ mx (m/log (+ (m/exp (- a mx)) (m/exp (- b mx))))))))

(defn- log-half-normal ^double [^double x]
  (if (<= x 0.0)
    Double/NEGATIVE_INFINITY
    (+ (m/log 2.0) (fr/lpdf d-half-n x))))

(defn- log-bern ^double [^double p ^long y]
  (let [pc (min (- 1.0 1.0e-12) (max 1.0e-12 p))]
    (if (= y 1) (m/log pc) (m/log (- 1.0 pc)))))

(defn- reporter-s ^double [^double f ^double eta]
  (clamped-sigmoid (+ (clamped-logit f) (softplus eta))))

(defn- round4 ^double [^double x]
  (/ (Math/round (* x 10000.0)) 10000.0))

;; ---------------------------------------------------------------------------
;; Dataset loading (cycles + C4 plate model.json)
;; ---------------------------------------------------------------------------

(defn- read-json-file [f]
  (json/parse-string (slurp f)))

(defn- discover-model-file [root]
  (let [proj-dir (io/file root "harness" "project")]
    (when (.isDirectory proj-dir)
      (->> (.listFiles proj-dir)
           (filter #(.isDirectory ^java.io.File %))
           (sort-by #(.getName ^java.io.File %))
           (map #(io/file % "model.json"))
           (filter #(.isFile ^java.io.File %))
           first))))

(defn- infer-plates [item-ids model]
  (if model
    (let [containers (vec (get model "containers"))
          c-names (mapv #(get % "id") containers)
          comps (vec (for [[ci c] (map-indexed vector containers)
                           comp (get c "components")]
                       (assoc comp :c-idx ci)))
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
      {:containers c-names :components k-names :c-of-k c-of-k :k-of-i k-of-i :nondet-items nondet})
    (let [prefixes (vec (sort (distinct (map #(first (str/split % #"-")) item-ids))))
          p-idx (into {} (map-indexed (fn [idx p] [p idx]) prefixes))]
      {:containers ["app"]
       :components (mapv #(str "slice-" %) prefixes)
       :c-of-k (vec (repeat (count prefixes) 0))
       :k-of-i (mapv #(get p-idx (first (str/split % #"-")) 0) item-ids)
       :nondet-items #{}})))

(defn load-cycle-dataset
  "Load filed cycles from `cycles-dir` and C4 plates from `model-path`."
  [{:keys [cycles-dir model-path oracle-pass oracle-total]
    :or {oracle-pass 114 oracle-total 114}}]
  (let [cdir (io/file cycles-dir)
        dirs (->> (.listFiles cdir)
                  (filter #(.isDirectory ^java.io.File %))
                  (filter #(.isFile (io/file % "scores.json")))
                  (sort-by #(.getName ^java.io.File %)))
        cycles (mapv (fn [^java.io.File d]
                       (let [scores (read-json-file (io/file d "scores.json"))
                             oci-f (io/file d "oci.json")
                             oci (when (.isFile oci-f) (read-json-file oci-f))]
                         {:cycle (.getName d)
                          :items (get scores "items")
                          :grader (or (get-in oci ["models" "grader"])
                                      (get oci "driver")
                                      "default-grader")}))
                     dirs)
        _ (when (empty? cycles)
            (throw (ex-info (str "No scored cycles in " cycles-dir) {:cycles-dir cycles-dir})))
        item-ids (vec (sort (distinct (for [c cycles it (:items c)] (get it "id")))))
        i-index (into {} (map-indexed (fn [idx id] [id idx]) item-ids))
        grader-ids (vec (sort (distinct (map :grader cycles))))
        g-index (into {} (map-indexed (fn [idx gid] [gid idx]) grader-ids))
        model (when (and model-path (.isFile (io/file model-path)))
                (read-json-file (io/file model-path)))
        plates (infer-plates item-ids model)
        obs (vec (for [[ti c] (map-indexed vector cycles)
                       it (:items c)
                       :let [iid (get it "id")
                             ev (str (get it "evidence"))
                             unreached? (str/starts-with? (str/lower-case (str/trim ev)) "not reached:")
                             verdict (if (and (= "pass" (get it "verdict")) (not unreached?)) 1 0)]]
                   {:i (get i-index iid) :t ti :g (get g-index (:grader c))
                    :v verdict :unreached? unreached?}))]
    (assoc plates
           :cycles (mapv :cycle cycles)
           :item-ids item-ids
           :grader-ids grader-ids
           :obs obs
           :oracle-pass oracle-pass
           :oracle-total oracle-total)))

;; ---------------------------------------------------------------------------
;; Collapsed Hierarchical Bayesian MCMC (Fastmath distributions + RNG)
;; ---------------------------------------------------------------------------

(defn- item-log-liks [obs-by-i beta-k nu-i deltas s-gs f-gs rho]
  (let [bk (double beta-k)
        ni (double nu-i)
        rh (double rho)]
    (loop [xs obs-by-i ll0 0.0 ll1 0.0]
      (if-let [{:keys [t g v]} (first xs)]
        (let [th (clamped-sigmoid (+ bk ni (double (nth deltas t))))
              sg (double (nth s-gs g))
              fg (double (nth f-gs g))
              p0 (+ (* th sg) (* (- 1.0 th) fg))
              p1 (+ (* rh sg) (* (- 1.0 rh) fg))]
          (recur (next xs) (+ ll0 (log-bern p0 v)) (+ ll1 (log-bern p1 v))))
        [ll0 ll1]))))

(defn- log-posterior [st obs-by-item k-of-i c-of-k rho]
  (let [{:keys [mu sC sK sI sT pi alpha beta nu delta f-g eta-g]} st]
    (if (or (<= sC 0.0) (<= sK 0.0) (<= sI 0.0) (<= sT 0.0)
            (<= pi 0.0) (>= pi 1.0)
            (some #(or (<= ^double % 0.0) (>= ^double % 1.0)) f-g))
      Double/NEGATIVE_INFINITY
      (let [d-alpha (fr/distribution :normal {:mu mu :sd sC})
            d-nu (fr/distribution :normal {:mu 0.0 :sd sI})
            d-delta (fr/distribution :normal {:mu 0.0 :sd sT})
            log-pi (m/log pi)
            log-1m-pi (m/log (- 1.0 pi))
            s-gs (mapv reporter-s f-g eta-g)
            lp-priors
            (+ (fr/lpdf d-mu mu)
               (log-half-normal sC) (log-half-normal sK)
               (log-half-normal sI) (log-half-normal sT)
               (fr/lpdf d-pi pi)
               (reduce + 0.0 (map #(fr/lpdf d-alpha %) alpha))
               (reduce + 0.0
                       (map-indexed
                        (fn [k bk]
                          (fr/lpdf (fr/distribution :normal {:mu (nth alpha (nth c-of-k k)) :sd sK}) bk))
                        beta))
               (reduce + 0.0 (map #(fr/lpdf d-nu %) nu))
               (reduce + 0.0 (map #(fr/lpdf d-delta %) delta))
               (reduce + 0.0 (map #(fr/lpdf d-f %) f-g))
               (reduce + 0.0 (map #(fr/lpdf d-eta %) eta-g)))
            lp-obs
            (reduce
             (fn [^double acc i]
               (let [[^double ll0 ^double ll1]
                     (item-log-liks (nth obs-by-item i)
                                    (nth beta (nth k-of-i i))
                                    (nth nu i) delta s-gs f-g rho)]
                 (+ acc (log-sum-exp (+ log-1m-pi ll0) (+ log-pi ll1)))))
             0.0 (range (count k-of-i)))]
        (+ lp-priors lp-obs)))))

(defn- mh-step [rng st lp prop-fn lp-fn]
  (let [[cand log-h] (prop-fn rng st)
        cand-lp (lp-fn cand)]
    (if (and (Double/isFinite cand-lp)
             (< (m/log (fr/drandom rng)) (+ (- cand-lp lp) log-h)))
      [cand cand-lp]
      [st lp])))

(defn- prop-normal [path ^double step]
  (fn [rng st]
    [(update-in st path #(+ ^double % (* step (fr/grandom rng)))) 0.0]))

(defn- prop-pos [path ^double step]
  (fn [rng st]
    (let [cur ^double (get-in st path)
          nxt (* cur (m/exp (* step (fr/grandom rng))))]
      [(assoc-in st path nxt) (m/log (/ nxt cur))])))

(defn- prop-unit [path ^double step]
  (fn [rng st]
    (let [cur ^double (get-in st path)
          nxt (clamped-sigmoid (+ (clamped-logit cur) (* step (fr/grandom rng))))
          jc (* cur (- 1.0 cur))
          jn (* nxt (- 1.0 nxt))]
      [(assoc-in st path nxt) (m/log (/ (max 1.0e-12 jn) (max 1.0e-12 jc)))])))

(defn- run-chain [obs-by-item k-of-i c-of-k C K I T G {:keys [seed warmup samples rho]}]
  (let [rng (fr/rng :mersenne seed)
        init {:mu (+ 0.5 (* 0.3 (fr/grandom rng)))
              :sC 0.5 :sK 0.6 :sI 0.8 :sT 0.6 :pi 0.15
              :alpha (vec (repeat C 0.8))
              :beta (vec (repeat K 0.8))
              :nu (vec (repeat I 0.0))
              :delta (vec (repeat T 0.0))
              :f-g (vec (repeat G 0.08))
              :eta-g (vec (repeat G 4.4))}
        lp-fn #(log-posterior % obs-by-item k-of-i c-of-k rho)
        props (vec (concat
                    [(prop-normal [:mu] 0.35)
                     (prop-pos [:sC] 0.25) (prop-pos [:sK] 0.25)
                     (prop-pos [:sI] 0.25) (prop-pos [:sT] 0.25)
                     (prop-unit [:pi] 0.35)]
                    (for [c (range C)] (prop-normal [:alpha c] 0.35))
                    (for [k (range K)] (prop-normal [:beta k] 0.35))
                    (for [i (range I)] (prop-normal [:nu i] 0.45))
                    (for [t (range T)] (prop-normal [:delta t] 0.35))
                    (for [g (range G)] (prop-unit [:f-g g] 0.30))
                    (for [g (range G)] (prop-normal [:eta-g g] 0.35))))
        draws (transient [])]
    (loop [iter 0 st init lp (lp-fn init)]
      (if (>= iter (+ warmup samples))
        (persistent! draws)
        (let [[st' lp'] (reduce (fn [[s l] pf] (mh-step rng s l pf lp-fn)) [st lp] props)]
          (when (>= iter warmup) (conj! draws st'))
          (recur (inc iter) st' lp'))))))

(defn- gelman-rubin-rhat
  "Compute classic Gelman-Rubin R-hat across chains for a scalar draw extractor."
  [chains f]
  (let [m (double (count chains))
        n (double (count (first chains)))
        chain-vals (mapv #(mapv f %) chains)
        means (mapv stats/mean chain-vals)
        vars (mapv stats/variance chain-vals)
        W (stats/mean vars)
        B (* n (stats/variance means))
        var-hat (+ (* (/ (- n 1.0) n) W) (* (/ 1.0 n) B))]
    (if (<= W 1.0e-12)
      1.0
      (round4 (Math/sqrt (/ var-hat W))))))

(defn fit-posterior
  "Run multi-chain MCMC on JVM Clojure with Fastmath and summarize into
   Tablecloth datasets + structured report."
  [dataset & {:keys [chains warmup samples seed rho]
              :or {chains 2 warmup 600 samples 1200 seed 42 rho 0.05}}]
  (let [{:keys [cycles item-ids grader-ids containers components c-of-k k-of-i obs
                oracle-pass oracle-total]} dataset
        C (count containers) K (count components) I (count item-ids)
        T (count cycles) G (count grader-ids)
        obs-by-item (vec (for [i (range I)] (vec (filter #(= i (:i %)) obs))))
        chain-draws (vec (pmap (fn [ci]
                                 (run-chain obs-by-item k-of-i c-of-k C K I T G
                                            {:seed (+ seed (* 1009 ci))
                                             :warmup warmup :samples samples :rho rho}))
                               (range chains)))
        post (vec (apply concat chain-draws))
        rhat-mu (gelman-rubin-rhat chain-draws :mu)
        comp-draws (mapv #(clamped-sigmoid (:mu %)) post)
        g-probs (mapv (fn [st]
                        (let [log-pi (m/log (:pi st))
                              log-1m-pi (m/log (- 1.0 (:pi st)))
                              s-gs (mapv reporter-s (:f-g st) (:eta-g st))]
                          (mapv (fn [i]
                                  (let [[^double ll0 ^double ll1]
                                        (item-log-liks (nth obs-by-item i)
                                                       (nth (:beta st) (nth k-of-i i))
                                                       (nth (:nu st) i)
                                                       (:delta st) s-gs (:f-g st) rho)
                                        a (+ log-pi ll1)
                                        b (+ log-1m-pi ll0)]
                                    (m/exp (- a (log-sum-exp a b)))))
                                (range I))))
                      post)
        beta-meds (mapv #(stats/median (:beta %)) post)
        comp-rows
        (mapv (fn [k]
                (let [bs (mapv #(nth (:beta %) k) post)
                      rates (mapv clamped-sigmoid bs)
                      below (stats/mean (map (fn [b med] (if (< b med) 1.0 0.0)) bs beta-meds))]
                  {:component (nth components k)
                   :container (nth containers (nth c-of-k k))
                   :items (count (filter #(= k %) k-of-i))
                   :beta_mean (round4 (stats/mean bs))
                   :carry_mean (round4 (stats/mean rates))
                   :carry_p05 (round4 (stats/quantile rates 0.05))
                   :carry_p95 (round4 (stats/quantile rates 0.95))
                   :p_below_median (round4 below)}))
              (range K))
        gap-rows
        (->> (for [i (range I)
                   :let [pgs (mapv #(nth % i) g-probs)
                         i-obs (nth obs-by-item i)
                         passes (count (filter #(= 1 (:v %)) i-obs))
                         unreached (count (filter :unreached? i-obs))
                         pm (stats/mean pgs)]]
               {:item (nth item-ids i)
                :component (nth components (nth k-of-i i))
                :cycles (count i-obs)
                :passes passes
                :unreached unreached
                :p_spec_gap (round4 pm)
                :p_spec_gap_p90 (round4 (stats/quantile pgs 0.90))
                :diagnosis (cond
                             (>= pm 0.5) "spec-gap-or-blocked-sense"
                             (= passes (count i-obs)) "carried"
                             :else "builder-draw-or-mixed")})
             (sort-by (comp - :p_spec_gap))
             vec)
        grader-rows
        (mapv (fn [g]
                (let [fs (mapv #(nth (:f-g %) g) post)
                      ss (mapv #(reporter-s (nth (:f-g %) g) (nth (:eta-g %) g)) post)
                      js (mapv - ss fs)]
                  {:grader (nth grader-ids g)
                   :sensitivity (round4 (stats/mean ss))
                   :false_pass (round4 (stats/mean fs))
                   :youden_j (round4 (stats/mean js))}))
              (range G))
        container-rows
        (mapv (fn [c]
                (let [c-items (filter #(= c (nth c-of-k (nth k-of-i %))) (range I))
                      sds (for [i c-items]
                            (stats/stddev (map (fn [st]
                                             (clamped-sigmoid (+ (nth (:beta st) (nth k-of-i i))
                                                                 (nth (:nu st) i)
                                                                 (nth (:delta st) (dec T)))))
                                           post)))]
                  {:container (nth containers c)
                   :items (count c-items)
                   :mean_theta_sd (round4 (stats/mean sds))}))
              (range C))
        both-dirs
        (when (>= T 2)
          (let [t1 (- T 2) t2 (dec T)]
            {:from_cycle (nth cycles t1)
             :to_cycle (nth cycles t2)
             :mean_p_improved
             (round4 (stats/mean
                      (for [i (range I)]
                        (stats/mean
                         (map (fn [st]
                                (let [b (nth (:beta st) (nth k-of-i i))
                                      n (nth (:nu st) i)]
                                  (if (> (clamped-sigmoid (+ b n (nth (:delta st) t2)))
                                         (clamped-sigmoid (+ b n (nth (:delta st) t1))))
                                    1.0 0.0)))
                              post)))))
             :mean_p_regressed
             (round4 (stats/mean
                      (for [i (range I)]
                        (stats/mean
                         (map (fn [st]
                                (let [b (nth (:beta st) (nth k-of-i i))
                                      n (nth (:nu st) i)]
                                  (if (< (clamped-sigmoid (+ b n (nth (:delta st) t2)))
                                         (clamped-sigmoid (+ b n (nth (:delta st) t1))))
                                    1.0 0.0)))
                              post)))))}))
        o-fail (max 0 (- oracle-total oracle-pass))
        omega-dist (fr/distribution :beta {:alpha (+ 50.0 oracle-pass) :beta (+ 1.0 o-fail)})]
    {:schema "loyly.posterior.scicloj.v1"
     :engine "scicloj/noj+fastmath+tablecloth"
     :cycles cycles
     :item_count I
     :observation_count (count obs)
     :mcmc {:chains chains :warmup warmup :samples samples :total_draws (count post)
            :seed seed :rho rho :rhat_mu rhat-mu}
     :instrument {:omega_mean (round4 (fr/mean omega-dist))
                  :omega_sd (round4 (Math/sqrt (fr/variance omega-dist)))
                  :oracle_pass oracle-pass
                  :oracle_total oracle-total}
     :spec_completeness {:mean (round4 (stats/mean comp-draws))
                         :p05 (round4 (stats/quantile comp-draws 0.05))
                         :p95 (round4 (stats/quantile comp-draws 0.95))}
     :components comp-rows
     :ranked_gaps gap-rows
     :both_directions both-dirs
     :graders grader-rows
     :containers container-rows
     :datasets {:components (tc/dataset comp-rows {:dataset-name "Components"})
                :gaps (tc/dataset gap-rows {:dataset-name "Ranked Spec Gaps"})
                :graders (tc/dataset grader-rows {:dataset-name "Graders"})}}))

(defn build-kindly-notebook
  "Build Kindly visual specs (Markdown, Tablecloth tables, Plotly charts) for Clay."
  [res]
  (let [gap-ds (-> (get-in res [:datasets :gaps])
                   (tc/order-by [:p_spec_gap] :desc))
        comp-ds (get-in res [:datasets :components])
        grad-ds (get-in res [:datasets :graders])]
    (kind/fragment
     [(kind/md (format "# Löyly Hierarchical Bayesian Posterior (Scicloj Noj)\n\n- **Cycles:** `%s` (%d verdicts across %d items)\n- **Spec completeness `E[σ(μ)]`:** **%.1f%%** (90%% CrI: %.1f%% .. %.1f%%, $\\hat{R}_{\\mu}$ = %.3f)\n- **Instrument truth `E[ω]`:** **%.4f** ± %.4f (%d/%d oracle goldens)"
                       (str/join ", " (:cycles res))
                       (:observation_count res) (:item_count res)
                       (* 100.0 (get-in res [:spec_completeness :mean]))
                       (* 100.0 (get-in res [:spec_completeness :p05]))
                       (* 100.0 (get-in res [:spec_completeness :p95]))
                       (get-in res [:mcmc :rhat_mu])
                       (get-in res [:instrument :omega_mean])
                       (get-in res [:instrument :omega_sd])
                       (get-in res [:instrument :oracle_pass])
                       (get-in res [:instrument :oracle_total])))
      (-> gap-ds
          (plotly/layer-bar {:=x :item :=y :p_spec_gap :=color :component
                             :=title "Ranked P(spec gap | obs) across cycles"}))
      (kind/table comp-ds)
      (kind/table (tc/select-columns gap-ds [:item :component :passes :cycles :unreached :p_spec_gap :diagnosis]))
      (kind/table grad-ds)])))

(defn render-clay-html!
  "Render a standalone interactive Scicloj/Clay HTML report to `out-html`."
  [res out-html]
  (let [clay-make! (requiring-resolve 'scicloj.clay.v2.api/make!)
        f (io/file out-html)
        base-dir (or (.getParent f) "/tmp")
        nb (build-kindly-notebook res)]
    (.mkdirs (io/file base-dir))
    (clay-make! {:single-value nb
                 :format [:html]
                 :base-target-path base-dir
                 :browse false
                 :show false})
    (let [clay-default (io/file base-dir ".clay.html")]
      (when (and (.isFile clay-default) (not= (.getCanonicalPath clay-default) (.getCanonicalPath f)))
        (io/copy clay-default f)
        (.delete clay-default)))
    (str f)))

(defn format-report [res]
  (let [{:keys [cycles item_count observation_count mcmc instrument spec_completeness
                components ranked_gaps both_directions graders containers]} res]
    (str/join
     "\n"
     (concat
      [(format "Scicloj Noj Hierarchical Bayesian Posterior (%d cycles: %s..%s | %d items | %d verdicts)"
               (count cycles) (first cycles) (last cycles) item_count observation_count)
       (format "  MCMC: %d chains x %d draws (%d total, R-hat(mu)=%.3f)"
               (:chains mcmc) (:samples mcmc) (:total_draws mcmc) (:rhat_mu mcmc))
       (format "  Instrument truth E[omega] = %.4f +/- %.4f (%d/%d oracle goldens)"
               (:omega_mean instrument) (:omega_sd instrument)
               (:oracle_pass instrument) (:oracle_total instrument))
       (format "  Spec completeness E[sigmoid(mu)] = %.1f%% (90%% CrI: %.1f%% .. %.1f%%)"
               (* 100.0 (:mean spec_completeness))
               (* 100.0 (:p05 spec_completeness))
               (* 100.0 (:p95 spec_completeness)))
       ""
       "Components (C4 partial pooling):"
       (str/join "\n"
                 (for [c components]
                   (format "  %-20s (%2d items)  carry=%.1f%% [%.1f%%..%.1f%%]  beta=%+.2f  P(<median)=%.2f"
                           (:component c) (:items c)
                           (* 100.0 (:carry_mean c)) (* 100.0 (:carry_p05 c)) (* 100.0 (:carry_p95 c))
                           (:beta_mean c) (:p_below_median c))))
       ""
       "Top ranked P(spec gap | obs):"
       (str/join "\n"
                 (for [it (take 8 ranked_gaps)]
                   (format "  %-8s %-18s  pass=%2d/%-2d  unreached=%d  P(gap)=%.3f  [%s]"
                           (:item it) (:component it) (:passes it) (:cycles it)
                           (:unreached it) (:p_spec_gap it) (:diagnosis it))))
       ""
       "Graders (sensitivity s, false-pass f, Youden's J):"
       (str/join "\n"
                 (for [g graders]
                   (format "  %-28s  s=%.3f  f=%.3f  J=%.3f"
                           (:grader g) (:sensitivity g) (:false_pass g) (:youden_j g))))]
      (when both_directions
        [""
         (format "Transition (%s -> %s):  P(improved)=%.3f  P(regressed)=%.3f"
                 (:from_cycle both_directions) (:to_cycle both_directions)
                 (:mean_p_improved both_directions) (:mean_p_regressed both_directions))])
      [""
       "Containers (posterior width sd(theta)):"
       (str/join "\n"
                 (for [c containers]
                   (format "  %-20s (%2d items)  mean_sd(theta)=%.4f"
                           (:container c) (:items c) (:mean_theta_sd c))))]))))

(defn- parse-args [argv]
  (loop [xs (vec argv) opts {:chains 2 :warmup 600 :samples 1200 :seed 42
                             :oracle-pass 114 :oracle-total 114}]
    (if-let [a (first xs)]
      (case a
        "--root" (recur (nnext xs) (assoc opts :root (second xs)))
        "--cycles-dir" (recur (nnext xs) (assoc opts :cycles-dir (second xs)))
        "--model" (recur (nnext xs) (assoc opts :model (second xs)))
        "--chains" (recur (nnext xs) (assoc opts :chains (Long/parseLong (second xs))))
        "--warmup" (recur (nnext xs) (assoc opts :warmup (Long/parseLong (second xs))))
        "--samples" (recur (nnext xs) (assoc opts :samples (Long/parseLong (second xs))))
        "--seed" (recur (nnext xs) (assoc opts :seed (Long/parseLong (second xs))))
        "--html" (recur (nnext xs) (assoc opts :html (second xs)))
        "--json" (recur (next xs) (assoc opts :json? true))
        (recur (next xs) opts))
      opts)))

(defn -main [& argv]
  (let [opts (parse-args argv)
        root (or (:root opts) ".")
        cycles-dir (or (:cycles-dir opts) (str (io/file root "harness" "cycles")))
        model-path (or (:model opts) (some-> (discover-model-file root) str))
        ds (load-cycle-dataset {:cycles-dir cycles-dir
                                :model-path model-path
                                :oracle-pass (:oracle-pass opts)
                                :oracle-total (:oracle-total opts)})
        res (fit-posterior ds
                           :chains (:chains opts)
                           :warmup (:warmup opts)
                           :samples (:samples opts)
                           :seed (:seed opts))]
    (when-let [html-path (:html opts)]
      (let [rendered (render-clay-html! res html-path)]
        (binding [*out* *err*]
          (println "Scicloj Clay notebook rendered:" rendered))))
    (if (:json? opts)
      (println (json/generate-string (dissoc res :datasets) {:pretty true}))
      (println (format-report res)))
    (shutdown-agents)))
