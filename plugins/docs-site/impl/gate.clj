#!/usr/bin/env bb
;; Executable 13-scenario publication gate for plugins/docs-site/docs/spec.feature
;; Enforces @docs-site-001 through @docs-site-013 (greenfield 7-page bundle with Living Organism home page + cycle replay + prototype oracle).
(ns docs-site.gate
  (:require [babashka.fs :as fs]
            [babashka.process :as proc]
            [cheshire.core :as json]
            [clojure.string :as str])
  (:import [java.net URLDecoder]
           [java.security MessageDigest]))

(defn- parse-args [argv]
  (loop [xs (vec argv) opts {}]
    (if (empty? xs)
      opts
      (case (first xs)
        "--repo" (recur (nnext xs) (assoc opts :repo (second xs)))
        (throw (ex-info (str "Unknown option: " (first xs)) {:arg (first xs)}))))))

(defn- sha256-file [path]
  (let [md (MessageDigest/getInstance "SHA-256")]
    (.update md (fs/read-all-bytes path))
    (apply str (map #(format "%02x" (bit-and % 0xff)) (.digest md)))))

(defn- run-cmd [cmd opts]
  (proc/shell (merge {:out :string :err :string :continue true} opts)
              (str/join " " (map #(str "'" (str/replace (str %) "'" "'\\''") "'") cmd))))

(defn- run-generator [repo out-dir]
  (let [gen (str (fs/path repo "plugins/docs-site/impl/generate.clj"))]
    (if-not (fs/regular-file? gen)
      {:exit 127 :out "" :err (str "missing generator: " gen)}
      (run-cmd ["bb" gen "--repo" (str repo) "--out" (str out-dir)] {:dir (str repo)}))))

(defn- count-feature-scenarios [feature-path]
  (count (re-seq #"(?m)^\s*Scenario(?: Outline)?:" (slurp (str feature-path)))))

(defn- count-cycle-scenarios [repo]
  (+ (count-feature-scenarios (fs/path repo "harness/specs/cycle.spec.feature"))
     (count-feature-scenarios (fs/path repo "harness/project/loyly/cycle.spec.feature"))))

(defn- load-plugins [repo]
  (->> (fs/glob (fs/path repo "plugins") "*/plugin.json")
       (sort-by str)
       (mapv #(json/parse-string (slurp (str %)) true))))

(defn- load-repo-cycles [repo]
  (->> (fs/list-dir (fs/path repo "harness/cycles"))
       (filter fs/directory?)
       (filter #(fs/regular-file? (fs/path % "scores.json")))
       (sort-by fs/file-name)
       (mapv (fn [d]
               (let [scores (json/parse-string (slurp (str (fs/path d "scores.json"))) true)
                     items (:items scores)
                     passed (count (filter #(= "pass" (:verdict %)) items))
                     failed (- (count items) passed)]
                 {:cycle (fs/file-name d) :total (count items) :passed passed :failed failed})))))

(defn- token-hex-set [tokens-path]
  (let [doc (json/parse-string (slurp (str tokens-path)) true)]
    (->> (vals (:color doc))
         (keep #(some-> (get-in % [:$value :hex]) str/lower-case))
         set)))

(defn- all-site-html [out-dir]
  (str/join "\n"
            (for [p ["index.html" "cycles.html" "adopt.html" "architecture.html" "plugins.html" "method.html" "from-prototype.html"]]
              (slurp (str (fs/path out-dir p))))))

(defn- check-local-links [bundle-dir]
  (let [htmls (->> (fs/glob bundle-dir "**.html") (sort-by str))]
    (vec
     (for [hf htmls
           :let [txt (slurp (str hf))
                 parent (fs/parent hf)]
           [_ _ raw-val] (re-seq #"(href|src)=\"([^\"]+)\"" txt)
           :when (not (some #(str/starts-with? raw-val %)
                            ["http://" "https://" "#" "mailto:" "data:" "${"]))
           :let [clean (-> raw-val (str/split #"[#?]" 2) first)
                 decoded (URLDecoder/decode clean "UTF-8")
                 target (fs/normalize (fs/path parent decoded))]
           :when (and (not (str/blank? clean)) (not (fs/exists? target)))]
       {:page (str (fs/relativize bundle-dir hf)) :ref raw-val}))))

(defn- check-001 [repo]
  (let [cli (str (fs/path repo "bin/loyly-clj"))
        aff (str (fs/path repo "plugins/docs-site/docs/affordances.yaml"))
        res (run-cmd [cli "affordances" "check" aff] {:dir (str repo)})]
    (when-not (zero? (:exit res))
      (throw (ex-info "affordances check failed" {:exit (:exit res) :out (:out res) :err (:err res)})))
    (let [parsed (json/parse-string (:out res) true)]
      (when-not (and (:ok parsed) (empty? (:errors parsed)))
        (throw (ex-info "affordances check reported errors" {:result parsed})))
      (str "ok (" (get-in parsed [:counts :actions]) " actions, "
           (get-in parsed [:counts :screens]) " screens, 0 errors)"))))

(defn- check-002 [out1]
  (doseq [req ["index.html" "cycles.html" "adopt.html" "architecture.html" "plugins.html" "method.html" "from-prototype.html"
               ".nojekyll" "tokens.json" "assets/site.css" "assets/site.js" "data/cycles.json" "build-manifest.json"]]
    (when-not (fs/regular-file? (fs/path out1 req))
      (throw (ex-info (str "missing required greenfield file: " req) {:file req}))))
  (doseq [legacy ["spec-v2.html" "eval" "replay"]]
    (when (fs/exists? (fs/path out1 legacy))
      (throw (ex-info (str "unexpected legacy artifact present: " legacy) {:legacy legacy}))))
  "7 greenfield pages + tokens.json + data/cycles.json + assets + .nojekyll present, 0 legacy files")

(defn- esc-html [s]
  (-> (str s)
      (str/replace "&" "&amp;")
      (str/replace "<" "&lt;")
      (str/replace ">" "&gt;")
      (str/replace "\"" "&quot;")))

(defn- check-003 [repo out1]
  (let [html (slurp (str (fs/path out1 "plugins.html")))
        plugins (load-plugins repo)]
    (doseq [{:keys [id summary]} plugins]
      (when-not (str/includes? html (str "data-plugin-id=\"" id "\""))
        (throw (ex-info (str "plugins.html missing card for " id) {:id id})))
      (when-not (str/includes? html (esc-html summary))
        (throw (ex-info (str "plugins.html missing manifest summary for " id) {:id id}))))
    (let [rendered (set (map second (re-seq #"data-plugin-id=\"([^\"]+)\"" html)))
          expected (set (map :id plugins))]
      (when-not (= rendered expected)
        (throw (ex-info "rendered plugin IDs diverge from manifests" {:rendered rendered :expected expected}))))
    (str (count plugins) "/" (count plugins) " plugin manifests rendered with 0 invented entries")))

(defn- check-004 [repo out1]
  (let [expected-core (count-cycle-scenarios repo)
        expected-legacy (count-feature-scenarios (fs/path repo "harness/spec.feature"))
        expected-sha (str/trim (:out (run-cmd ["git" "rev-parse" "--short" "HEAD"] {:dir (str repo)})))
        plugins-html (slurp (str (fs/path out1 "plugins.html")))
        manifest (json/parse-string (slurp (str (fs/path out1 "build-manifest.json"))) true)]
    (when-not (str/includes? plugins-html (str expected-core))
      (throw (ex-info "plugins.html missing core scenario count" {:expected expected-core})))
    (when-not (= expected-core (get-in manifest [:provenance :core_scenario_count]))
      (throw (ex-info "manifest core_scenario_count mismatch" {:expected expected-core})))
    (when-not (= expected-legacy (get-in manifest [:provenance :legacy_oracle_scenario_count]))
      (throw (ex-info "manifest legacy_oracle_scenario_count mismatch" {:expected expected-legacy})))
    (when-not (= expected-sha (get-in manifest [:provenance :git_sha]))
      (throw (ex-info "manifest git_sha mismatch" {:expected expected-sha})))
    (str "core=" expected-core ", oracle=" expected-legacy ", sha=" expected-sha)))

(defn- check-005 [repo out1]
  (let [all-html (all-site-html out1)
        method-html (slurp (str (fs/path out1 "method.html")))
        diagrams (->> (fs/list-dir (fs/path repo "docs/wow/diagrams"))
                      (filter #(re-find #"\.(jpg|png|svg)$" (fs/file-name %)))
                      (map fs/file-name)
                      sort)
        guides (->> (fs/list-dir (fs/path repo "docs"))
                    (filter #(str/ends-with? (fs/file-name %) ".html"))
                    (map fs/file-name)
                    sort)]
    (doseq [d diagrams]
      (when-not (fs/regular-file? (fs/path out1 "diagrams" d))
        (throw (ex-info (str "missing copied diagram: " d) {:diagram d})))
      (when-not (str/includes? all-html (str "diagrams/" d))
        (throw (ex-info (str "no site page references diagram: " d) {:diagram d}))))
    (doseq [g guides]
      (when-not (fs/regular-file? (fs/path out1 "guides" g))
        (throw (ex-info (str "missing copied guide: " g) {:guide g})))
      (when-not (str/includes? method-html (str "guides/" g))
        (throw (ex-info (str "method.html does not link guide: " g) {:guide g}))))
    (str (count diagrams) " diagrams & " (count guides) " guides copied and linked")))

(defn- check-006 [out1]
  (let [broken (check-local-links out1)]
    (when (seq broken)
      (throw (ex-info "broken local links detected" {:broken broken})))
    "0 broken local links across all emitted HTML pages"))

(defn- check-007 [repo out1]
  (let [tok-doc (json/parse-string (slurp (str (fs/path repo "docs/plan/tokens.json"))) true)
        tokens (token-hex-set (fs/path repo "docs/plan/tokens.json"))
        display-primary (first (get-in tok-doc [:fontFamily :display :$value]))
        body-primary    (first (get-in tok-doc [:fontFamily :body :$value]))
        mono-primary    (first (get-in tok-doc [:fontFamily :mono :$value]))
        css (slurp (str (fs/path out1 "assets/site.css")))
        idx (slurp (str (fs/path out1 "index.html")))
        found (set (map str/lower-case (re-seq #"#[0-9a-fA-F]{3,8}\b" css)))
        illegal (remove tokens found)
        svgs (->> (fs/glob (fs/path out1 "diagrams") "*.svg") (sort-by str))
        svg-illegal (vec (for [sf svgs
                               :let [stxt (slurp (str sf))
                                     shex (set (map str/lower-case (re-seq #"#[0-9a-fA-F]{3,8}\b" stxt)))
                                     bad (vec (sort (remove tokens shex)))]
                               :when (seq bad)]
                           {:svg (fs/file-name sf) :illegal bad}))
        svg-bad-font (vec (for [sf svgs
                                :let [stxt (slurp (str sf))]
                                :when (or (not (str/includes? stxt display-primary))
                                          (re-find #"(?i)trebuchet|verdana|liberation" stxt)
                                          (str/includes? stxt "hsl("))]
                            (fs/file-name sf)))]
    (when (seq illegal)
      (throw (ex-info "un-tokenized hex colour literals in site.css" {:illegal (vec illegal)})))
    (when (seq svg-illegal)
      (throw (ex-info "un-tokenized hex colour literals in SVG diagrams" {:svgs svg-illegal})))
    (when (seq svg-bad-font)
      (throw (ex-info "SVG diagrams must use brand display font from tokens.json with zero stray fonts" {:svgs svg-bad-font})))
    (doseq [fam [display-primary body-primary mono-primary]]
      (when-not (str/includes? css fam)
        (throw (ex-info (str "site.css missing brand fontFamily token: " fam) {:font fam})))
      (when-not (str/includes? idx (str/replace fam " " "+"))
        (throw (ex-info (str "index.html missing font stylesheet for: " fam) {:font fam}))))
    (when (str/includes? css "prefers-color-scheme: dark")
      (throw (ex-info "site.css must be light-first (opt-in dark toggle only)" {})))
    (str (count found) " CSS colours, 3 brand fonts (" display-primary "/" body-primary "/" mono-primary "), & " (count svgs) " SVGs strictly from tokens.json")))

(defn- check-008 [out1]
  (let [idx (slurp (str (fs/path out1 "index.html")))
        cyc (slurp (str (fs/path out1 "cycles.html")))
        arch (slurp (str (fs/path out1 "architecture.html")))
        plug (slurp (str (fs/path out1 "plugins.html")))]
    (doseq [[label content needle]
            [["index.html" idx "data-tool=\"toggleTheme\""]
             ["index.html" idx "data-tool=\"inspectDiagram\""]
             ["index.html" idx "data-tool=\"explorePhilosophy\""]
             ["index.html" idx "role=\"dialog\""]
             ["cycles.html" cyc "data-tool=\"replayCycle\""]
             ["cycles.html" cyc "data-tool=\"compareCycles\""]
             ["architecture.html" arch "data-tool=\"switchArchitecturePlate\""]
             ["architecture.html" arch "role=\"tablist\""]
             ["architecture.html" arch "role=\"tab\""]
             ["architecture.html" arch "aria-selected="]
             ["plugins.html" plug "data-tool=\"filterPlugins\""]
             ["plugins.html" plug "aria-pressed="]]]
      (when-not (str/includes? content needle)
        (throw (ex-info (str label " missing affordance/ARIA marker: " needle) {:file label :needle needle}))))
    "all 7 data-tool bindings and ARIA roles verified across screens"))

(defn- check-009 [out1 out2]
  (let [m1 (slurp (str (fs/path out1 "build-manifest.json")))
        m2 (slurp (str (fs/path out2 "build-manifest.json")))]
    (when-not (= m1 m2)
      (throw (ex-info "build-manifest.json differs across identical runs" {})))
    (let [files (:files (json/parse-string m1 true))]
      (doseq [{:keys [path sha256]} files]
        (let [h1 (sha256-file (fs/path out1 path))
              h2 (sha256-file (fs/path out2 path))]
          (when-not (= sha256 h1 h2)
            (throw (ex-info (str "SHA-256 mismatch for " path) {:path path})))))
      (str (count files) " emitted files byte-for-byte identical across 2 runs"))))

(defn- check-010 [repo tmp]
  (let [broken-repo (fs/path tmp "broken-repo")
        broken-out (fs/path tmp "broken-out")]
    (fs/create-dirs (fs/path broken-repo "plugins/docs-site"))
    (fs/copy-tree (fs/path repo "plugins/docs-site") (fs/path broken-repo "plugins/docs-site") {:replace-existing true})
    (let [res (run-generator broken-repo broken-out)]
      (when (= 127 (:exit res))
        (throw (ex-info "generator missing (exit 127)" {})))
      (when (zero? (:exit res))
        (throw (ex-info "generator succeeded despite missing sources" {})))
      (when-not (str/includes? (str (:err res) (:out res)) "harness/spec.feature")
        (throw (ex-info "diagnostic did not name missing harness/spec.feature" {:err (:err res)})))
      (when (fs/exists? (fs/path broken-out "index.html"))
        (throw (ex-info "partial index.html written despite failure" {})))
      (str "exited " (:exit res) " naming missing source with no partial index.html"))))

(defn- check-011 [repo out1]
  (let [expected (load-repo-cycles repo)
        emitted (json/parse-string (slurp (str (fs/path out1 "data/cycles.json"))) true)
        got (mapv #(select-keys % [:cycle :total :passed :failed]) (:cycles emitted))
        cyc-html (slurp (str (fs/path out1 "cycles.html")))]
    (when (empty? expected)
      (throw (ex-info "no filed cycles found in harness/cycles" {})))
    (when-not (= expected got)
      (throw (ex-info "data/cycles.json diverges from harness/cycles records"
                      {:expected expected :got got})))
    (doseq [needle ["id=\"cycles-data\"" "id=\"cycle-matrix\"" "id=\"cycle-diff\"" "data-tool=\"replayCycle\"" "data-tool=\"compareCycles\""]]
      (when-not (str/includes? cyc-html needle)
        (throw (ex-info (str "cycles.html missing replay UI element: " needle) {:needle needle}))))
    (let [total-verdicts (reduce + 0 (map :total expected))]
      (str (count expected) " generations (" total-verdicts " verdicts) derived verbatim into cycles.html & data/cycles.json"))))

(defn- check-012 [repo out1]
  (let [fp-html (slurp (str (fs/path out1 "from-prototype.html")))
        method-html (slurp (str (fs/path out1 "method.html")))
        adopt-html (slurp (str (fs/path out1 "adopt.html")))
        driver (str (fs/path repo "plugins/docs-site/oracle/driver.clj"))
        res (run-cmd ["bb" driver "--repo" (str repo) "--verify" "--out-dir" (str out1)] {:dir (str repo)})]
    (doseq [h ["From prototype: the prototype as the oracle"
               "1. Run the prototype as an oracle"
               "2. Trust the oracle only after it reproduces stored runs"
               "3. Findings go into the spec before the build"
               "4. Replay recorded AI replies"
               "5. Evidence images, separate from cycle images"
               "6. The cycle, end to end"
               "Appendix A: Stack lanes"
               "Appendix B: Worked example"]]
      (when-not (str/includes? fp-html h)
        (throw (ex-info (str "from-prototype.html missing heading: " h) {:heading h}))))
    (when-not (and (str/includes? method-html "from-prototype.html")
                   (str/includes? adopt-html "from-prototype.html"))
      (throw (ex-info "from-prototype.html must be linked from both method.html and adopt.html" {})))
    (when-not (zero? (:exit res))
      (throw (ex-info (str "prototype oracle verify failed:\n" (:out res) (:err res)) {:exit (:exit res)})))
    "from-prototype.html rendered from Markdown, linked, and prototype oracle 10/10 identical"))

(defn- check-013 [out1]
  (let [idx (slurp (str (fs/path out1 "index.html")))
        css (slurp (str (fs/path out1 "assets/site.css")))
        js  (slurp (str (fs/path out1 "assets/site.js")))]
    (doseq [needle ["id=\"bio-canvas\"" "data-tool=\"explorePhilosophy\"" "id=\"zone-dna\"" "id=\"zone-fence\""
                    "id=\"zone-cell\"" "id=\"zone-senses\"" "id=\"zone-brain\"" "id=\"zone-fossil\""
                    "id=\"bio-regen\"" "id=\"bio-bounce\"" "id=\"bio-evolve\""]]
      (when-not (str/includes? idx needle)
        (throw (ex-info (str "index.html missing biological element: " needle) {:needle needle}))))
    (when-not (and (str/includes? css "prefers-reduced-motion")
                   (str/includes? js "prefers-reduced-motion"))
      (throw (ex-info "missing prefers-reduced-motion support for biology animation" {})))
    "index.html renders interactive 5-stage living-organism SVG, regen/bounce/evolve controls & reduced-motion"))

(defn -main [& argv]
  (let [{:keys [repo]} (parse-args argv)
        repo (fs/canonicalize (or repo "."))
        tmp (fs/create-temp-dir {:prefix "loyly-docs-site-gate-"})
        out1 (fs/path tmp "out-1")
        out2 (fs/path tmp "out-2")]
    (try
      (let [results (atom [])
            run-step (fn [tag title f]
                       (try
                         (let [detail (f)]
                           (println (format "  ok   %s  %s — %s" tag title detail))
                           (swap! results conj {:tag tag :ok true}))
                         (catch Throwable t
                           (println (format "  FAIL %s  %s — %s" tag title (.getMessage t)))
                           (swap! results conj {:tag tag :ok false}))))]
        (run-step "@docs-site-001" "Affordance contract & DTCG tokens valid" #(check-001 repo))
        (let [g1 (run-generator repo out1)
              g2 (run-generator repo out2)
              req! (fn []
                     (when-not (zero? (:exit g1))
                       (throw (ex-info (str "generator failed: " (str/trim (:err g1))) {})))
                     (when-not (zero? (:exit g2))
                       (throw (ex-info (str "generator run 2 failed: " (str/trim (:err g2))) {}))))]
          (run-step "@docs-site-002" "7 greenfield pages emitted with 0 legacy files" #(do (req!) (check-002 out1)))
          (run-step "@docs-site-003" "Plugin catalog derived from plugin.json manifests" #(do (req!) (check-003 repo out1)))
          (run-step "@docs-site-004" "Core & oracle scenario counts + git SHA derived" #(do (req!) (check-004 repo out1)))
          (run-step "@docs-site-005" "Diagrams & standalone guides copied and linked" #(do (req!) (check-005 repo out1)))
          (run-step "@docs-site-006" "Zero broken local links across all pages" #(do (req!) (check-006 out1)))
          (run-step "@docs-site-007" "Light-first CSS uses only tokens.json colours" #(do (req!) (check-007 repo out1)))
          (run-step "@docs-site-008" "WebMCP data-tool & ARIA roles conform" #(do (req!) (check-008 out1)))
          (run-step "@docs-site-009" "Deterministic & idempotent SHA-256 digests" #(do (req!) (check-009 out1 out2)))
          (run-step "@docs-site-010" "Missing required source fails loudly, no partial output" #(check-010 repo tmp))
          (run-step "@docs-site-011" "Oracle cycle replay derived verbatim from harness/cycles" #(do (req!) (check-011 repo out1)))
          (run-step "@docs-site-012" "From-prototype chapter & prototype oracle golden 10/10" #(do (req!) (check-012 repo out1)))
          (run-step "@docs-site-013" "Living-organism biology animation & reduced motion" #(do (req!) (check-013 out1))))
        (let [passed (count (filter :ok @results))
              total (count @results)]
          (println (format "\ndocs-site gate: %d/%d passed" passed total))
          (System/exit (if (= passed total) 0 1))))
      (finally
        (fs/delete-tree tmp)))))

(apply -main *command-line-args*)
