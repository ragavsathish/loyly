(ns loyly.posterior.notebook
  "Scicloj Kindly + Tableplot Plotly + Clay standalone HTML notebook renderer."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [scicloj.kindly.v4.kind :as kind]
            [scicloj.tableplot.v1.plotly :as plotly]
            [tablecloth.api :as tc]))

(defn- summary-markdown [res]
  (let [{:keys [cycles observation_count tool_observation_count anchored_cell_count
                item_count spec_completeness diagnostics ppc instrument]} res]
    (kind/md
     (format
      (str "# Löyly Hierarchical Bayesian Posterior (Scicloj cmdstan-clj / Stan NUTS)\n\n"
           "- **Cycles:** `%s` (%d verdicts, %d layered tool obs, %d deterministic anchors across %d items)\n"
           "- **Spec completeness `E[σ(μ)]`:** **%.1f%%** (90%% CrI: %.1f%% .. %.1f%%)\n"
           "- **HMC/NUTS Diagnostics:** ESS(μ)=%.1f, $\\hat{R}_{\\max}$=%.3f, divergences=%d (%s)\n"
           "- **Posterior predictive check:** obs **%.1f%%** vs pred **%.1f%%** (Bayesian $p$=%.3f, max err=%.3f, gate=**%s**)\n"
           "- **Instrument truth `E[ω]`:** **%.4f** ± %.4f (%d/%d oracle goldens)")
      (str/join ", " cycles)
      observation_count (or tool_observation_count 0) (or anchored_cell_count 0) item_count
      (* 100.0 (:mean spec_completeness)) (* 100.0 (:p05 spec_completeness)) (* 100.0 (:p95 spec_completeness))
      (double (:ess_mu diagnostics)) (double (:max_split_rhat diagnostics)) (long (:divergences diagnostics))
      (if (:diagnostics_ok diagnostics) "OK" "CHECK")
      (* 100.0 (:observed_pass_rate ppc)) (* 100.0 (:predicted_pass_rate ppc))
      (:bayesian_p ppc) (:max_cycle_abs_err ppc) (if (:ppc_ok ppc) "OK" "CHECK")
      (:omega_mean instrument) (double (or (:omega_sd instrument) 0.0))
      (:oracle_pass instrument) (:oracle_total instrument)))))

(defn- ppc-long-dataset [ppc]
  (tc/dataset
   (mapcat (fn [{:keys [cycle observed predicted]}]
             [{:cycle cycle :series "Observed" :pass_rate observed}
              {:cycle cycle :series "Posterior Predicted" :pass_rate predicted}])
           (:by_cycle ppc))
   {:dataset-name "PPC Calibration"}))

(defn build-kindly-notebook
  "Build Kindly visual specs (Markdown, NUTS traceplot, Plotly charts, Tablecloth tables) for Clay."
  [res]
  (let [samples (get-in res [:datasets :samples])
        gap-ds (-> (get-in res [:datasets :gaps]) (tc/order-by [:p_spec_gap] :desc))
        comp-ds (get-in res [:datasets :components])
        grad-ds (get-in res [:datasets :graders])
        ppc-long (ppc-long-dataset (:ppc res))]
    (kind/fragment
     (vec
      (concat
       [(summary-markdown res)
        (-> samples
            (plotly/layer-line {:=x :i :=y :mu :=color :chain :=color-type :nominal
                                :=mark-opacity 0.6 :=title "Stan NUTS Traceplot (mu)"}))
        (-> gap-ds
            (plotly/layer-bar {:=x :item :=y :p_spec_gap :=color :component
                               :=title "Ranked P(spec gap | obs) across cycles"}))
        (-> ppc-long
            (plotly/layer-line {:=x :cycle :=y :pass_rate :=color :series
                                :=title "Posterior Predictive Check: Observed vs Predicted Pass Rate"}))
        (kind/table comp-ds)
        (kind/table (tc/select-columns gap-ds [:item :component :observed_passes :observed_cycles
                                               :unreached_count :p_spec_gap :diagnosis]))
        (kind/table grad-ds)]
       (when (seq (:tools res))
         [(kind/table (tc/dataset (:tools res) {:dataset-name "Layered Tool Reporters"}))]))))))

(defn render-clay-html!
  "Render a standalone interactive Scicloj/Clay HTML report to `out-html`."
  [res out-html]
  (let [clay-make! (requiring-resolve 'scicloj.clay.v2.api/make!)
        f (io/file out-html)
        base-dir (or (.getParent f) "/tmp")]
    (.mkdirs (io/file base-dir))
    (clay-make! {:single-value (build-kindly-notebook res)
                 :format [:html]
                 :base-target-path base-dir
                 :browse false
                 :show false})
    (let [clay-default (io/file base-dir ".clay.html")]
      (when (and (.isFile clay-default) (not= (.getCanonicalPath clay-default) (.getCanonicalPath f)))
        (io/copy clay-default f)
        (.delete clay-default)))
    (str f)))
