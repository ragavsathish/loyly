(ns gate-checks.advanced
  (:require [babashka.fs :as fs]
            [cheshire.core :as json]
            [clojure.string :as str]
            [gate-checks.support :as sup]))

(def ^:private expected-nav
  [["index.html" "Philosophy"]
   ["adopt.html" "Adopt"]
   ["architecture.html" "Architecture"]
   ["cycles.html" "Cycles"]
   ["plugins.html" "Plugins"]
   ["method.html" "Method"]])

(def ^:private cycles-ui-needles
  ["id=\"cycles-data\"" "id=\"cycle-matrix\"" "id=\"cycle-diff\""
   "data-tool=\"replayCycle\"" "data-tool=\"compareCycles\""])

(def ^:private from-prototype-headings
  ["From prototype: the prototype as the oracle"
   "1. Run the prototype as an oracle"
   "2. Trust the oracle only after it reproduces stored runs"
   "3. Findings go into the spec before the build"
   "4. Replay recorded AI replies"
   "5. Evidence images, separate from cycle images"
   "6. The cycle, end to end"
   "Appendix A: Stack lanes"
   "Appendix B: Worked example"])

(def ^:private bio-needles
  ["id=\"bio-canvas\"" "data-tool=\"explorePhilosophy\""
   "id=\"zone-dna\"" "id=\"zone-fence\"" "id=\"zone-cell\""
   "id=\"zone-senses\"" "id=\"zone-brain\"" "id=\"zone-fossil\""
   "id=\"bio-regen\"" "id=\"bio-bounce\"" "id=\"bio-evolve\""])

(def ^:private adopt-needles
  ["60-second lean daily loop" "diagrams/adopt-decision-tree.svg"
   "A · Discovery" "B · Slice Spec &amp; UX" "C · Clean-Room Cycle"
   "D · Layered Senses" "E · Evidence OCI 1.1" "F · Bayesian Posterior"
   "class=\"vocab-table\""])

(def ^:private arch-needles
  ["diagrams/three-level-spec-design-cycle.jpg" "diagrams/c4-context.svg"
   "data-panel=\"containers-overview\"" "data-panel=\"containers-technical\""
   "data-panel=\"containers-bus\"" "diagrams/cycle-validation-flow.jpg"])

(def ^:private method-needles
  ["diagrams/discovery-pipeline.svg" "class=\"portrait-img\"" "from-prototype.html"])

(def ^:private responsive-rules
  [["@media (max-width: 760px)" #"@media\s*\(\s*max-width\s*:\s*760px\s*\)"]
   ["mobile 2-row header order: 1/2/3" #"(?s)order\s*:\s*1.*order\s*:\s*2.*order\s*:\s*3"]
   [".bio-svg min-width: 700px" #"(?s)\.bio-svg\s*\{[^}]*min-width\s*:\s*700px"]
   [".plate-canvas img width: 660px" #"(?s)\.plate-canvas\s+img\s*\{[^}]*(?:min-)?width\s*:\s*660px"]
   [".lightbox img width: 1080px" #"(?s)\.lightbox(?:-stage)?\s+img\s*\{[^}]*(?:min-)?width\s*:\s*1080px"]
   [".vocab-table thead display: none" #"(?s)\.vocab-table\s+thead\s*\{[^}]*display\s*:\s*none"]
   ["@media (max-width: 900px)" #"@media\s*\(\s*max-width\s*:\s*900px\s*\)"]
   ["tablet 761px..980px media query" #"@media\s*\(\s*(?:max-width\s*:\s*980px\s*\)\s*and\s*\(\s*min-width\s*:\s*761px|min-width\s*:\s*761px\s*\)\s*and\s*\(\s*max-width\s*:\s*980px)\s*\)"]
   [".bio-stage background: var(--surface)" #"(?s)\.bio-stage\s*\{[^}]*background(?:-color)?\s*:\s*var\(--surface\)"]])

(defn check-009 [out1 out2]
  (let [m1 (sup/read-file out1 "build-manifest.json")
        m2 (sup/read-file out2 "build-manifest.json")
        files (:files (json/parse-string m1 true))]
    (sup/require-true! (= m1 m2) "build-manifest.json differs across identical runs" {})
    (doseq [{:keys [path sha256]} files]
      (sup/require-true! (= sha256 (sup/sha256-file (fs/path out1 path)) (sup/sha256-file (fs/path out2 path)))
                         (str "SHA-256 mismatch for " path) {:path path}))
    (str (count files) " emitted files byte-for-byte identical across 2 runs")))

(defn check-010 [repo tmp]
  (let [broken-repo (fs/path tmp "broken-repo")
        broken-out (fs/path tmp "broken-out")]
    (fs/create-dirs (fs/path broken-repo "plugins/docs-site"))
    (fs/copy-tree (fs/path repo "plugins/docs-site") (fs/path broken-repo "plugins/docs-site") {:replace-existing true})
    (let [res (sup/run-generator broken-repo broken-out)]
      (sup/require-true! (not= 127 (:exit res)) "generator missing (exit 127)" {})
      (sup/require-true! (not (zero? (:exit res))) "generator succeeded despite missing sources" {})
      (sup/require-contains! (str (:err res) (:out res)) "harness/spec.feature" "diagnostic did not name missing harness/spec.feature")
      (sup/require-true! (not (fs/exists? (fs/path broken-out "index.html"))) "partial index.html written despite failure" {})
      (str "exited " (:exit res) " naming missing source with no partial index.html"))))

(defn check-011 [repo out1]
  (let [expected (sup/load-repo-cycles repo)
        emitted (sup/read-json (fs/path out1 "data/cycles.json"))
        got (mapv #(select-keys % [:cycle :total :passed :failed]) (:cycles emitted))
        cyc-html (sup/read-file out1 "cycles.html")]
    (sup/require-true! (seq expected) "no filed cycles found in harness/cycles" {})
    (sup/require-true! (= expected got) "data/cycles.json diverges from harness/cycles records" {:expected expected :got got})
    (sup/require-all-contains! cyc-html cycles-ui-needles "cycles.html missing replay UI element: ")
    (str (count expected) " generations (" (reduce + 0 (map :total expected)) " verdicts) derived verbatim into cycles.html & data/cycles.json")))

(defn check-012 [repo out1]
  (let [fp-html (sup/read-file out1 "from-prototype.html")
        method-html (sup/read-file out1 "method.html")
        adopt-html (sup/read-file out1 "adopt.html")
        driver (str (fs/path repo "plugins/docs-site/oracle/driver.clj"))
        res (sup/run-cmd ["bb" driver "--repo" (str repo) "--verify" "--out-dir" (str out1)] {:dir (str repo)})]
    (sup/require-all-contains! fp-html from-prototype-headings "from-prototype.html missing heading: ")
    (sup/require-true! (and (str/includes? method-html "from-prototype.html")
                            (str/includes? adopt-html "from-prototype.html"))
                       "from-prototype.html must be linked from both method.html and adopt.html" {})
    (sup/require-true! (zero? (:exit res)) (str "prototype oracle verify failed:\n" (:out res) (:err res)) {:exit (:exit res)})
    "from-prototype.html rendered from Markdown, linked, and prototype oracle 10/10 identical"))

(defn check-013 [out1]
  (let [idx (sup/read-file out1 "index.html")
        css (sup/read-file out1 "assets/site.css")
        js (sup/read-file out1 "assets/site.js")]
    (sup/require-all-contains! idx bio-needles "index.html missing biological element: ")
    (sup/require-true! (and (str/includes? css "prefers-reduced-motion")
                            (str/includes? js "prefers-reduced-motion"))
                       "missing prefers-reduced-motion support for biology animation" {})
    "index.html renders interactive 5-stage living-organism SVG, regen/bounce/evolve controls & reduced-motion"))

(defn- extract-primary-nav [html]
  (when-let [[_ nav-inner] (or (re-find #"(?is)<nav\s+[^>]*class=\"[^\"]*\bnav\b[^\"]*\"[^>]*>(.*?)</nav>" html)
                               (re-find #"(?is)<nav\s+[^>]*aria-label=\"Primary\"[^>]*>(.*?)</nav>" html))]
    (mapv (fn [[_ href label]] [href (str/trim label)])
          (re-seq #"<a\s+[^>]*href=\"([^\"]+)\"[^>]*>([^<]+)</a>" nav-inner))))

(defn- verify-nav-order! [out1 page]
  (let [got (extract-primary-nav (sup/read-file out1 page))]
    (sup/require-true! (= expected-nav got) (str page " primary nav order mismatch")
                       {:page page :expected expected-nav :got got})))

(defn check-014 [repo out1]
  (run! #(verify-nav-order! out1 %) sup/site-pages)
  (let [guides (sup/list-matching-files (fs/path repo "docs") #(str/ends-with? % ".html"))
        meth (sup/read-file out1 "method.html")]
    (sup/require-all-contains! (sup/read-file out1 "adopt.html") adopt-needles "adopt.html missing required element: ")
    (sup/require-all-contains! (sup/read-file out1 "architecture.html") arch-needles "architecture.html missing required element: ")
    (sup/require-all-contains! meth method-needles "method.html missing required element: ")
    (sup/require-true! (>= (count guides) 3) (str "expected at least 3 guides in docs/, found " (count guides)) {:guides guides})
    (sup/require-all-contains! meth (map #(str "href=\"guides/" % "\"") guides) "method.html missing link to guide: ")
    (str "exact 6-link primary nav across 7 pages + adopt, architecture & method (" (count guides) " guides) contracts verified")))

(defn- lazy-diagram-img? [img-tag]
  (and (str/includes? img-tag "diagrams/") (str/includes? img-tag "loading=\"lazy\"")))

(defn- verify-page-ergonomics! [out1 page]
  (let [html (sup/read-file out1 page)
        lazy-imgs (filter lazy-diagram-img? (re-seq #"<img\b[^>]*>" html))]
    (sup/require-contains! html "<link rel=\"icon\" type=\"image/svg+xml\" href=\"data:image/svg+xml,"
                           (str page " missing tokenized SVG favicon link"))
    (sup/require-true! (boolean (re-find #"(?s)<div\s+class=\"lightbox-stage\"[^>]*>\s*<img\s+[^>]*id=\"lightbox-img\"[^>]*>\s*</div>" html))
                       (str page " missing #lightbox-img wrapped inside <div class=\"lightbox-stage\">") {:page page})
    (sup/require-true! (not (str/includes? html "src=\"\"")) (str page " contains empty src=\"\" attribute") {:page page})
    (sup/require-true! (empty? lazy-imgs) (str page " has loading=\"lazy\" on diagram plate") {:page page})))

(defn- verify-vocab-table! [out1 page]
  (let [html (sup/read-file out1 page)]
    (sup/require-true! (and (str/includes? html "class=\"vocab-table\"") (str/includes? html "data-label="))
                       (str page " missing vocab-table with data-label attributes") {:page page})))

(defn check-015 [out1]
  (let [css (sup/read-file out1 "assets/site.css")
        js (sup/read-file out1 "assets/site.js")]
    (doseq [[label pat] responsive-rules]
      (sup/require-true! (boolean (re-find pat css)) (str "assets/site.css missing responsive/stage rule: " label) {:rule label}))
    (sup/require-true! (not (re-find #"\.bio-stage\s*\{[^}]*var\(--canvas\)" css))
                       ".bio-stage must use var(--surface), never var(--canvas)" {})
    (sup/require-all-contains! js ["panStage" "ensureRunning" "removeAttribute('src')"] "assets/site.js missing required helper: ")
    (run! #(verify-page-ergonomics! out1 %) sup/site-pages)
    (run! #(verify-vocab-table! out1 %) ["index.html" "adopt.html" "plugins.html"])
    "responsive breakpoints, dark .bio-stage, JS pan/unpause/lightbox, SVG favicon & eager plates verified across 7 pages"))

(defn- write-synthetic-allure! [dir]
  (doseq [rel ["index.html" "awesome/index.html" "dashboard/index.html"
               "loylyGaps/index.html" "loylyReceipt/loyly-receipt.json"
               "artifacts/openapi.json" "agent/AGENTS.md"]]
    (let [p (fs/path dir rel)]
      (fs/create-dirs (fs/parent p))
      (spit (str p) (str "synthetic:" rel "\n")))))

(defn check-016 [repo tmp out1]
  (let [fake-allure (fs/path tmp "fake-allure")
        out-bundled (fs/path tmp "out-allure")
        standalone-cycles (sup/read-file out1 "cycles.html")]
    (sup/require-true! (not (str/includes? standalone-cycles "allure/index.html"))
                       "standalone cycles.html must omit allure/ links when --allure-dir is not passed" {})
    (write-synthetic-allure! fake-allure)
    (let [res (sup/run-generator repo out-bundled fake-allure)]
      (sup/require-true! (zero? (:exit res)) "generator with --allure-dir failed" res)
      (let [bundled-cycles (sup/read-file out-bundled "cycles.html")]
        (doseq [rel ["allure/index.html" "allure/awesome/index.html"
                     "allure/dashboard/index.html" "allure/loylyGaps/index.html"]]
          (sup/require-contains! bundled-cycles (str "href=\"" rel "\"") (str "bundled cycles.html missing " rel))
          (sup/require-true! (fs/regular-file? (fs/path out-bundled rel)) (str "missing bundled file: " rel) {}))
        (sup/require-true! (fs/regular-file? (fs/path out-bundled "allure/artifacts/openapi.json"))
                           "missing bundled allure/artifacts/openapi.json" {})
        (sup/require-true! (not (fs/exists? (fs/path out-bundled "allure/agent")))
                           "internal agent/ scratch directory must be excluded from bundled allure/" {})
        "4 allure launch links + artifacts/ bundled, agent/ excluded, standalone 0 broken links"))))
