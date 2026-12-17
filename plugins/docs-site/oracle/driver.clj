#!/usr/bin/env bb
;; Read-only prototype oracle driver & lane-agnostic verifier for plugins/docs-site/
;; Implements docs/wow/from-prototype.md §§1-2:
;;   - Runs generator read-only on neutral cases (oracle/cases.json)
;;   - Normalises only keys listed in oracle/normalised-keys.json
;;   - Supports --record (capture reference + golden), --reproduce-stored (§2), and --verify (§1)
;;   - Reports per case: identical | different (<fields>) | refused-by-one-side
(ns docs-site.oracle
  (:require [babashka.fs :as fs]
            [babashka.process :as proc]
            [cheshire.core :as json]
            [clojure.string :as str])
  (:import [java.net URLDecoder]
           [java.security MessageDigest]))

(defn- parse-args [argv]
  (loop [xs (vec argv) opts {:mode :verify}]
    (if (empty? xs)
      opts
      (case (first xs)
        "--repo" (recur (nnext xs) (assoc opts :repo (second xs)))
        "--record" (recur (next xs) (assoc opts :mode :record))
        "--reproduce-stored" (recur (next xs) (assoc opts :mode :reproduce))
        "--verify" (recur (next xs) (assoc opts :mode :verify))
        "--out-dir" (recur (nnext xs) (assoc opts :out-dir (second xs)))
        (throw (ex-info (str "Unknown option: " (first xs)) {:arg (first xs)}))))))

(defn- sha256-file [path]
  (let [md (MessageDigest/getInstance "SHA-256")]
    (.update md (fs/read-all-bytes path))
    (apply str (map #(format "%02x" (bit-and % 0xff)) (.digest md)))))

(defn- run-cmd [cmd opts]
  (proc/shell (merge {:out :string :err :string :continue true} opts)
              (str/join " " (map #(str "'" (str/replace (str %) "'" "'\\''") "'") cmd))))

(defn- run-lane-generate [repo out-dir]
  (run-cmd ["bb" (str (fs/path repo "plugins/docs-site/impl/generate.clj"))
            "--repo" (str repo) "--out" (str out-dir)]
           {:dir (str repo)}))

(defn- token-hex-set [repo]
  (let [doc (json/parse-string (slurp (str (fs/path repo "plugins/docs-site/docs/tokens.json"))) true)]
    (->> (vals (:color doc))
         (keep #(some-> (get-in % [:$value :hex]) str/lower-case))
         set)))

(defn- broken-local-links [bundle]
  (let [htmls (->> (fs/glob bundle "**.html") (sort-by str))]
    (vec
     (for [hf htmls
           :let [txt (slurp (str hf)) parent (fs/parent hf)]
           [_ _ raw-val] (re-seq #"(href|src)=\"([^\"]+)\"" txt)
           :when (not (some #(str/starts-with? raw-val %)
                            ["http://" "https://" "#" "mailto:" "data:" "${"]))
           :let [clean (-> raw-val (str/split #"[#?]" 2) first)
                 decoded (URLDecoder/decode clean "UTF-8")
                 target (fs/normalize (fs/path parent decoded))]
           :when (and (not (str/blank? clean)) (not (fs/exists? target)))]
       {:page (str (fs/relativize bundle hf)) :ref raw-val}))))

(defn- read-if-exists [p]
  (when (fs/regular-file? p) (slurp (str p))))

(defn- evaluate-cases [repo cases-doc out1 out2]
  (let [cases (into {} (for [c (:cases cases-doc)] [(:id c) c]))
        c1 (get cases "case-01")
        c5 (get cases "case-05")
        c7 (get cases "case-07")
        manifest1 (some-> (read-if-exists (fs/path out1 "build-manifest.json")) (json/parse-string true))
        manifest2 (some-> (read-if-exists (fs/path out2 "build-manifest.json")) (json/parse-string true))
        cycles-doc (some-> (read-if-exists (fs/path out1 "data/cycles.json")) (json/parse-string true))
        plugins-html (or (read-if-exists (fs/path out1 "plugins.html")) "")
        fp-html (or (read-if-exists (fs/path out1 "from-prototype.html")) "")
        css (or (read-if-exists (fs/path out1 "assets/site.css")) "")
        all-html (str/join "\n" (keep #(read-if-exists (fs/path out1 %))
                                      ["index.html" "cycles.html" "adopt.html" "architecture.html"
                                       "plugins.html" "method.html" "from-prototype.html"]))
        tokens (token-hex-set repo)
        css-hexes (set (map str/lower-case (re-seq #"#[0-9a-fA-F]{3,8}\b" css)))
        illegal-hexes (vec (sort (remove tokens css-hexes)))
        tmp-refusal (fs/create-temp-dir {:prefix "loyly-oracle-refusal-"})]
    (try
      ;; Refusal probe (case-10)
      (fs/create-dirs (fs/path tmp-refusal "repo/plugins/docs-site"))
      (fs/copy-tree (fs/path repo "plugins/docs-site") (fs/path tmp-refusal "repo/plugins/docs-site") {:replace-existing true})
      (let [ref-out (fs/path tmp-refusal "out")
            ref-res (run-lane-generate (fs/path tmp-refusal "repo") ref-out)
            m1-files (mapv #(select-keys % [:path :sha256]) (:files manifest1))
            m2-files (mapv #(select-keys % [:path :sha256]) (:files manifest2))]
        {"case-01" {:missing_files (vec (sort (remove #(fs/regular-file? (fs/path out1 %)) (:required_files c1))))
                    :legacy_present (vec (sort (filter #(fs/exists? (fs/path out1 %)) (:forbidden_paths c1))))}
         "case-02" {:rendered_plugin_ids (vec (sort (distinct (map second (re-seq #"data-plugin-id=\"([^\"]+)\"" plugins-html)))))}
         "case-03" {:core_scenario_count (get-in manifest1 [:provenance :core_scenario_count])
                    :legacy_oracle_scenario_count (get-in manifest1 [:provenance :legacy_oracle_scenario_count])
                    :diagram_count (get-in manifest1 [:provenance :diagram_count])
                    :guide_count (get-in manifest1 [:provenance :guide_count])}
         "case-04" {:cycle_count (count (:cycles cycles-doc))
                    :cycles (mapv #(select-keys % [:cycle :slice :total :passed :failed :panel_outcome :pushed])
                                  (:cycles cycles-doc))}
         "case-05" {:present (fs/regular-file? (fs/path out1 "from-prototype.html"))
                    :missing_headings (vec (remove #(str/includes? fp-html %) (:required_headings c5)))
                    :has_worked_example_table (and (str/includes? fp-html "Pattern syntax")
                                                   (str/includes? fp-html "Requirement links"))}
         "case-06" {:illegal_hexes illegal-hexes
                    :forced_dark_media (str/includes? css "prefers-color-scheme: dark")
                    :token_hex_count (count css-hexes)}
         "case-07" {:missing_tools (vec (remove #(str/includes? all-html (str "data-tool=\"" % "\""))
                                                (:required_tools c7)))
                    :has_aria_roles (every? #(str/includes? all-html %)
                                            ["role=\"tablist\"" "role=\"tab\"" "role=\"dialog\"" "aria-selected=" "aria-pressed="])}
         "case-08" {:broken_links (broken-local-links out1)}
         "case-09" {:deterministic (= m1-files m2-files)
                    :emitted_file_count (count m1-files)}
         "case-10" {:refused (not (zero? (:exit ref-res)))
                    :names_missing_source (str/includes? (str (:err ref-res) (:out ref-res)) "harness/spec.feature")
                    :no_partial_index (not (fs/exists? (fs/path ref-out "index.html")))}})
      (finally
        (fs/delete-tree tmp-refusal)))))

(defn- diff-case [cid expected actual]
  (if (= expected actual)
    {:id cid :verdict "identical"}
    (let [keys-all (sort (distinct (concat (keys expected) (keys actual))))
          diffs (vec (for [k keys-all :when (not= (get expected k) (get actual k))]
                       {:field (name k) :expected (get expected k) :actual (get actual k)}))
          refused-one? (and (= cid "case-10") (not= (:refused expected) (:refused actual)))]
      {:id cid
       :verdict (if refused-one? "refused-by-one-side" "different")
       :diffs diffs})))

(defn -main [& argv]
  (let [{:keys [repo mode out-dir]} (parse-args argv)
        repo (fs/canonicalize (or repo "."))
        oracle-dir (fs/path repo "plugins/docs-site/oracle")
        cases-doc (json/parse-string (slurp (str (fs/path oracle-dir "cases.json"))) true)
        tmp (fs/create-temp-dir {:prefix "loyly-docs-site-oracle-"})
        o1 (if out-dir (fs/canonicalize out-dir) (fs/path tmp "run-1"))
        o2 (fs/path tmp "run-2")]
    (try
      (let [r1 (when-not out-dir (run-lane-generate repo o1))
            r2 (run-lane-generate repo o2)]
        (when (and r1 (not (zero? (:exit r1))))
          (throw (ex-info (str "generator failed: " (:err r1)) {})))
        (when-not (zero? (:exit r2))
          (throw (ex-info (str "generator run 2 failed: " (:err r2)) {})))
        (let [observed (evaluate-cases repo cases-doc o1 o2)
              golden-path (fs/path oracle-dir "golden.json")
              ref-path (fs/path oracle-dir "reference.json")]
          (case mode
            :record
            (let [ref-doc {:schema "loyly.prototype-oracle.reference.v1"
                           :prototype_commit (str/trim (:out (run-cmd ["git" "rev-parse" "--short" "HEAD"] {:dir (str repo)})))
                           :normalised_keys ["git_sha" "absolute_temp_paths" "elapsed_ms"]
                           :results (into (sorted-map) observed)}]
              (spit (str ref-path) (str (json/generate-string ref-doc {:pretty true}) "\n"))
              (spit (str golden-path) (str (json/generate-string {:schema "loyly.prototype-oracle.golden.v1"
                                                                  :results (into (sorted-map) observed)}
                                                                 {:pretty true}) "\n"))
              (println (format "Recorded oracle reference & golden (%d neutral cases) -> %s"
                               (count observed) (str oracle-dir))))

            (:reproduce :verify)
            (let [golden (json/parse-string (slurp (str golden-path)) true)
                  expected (:results golden)
                  verdicts (mapv (fn [cid]
                                   (diff-case cid (get expected (keyword cid)) (get observed cid)))
                                 (sort (keys observed)))
                  ident (count (filter #(= "identical" (:verdict %)) verdicts))]
              (doseq [{:keys [id verdict diffs]} verdicts]
                (if (= "identical" verdict)
                  (println (format "  identical  %s" id))
                  (println (format "  %-18s %s  %s" verdict id (pr-str diffs)))))
              (println (format "\noracle %s: %d/%d identical" (name mode) ident (count verdicts)))
              (System/exit (if (= ident (count verdicts)) 0 1))))))
      (finally
        (fs/delete-tree tmp)))))

(apply -main *command-line-args*)
