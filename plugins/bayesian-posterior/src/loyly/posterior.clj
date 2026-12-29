(ns loyly.posterior
  "Hierarchical Bayesian posterior over clean-room cycle evidence powered by
   Scicloj cmdstan-clj (Stan NUTS/HMC) + Noj (Tablecloth, Tableplot, Clay).

   Public facade & CLI over loyly.posterior.{dataset,diagnostics,stan,notebook}."
  (:require [babashka.fs :as fs]
            [cheshire.core :as json]
            [clojure.string :as str]
            [loyly.posterior.dataset :as ds]
            [loyly.posterior.diagnostics :as diag]
            [loyly.posterior.notebook :as nb]
            [loyly.posterior.stan :as stan]))

(def load-cycle-dataset ds/load-cycle-dataset)
(def export-stan-data ds/export-stan-data)
(def ess-1d diag/ess-1d)
(def split-r-hat diag/split-r-hat)
(def fit-posterior stan/fit-posterior)
(def run-sbc stan/run-sbc)
(def build-kindly-notebook nb/build-kindly-notebook)
(def render-clay-html! nb/render-clay-html!)

(defn format-sbc-report [sbc]
  (str/join
   "\n"
   [(format "Simulation-Based Calibration (Stan NUTS) — %d replicates x %d planted gaps on %d cycles x %d items (%d cells)"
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

(defn- format-diag-line [diagnostics]
  (format "  Stan NUTS diagnostics: ESS(mu)=%.1f ESS(pi)=%.1f ESS(min)=%.1f split-R-hat=%.3f divergences=%d (%s)"
          (double (or (:ess_mu diagnostics) 0.0))
          (double (or (:ess_pi diagnostics) 0.0))
          (double (or (:ess_min diagnostics) 0.0))
          (double (or (:max_split_rhat diagnostics) 1.0))
          (long (or (:divergences diagnostics) 0))
          (if (:diagnostics_ok diagnostics) "OK" "CHECK")))

(defn- format-ppc-line [ppc]
  (format "  Posterior predictive check: obs=%.1f%% pred=%.1f%% [%.1f%%..%.1f%%] p=%.3f max_err=%.3f (%s)"
          (* 100.0 (:observed_pass_rate ppc))
          (* 100.0 (:predicted_pass_rate ppc))
          (* 100.0 (:predicted_p05 ppc))
          (* 100.0 (:predicted_p95 ppc))
          (:bayesian_p ppc)
          (:max_cycle_abs_err ppc)
          (if (:ppc_ok ppc) "OK" "CHECK")))

(defn- format-header-lines [{:keys [cycles item_count observation_count tool_observation_count
                                    anchored_cell_count diagnostics ppc instrument spec_completeness]}]
  [(format "Hierarchical Bayesian Posterior via Scicloj cmdstan-clj (%d cycles: %s..%s | %d items | %d verdicts | %d tool obs | %d anchors)"
           (count cycles) (first cycles) (last cycles) item_count observation_count
           (or tool_observation_count 0) (or anchored_cell_count 0))
   (format-diag-line diagnostics)
   (format "  Instrument truth E[omega] = %.4f (%d/%d oracle goldens)"
           (:omega_mean instrument) (:oracle_pass instrument) (:oracle_total instrument))
   (format "  Spec completeness E[sigmoid(mu)] = %.1f%% (90%% CrI: %.1f%% .. %.1f%%)"
           (* 100.0 (:mean spec_completeness))
           (* 100.0 (:p05 spec_completeness))
           (* 100.0 (:p95 spec_completeness)))
   (format-ppc-line ppc)])

(defn- format-section [title rows row-fn]
  ["" title (str/join "\n" (map row-fn rows))])

(defn- format-component-row [c]
  (format "  %-20s (%2d items)  carry=%.1f%% [%.1f%%..%.1f%%]  beta=%+.2f  P(<median)=%.2f"
          (:component c) (:item_count c)
          (* 100.0 (:carry_prob_mean c)) (* 100.0 (:carry_prob_p05 c))
          (* 100.0 (:carry_prob_p95 c)) (:beta_mean c) (:p_below_median c)))

(defn- format-gap-row [it]
  (format "  %-8s %-18s  pass=%2d/%-2d  unreached=%d  P(gap)=%.3f  [%s]"
          (:item it) (:component it) (:observed_passes it) (:observed_cycles it)
          (:unreached_count it) (:p_spec_gap it) (:diagnosis it)))

(defn- format-grader-row [g]
  (format "  %-28s  s=%.3f  f=%.3f  J=%.3f%s"
          (:grader g) (:sensitivity_mean g) (:false_pass_mean g) (:youden_j g)
          (if (:anchored g) "  [golden-anchored]" "")))

(defn- format-tool-row [tl]
  (format "  %-28s  obs=%d (runs=%d)  s=%.3f  f=%.3f  J=%.3f"
          (:tool tl) (:observations tl) (:collapsed_runs tl)
          (:sensitivity_mean tl) (:false_pass_mean tl) (:youden_j tl)))

(defn- format-container-row [c]
  (format "  %-20s (%2d items)  mean_sd(theta)=%.4f"
          (:container c) (:item_count c) (:mean_theta_sd c)))

(defn format-report [res]
  (let [{:keys [components ranked_gaps both_directions graders tools containers]} res]
    (str/join
     "\n"
     (concat
      (format-header-lines res)
      (format-section "Components (partial pooling across regeneration units):" components format-component-row)
      (format-section "Top ranked P(spec gap | obs)  [gap vs builder draw]:" (take 8 ranked_gaps) format-gap-row)
      (format-section "Graders (sensitivity s, false-pass f, Youden's J):" graders format-grader-row)
      (when (seq tools)
        (format-section "Layered tool reporters (deduplicated 1 obs per item/tool/cycle):" tools format-tool-row))
      (when both_directions
        ["" (format "Transition (%s -> %s):  P(improved)=%.3f  P(regressed)=%.3f"
                    (:from_cycle both_directions) (:to_cycle both_directions)
                    (:mean_p_improved both_directions) (:mean_p_regressed both_directions))])
      (format-section "Containers (posterior width sd(theta), whole-container rebuild signal):"
                      containers format-container-row)))))

(def ^:private VALUE-FLAGS
  {"--root" [:root identity]
   "--cycles-dir" [:cycles-dir identity]
   "--results-dir" [:results-dir identity]
   "--model" [:model identity]
   "--export-stan-data" [:export-stan-data identity]
   "--html" [:html identity]
   "--chains" [:chains #(Long/parseLong %)]
   "--warmup" [:warmup #(Long/parseLong %)]
   "--samples" [:samples #(Long/parseLong %)]
   "--adapt-delta" [:adapt-delta #(Double/parseDouble %)]
   "--seed" [:seed #(Long/parseLong %)]
   "--oracle-pass" [:oracle-pass #(Long/parseLong %)]
   "--oracle-total" [:oracle-total #(Long/parseLong %)]
   "--sbc-replicates" [:sbc-replicates #(Long/parseLong %)]
   "--sbc-gaps" [:sbc-gaps #(Long/parseLong %)]})

(def ^:private BOOL-FLAGS
  {"--sbc" :sbc?
   "--json" :json?})

(defn- parse-arg-step [xs opts]
  (let [flag (first xs)]
    (cond
      (contains? VALUE-FLAGS flag)
      (let [[k parse-fn] (get VALUE-FLAGS flag)]
        [(nnext xs) (assoc opts k (parse-fn (second xs)))])
      (contains? BOOL-FLAGS flag)
      [(next xs) (assoc opts (get BOOL-FLAGS flag) true)]
      :else [(next xs) opts])))

(defn- parse-args [argv]
  (loop [xs (vec argv)
         opts {:chains 4 :warmup 300 :samples 400 :adapt-delta 0.95 :seed 42
               :oracle-pass 114 :oracle-total 114
               :sbc-replicates 6 :sbc-gaps 3}]
    (if (seq xs)
      (let [[xs' opts'] (parse-arg-step xs opts)]
        (recur xs' opts'))
      opts)))

(defn- resolve-model-path [root explicit-model]
  (or explicit-model
      (let [repo-model (fs/path root "harness" "project" (fs/file-name (fs/absolutize root)) "model.json")]
        (if (fs/regular-file? repo-model)
          (str repo-model)
          (some-> (first (sort (fs/glob (fs/path root "harness" "project") "*/model.json"))) str)))))

(defn- emit-output [opts result text-fn]
  (if (:json? opts)
    (println (json/generate-string (dissoc result :datasets) {:pretty true}))
    (println (text-fn result))))

(defn -main [& argv]
  (let [opts (parse-args argv)
        root (or (:root opts) ".")
        dataset (load-cycle-dataset {:cycles-dir (or (:cycles-dir opts) (str (fs/path root "harness" "cycles")))
                                     :results-dir (:results-dir opts)
                                     :model-path (resolve-model-path root (:model opts))
                                     :oracle-pass (:oracle-pass opts)
                                     :oracle-total (:oracle-total opts)})]
    (when-let [out (:export-stan-data opts)]
      (fs/create-dirs (fs/parent (fs/absolutize out)))
      (spit out (str (json/generate-string (export-stan-data dataset) {:pretty true}) "\n")))
    (if (:sbc? opts)
      (emit-output opts (run-sbc dataset :replicates (:sbc-replicates opts)
                                 :planted-gaps (:sbc-gaps opts) :seed (:seed opts)
                                 :chains (:chains opts) :warmup (:warmup opts)
                                 :samples (:samples opts) :adapt-delta (:adapt-delta opts))
                   format-sbc-report)
      (let [res (fit-posterior dataset :chains (:chains opts)
                               :warmup (:warmup opts) :samples (:samples opts)
                               :adapt-delta (:adapt-delta opts))]
        (when-let [html-path (:html opts)]
          (let [rendered (render-clay-html! res html-path)]
            (binding [*out* *err*]
              (println "Scicloj Clay notebook rendered:" rendered))))
        (emit-output opts res format-report)))
    (shutdown-agents)))
