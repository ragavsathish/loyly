(ns docs-site.pages-editorial
  (:require [clojure.string :as str]
            [docs-site.html :as html]
            [docs-site.markdown :as md]))

(def ^:private adopt-module-rows
  [[[nil "<strong>A · Discovery</strong>"] ["Bring" "Raw domain evidence (mail, interviews, rules, incidents)"] ["Skip" "Executable specs, harness, OCI, posterior"] ["Entrypoint" "<code>raw/ → docs/wiki/</code>"]]
   [[nil "<strong>B · Slice Spec &amp; UX</strong>"] ["Bring" "Slice specs, <code>affordances.yaml</code>, DTCG <code>tokens.json</code>"] ["Skip" "Clean-room rebuilds, Pi, OCI, posterior"] ["Entrypoint" "<code>bin/loyly-clj affordances check</code>"]]
   [[nil "<strong>C · Clean-Room Cycle</strong>"] ["Bring" "Any spec format + any coding agent"] ["Skip" "Gherkin, Pi, OCI referrers, Bayesian model"] ["Entrypoint" "<code>skills/loyly-cycle/SKILL.md</code>"]]
   [[nil "<strong>D · Layered Senses</strong>"] ["Bring" "Running service or OCI image"] ["Skip" "Clean-room rebuilds, discovery wiki"] ["Entrypoint" "<code>bin/loyly-clj measure</code>"]]
   [[nil "<strong>E · Evidence OCI 1.1</strong>"] ["Bring" "Built image + Allure results"] ["Skip" "Pi worker, Bayesian posterior"] ["Entrypoint" "<code>bin/loyly-oci-scan</code>"]]
   [[nil "<strong>F · Bayesian Posterior</strong>"] ["Bring" "Scored multi-cycle run history"] ["Skip" "Everything else"] ["Entrypoint" "<code>bin/loyly-clj posterior-scicloj</code>"]]])

(def ^:private container-panels
  [{:id "containers-overview" :src "diagrams/c4-containers-overview.jpg" :alt "C4 Container View — Core Harness &amp; Plugin Ecosystem"
    :cap "Core harness surrounded by opt-in plugins and zero-coupling external RDM validation." :link-label "Open JPG ↗" :hidden? false}
   {:id "containers-technical" :src "diagrams/c4-containers-mermaid.png" :alt "C4 Container Graph (Technical)"
    :cap "Technical container graph showing data flows between Core CLI, Durable Worker, Sandboxes, SQLite, Plugins, and GHCR." :link-label "Open PNG ↗" :hidden? true}
   {:id "containers-bus" :src "diagrams/c4-containers.svg" :alt "C4 Container View — Schema Interoperability Bus"
    :cap "Living-organism cellular factory communicating strictly over versioned contracts." :link-label "Open SVG ↗" :hidden? true}])

(defn- adopt-loop-section []
  (str
   "  <section class=\"section\">\n    <div class=\"section-head\">\n"
   "      <div class=\"eyebrow\">Recommended Starting Point</div>\n"
   "      <h2>The 60-second lean daily loop.</h2>\n"
   "      <p>With strong frontier coding models, start with fast daily feedback and add heavier ceremony only when milestones or release compliance demand it.</p>\n"
   "    </div>\n    <div class=\"three\">\n"
   "      <article class=\"card card-accent\"><div class=\"eyebrow\">Daily (~60s)</div><h3>Specs + Senses</h3><p>Keep slice specs, UX affordances, and DTCG tokens beside incremental edits; verify with an offline gate and fast runtime probes.</p></article>\n"
   "      <article class=\"card\"><div class=\"eyebrow\">Milestones</div><h3>Clean-Room Rebuild</h3><p>Regenerate from zero at release cuts to prove the specification alone still carries the product without hidden patch debt.</p></article>\n"
   "      <article class=\"card card-warm\"><div class=\"eyebrow\">Release &amp; Scale</div><h3>OCI &amp; Calibration</h3><p>Layer tamper-evident OCI 1.1 referrers, deep secret scanning, external RDM validation, and Bayesian score calibration.</p></article>\n"
   "    </div>\n    <a class=\"card card-link card-warm\" href=\"from-prototype.html\">\n"
   "      <div class=\"eyebrow\">Already Have a Running Prototype?</div>\n"
   "      <h3>From prototype: the prototype as the oracle</h3>\n"
   "      <p>Use an existing vibe-coded demo or legacy script as read-only evidence — reproduce stored runs first, move findings into the spec before building, and judge every rebuild against neutral goldens.</p>\n"
   "      <span class=\"go\">Read the prototype-as-oracle chapter →</span>\n"
   "    </a>\n  </section>"))

(defn page-adopt []
  (html/layout
   "adopt.html"
   "Adopt À La Carte — Löyly"
   (str
    "  <section class=\"section first\">\n    <div>\n"
    "      <div class=\"eyebrow\">Practical Adoption</div>\n      <h1>Adopt À La Carte</h1>\n"
    "      <p class=\"standfirst\">Nothing in Löyly is all-or-nothing. Pick one standalone module, ignore the rest, run in-repo or from a side repository, and apply it to either a legacy or greenfield project.</p>\n"
    "    </div>\n  </section>\n\n"
    (adopt-loop-section) "\n\n"
    "  <section class=\"section\">\n    <div class=\"section-head\"><div class=\"eyebrow\">Decision Tree</div><h2>Start with what pays rent today.</h2></div>\n"
    (html/render-plate {:title "Löyly À La Carte Adoption Decision Tree" :src "diagrams/adopt-decision-tree.svg" :alt "Löyly À La Carte Adoption Decision Tree"})
    "\n  </section>\n\n"
    "  <section class=\"section\">\n    <div class=\"section-head\"><div class=\"eyebrow\">Six Standalone Modules</div><h2>What you bring vs. what you skip.</h2></div>\n"
    (html/render-vocab-table ["Module" "What You Bring" "What You Can Skip" "Entrypoint"] adopt-module-rows)
    "\n  </section>")))

(defn- render-container-panel [{:keys [id src alt cap link-label hidden?]}]
  (str "      <div data-panel=\"" id "\"" (when hidden? " hidden") ">\n"
       "        <div class=\"plate-canvas\"><img src=\"" src "\" alt=\"" alt "\" data-zoom></div>\n"
       "        <div class=\"plate-hint\">Swipe diagram ↔ or tap image to inspect</div>\n"
       "        <div class=\"plate-cap\"><span>" cap "</span><a href=\"" src "\" target=\"_blank\" rel=\"noreferrer\">" link-label "</a></div>\n"
       "      </div>"))

(defn- arch-containers-section []
  (str
   "  <section class=\"section\">\n    <div class=\"section-head\">\n"
   "      <div class=\"eyebrow\">C4 Level 2 · Container Views</div>\n"
   "      <h2>Core harness, optional plugins, and schema interoperability bus.</h2>\n    </div>\n"
   "    <div class=\"plate\">\n      <div class=\"plate-bar\">\n"
   "        <div class=\"tabs\" role=\"tablist\" aria-label=\"Architecture plate\" data-tool=\"switchArchitecturePlate\">\n"
   "          <button type=\"button\" class=\"tab\" role=\"tab\" aria-selected=\"true\" data-tab=\"containers-overview\">Overview Map</button>\n"
   "          <button type=\"button\" class=\"tab\" role=\"tab\" aria-selected=\"false\" data-tab=\"containers-technical\">Container Graph</button>\n"
   "          <button type=\"button\" class=\"tab\" role=\"tab\" aria-selected=\"false\" data-tab=\"containers-bus\">Schema Bus</button>\n"
   "        </div>\n        <span class=\"card-meta\">Click any diagram to inspect full size</span>\n      </div>\n"
   (str/join "\n" (map render-container-panel container-panels))
   "\n    </div>\n  </section>"))

(defn- arch-dynamic-section [core-count]
  (str
   "  <section class=\"section\">\n    <div class=\"section-head\"><div class=\"eyebrow\">Dynamic View</div><h2>Five stages from pinned spec to external validation.</h2></div>\n"
   (html/render-plate {:title "Clean-Room Cycle, Optional Plugins & External Validation" :src "diagrams/cycle-validation-flow.jpg" :alt "Clean-Room Cycle, Optional Plugins & External Validation"})
   "\n    <ol class=\"stages\">\n"
   "      <li><span class=\"step-n\">01 · Prepare</span><h3>Formal Proof</h3><p>Pin 40-char SHAs, fence specs, prove formal invariants.</p></li>\n"
   "      <li><span class=\"step-n\">02 · Build</span><h3>Clean Room</h3><p>Fresh builder grows disposable <code>impl/</code> against offline gate.</p></li>\n"
   "      <li><span class=\"step-n\">03 · Grade</span><h3>Independent Audit</h3><p>Different-model grader, blind review, and Evidence Auditor.</p></li>\n"
   "      <li><span class=\"step-n\">04 · Seal</span><h3>OCI 1.1 &amp; Scan</h3><p>Optional provenance referrers and deep secret scan.</p></li>\n"
   "      <li><span class=\"step-n\">05 · Validate</span><h3>External RDM</h3><p>All " core-count " specs verified externally through SHACL and release-gate.</p></li>\n"
   "    </ol>\n  </section>"))

(defn page-architecture [{:keys [core-count]}]
  (html/layout
   "architecture.html"
   "Architecture — Löyly"
   (str
    "  <section class=\"section first\">\n    <div>\n"
    "      <div class=\"eyebrow\">C4 Views &amp; Schema Bus</div>\n      <h1>Architecture</h1>\n"
    "      <p class=\"standfirst\">Löyly separates durable domain truth from disposable implementations and communicates across layers through small, versioned JSON, Allure, and OCI 1.1 schemas.</p>\n"
    "    </div>\n  </section>\n\n"
    "  <section class=\"section\">\n    <div class=\"section-head\">\n"
    "      <div class=\"eyebrow\">Four-Tier HCD &amp; Design Compiler · ISO 9241-210</div>\n"
    "      <h2>From human evidence to compiled design cuts and clean-room evaluation.</h2>\n"
    "      <p>Pairs Level 0 qualitative discovery and Level 1 stack-free Gherkin + Allium 3 specifications with an optional Level 2 Design Compiler that splits builder-safe design cuts (OpenAPI + Mermaid) from grader-only oracle truth (OTLP spans + Allure 3).</p>\n"
    "    </div>\n"
    (html/render-plate
     {:title "Löyly Human-Centered Clean-Room Architecture (ISO 9241-210 + Design Compiler)"
      :src "diagrams/three-level-spec-design-cycle.jpg"
      :alt "Löyly Human-Centered Clean-Room Architecture (ISO 9241-210 + Design Compiler)"
      :caption-html "<span>See <code>plugins/design-compiler/</code> and <code>docs/research/2026-12-design-compiler-hcd-synthesis.md</code>.</span><a href=\"plugins.html\">Inspect Design Compiler plugin →</a>"})
    "\n  </section>\n\n"
    "  <section class=\"section\">\n    <div class=\"section-head\"><div class=\"eyebrow\">C4 Level 1 · System Context</div><h2>How operators, repositories, models, and registries interact.</h2></div>\n"
    (html/render-plate {:title "Löyly C4 System Context" :src "diagrams/c4-context.svg" :alt "Löyly C4 System Context"})
    "\n  </section>\n\n"
    (arch-containers-section) "\n\n"
    (arch-dynamic-section core-count))))

(defn- render-plugin-card [{:keys [id display_name summary owned_paths core_bindings]}]
  (let [primary-path (or (first core_bindings) (first owned_paths) (str "plugins/" id "/"))]
    (str "      <article class=\"card\" data-tier=\"plugin\" data-plugin-id=\"" (html/esc id) "\">\n"
         "        <div class=\"eyebrow\">Plugin · " (html/esc id) "</div>\n"
         "        <h3>" (html/esc (or display_name id)) "</h3>\n"
         "        <p>" (html/esc summary) "</p>\n"
         "        <div class=\"card-meta\"><code>" (html/esc primary-path) "</code> · <code>plugins/" (html/esc id) "/plugin.json</code></div>\n"
         "      </article>")))

(defn- core-foundation-rows [core-count legacy-count]
  [[[nil "<strong>Immutable Evidence</strong>"] ["Location" "<code>raw/</code>"] ["Principle" "Original domain material; never edited after capture."]]
   [[nil "<strong>Domain Truth</strong>"] ["Location" "<code>docs/wiki/</code>"] ["Principle" "Source-cited domain knowledge with zero stack leakage."]]
   [[nil "<strong>Slice Specifications</strong>"] ["Location" "<code>docs/plan/</code>"] ["Principle" "Stamped Gherkin scenarios, stack-free Allium 3 models, DTCG tokens, UX affordances, and decisions."]]
   [[nil "<strong>Shared 3-Repo Oracle</strong>"] ["Location" "<code>harness/*.{sh,clj}</code>"] ["Principle" (str "Self-check, fencing, offline gate, deterministic scoring (" legacy-count " oracle scenarios).")]]
   [[nil "<strong>Core Cycle Harness</strong>"] ["Location" "<code>harness/loyly-clj/</code>"] ["Principle" (str "Clean-room orchestration, Malli formal spine, Evidence Auditor (" core-count " executable scenarios).")]]])

(defn page-plugins [{:keys [core-count legacy-count plugins]}]
  (html/layout
   "plugins.html"
   "Core & Plugins — Löyly"
   (str
    "  <section class=\"section first\">\n    <div>\n"
    "      <div class=\"eyebrow\">Physical Boundary</div>\n      <h1>Core &amp; Plugins</h1>\n"
    "      <p class=\"standfirst\">Core Löyly lives outside <code>plugins/</code> and runs standalone with zero extensions. Every optional capability below is discovered directly from its <code>loyly.plugin.v1</code> manifest.</p>\n"
    "    </div>\n  </section>\n\n"
    "  <section class=\"section\">\n    <div class=\"section-head\">\n"
    "      <div class=\"eyebrow\">Irreducible Foundation</div>\n      <h2>Core Löyly (not plugins)</h2>\n"
    "      <p>Verified by " core-count " executable cycle harness scenarios alongside " legacy-count " shared legacy oracle scenarios.</p>\n"
    "    </div>\n"
    (html/render-vocab-table ["Core Layer" "Location" "Principle"] (core-foundation-rows core-count legacy-count))
    "\n  </section>\n\n"
    "  <section class=\"section\">\n    <div class=\"section-head\"><div class=\"eyebrow\">Catalog · Derived Live From Manifests</div><h2>Optional Extensions (" (count plugins) ")</h2></div>\n"
    "    <div class=\"tabs\" role=\"group\" aria-label=\"Module tier\" data-tool=\"filterPlugins\">\n"
    "      <button type=\"button\" class=\"tab\" data-filter=\"all\" aria-pressed=\"true\">All (" (+ 2 (count plugins)) ")</button>\n"
    "      <button type=\"button\" class=\"tab\" data-filter=\"core\" aria-pressed=\"false\">Core (2)</button>\n"
    "      <button type=\"button\" class=\"tab\" data-filter=\"plugin\" aria-pressed=\"false\">Plugins (" (count plugins) ")</button>\n"
    "    </div>\n    <p class=\"status-note\" role=\"status\" id=\"filter-status\">Showing all modules.</p>\n"
    "    <div class=\"grid-2\">\n"
    "      <article class=\"card card-accent\" data-tier=\"core\"><div class=\"eyebrow\">Core · Foundation</div><h3>Domain Truth &amp; Shared Oracle</h3><p>Immutable <code>raw/</code> corpus, stack-free <code>docs/wiki/</code>, and the 11 shared 3-repo oracle files (" legacy-count " scenarios).</p><div class=\"card-meta\"><code>raw/</code> · <code>docs/wiki/</code> · <code>harness/spec.feature</code></div></article>\n"
    "      <article class=\"card card-accent\" data-tier=\"core\"><div class=\"eyebrow\">Core · Engine</div><h3>Clean-Room Cycle Harness</h3><p>Deterministic runner, Malli formal examiner, independent evidence auditor, and portable <code>loyly-cycle</code> skill (" core-count " executable scenarios).</p><div class=\"card-meta\"><code>harness/loyly-clj/</code> · <code>skills/loyly-cycle/</code></div></article>\n"
    (str/join "\n" (map render-plugin-card plugins))
    "\n    </div>\n  </section>")))

(defn- render-guide-card [{:keys [file title heading]}]
  (str "      <a class=\"card card-link card-accent\" href=\"guides/" (html/esc file) "\">\n"
       "        <div class=\"eyebrow\">Essay</div>\n        <h3>" (html/esc title) "</h3>\n"
       "        <p>" (html/esc heading) "</p>\n        <span class=\"go\">Read essay →</span>\n      </a>"))

(defn- method-reference-section []
  (str
   "  <section class=\"section\">\n    <div class=\"section-head\"><div class=\"eyebrow\">Repository Reference</div><h2>Source documents in <code>docs/wow/</code>.</h2></div>\n"
   "    <div class=\"grid-2\">\n"
   "      <a class=\"card card-link\" href=\"https://github.com/scope-impact/loyly/blob/master/docs/wow/way-of-working.md\" target=\"_blank\" rel=\"noreferrer\"><h3>Way of Working</h3><p>The layer pipeline, custody model, and anti-drift rules.</p><span class=\"go\">Open on GitHub ↗</span></a>\n"
   "      <a class=\"card card-link\" href=\"https://github.com/scope-impact/loyly/blob/master/docs/wow/invariants.md\" target=\"_blank\" rel=\"noreferrer\"><h3>System Invariants</h3><p>Every rule paired with its concrete enforcement point.</p><span class=\"go\">Open on GitHub ↗</span></a>\n"
   "      <a class=\"card card-link\" href=\"https://github.com/scope-impact/loyly/blob/master/docs/wow/discovery.md\" target=\"_blank\" rel=\"noreferrer\"><h3>Discovery Workflow</h3><p>Raw capture, Event Storming, Event Modeling, and C4 topology.</p><span class=\"go\">Open on GitHub ↗</span></a>\n"
   "      <a class=\"card card-link\" href=\"https://github.com/scope-impact/loyly/blob/master/docs/wow/harness.md\" target=\"_blank\" rel=\"noreferrer\"><h3>Harness Guide</h3><p>Fencing, clean-room regeneration, independent grading, and scoring.</p><span class=\"go\">Open on GitHub ↗</span></a>\n"
   "      <a class=\"card card-link card-warm\" href=\"from-prototype.html\"><h3>From Prototype (Oracle)</h3><p>Using an existing running prototype as read-only evidence alongside slice-by-slice rebuilds.</p><span class=\"go\">Read chapter →</span></a>\n"
   "    </div>\n  </section>"))

(defn page-method [{:keys [guides]}]
  (html/layout
   "method.html"
   "Method & Guides — Löyly"
   (str
    "  <section class=\"section first\">\n    <div>\n"
    "      <div class=\"eyebrow\">Way of Working</div>\n      <h1>Method &amp; Guides</h1>\n"
    "      <p class=\"standfirst\">How Löyly turns raw evidence into executable specifications — plus three standalone essays on method flow, harness categories, and fitness functions.</p>\n"
    "    </div>\n  </section>\n\n"
    "  <section class=\"section\">\n    <div class=\"section-head\"><div class=\"eyebrow\">Standalone Essays</div><h2>Long-form guides.</h2></div>\n"
    "    <div class=\"three\">\n" (str/join "\n" (map render-guide-card guides)) "\n    </div>\n"
    "    <a class=\"card card-link card-warm\" href=\"from-prototype.html\">\n"
    "      <div class=\"eyebrow\">New Chapter · Rendered Live From docs/wow/from-prototype.md</div>\n"
    "      <h3>From prototype: the prototype as the oracle</h3>\n"
    "      <p>Extends way-of-working.md §5: run a pinned prototype read-only beside the rebuild, reproduce stored runs before trusting verdicts, replay recorded AI replies, and separate evidence OCI images from cycle images.</p>\n"
    "      <span class=\"go\">Read chapter →</span>\n    </a>\n  </section>\n\n"
    "  <section class=\"section\">\n    <div class=\"section-head\"><div class=\"eyebrow\">Upstream Discovery</div><h2>From raw evidence to domain wiki and slice plans.</h2></div>\n"
    (html/render-plate {:title "Qualitative Discovery Pipeline" :src "diagrams/discovery-pipeline.svg" :alt "Qualitative Discovery Pipeline" :portrait? true})
    "\n  </section>\n\n"
    (method-reference-section))))

(defn page-from-prototype [{:keys [from-prototype-md]}]
  (let [h1 (or (some-> (re-find #"(?m)^#\s+(.+)$" from-prototype-md) second str/trim)
               "From prototype: the prototype as the oracle")]
    (html/layout
     "method.html"
     (str h1 " — Löyly")
     (str
      "  <section class=\"section first\">\n    <div>\n"
      "      <div class=\"breadcrumb\"><a href=\"method.html\">← Method &amp; Guides</a><span>·</span><span>docs/wow/from-prototype.md</span></div>\n"
      "      <div class=\"eyebrow\">Way of Working · Prototype as Oracle</div>\n"
      "      <h1>" (html/esc h1) "</h1>\n"
      "      <div class=\"actions\">\n"
      "        <a class=\"btn primary\" href=\"cycles.html\">Replay Oracle Cycles →</a>\n"
      "        <a class=\"btn\" href=\"adopt.html\">Adopt À La Carte</a>\n"
      "      </div>\n    </div>\n  </section>\n\n"
      "  <section class=\"section\">\n    <article class=\"prose\">\n"
      (md/render-markdown-blocks from-prototype-md)
      "\n    </article>\n  </section>\n\n"
      "  <section class=\"section\">\n    <div class=\"story-box\">\n"
      "      <div class=\"eyebrow\">Dogfooded On This Site</div>\n"
      "      <h3>This documentation site is verified by its own prototype oracle.</h3>\n"
      "      <p>Before this page was built, a read-only neutral oracle driver (<code>plugins/docs-site/oracle/driver.clj</code>) reproduced the prior site's stored output 10/10, filed its findings in <code>plugins/docs-site/raw/run/oracle-docs-site.md</code> with <code>raw/SHA256SUMS</code>, updated the slice specification, and verified this rebuild against <code>oracle/golden.json</code>.</p>\n"
      "    </div>\n  </section>"))))
