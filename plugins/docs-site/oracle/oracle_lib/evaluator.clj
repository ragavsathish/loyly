(ns oracle-lib.evaluator
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [oracle-lib.cli :as cli]))

(def ^:private site-pages
  ["index.html" "cycles.html" "adopt.html" "architecture.html"
   "plugins.html" "method.html" "from-prototype.html"])

(def ^:private aria-markers
  ["role=\"tablist\"" "role=\"tab\"" "role=\"dialog\"" "aria-selected=" "aria-pressed="])

(defn- load-bundle-inputs [repo out1 out2]
  (let [css (or (cli/read-if-exists (fs/path out1 "assets/site.css")) "")
        css-hexes (set (map str/lower-case (re-seq #"#[0-9a-fA-F]{3,8}\b" css)))]
    {:out1 out1
     :manifest1 (cli/read-json-if-exists (fs/path out1 "build-manifest.json"))
     :manifest2 (cli/read-json-if-exists (fs/path out2 "build-manifest.json"))
     :cycles-doc (cli/read-json-if-exists (fs/path out1 "data/cycles.json"))
     :plugins-html (or (cli/read-if-exists (fs/path out1 "plugins.html")) "")
     :fp-html (or (cli/read-if-exists (fs/path out1 "from-prototype.html")) "")
     :css css
     :css-hexes css-hexes
     :illegal-hexes (vec (sort (remove (cli/token-hex-set repo) css-hexes)))
     :all-html (str/join "\n" (keep #(cli/read-if-exists (fs/path out1 %)) site-pages))}))

(defn- run-refusal-probe [repo]
  (let [tmp (fs/create-temp-dir {:prefix "loyly-oracle-refusal-"})
        ref-repo (fs/path tmp "repo")
        ref-out (fs/path tmp "out")]
    (try
      (fs/create-dirs (fs/path ref-repo "plugins/docs-site"))
      (fs/copy-tree (fs/path repo "plugins/docs-site")
                    (fs/path ref-repo "plugins/docs-site")
                    {:replace-existing true})
      (let [res (cli/run-lane-generate ref-repo ref-out)]
        {:refused (not (zero? (:exit res)))
         :names_missing_source (str/includes? (str (:err res) (:out res)) "harness/spec.feature")
         :no_partial_index (not (fs/exists? (fs/path ref-out "index.html")))})
      (finally (fs/delete-tree tmp)))))

(defn- eval-case-01 [{:keys [out1]} spec]
  {:missing_files (vec (sort (remove #(fs/regular-file? (fs/path out1 %)) (:required_files spec))))
   :legacy_present (vec (sort (filter #(fs/exists? (fs/path out1 %)) (:forbidden_paths spec))))})

(defn- eval-case-02 [{:keys [plugins-html]}]
  {:rendered_plugin_ids
   (vec (sort (distinct (map second (re-seq #"data-plugin-id=\"([^\"]+)\"" plugins-html)))))})

(defn- eval-case-03 [{:keys [manifest1]}]
  (select-keys (:provenance manifest1)
               [:core_scenario_count :legacy_oracle_scenario_count :diagram_count :guide_count]))

(defn- eval-case-04 [{:keys [cycles-doc]}]
  {:cycle_count (count (:cycles cycles-doc))
   :cycles (mapv #(select-keys % [:cycle :slice :total :passed :failed :panel_outcome :pushed])
                 (:cycles cycles-doc))})

(defn- eval-case-05 [{:keys [out1 fp-html]} spec]
  {:present (fs/regular-file? (fs/path out1 "from-prototype.html"))
   :missing_headings (vec (remove #(str/includes? fp-html %) (:required_headings spec)))
   :has_worked_example_table (and (str/includes? fp-html "Pattern syntax")
                                  (str/includes? fp-html "Requirement links"))})

(defn- eval-case-06 [{:keys [css css-hexes illegal-hexes]}]
  {:illegal_hexes illegal-hexes
   :forced_dark_media (str/includes? css "prefers-color-scheme: dark")
   :min_token_hexes_met (>= (count css-hexes) 16)})

(defn- eval-case-07 [{:keys [all-html]} spec]
  {:missing_tools (vec (remove #(str/includes? all-html (str "data-tool=\"" % "\""))
                               (:required_tools spec)))
   :has_aria_roles (every? #(str/includes? all-html %) aria-markers)})

(defn- eval-case-09 [{:keys [manifest1 manifest2]}]
  (let [m1 (mapv #(select-keys % [:path :sha256]) (:files manifest1))
        m2 (mapv #(select-keys % [:path :sha256]) (:files manifest2))]
    {:deterministic (= m1 m2) :emitted_file_count (count m1)}))

(defn evaluate-cases [repo cases-doc out1 out2]
  (let [cases (into {} (map (juxt :id identity) (:cases cases-doc)))
        ctx (load-bundle-inputs repo out1 out2)]
    {"case-01" (eval-case-01 ctx (get cases "case-01"))
     "case-02" (eval-case-02 ctx)
     "case-03" (eval-case-03 ctx)
     "case-04" (eval-case-04 ctx)
     "case-05" (eval-case-05 ctx (get cases "case-05"))
     "case-06" (eval-case-06 ctx)
     "case-07" (eval-case-07 ctx (get cases "case-07"))
     "case-08" {:broken_links (cli/broken-local-links out1)}
     "case-09" (eval-case-09 ctx)
     "case-10" (run-refusal-probe repo)}))

(defn- field-diffs [expected actual]
  (->> (concat (keys expected) (keys actual))
       distinct sort
       (keep (fn [k]
               (when (not= (get expected k) (get actual k))
                 {:field (name k) :expected (get expected k) :actual (get actual k)})))
       vec))

(defn diff-case [cid expected actual]
  (if (= expected actual)
    {:id cid :verdict "identical"}
    (let [refused-one? (and (= cid "case-10") (not= (:refused expected) (:refused actual)))]
      {:id cid
       :verdict (if refused-one? "refused-by-one-side" "different")
       :diffs (field-diffs expected actual)})))
