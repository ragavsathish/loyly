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

(defn- load-optional-json [^java.io.File f]
  (when (and f (.isFile f))
    (read-json-file f)))

(defn- list-result-files [^java.io.File dir]
  (when (and dir (.isDirectory dir))
    (->> (file-seq dir)
         (filter #(.isFile ^java.io.File %))
         (filter #(str/ends-with? (.getName ^java.io.File %) "-result.json")))))

(defn- extract-allure-tool-obs [dirs i-index ti]
  (let [files (mapcat list-result-files dirs)
        grouped
        (reduce
         (fn [acc ^java.io.File f]
           (try
             (let [doc (read-json-file f)
                   labels (get doc "labels")
                   tool (some #(when (= "tool" (get % "name")) (get % "value")) labels)
                   tags (keep #(when (= "tag" (get % "name")) (get % "value")) labels)
                   pass? (= "passed" (str/lower-case (str (get doc "status"))))]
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
  "Load filed cycles from `cycles-dir`, C4 plates from `model-path`, and optional
   layered Allure tool results, deterministic anchors, and judge goldens."
  [{:keys [cycles-dir model-path results-dir det-anchors judge-goldens
           oracle-pass oracle-total]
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
                          :dir d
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
        nondet (:nondet-items plates)
        obs (vec (for [[ti c] (map-indexed vector cycles)
                       it (:items c)
                       :let [iid (get it "id")
                             ev (str (get it "evidence"))
                             unreached? (str/starts-with? (str/lower-case (str/trim ev)) "not reached:")
                             verdict (if (and (= "pass" (get it "verdict")) (not unreached?)) 1 0)]]
                   {:i (get i-index iid) :t ti :g (get g-index (:grader c))
                    :v verdict :unreached? unreached?}))
        raw-tool-obs (vec (mapcat (fn [[ti c]]
                                    (let [scan-dirs (cond-> [(io/file (:dir c) "results")
                                                             (io/file (:dir c) "allure-results")]
                                                      results-dir (conj (io/file results-dir (:cycle c))))]
                                      (extract-allure-tool-obs scan-dirs i-index ti)))
                                  (map-indexed vector cycles)))
        tool-ids (vec (sort (distinct (map :tool raw-tool-obs))))
        j-index (into {} (map-indexed (fn [idx tid] [tid idx]) tool-ids))
        tool-obs (mapv #(-> % (assoc :j (get j-index (:tool %))) (dissoc :tool)) raw-tool-obs)
        file-anchors (normalize-anchors (load-optional-json (io/file cdir "anchors.json")))
        merged-anchors (merge file-anchors (normalize-anchors det-anchors))
        anchor-map (into {}
                         (for [[ti c] (map-indexed vector cycles)
                               [i iid] (map-indexed vector item-ids)
                               :when (not (contains? nondet iid))
                               :let [z (or (get merged-anchors [iid (:cycle c)])
                                           (get merged-anchors iid))]
                               :when (some? z)]
                           [[i ti] (double z)]))
        file-goldens (normalize-goldens (load-optional-json (io/file cdir "judge-goldens.json")))
        merged-goldens (merge file-goldens (normalize-goldens judge-goldens))
        grader-goldens (mapv #(get merged-goldens %) grader-ids)]
    (assoc plates
           :cycles (mapv :cycle cycles)
           :item-ids item-ids
           :grader-ids grader-ids
           :tool-ids tool-ids
           :obs obs
           :tool-obs tool-obs
           :anchor-map anchor-map
           :grader-goldens grader-goldens
           :oracle-pass oracle-pass
           :oracle-total oracle-total)))

;; ---------------------------------------------------------------------------
;; Collapsed Hierarchical Bayesian MCMC (Fastmath distributions + RNG)
;; ---------------------------------------------------------------------------

(defn- grader-s-vec [st grader-goldens]
  (mapv (fn [g f e sa]
          (if (nth grader-goldens g) sa (reporter-s f e)))
        (range (count (:f-g st)))
        (:f-g st)
        (:eta-g st)
        (:s-anchor st)))

(defn- item-log-liks [i obs-by-i tool-by-i anchor-map beta-k nu-i deltas s-gs f-gs s-js f-js rho]
  (let [bk (double beta-k)
        ni (double nu-i)
        rh (double rho)
        [ll0 ll1]
        (loop [xs obs-by-i ll0 0.0 ll1 0.0]
          (if-let [{:keys [t g v]} (first xs)]
            (let [sg (double (nth s-gs g))
                  fg (double (nth f-gs g))]
              (if-let [z-det (get anchor-map [i t])]
                (let [z (double z-det)
                      p (+ (* z sg) (* (- 1.0 z) fg))
                      ll (log-bern p v)]
                  (recur (next xs) (+ ll0 ll) (+ ll1 ll)))
                (let [th (clamped-sigmoid (+ bk ni (double (nth deltas t))))
                      p0 (+ (* th sg) (* (- 1.0 th) fg))
                      p1 (+ (* rh sg) (* (- 1.0 rh) fg))]
                  (recur (next xs) (+ ll0 (log-bern p0 v)) (+ ll1 (log-bern p1 v))))))
            [ll0 ll1]))]
    (loop [xs tool-by-i ll0 ll0 ll1 ll1]
      (if-let [{:keys [t j r]} (first xs)]
        (let [sj (double (nth s-js j))
              fj (double (nth f-js j))]
          (if-let [z-det (get anchor-map [i t])]
            (let [z (double z-det)
                  p (+ (* z sj) (* (- 1.0 z) fj))
                  ll (log-bern p r)]
              (recur (next xs) (+ ll0 ll) (+ ll1 ll)))
            (let [th (clamped-sigmoid (+ bk ni (double (nth deltas t))))
                  p0 (+ (* th sj) (* (- 1.0 th) fj))
                  p1 (+ (* rh sj) (* (- 1.0 rh) fj))]
              (recur (next xs) (+ ll0 (log-bern p0 r)) (+ ll1 (log-bern p1 r))))))
        [ll0 ll1]))))

(defn- log-posterior [st obs-by-item tool-by-item anchor-map grader-goldens k-of-i c-of-k rho]
  (let [{:keys [mu sC sK sI sT pi alpha beta nu delta f-g eta-g s-anchor f-j eta-j]} st]
    (if (or (<= sC 0.0) (<= sK 0.0) (<= sI 0.0) (<= sT 0.0)
            (<= pi 0.0) (>= pi 1.0)
            (some #(or (<= ^double % 0.0) (>= ^double % 1.0)) f-g)
            (some #(or (<= ^double % 0.0) (>= ^double % 1.0)) s-anchor)
            (some #(or (<= ^double % 0.0) (>= ^double % 1.0)) f-j))
      Double/NEGATIVE_INFINITY
      (let [d-alpha (fr/distribution :normal {:mu mu :sd sC})
            d-nu (fr/distribution :normal {:mu 0.0 :sd sI})
            d-delta (fr/distribution :normal {:mu 0.0 :sd sT})
            log-pi (m/log pi)
            log-1m-pi (m/log (- 1.0 pi))
            s-gs (grader-s-vec st grader-goldens)
            s-js (mapv reporter-s f-j eta-j)
            lp-graders
            (reduce
             (fn [^double acc g]
               (if-let [{:keys [a b c d]} (nth grader-goldens g)]
                 (+ acc
                    (fr/lpdf (fr/distribution :beta {:alpha a :beta b}) (nth s-anchor g))
                    (fr/lpdf (fr/distribution :beta {:alpha c :beta d}) (nth f-g g)))
                 (+ acc (fr/lpdf d-f (nth f-g g)) (fr/lpdf d-eta (nth eta-g g)))))
             0.0 (range (count f-g)))
            lp-tools
            (reduce
             (fn [^double acc j]
               (+ acc (fr/lpdf d-f (nth f-j j)) (fr/lpdf d-eta (nth eta-j j))))
             0.0 (range (count f-j)))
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

(defn- run-chain [obs-by-item tool-by-item anchor-map grader-goldens k-of-i c-of-k dims opts]
  (let [{:keys [C K I T G J]} dims
        {:keys [seed warmup samples rho]} opts
        rng (fr/rng :mersenne seed)
        init {:mu (+ 0.5 (* 0.3 (fr/grandom rng)))
              :sC 0.5 :sK 0.6 :sI 0.8 :sT 0.6 :pi 0.15
              :alpha (vec (repeat C 0.8))
              :beta (vec (repeat K 0.8))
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
        lp-fn #(log-posterior % obs-by-item tool-by-item anchor-map grader-goldens k-of-i c-of-k rho)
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
                    (for [g (range G)]
                      (if (nth grader-goldens g)
                        (prop-unit [:s-anchor g] 0.25)
                        (prop-normal [:eta-g g] 0.35)))
                    (for [j (range J)] (prop-unit [:f-j j] 0.30))
                    (for [j (range J)] (prop-normal [:eta-j j] 0.35))))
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
  (let [n (double (count (first chains)))
        chain-vals (mapv #(mapv f %) chains)
        means (mapv stats/mean chain-vals)
        vars (mapv stats/variance chain-vals)
        W (stats/mean vars)
        B (* n (stats/variance means))
        var-hat (+ (* (/ (- n 1.0) n) W) (* (/ 1.0 n) B))]
    (if (<= W 1.0e-12)
      1.0
      (round4 (Math/sqrt (/ var-hat W))))))

(defn- compute-ppc
  "Posterior Predictive Check (Carpenter et al. 2405.19521): replicate verdicts
   from posterior draws and verify overall and per-cycle calibration."
  [post g-probs obs cycles k-of-i anchor-map grader-goldens rho seed]
  (let [rng (fr/rng :mersenne (+ seed 7919))
        rh (double rho)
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
                          (let [th (clamped-sigmoid (+ (double (nth beta (nth k-of-i i)))
                                                       (double (nth nu i))
                                                       (double (nth delta t))))
                                pgi (double (nth gp i))]
                            (+ (* (- 1.0 pgi) th) (* pgi rh))))
                     sg (double (nth s-gs g))
                     fg (double (nth f-gs g))
                     p-obs (+ (* pz sg) (* (- 1.0 pz) fg))
                     hit (if (< (fr/drandom rng) p-obs) 1 0)]
                 (when (= 1 hit) (aset t-hits t (inc (aget t-hits t))))
                 (+ acc hit)))
             0 obs)]
        (aset rep-rates di (if (pos? n-obs) (/ (double total-hits) n-obs) 0.0))
        (dotimes [t T]
          (let [cnt (count (nth obs-by-t t))]
            (when (pos? cnt)
              (aset cyc-pred-sums t (+ (aget cyc-pred-sums t) (/ (double (aget t-hits t)) (double cnt)))))))))
    (let [rr (vec rep-rates)
          pred-mean (if (seq rr) (stats/mean rr) 0.0)
          bayesian-p (if (seq rr) (stats/mean (map #(if (>= ^double % obs-rate) 1.0 0.0) rr)) 0.5)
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
       :predicted_p05 (round4 (if (seq rr) (stats/quantile rr 0.05) 0.0))
       :predicted_p95 (round4 (if (seq rr) (stats/quantile rr 0.95) 0.0))
       :bayesian_p (round4 bayesian-p)
       :max_cycle_abs_err (round4 max-err)
       :ppc_ok ppc-ok
       :by_cycle by-cycle})))

(defn fit-posterior
  "Run multi-chain MCMC on JVM Clojure with Fastmath and summarize into
   Tablecloth datasets + structured report + PPC calibration gate."
  [dataset & {:keys [chains warmup samples seed rho]
              :or {chains 2 warmup 600 samples 1200 seed 42 rho 0.05}}]
  (let [{:keys [cycles item-ids grader-ids tool-ids containers components c-of-k k-of-i
                obs tool-obs anchor-map grader-goldens oracle-pass oracle-total]} dataset
        tool-ids (or tool-ids [])
        tool-obs (or tool-obs [])
        anchor-map (or anchor-map {})
        grader-goldens (or grader-goldens (vec (repeat (count grader-ids) nil)))
        C (count containers) K (count components) I (count item-ids)
        T (count cycles) G (count grader-ids) J (count tool-ids)
        obs-by-item (vec (for [i (range I)] (vec (filter #(= i (:i %)) obs))))
        tool-by-item (vec (for [i (range I)] (vec (filter #(= i (:i %)) tool-obs))))
        dims {:C C :K K :I I :T T :G G :J J}
        chain-draws (vec (pmap (fn [ci]
                                 (run-chain obs-by-item tool-by-item anchor-map grader-goldens
                                            k-of-i c-of-k dims
                                            {:seed (+ seed (* 1009 ci))
                                             :warmup warmup :samples samples :rho rho}))
                               (range chains)))
        post (vec (apply concat chain-draws))
        rhat-mu (gelman-rubin-rhat chain-draws :mu)
        comp-draws (mapv #(clamped-sigmoid (:mu %)) post)
        g-probs (mapv (fn [st]
                        (let [log-pi (m/log (:pi st))
                              log-1m-pi (m/log (- 1.0 (:pi st)))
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
                                    (m/exp (- a (log-sum-exp a b)))))
                                (range I))))
                      post)
        ppc (compute-ppc post g-probs obs cycles k-of-i anchor-map grader-goldens rho seed)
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
                         anchored (count (filter #(contains? anchor-map [i (:t %)]) i-obs))
                         pm (stats/mean pgs)]]
               {:item (nth item-ids i)
                :component (nth components (nth k-of-i i))
                :cycles (count i-obs)
                :passes passes
                :unreached unreached
                :anchored anchored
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
                      ss (mapv #(nth (grader-s-vec % grader-goldens) g) post)
                      js (mapv - ss fs)]
                  {:grader (nth grader-ids g)
                   :anchored (boolean (nth grader-goldens g))
                   :sensitivity (round4 (stats/mean ss))
                   :false_pass (round4 (stats/mean fs))
                   :youden_j (round4 (stats/mean js))}))
              (range G))
        tool-rows
        (mapv (fn [j]
                (let [fs (mapv #(nth (:f-j %) j) post)
                      ss (mapv #(reporter-s (nth (:f-j %) j) (nth (:eta-j %) j)) post)
                      js (mapv - ss fs)
                      j-obs (filter #(= j (:j %)) tool-obs)]
                  {:tool (nth tool-ids j)
                   :observations (count j-obs)
                   :collapsed_runs (reduce + 0 (map :runs j-obs))
                   :sensitivity (round4 (stats/mean ss))
                   :false_pass (round4 (stats/mean fs))
                   :youden_j (round4 (stats/mean js))}))
              (range J))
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
     :tool_observation_count (count tool-obs)
     :anchored_cell_count (count anchor-map)
     :mcmc {:chains chains :warmup warmup :samples samples :total_draws (count post)
            :seed seed :rho rho :rhat_mu rhat-mu}
     :ppc ppc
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
     :tools tool-rows
     :containers container-rows
     :datasets {:components (tc/dataset comp-rows {:dataset-name "Components"})
                :gaps (tc/dataset gap-rows {:dataset-name "Ranked Spec Gaps"})
                :graders (tc/dataset grader-rows {:dataset-name "Graders"})
                :ppc (tc/dataset (:by_cycle ppc) {:dataset-name "Posterior Predictive Check"})}}))

(defn build-kindly-notebook
  "Build Kindly visual specs (Markdown, Tablecloth tables, Plotly charts) for Clay."
  [res]
  (let [gap-ds (-> (get-in res [:datasets :gaps])
                   (tc/order-by [:p_spec_gap] :desc))
        comp-ds (get-in res [:datasets :components])
        grad-ds (get-in res [:datasets :graders])
        ppc (:ppc res)
        ppc-long (tc/dataset
                  (mapcat (fn [{:keys [cycle observed predicted]}]
                            [{:cycle cycle :series "Observed" :pass_rate observed}
                             {:cycle cycle :series "Posterior Predicted" :pass_rate predicted}])
                          (:by_cycle ppc))
                  {:dataset-name "PPC Calibration"})]
    (kind/fragment
     (vec
      (concat
       [(kind/md (format "# Löyly Hierarchical Bayesian Posterior (Scicloj Noj)\n\n- **Cycles:** `%s` (%d verdicts, %d layered tool obs, %d deterministic anchors across %d items)\n- **Spec completeness `E[σ(μ)]`:** **%.1f%%** (90%% CrI: %.1f%% .. %.1f%%, $\\hat{R}_{\\mu}$ = %.3f)\n- **Posterior predictive check (Carpenter et al. 2405.19521):** obs **%.1f%%** vs pred **%.1f%%** (Bayesian $p$ = %.3f, max cycle err = %.3f, gate = **%s**)\n- **Instrument truth `E[ω]`:** **%.4f** ± %.4f (%d/%d oracle goldens)\n\n*Grounded in arXiv `2405.19521`, `2601.22336`, `2510.23874`, `2606.15031`, and `2208.07935`.*"
                         (str/join ", " (:cycles res))
                         (:observation_count res) (:tool_observation_count res)
                         (:anchored_cell_count res) (:item_count res)
                         (* 100.0 (get-in res [:spec_completeness :mean]))
                         (* 100.0 (get-in res [:spec_completeness :p05]))
                         (* 100.0 (get-in res [:spec_completeness :p95]))
                         (get-in res [:mcmc :rhat_mu])
                         (* 100.0 (:observed_pass_rate ppc))
                         (* 100.0 (:predicted_pass_rate ppc))
                         (:bayesian_p ppc)
                         (:max_cycle_abs_err ppc)
                         (if (:ppc_ok ppc) "OK" "CHECK")
                         (get-in res [:instrument :omega_mean])
                         (get-in res [:instrument :omega_sd])
                         (get-in res [:instrument :oracle_pass])
                         (get-in res [:instrument :oracle_total])))
        (-> gap-ds
            (plotly/layer-bar {:=x :item :=y :p_spec_gap :=color :component
                               :=title "Ranked P(spec gap | obs) across cycles"}))
        (-> ppc-long
            (plotly/layer-line {:=x :cycle :=y :pass_rate :=color :series
                                :=title "Posterior Predictive Check: Observed vs Predicted Pass Rate"}))
        (kind/table comp-ds)
        (kind/table (tc/select-columns gap-ds [:item :component :passes :cycles :unreached :p_spec_gap :diagnosis]))
        (kind/table grad-ds)]
       (when (seq (:tools res))
         [(kind/table (tc/dataset (:tools res) {:dataset-name "Layered Tool Reporters"}))]))))))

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
  (let [{:keys [cycles item_count observation_count tool_observation_count anchored_cell_count
                mcmc ppc instrument spec_completeness components ranked_gaps both_directions
                graders tools containers]} res]
    (str/join
     "\n"
     (concat
      [(format "Scicloj Noj Hierarchical Bayesian Posterior (%d cycles: %s..%s | %d items | %d verdicts | %d tool obs | %d anchors)"
               (count cycles) (first cycles) (last cycles) item_count observation_count
               (or tool_observation_count 0) (or anchored_cell_count 0))
       (format "  MCMC: %d chains x %d draws (%d total, R-hat(mu)=%.3f)"
               (:chains mcmc) (:samples mcmc) (:total_draws mcmc) (:rhat_mu mcmc))
       (format "  PPC:  obs=%.1f%% pred=%.1f%% [%.1f%%..%.1f%%] bayesian_p=%.3f max_err=%.3f (%s)"
               (* 100.0 (:observed_pass_rate ppc))
               (* 100.0 (:predicted_pass_rate ppc))
               (* 100.0 (:predicted_p05 ppc))
               (* 100.0 (:predicted_p95 ppc))
               (:bayesian_p ppc)
               (:max_cycle_abs_err ppc)
               (if (:ppc_ok ppc) "OK" "CHECK"))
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
                   (format "  %-28s  s=%.3f  f=%.3f  J=%.3f%s"
                           (:grader g) (:sensitivity g) (:false_pass g) (:youden_j g)
                           (if (:anchored g) "  [golden-anchored]" ""))))]
      (when (seq tools)
        [""
         "Layered tool reporters (deduplicated 1 obs per item/tool/cycle):"
         (str/join "\n"
                   (for [tl tools]
                     (format "  %-28s  obs=%d (runs=%d)  s=%.3f  f=%.3f  J=%.3f"
                             (:tool tl) (:observations tl) (:collapsed_runs tl)
                             (:sensitivity tl) (:false_pass tl) (:youden_j tl))))])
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
        "--results-dir" (recur (nnext xs) (assoc opts :results-dir (second xs)))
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
                                :results-dir (:results-dir opts)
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
