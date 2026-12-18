(ns docs-site.page-home
  (:require [docs-site.html :as html]))

(def ^:private vocab-rows
  [[[nil "<strong>Organism</strong>"]
    ["Role" "The living system — enduring identity, users, state, senses, and lineage."]
    ["Lifespan" "Stays alive continuously"]
    ["Location" "Repo root + GHCR <code>:cycle-NN</code>"]]
   [[nil "<strong>Germline DNA</strong>"]
    ["Role" "Stack-free multimodal source of truth pinned by git SHA (wiki, Gherkin, Allium 3, affordances, brand tokens)."]
    ["Lifespan" "Evolves deliberately"]
    ["Location" "<code>raw/</code>, <code>docs/wiki/</code>, <code>docs/plan/</code>"]]
   [[nil "<strong>Disposable Cell</strong>"]
    ["Role" "Implementation grown fresh per slice and replaced cleanly in circulation."]
    ["Lifespan" "Disposable (cellular turnover)"]
    ["Location" "<code>impl/</code> → <code>:cycle-NN</code> OCI"]]
   [[nil "<strong>Innate Immunity</strong>"]
    ["Role" "Universal physics senses true for any service (fuzz, chaos, SIGKILL, EROFS, coverage)."]
    ["Lifespan" "Universal across cells"]
    ["Location" "<code>loyly.probes.*</code>"]]
   [[nil "<strong>Organism Organs</strong>"]
    ["Role" "Domain senses belonging to the organism (UX affordances, slot-race, blind refusal, guest clock)."]
    ["Lifespan" "Outlives any cell"]
    ["Location" "<code>harness/project/&lt;org&gt;/</code>"]]
   [[nil "<strong>Nerve Signal Bus</strong>"]
    ["Role" "Versioned schemas connecting DNA contracts and sensory organs without coupling."]
    ["Lifespan" "Stable contracts"]
    ["Location" "<code>checklist.json</code>, Allure 3, OCI 1.1"]]
   [[nil "<strong>Bayesian Brain</strong>"]
    ["Role" "Hierarchical posterior separating spec gaps (<code>g_i</code>) from noisy draws (<code>δ_t</code>)."]
    ["Lifespan" "Post-cycle, strictly one-way"]
    ["Location" "<code>bin/loyly-clj posterior-scicloj</code>"]]])

(defn- svg-dna-and-fence []
  (str
   "          <defs>\n"
   "            <filter id=\"bio-glow\" x=\"-40%\" y=\"-40%\" width=\"180%\" height=\"180%\"><feGaussianBlur stdDeviation=\"2.2\" result=\"b\"/><feMerge><feMergeNode in=\"b\"/><feMergeNode in=\"SourceGraphic\"/></feMerge></filter>\n"
   "            <marker id=\"bio-arr-ok\" viewBox=\"0 0 10 10\" refX=\"8\" refY=\"5\" markerWidth=\"6\" markerHeight=\"6\" orient=\"auto\"><path d=\"M 0 1.5 L 9 5 L 0 8.5 z\" fill=\"var(--ok)\"/></marker>\n"
   "            <marker id=\"bio-arr-acc\" viewBox=\"0 0 10 10\" refX=\"8\" refY=\"5\" markerWidth=\"6\" markerHeight=\"6\" orient=\"auto\"><path d=\"M 0 1.5 L 9 5 L 0 8.5 z\" fill=\"var(--accent)\"/></marker>\n"
   "          </defs>\n"
   "          <rect x=\"18\" y=\"22\" width=\"210\" height=\"388\" rx=\"12\" fill=\"var(--ground)\" stroke=\"var(--rule)\" stroke-width=\"1.2\"/>\n"
   "          <rect x=\"278\" y=\"22\" width=\"416\" height=\"388\" rx=\"12\" fill=\"var(--surface)\" stroke=\"var(--rule)\" stroke-width=\"1.2\"/>\n"
   "          <rect x=\"716\" y=\"22\" width=\"246\" height=\"388\" rx=\"12\" fill=\"var(--ground)\" stroke=\"var(--rule)\" stroke-width=\"1.2\"/>\n"
   "          <g id=\"zone-dna\" class=\"bio-zone\" data-zone-stage=\"0\" tabindex=\"0\" role=\"button\" aria-label=\"Focus Stage 01: Germline DNA\">\n"
   "            <text x=\"123\" y=\"48\" text-anchor=\"middle\" font-size=\"13.5\" font-weight=\"700\">GERMLINE DNA</text>\n"
   "            <text id=\"bio-dna-pin\" x=\"123\" y=\"64\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"10.5\" fill=\"var(--muted)\">pinned by git SHA</text>\n"
   "            <g id=\"dna-helix-dyn\"></g>\n"
   "            <text x=\"30\" y=\"108\" class=\"bio-mono\" font-size=\"10\" fill=\"var(--muted)\">raw/</text>\n"
   "            <text x=\"30\" y=\"174\" class=\"bio-mono\" font-size=\"10\" fill=\"var(--muted)\">wiki/</text>\n"
   "            <text x=\"30\" y=\"240\" class=\"bio-mono\" font-size=\"10\" fill=\"var(--accent)\">Gherkin</text>\n"
   "            <text x=\"30\" y=\"304\" class=\"bio-mono\" font-size=\"10\" fill=\"var(--accent)\">Allium 3</text>\n"
   "            <text x=\"30\" y=\"362\" class=\"bio-mono\" font-size=\"10\" fill=\"var(--muted)\">tokens</text>\n"
   "            <text x=\"123\" y=\"394\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"10\" fill=\"var(--muted)\">Endures across generations</text>\n"
   "          </g>\n"
   "          <g id=\"zone-fence\" class=\"bio-zone\" data-zone-stage=\"1\" tabindex=\"0\" role=\"button\" aria-label=\"Focus Stage 02: Weismann Barrier\">\n"
   "            <path id=\"fence-line-a\" d=\"M 250 42 L 250 396\" fill=\"none\" stroke=\"var(--accent)\" stroke-width=\"2.2\" stroke-dasharray=\"7 5\"/>\n"
   "            <path id=\"fence-line-b\" d=\"M 258 42 L 258 396\" fill=\"none\" stroke=\"var(--ring)\" stroke-width=\"1.4\" stroke-dasharray=\"7 5\"/>\n"
   "            <text x=\"254\" y=\"16\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"10\" font-weight=\"500\" fill=\"var(--accent)\">WEISMANN FENCE</text>\n"
   "            <text x=\"254\" y=\"116\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"10\" fill=\"var(--accent)\" opacity=\"0.55\">›</text>\n"
   "            <text x=\"254\" y=\"212\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"10\" fill=\"var(--accent)\" opacity=\"0.55\">›</text>\n"
   "            <text x=\"254\" y=\"360\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"10\" fill=\"var(--accent)\" opacity=\"0.55\">›</text>\n"
   "            <g id=\"mrna-particles\"></g>\n"
   "            <circle id=\"weismann-bounce-orb\" cx=\"360\" cy=\"292\" r=\"6\" fill=\"var(--warm)\" opacity=\"0\" filter=\"url(#bio-glow)\"/>\n"
   "            <circle id=\"weismann-shock-ring\" cx=\"258\" cy=\"292\" r=\"10\" fill=\"none\" stroke=\"var(--warm)\" stroke-width=\"2.2\" opacity=\"0\" filter=\"url(#bio-glow)\"/>\n"
   "            <circle id=\"weismann-shock-ring-2\" cx=\"258\" cy=\"292\" r=\"10\" fill=\"none\" stroke=\"var(--accent)\" stroke-width=\"1.4\" opacity=\"0\"/>\n"
   "            <g id=\"weismann-shards\"></g>\n"
   "            <text id=\"weismann-refused-lbl\" x=\"268\" y=\"268\" class=\"bio-mono\" font-size=\"10\" font-weight=\"500\" fill=\"var(--warm)\" opacity=\"0\">REFUSED · EROFS / FENCE</text>\n"
   "          </g>\n"))

(defn- svg-chamber [latest]
  (str
   "          <g id=\"zone-senses\" class=\"bio-zone\" data-zone-stage=\"3\" tabindex=\"0\" role=\"button\" aria-label=\"Focus Stage 04: Innate Immunity &amp; Organism Organs\">\n"
   "            <text x=\"486\" y=\"48\" text-anchor=\"middle\" font-size=\"13.5\" font-weight=\"700\">STERILE CELL CHAMBER</text>\n"
   "            <text x=\"486\" y=\"64\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"10.5\" fill=\"var(--muted)\">disposable soma · enduring organism organs</text>\n"
   "            <circle cx=\"486\" cy=\"224\" r=\"126\" fill=\"none\" stroke=\"var(--ok)\" stroke-width=\"1.2\" stroke-dasharray=\"4 5\" opacity=\"0.55\"/>\n"
   "            <g id=\"bio-scan-beams\"></g>\n"
   "            <g id=\"bio-probe-orbits\"></g>\n"
   "            <g id=\"organ-0\" class=\"bio-organ\"><rect x=\"414\" y=\"82\" width=\"144\" height=\"24\" rx=\"12\" fill=\"var(--ok-wash)\" stroke=\"var(--ok)\" stroke-width=\"1.3\"/><text x=\"486\" y=\"98\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"10\" fill=\"var(--ok)\">UX Affordances Organ</text></g>\n"
   "            <g id=\"organ-1\" class=\"bio-organ\"><rect x=\"294\" y=\"212\" width=\"104\" height=\"24\" rx=\"12\" fill=\"var(--ok-wash)\" stroke=\"var(--ok)\" stroke-width=\"1.3\"/><text x=\"346\" y=\"228\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"10\" fill=\"var(--ok)\">Blind Judge</text></g>\n"
   "            <g id=\"organ-2\" class=\"bio-organ\"><rect x=\"568\" y=\"212\" width=\"118\" height=\"24\" rx=\"12\" fill=\"var(--ok-wash)\" stroke=\"var(--ok)\" stroke-width=\"1.3\"/><text x=\"627\" y=\"228\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"10\" fill=\"var(--ok)\">Slot-Race / Clock</text></g>\n"
   "            <g id=\"organ-3\" class=\"bio-organ\"><rect x=\"424\" y=\"342\" width=\"124\" height=\"24\" rx=\"12\" fill=\"var(--ok-wash)\" stroke=\"var(--ok)\" stroke-width=\"1.3\"/><text x=\"486\" y=\"358\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"10\" fill=\"var(--ok)\">26 Physics Probes</text></g>\n"
   "          </g>\n"
   "          <g id=\"zone-cell\" class=\"bio-zone\" data-zone-stage=\"2\" tabindex=\"0\" role=\"button\" aria-label=\"Focus Stage 03: Disposable Cell\">\n"
   "            <g id=\"bio-blebs\"></g>\n"
   "            <g id=\"bio-cell-body\">\n"
   "              <path id=\"bio-cell-membrane\" d=\"M 562,224 A 76,76 0 1,0 410,224 A 76,76 0 1,0 562,224 Z\" fill=\"var(--accent-wash)\" stroke=\"var(--accent)\" stroke-width=\"2.4\"/>\n"
   "              <path id=\"bio-cell-inner\" d=\"M 552,224 A 66,66 0 1,0 420,224 A 66,66 0 1,0 552,224 Z\" fill=\"none\" stroke=\"var(--ring)\" stroke-width=\"1\" stroke-dasharray=\"3 4\"/>\n"
   "              <ellipse id=\"bio-cell-core\" cx=\"486\" cy=\"224\" rx=\"54\" ry=\"29\" fill=\"var(--surface)\" stroke=\"var(--accent)\" stroke-width=\"1.4\"/>\n"
   "            </g>\n"
   "            <text x=\"486\" y=\"220\" text-anchor=\"middle\" font-size=\"12\" font-weight=\"700\">Disposable Cell</text>\n"
   "            <text id=\"bio-cell-gen\" x=\"486\" y=\"236\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"9.5\" fill=\"var(--accent)\">impl/ · :cycle-" (html/esc (:cycle latest)) "</text>\n"
   "            <circle id=\"bio-fossil-capsule\" cx=\"486\" cy=\"224\" r=\"6.5\" fill=\"var(--ok)\" opacity=\"0\" filter=\"url(#bio-glow)\"/>\n"
   "          </g>\n"))

(defn- svg-brain-and-fossils [latest]
  (str
   "          <g id=\"zone-nerves\" class=\"bio-zone\">\n"
   "            <path id=\"axon-1\" d=\"M 558 94 C 650 94, 674 130, 734 130\" fill=\"none\" stroke=\"var(--ok)\" stroke-width=\"1.6\" marker-end=\"url(#bio-arr-ok)\"/>\n"
   "            <path id=\"axon-2\" d=\"M 686 224 L 734 162\" fill=\"none\" stroke=\"var(--ok)\" stroke-width=\"1.6\" marker-end=\"url(#bio-arr-ok)\"/>\n"
   "            <path id=\"axon-3\" d=\"M 548 354 C 656 354, 676 194, 734 194\" fill=\"none\" stroke=\"var(--ok)\" stroke-width=\"1.6\" marker-end=\"url(#bio-arr-ok)\"/>\n"
   "            <circle id=\"synapse-0\" cx=\"736\" cy=\"130\" r=\"5\" fill=\"none\" stroke=\"var(--ok)\" stroke-width=\"1.6\" opacity=\"0\"/>\n"
   "            <circle id=\"synapse-1\" cx=\"736\" cy=\"162\" r=\"5\" fill=\"none\" stroke=\"var(--ok)\" stroke-width=\"1.6\" opacity=\"0\"/>\n"
   "            <circle id=\"synapse-2\" cx=\"736\" cy=\"194\" r=\"5\" fill=\"none\" stroke=\"var(--ok)\" stroke-width=\"1.6\" opacity=\"0\"/>\n"
   "            <g id=\"bio-nerve-pulses\"></g>\n"
   "          </g>\n"
   "          <g id=\"zone-brain\" class=\"bio-zone\" data-zone-stage=\"4\" tabindex=\"0\" role=\"button\" aria-label=\"Focus Stage 05: Bayesian Brain &amp; Fossil Record\">\n"
   "            <text x=\"839\" y=\"48\" text-anchor=\"middle\" font-size=\"13.5\" font-weight=\"700\">BRAIN &amp; FOSSILS</text>\n"
   "            <text x=\"839\" y=\"64\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"10.5\" fill=\"var(--muted)\">selection &amp; memory</text>\n"
   "            <rect x=\"736\" y=\"84\" width=\"206\" height=\"150\" rx=\"10\" fill=\"var(--surface)\" stroke=\"var(--ok)\" stroke-width=\"1.8\"/>\n"
   "            <text x=\"839\" y=\"106\" text-anchor=\"middle\" font-size=\"14\" font-weight=\"700\">Bayesian Brain</text>\n"
   "            <text x=\"839\" y=\"122\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"9.5\" fill=\"var(--ok)\">Allure 3 -> loyly.posterior</text>\n"
   "            <text x=\"752\" y=\"144\" class=\"bio-mono\" font-size=\"9.5\" fill=\"var(--muted)\">Spec gap (g_i)</text>\n"
   "            <rect x=\"846\" y=\"136\" width=\"82\" height=\"9\" rx=\"4.5\" fill=\"var(--sunken)\"/>\n"
   "            <rect id=\"bar-gi\" x=\"846\" y=\"136\" width=\"23\" height=\"9\" rx=\"4.5\" fill=\"var(--accent)\"/>\n"
   "            <text x=\"752\" y=\"164\" class=\"bio-mono\" font-size=\"9.5\" fill=\"var(--muted)\">Noise (delta_t)</text>\n"
   "            <rect x=\"846\" y=\"156\" width=\"82\" height=\"9\" rx=\"4.5\" fill=\"var(--sunken)\"/>\n"
   "            <rect id=\"bar-dt\" x=\"846\" y=\"156\" width=\"59\" height=\"9\" rx=\"4.5\" fill=\"var(--ok)\"/>\n"
   "            <rect x=\"750\" y=\"174\" width=\"178\" height=\"40\" rx=\"6\" fill=\"var(--ground)\" stroke=\"var(--rule)\"/>\n"
   "            <path id=\"bio-post-area\" d=\"M752,212 L926,212 Z\" fill=\"var(--ok-wash)\" opacity=\"0.85\"/>\n"
   "            <path id=\"bio-post-curve\" d=\"M752,212 L926,212\" fill=\"none\" stroke=\"var(--ok)\" stroke-width=\"1.8\"/>\n"
   "            <text id=\"bio-brain-meta\" x=\"839\" y=\"227\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"9.5\" fill=\"var(--muted)\">54 specs · gen #11 · g_i=0.28</text>\n"
   "          </g>\n"
   "          <g id=\"zone-fossil\" class=\"bio-zone\" data-zone-stage=\"4\" tabindex=\"0\" role=\"button\" aria-label=\"Focus Stage 05: OCI 1.1 Fossil Record\">\n"
   "            <rect x=\"736\" y=\"248\" width=\"206\" height=\"142\" rx=\"10\" fill=\"var(--surface)\" stroke=\"var(--rule-hi)\" stroke-width=\"1.6\"/>\n"
   "            <text x=\"839\" y=\"271\" text-anchor=\"middle\" font-size=\"13.5\" font-weight=\"700\">OCI 1.1 Fossil Record</text>\n"
   "            <rect x=\"752\" y=\"284\" width=\"174\" height=\"24\" rx=\"5\" fill=\"var(--ok-wash)\" stroke=\"var(--ok)\" stroke-width=\"1\"/>\n"
   "            <rect id=\"bio-fossil-flash\" x=\"752\" y=\"284\" width=\"174\" height=\"24\" rx=\"5\" fill=\"var(--ok)\" opacity=\"0\"/>\n"
   "            <text id=\"bio-fossil-latest\" x=\"839\" y=\"300\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"10.5\" fill=\"var(--ok)\">:cycle-" (html/esc (:cycle latest)) " · " (html/esc (:score latest)) " sealed</text>\n"
   "            <rect x=\"752\" y=\"315\" width=\"174\" height=\"22\" rx=\"5\" fill=\"var(--ground)\" stroke=\"var(--rule)\"/>\n"
   "            <text id=\"bio-fossil-prev\" x=\"839\" y=\"330\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"10\" fill=\"var(--muted)\">:cycle-10 · :cycle-09 · :cycle-08</text>\n"
   "            <rect x=\"752\" y=\"344\" width=\"174\" height=\"22\" rx=\"5\" fill=\"var(--sunken)\" stroke=\"var(--rule)\"/>\n"
   "            <text id=\"bio-fossil-older\" x=\"839\" y=\"359\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"10\" fill=\"var(--muted)\">provenance · infra · QDPX</text>\n"
   "          </g>\n"
   "          <g id=\"zone-return\" class=\"bio-zone\">\n"
   "            <path id=\"return-arc\" d=\"M 839 390 L 839 448 Q 839 464 820 464 L 142 464 Q 123 464 123 448 L 123 414\" fill=\"none\" stroke=\"var(--accent)\" stroke-width=\"2\" stroke-dasharray=\"6 5\" marker-end=\"url(#bio-arr-acc)\"/>\n"
   "            <rect x=\"354\" y=\"450\" width=\"272\" height=\"24\" rx=\"12\" fill=\"var(--accent-wash)\" stroke=\"var(--accent)\" stroke-width=\"1.2\"/>\n"
   "            <text x=\"490\" y=\"466\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"10.5\" font-weight=\"500\" fill=\"var(--accent)\">ONE-WAY HUMAN SPEC REVISION (EVOLUTION)</text>\n"
   "          </g>\n"))

(defn- hero-and-organism [cycles latest]
  (str
   "  <section class=\"section first\">\n    <div>\n"
   "      <div class=\"eyebrow\">Specification-First Engineering · The Living Organism</div>\n"
   "      <h1>Löyly</h1>\n"
   "      <p class=\"standfirst\">Most software treats code as the permanent body and documentation as an afterthought that rots. Biology works the opposite way: <strong>DNA endures across generations while individual cells are shed and regrown</strong>. Deleting and regenerating the implementation is not a catastrophe — it is a measurement.</p>\n"
   "    </div>\n    <div class=\"bio-shell\" data-tool=\"explorePhilosophy\">\n"
   "      <div class=\"bio-bar\">\n"
   "        <div class=\"tabs\" role=\"group\" aria-label=\"Living organism controls\">\n"
   "          <button type=\"button\" class=\"btn primary\" id=\"bio-play\">Play Guided Tour</button>\n"
   "          <button type=\"button\" class=\"btn\" id=\"bio-regen\">Shed &amp; Regenerate Cell</button>\n"
   "          <button type=\"button\" class=\"btn\" id=\"bio-bounce\">Test Reverse Patch</button>\n"
   "          <button type=\"button\" class=\"btn\" id=\"bio-evolve\">Evolve Spec (One-Way)</button>\n"
   "        </div>\n        <div class=\"bio-meta-row\">\n"
   "          <button type=\"button\" class=\"tab\" id=\"bio-speed\" aria-pressed=\"false\">1× Speed</button>\n"
   "          <button type=\"button\" class=\"tab\" id=\"bio-pause\" aria-pressed=\"false\">Pause</button>\n"
   "        </div>\n      </div>\n"
   "      <span class=\"status-note\" role=\"status\" id=\"bio-status\">Showing full living organism.</span>\n"
   "      <div class=\"bio-stage\">\n"
   "        <svg id=\"bio-canvas\" class=\"bio-svg\" viewBox=\"0 0 980 490\" role=\"img\" aria-label=\"Interactive biological diagram of Löyly: Germline DNA, Weismann Fence, Disposable Cell, Organism Organs, Innate Immunity, Bayesian Brain, and Fossil Record\">\n"
   (svg-dna-and-fence) (svg-chamber latest) (svg-brain-and-fossils latest)
   "        </svg>\n      </div>\n"
   "      <div class=\"bio-pan-hint\">Swipe diagram ↔ or tap a stage pill to pan</div>\n"
   "      <div class=\"tabs bio-stages\" role=\"group\" aria-label=\"Biological layer stages\">\n"
   "        <button type=\"button\" class=\"tab\" data-bio-stage=\"-1\" aria-pressed=\"true\">Full Organism</button>\n"
   "        <button type=\"button\" class=\"tab\" data-bio-stage=\"0\" aria-pressed=\"false\">01 · Germline DNA</button>\n"
   "        <button type=\"button\" class=\"tab\" data-bio-stage=\"1\" aria-pressed=\"false\">02 · Weismann Fence</button>\n"
   "        <button type=\"button\" class=\"tab\" data-bio-stage=\"2\" aria-pressed=\"false\">03 · Disposable Cell</button>\n"
   "        <button type=\"button\" class=\"tab\" data-bio-stage=\"3\" aria-pressed=\"false\">04 · Senses &amp; Organs</button>\n"
   "        <button type=\"button\" class=\"tab\" data-bio-stage=\"4\" aria-pressed=\"false\">05 · Brain &amp; Fossils</button>\n"
   "      </div>\n      <div class=\"bio-caption\">\n"
   "        <span class=\"bio-badge\" id=\"bio-cap-badge\">Living Organism · Full Cycle</span>\n"
   "        <h3 id=\"bio-cap-title\">DNA endures. Cells turn over. Organs remember. Generations evolve.</h3>\n"
   "        <p id=\"bio-cap-body\">Click any biological region in the diagram, play the guided tour, shed and regrow the cell, test a reverse patch against Weismann's Fence, or evolve the spec one-way.</p>\n"
   "      </div>\n    </div>\n    <div class=\"actions\">\n"
   "      <a class=\"btn primary\" href=\"adopt.html\">Adopt À La Carte →</a>\n"
   "      <a class=\"btn\" href=\"architecture.html\">View Architecture</a>\n"
   "      <a class=\"btn\" href=\"cycles.html\">Replay " (count cycles) " Fossil Generations</a>\n"
   "    </div>\n  </section>"))

(defn- premise-and-funnel [{:keys [core-count plugin-count cycles]} latest]
  (str
   "  <section class=\"section\">\n    <div class=\"two\">\n      <div class=\"story-box\">\n"
   "        <div class=\"eyebrow\">The Real Incident Behind the Repo</div>\n"
   "        <h2>Three representations, one cold sauna.</h2>\n"
   "        <p>In 2022, a resident of a Finnish housing cooperative booked a standing sauna slot, Tuesdays at 17:00. The booking became three things maintained by hand: a line on the posted slot list, a programme on the stove timer, and a charge on the monthly invoice.</p>\n"
   "        <p>Five months later two of the three had changed and one had not, and the resident stood in a cold sauna at a time they still believed was theirs. Nobody malfunctioned — the representations were never one thing, so they drifted.</p>\n"
   "      </div>\n      <div style=\"display:grid;gap:14px;\">\n"
   "        <div class=\"eyebrow\">The Six-Layer Funnel</div>\n"
   "        <h2>One domain language from raw mail to verified build.</h2>\n"
   "        <ol class=\"layers\">\n"
   "          <li><span class=\"l-name\">01 · Evidence</span><span class=\"l-desc\">Immutable <code>raw/</code> sources — never edited after capture.</span></li>\n"
   "          <li><span class=\"l-name\">02 · Domain Wiki</span><span class=\"l-desc\">Stack-free <code>docs/wiki/</code> citing raw evidence.</span></li>\n"
   "          <li><span class=\"l-name\">03 · Slice Specs</span><span class=\"l-desc\">Executable Gherkin scenarios, stack-free Allium 3 models, DTCG tokens &amp; UX affordances.</span></li>\n"
   "          <li><span class=\"l-name\">04 · Clean-Room</span><span class=\"l-desc\">Fresh builder generates disposable <code>impl/</code> (" (count cycles) " filed generations, latest " (html/esc (:score latest)) ").</span></li>\n"
   "          <li><span class=\"l-name\">05 · Independent</span><span class=\"l-desc\">Different-model grader, blind review, and " core-count " executable harness specs.</span></li>\n"
   "          <li><span class=\"l-name\">06 · Optional</span><span class=\"l-desc\">Layer any of " plugin-count " opt-in plugins only when they pay rent.</span></li>\n"
   "        </ol>\n      </div>\n    </div>\n  </section>"))

(defn- read-next-section [cycles latest plugin-count]
  (str
   "  <section class=\"section\">\n    <div class=\"section-head\">\n"
   "      <div class=\"eyebrow\">Read Next</div>\n      <h2>Explore by role or question.</h2>\n    </div>\n"
   "    <div class=\"grid-2\">\n"
   "      <a class=\"card card-link card-accent\" href=\"adopt.html\"><h3>Adopt À La Carte</h3><p>Start with the 60-second lean daily loop and choose only the modules that pay rent on your codebase.</p><span class=\"go\">Open adoption guide →</span></a>\n"
   "      <a class=\"card card-link card-accent\" href=\"architecture.html\"><h3>Architecture</h3><p>System context, container views, schema interoperability bus, and the five-stage clean-room cycle.</p><span class=\"go\">View C4 diagrams →</span></a>\n"
   "      <a class=\"card card-link card-warm\" href=\"cycles.html\"><h3>Oracle Cycles (" (count cycles) " Generations)</h3><p>Step through filed clean-room generations (" (html/esc (:cycle (first cycles))) "–" (html/esc (:cycle latest)) "), inspect verbatim grader evidence, and diff any two generations side by side.</p><span class=\"go\">Launch cycle replay →</span></a>\n"
   "      <a class=\"card card-link\" href=\"plugins.html\"><h3>Core &amp; Plugins</h3><p>Exact boundary between immutable core foundations and " plugin-count " optional manifest-backed plugins.</p><span class=\"go\">Inspect catalog →</span></a>\n"
   "    </div>\n  </section>"))

(defn page-index [{:keys [plugin-count cycles] :as ctx}]
  (let [latest (last cycles)]
    (html/layout
     "index.html"
     "Löyly — The Living Organism · Documentation as Source of Truth"
     (str
      (hero-and-organism cycles latest) "\n\n"
      "  <section class=\"section\">\n    <div class=\"section-head\">\n"
      "      <div class=\"eyebrow\">Biological Vocabulary · docs/wow/architecture.md §1</div>\n"
      "      <h2>How every biological role maps to the repository.</h2>\n"
      "      <p>The metaphor is not decorative — every layer below has a concrete lifespan and an exact physical location in the repository.</p>\n"
      "    </div>\n"
      (html/render-vocab-table ["Biological Layer" "Role in Löyly" "Lifespan" "Location"] vocab-rows)
      "\n  </section>\n\n"
      (premise-and-funnel ctx latest) "\n\n"
      "  <section class=\"section\">\n    <div class=\"section-head\">\n"
      "      <div class=\"eyebrow\">Core Principles vs. Extensions</div>\n"
      "      <h2>Core Löyly works with zero plugins installed.</h2>\n"
      "      <p>Keep the irreducible core lean and framework-free; adopt supply-chain sealing, runtime probes, C4 modeling, or Bayesian calibration à la carte.</p>\n"
      "    </div>\n"
      (html/render-plate
       {:title "Löyly Architecture — Core Principles vs. Optional Plugins"
        :src "diagrams/core-vs-plugins-overview.jpg"
        :alt "Löyly Architecture — Core Principles vs. Optional Plugins"
        :caption-html (str "<span>Every optional plugin communicates over small versioned schemas.</span><a href=\"plugins.html\">Browse all " plugin-count " plugins →</a>")})
      "\n  </section>\n\n"
      (read-next-section cycles latest plugin-count)))))
