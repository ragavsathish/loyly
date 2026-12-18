(ns gate-checks.core
  (:require [babashka.fs :as fs]
            [cheshire.core :as json]
            [clojure.string :as str]
            [gate-checks.support :as sup]))

(def ^:private required-greenfield-files
  ["index.html" "cycles.html" "adopt.html" "architecture.html"
   "plugins.html" "method.html" "from-prototype.html"
   ".nojekyll" "tokens.json" "assets/site.css" "assets/site.js"
   "data/cycles.json" "build-manifest.json"])

(def ^:private legacy-paths ["spec-v2.html" "eval" "replay"])

(def ^:private tool-assertions
  [["index.html" "data-tool=\"toggleTheme\""]
   ["index.html" "data-tool=\"inspectDiagram\""]
   ["index.html" "data-tool=\"explorePhilosophy\""]
   ["index.html" "role=\"dialog\""]
   ["cycles.html" "data-tool=\"replayCycle\""]
   ["cycles.html" "data-tool=\"compareCycles\""]
   ["architecture.html" "data-tool=\"switchArchitecturePlate\""]
   ["architecture.html" "role=\"tablist\""]
   ["architecture.html" "role=\"tab\""]
   ["architecture.html" "aria-selected="]
   ["plugins.html" "data-tool=\"filterPlugins\""]
   ["plugins.html" "aria-pressed="]])

(defn check-001 [repo]
  (let [cli (str (fs/path repo "bin/loyly-clj"))
        aff (str (fs/path repo "plugins/docs-site/docs/affordances.yaml"))
        res (sup/run-cmd [cli "affordances" "check" aff] {:dir (str repo)})]
    (sup/require-true! (zero? (:exit res)) "affordances check failed"
                       {:exit (:exit res) :out (:out res) :err (:err res)})
    (let [parsed (json/parse-string (:out res) true)]
      (sup/require-true! (and (:ok parsed) (empty? (:errors parsed)))
                         "affordances check reported errors" {:result parsed})
      (str "ok (" (get-in parsed [:counts :actions]) " actions, "
           (get-in parsed [:counts :screens]) " screens, 0 errors)"))))

(defn check-002 [out1]
  (doseq [req required-greenfield-files]
    (sup/require-true! (fs/regular-file? (fs/path out1 req))
                       (str "missing required greenfield file: " req) {:file req}))
  (doseq [legacy legacy-paths]
    (sup/require-true! (not (fs/exists? (fs/path out1 legacy)))
                       (str "unexpected legacy artifact present: " legacy) {:legacy legacy}))
  "7 greenfield pages + tokens.json + data/cycles.json + assets + .nojekyll present, 0 legacy files")

(defn- verify-plugin-card! [html {:keys [id summary]}]
  (sup/require-contains! html (str "data-plugin-id=\"" id "\"") (str "plugins.html missing card for " id))
  (sup/require-contains! html (sup/esc-html summary) (str "plugins.html missing manifest summary for " id)))

(defn check-003 [repo out1]
  (let [html (sup/unescape-apos (sup/read-file out1 "plugins.html"))
        plugins (sup/load-plugins repo)
        rendered (set (map second (re-seq #"data-plugin-id=\"([^\"]+)\"" html)))
        expected (set (map :id plugins))]
    (run! #(verify-plugin-card! html %) plugins)
    (sup/require-true! (= rendered expected) "rendered plugin IDs diverge from manifests"
                       {:rendered rendered :expected expected})
    (str (count plugins) "/" (count plugins) " plugin manifests rendered with 0 invented entries")))

(defn check-004 [repo out1]
  (let [expected-core (sup/count-cycle-scenarios repo)
        expected-legacy (sup/count-feature-scenarios (fs/path repo "harness/spec.feature"))
        expected-sha (str/trim (:out (sup/run-cmd ["git" "rev-parse" "--short" "HEAD"] {:dir (str repo)})))
        plugins-html (sup/read-file out1 "plugins.html")
        prov (:provenance (sup/read-json (fs/path out1 "build-manifest.json")))]
    (sup/require-contains! plugins-html (str expected-core) "plugins.html missing core scenario count")
    (sup/require-true! (= expected-core (:core_scenario_count prov))
                       "manifest core_scenario_count mismatch" {:expected expected-core})
    (sup/require-true! (= expected-legacy (:legacy_oracle_scenario_count prov))
                       "manifest legacy_oracle_scenario_count mismatch" {:expected expected-legacy})
    (sup/require-true! (= expected-sha (:git_sha prov))
                       "manifest git_sha mismatch" {:expected expected-sha})
    (str "core=" expected-core ", oracle=" expected-legacy ", sha=" expected-sha)))

(defn- verify-asset-ref! [{:keys [out1 html dir label]} fname]
  (sup/require-true! (fs/regular-file? (fs/path out1 dir fname))
                     (str "missing copied " label ": " fname) {label fname})
  (sup/require-contains! html (str dir "/" fname) (str "missing reference to " label ": " fname)))

(defn check-005 [repo out1]
  (let [all-html (sup/all-site-html out1)
        method-html (sup/read-file out1 "method.html")
        diagrams (sup/list-matching-files (fs/path repo "docs/wow/diagrams") #(re-find #"\.(jpg|png|svg)$" %))
        guides (sup/list-matching-files (fs/path repo "docs") #(str/ends-with? % ".html"))]
    (run! #(verify-asset-ref! {:out1 out1 :html all-html :dir "diagrams" :label "diagram"} %) diagrams)
    (run! #(verify-asset-ref! {:out1 out1 :html method-html :dir "guides" :label "guide"} %) guides)
    (str (count diagrams) " diagrams & " (count guides) " guides copied and linked")))

(defn check-006 [out1]
  (let [broken (sup/check-local-links out1)]
    (sup/require-true! (empty? broken) "broken local links detected" {:broken broken})
    "0 broken local links across all emitted HTML pages"))

(defn- extract-hexes [txt]
  (set (map str/lower-case (re-seq #"#[0-9a-fA-F]{3,8}\b" txt))))

(defn- svg-illegal-entry [tokens sf]
  (let [bad (vec (sort (remove tokens (extract-hexes (slurp (str sf))))))]
    (when (seq bad) {:svg (fs/file-name sf) :illegal bad})))

(defn- svg-bad-font? [display-primary sf]
  (let [stxt (slurp (str sf))]
    (or (not (str/includes? stxt display-primary))
        (boolean (re-find #"(?i)trebuchet|verdana|liberation" stxt))
        (str/includes? stxt "hsl("))))

(defn- verify-brand-fonts! [css idx families]
  (doseq [fam families]
    (sup/require-contains! css fam (str "site.css missing brand fontFamily token: " fam))
    (sup/require-contains! idx (str/replace fam " " "+") (str "index.html missing font stylesheet for: " fam))))

(defn check-007 [repo out1]
  (let [tok-path (fs/path repo "docs/plan/tokens.json")
        tok-doc (sup/read-json tok-path)
        tokens (sup/token-hex-set tok-path)
        families (mapv #(first (get-in tok-doc [:fontFamily % :$value])) [:display :body :mono])
        css (sup/read-file out1 "assets/site.css")
        idx (sup/read-file out1 "index.html")
        found (extract-hexes css)
        svgs (sort-by str (fs/glob (fs/path out1 "diagrams") "*.svg"))
        svg-illegal (vec (keep #(svg-illegal-entry tokens %) svgs))
        svg-bad-font (mapv fs/file-name (filter #(svg-bad-font? (first families) %) svgs))]
    (sup/require-true! (empty? (remove tokens found)) "un-tokenized hex colour literals in site.css" {:illegal (vec (remove tokens found))})
    (sup/require-true! (empty? svg-illegal) "un-tokenized hex colour literals in SVG diagrams" {:svgs svg-illegal})
    (sup/require-true! (empty? svg-bad-font) "SVG diagrams must use brand display font from tokens.json" {:svgs svg-bad-font})
    (verify-brand-fonts! css idx families)
    (sup/require-true! (not (str/includes? css "prefers-color-scheme: dark")) "site.css must be light-first" {})
    (str (count found) " CSS colours, 3 brand fonts (" (str/join "/" families) "), & " (count svgs) " SVGs strictly from tokens.json")))

(defn check-008 [out1]
  (let [pages (into {} (map (fn [p] [p (sup/read-file out1 p)])
                            ["index.html" "cycles.html" "architecture.html" "plugins.html"]))]
    (doseq [[label needle] tool-assertions]
      (sup/require-contains! (get pages label) needle (str label " missing affordance/ARIA marker: " needle)))
    "all 7 data-tool bindings and ARIA roles verified across screens"))
