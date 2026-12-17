#!/usr/bin/env bb
;; Greenfield, spec-driven multi-page static documentation site generator for Löyly.
;; Cites: ../docs/plan.md, ../docs/decisions.md, ../docs/affordances.yaml,
;;        ../docs/tokens.json, ../docs/spec.feature.
(ns docs-site.generate
  (:require [babashka.fs :as fs]
            [babashka.process :as proc]
            [cheshire.core :as json]
            [clojure.string :as str])
  (:import [java.security MessageDigest]))

(defn- parse-args [argv]
  (loop [xs (vec argv) opts {}]
    (if (empty? xs)
      opts
      (case (first xs)
        "--repo" (recur (nnext xs) (assoc opts :repo (second xs)))
        "--out" (recur (nnext xs) (assoc opts :out (second xs)))
        (throw (ex-info (str "Unknown option: " (first xs)) {:arg (first xs)}))))))

(defn- esc [s]
  (-> (str s)
      (str/replace "&" "&amp;")
      (str/replace "<" "&lt;")
      (str/replace ">" "&gt;")
      (str/replace "\"" "&quot;")))

(defn- sha256-file [path]
  (let [md (MessageDigest/getInstance "SHA-256")]
    (.update md (fs/read-all-bytes path))
    (apply str (map #(format "%02x" (bit-and % 0xff)) (.digest md)))))

(defn- require-file! [repo rel]
  (let [p (fs/path repo rel)]
    (when-not (fs/regular-file? p)
      (throw (ex-info (str "missing required source: " rel) {:path rel})))
    p))

(defn- git-short-sha [repo]
  (let [res (proc/shell {:dir (str repo) :out :string :err :string :continue true}
                        "git" "rev-parse" "--short" "HEAD")]
    (if (zero? (:exit res)) (str/trim (:out res)) "unknown")))

(defn- count-scenarios [path]
  (count (re-seq #"(?m)^\s*Scenario(?: Outline)?:" (slurp (str path)))))

(defn- load-plugins [repo]
  (let [files (->> (fs/glob (fs/path repo "plugins") "*/plugin.json") (sort-by str))]
    (when (empty? files)
      (throw (ex-info "missing required source: plugins/*/plugin.json" {})))
    (mapv #(json/parse-string (slurp (str %)) true) files)))

(defn- load-tokens [repo]
  (let [p (require-file! repo "plugins/docs-site/docs/tokens.json")
        doc (json/parse-string (slurp (str p)) true)]
    (into {} (for [[k v] (:color doc) :let [hex (get-in v [:$value :hex])] :when (string? hex)]
               [(name k) hex]))))

(defn- load-diagrams [repo]
  (let [dir (fs/path repo "docs/wow/diagrams")]
    (when-not (fs/directory? dir)
      (throw (ex-info "missing required source: docs/wow/diagrams" {})))
    (require-file! repo "docs/wow/diagrams/core-vs-plugins-overview.jpg")
    (->> (fs/list-dir dir)
         (filter #(re-find #"\.(jpg|png|svg)$" (fs/file-name %)))
         (sort-by fs/file-name)
         (mapv (fn [p] {:file (fs/file-name p) :path p})))))

(defn- extract-html-meta [path]
  (let [txt (slurp (str path))
        title (some-> (re-find #"(?is)<title>(.*?)</title>" txt) second str/trim)
        h1 (some-> (re-find #"(?is)<h1[^>]*>(.*?)</h1>" txt) second
                   (str/replace #"<[^>]+>" "")
                   (str/replace #"\s+" " ")
                   str/trim)]
    {:file (fs/file-name path)
     :title (or title (fs/file-name path))
     :heading (or h1 title (fs/file-name path))
     :path path}))

(defn- load-guides [repo]
  (->> (fs/list-dir (fs/path repo "docs"))
       (filter #(str/ends-with? (fs/file-name %) ".html"))
       (sort-by fs/file-name)
       (mapv extract-html-meta)))

(defn- tok [tokens k]
  (or (get tokens k)
      (throw (ex-info (str "missing colour token: " k) {:token k}))))

(defn- build-css [tokens]
  (let [light-keys ["ground" "surface" "sunken" "ink" "muted" "faint"
                    "rule" "rule-hi" "accent" "accent-ink" "accent-wash"
                    "warm" "warm-wash"]
        vars (fn [prefix]
               (str/join "\n" (for [k light-keys] (str "  --" k ": " (tok tokens (str prefix k)) ";"))))]
    (str
     ":root {\n"
     (vars "") "\n"
     "  --canvas: " (tok tokens "canvas") ";\n"
     "  --scrim: " (tok tokens "scrim") ";\n"
     "  --display: \"Archivo\", \"Helvetica Neue\", Arial, sans-serif;\n"
     "  --body: \"Source Serif 4\", Georgia, \"Times New Roman\", serif;\n"
     "  --mono: \"IBM Plex Mono\", ui-monospace, \"SF Mono\", Menlo, monospace;\n"
     "}\n"
     ":root[data-theme=\"dark\"] {\n"
     (vars "dark-") "\n"
     "  color-scheme: dark;\n"
     "}\n"
     "* { box-sizing: border-box; }\n"
     "html { background: var(--ground); scroll-behavior: smooth; }\n"
     "body { margin: 0; background: var(--ground); color: var(--ink); font-family: var(--body); font-size: 17px; line-height: 1.64; -webkit-font-smoothing: antialiased; }\n"
     "a { color: var(--accent); text-underline-offset: 3px; }\n"
     "a:hover { color: var(--ink); }\n"
     "code { font-family: var(--mono); font-size: 0.84em; background: var(--sunken); padding: 1px 5px; border-radius: 4px; }\n"
     "/* Top navigation */\n"
     ".topbar { position: sticky; top: 0; z-index: 20; background: var(--surface); border-bottom: 1px solid var(--rule); }\n"
     ".topbar-inner { max-width: 1080px; margin: 0 auto; padding: 14px 24px; display: flex; flex-wrap: wrap; gap: 12px 24px; align-items: center; justify-content: space-between; }\n"
     ".brand { font-family: var(--display); font-weight: 700; font-size: 19px; letter-spacing: -0.02em; color: var(--ink); text-decoration: none; }\n"
     ".nav { display: flex; flex-wrap: wrap; gap: 6px 20px; align-items: center; font-family: var(--display); font-size: 14.5px; font-weight: 500; }\n"
     ".nav a { color: var(--muted); text-decoration: none; padding: 4px 2px; border-bottom: 2px solid transparent; }\n"
     ".nav a:hover { color: var(--ink); }\n"
     ".nav a[aria-current=\"page\"] { color: var(--ink); border-bottom-color: var(--accent); font-weight: 600; }\n"
     ".nav-right { display: flex; gap: 10px; align-items: center; }\n"
     ".ghost-btn { font-family: var(--mono); font-size: 12px; padding: 5px 10px; border-radius: 5px; border: 1px solid var(--rule); background: var(--ground); color: var(--muted); cursor: pointer; text-decoration: none; }\n"
     ".ghost-btn:hover, .ghost-btn:focus-visible { border-color: var(--accent); color: var(--ink); outline: none; }\n"
     "/* Page shell */\n"
     ".page { max-width: 1080px; margin: 0 auto; padding: 56px 24px 96px; display: grid; grid-template-columns: minmax(0, 1fr); gap: 60px; }\n"
     ".page * { min-width: 0; }\n"
     ".eyebrow { font-family: var(--mono); font-size: 11.5px; letter-spacing: 0.13em; text-transform: uppercase; color: var(--faint); font-weight: 500; }\n"
     "h1 { font-family: var(--display); font-weight: 700; font-size: clamp(34px, 5vw, 52px); line-height: 1.06; letter-spacing: -0.025em; margin: 10px 0 0; text-wrap: balance; }\n"
     "h2 { font-family: var(--display); font-weight: 600; font-size: clamp(23px, 2.8vw, 30px); line-height: 1.18; letter-spacing: -0.015em; margin: 0; }\n"
     "h3 { font-family: var(--display); font-weight: 600; font-size: 18px; line-height: 1.25; margin: 0; }\n"
     "p { margin: 0; max-width: 66ch; }\n"
     ".standfirst { max-width: 62ch; color: var(--muted); font-size: 19px; line-height: 1.55; margin-top: 18px; }\n"
     ".actions { display: flex; flex-wrap: wrap; gap: 10px 12px; margin-top: 26px; }\n"
     ".btn { display: inline-flex; align-items: center; gap: 8px; font-family: var(--display); font-weight: 600; font-size: 14.5px; padding: 10px 18px; border-radius: 6px; text-decoration: none; border: 1px solid var(--rule-hi); background: var(--surface); color: var(--ink); }\n"
     ".btn:hover { border-color: var(--accent); color: var(--accent); }\n"
     ".btn.primary { background: var(--accent); color: var(--accent-ink); border-color: var(--accent); }\n"
     ".btn.primary:hover { color: var(--accent-ink); opacity: 0.92; }\n"
     "/* Sections */\n"
     ".section { display: grid; grid-template-columns: minmax(0, 1fr); gap: 22px; padding-top: 40px; border-top: 1px solid var(--rule); }\n"
     ".section.first { border-top: 0; padding-top: 0; }\n"
     ".section-head { display: grid; gap: 8px; }\n"
     ".section-head p { color: var(--muted); font-size: 16px; }\n"
     "/* Two-column editorial prose & grids */\n"
     ".two { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 28px; align-items: start; }\n"
     ".three { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 18px; }\n"
     ".grid-2 { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 18px; }\n"
     "@media (max-width: 820px) { .two, .three, .grid-2 { grid-template-columns: minmax(0, 1fr); } }\n"
     "/* Calm cards */\n"
     ".card { background: var(--surface); border: 1px solid var(--rule); border-radius: 8px; padding: 22px 24px; display: grid; gap: 10px; align-content: start; }\n"
     ".card p { font-size: 15.5px; color: var(--muted); }\n"
     ".card-link { text-decoration: none; color: inherit; transition: border-color 0.14s ease; }\n"
     ".card-link:hover { border-color: var(--accent); }\n"
     ".card-link .go { font-family: var(--display); font-size: 14px; font-weight: 600; color: var(--accent); margin-top: 4px; }\n"
     ".card-accent { border-top: 3px solid var(--accent); }\n"
     ".card-warm { border-top: 3px solid var(--warm); }\n"
     ".card-meta { font-family: var(--mono); font-size: 12px; color: var(--faint); overflow-wrap: anywhere; }\n"
     "/* Quote / story box */\n"
     ".story-box { background: var(--surface); border: 1px solid var(--rule); border-left: 3px solid var(--warm); border-radius: 0 8px 8px 0; padding: 24px 28px; display: grid; gap: 14px; }\n"
     ".story-box p { font-size: 16.5px; max-width: 64ch; }\n"
     "/* Layer list */\n"
     ".layers { list-style: none; margin: 0; padding: 0; display: grid; gap: 10px; }\n"
     ".layers li { display: grid; grid-template-columns: 150px minmax(0, 1fr); gap: 14px; align-items: baseline; background: var(--surface); border: 1px solid var(--rule); border-radius: 6px; padding: 12px 16px; }\n"
     ".layers .l-name { font-family: var(--mono); font-size: 11.5px; font-weight: 500; letter-spacing: 0.08em; text-transform: uppercase; color: var(--accent); }\n"
     ".layers .l-desc { font-size: 15.5px; color: var(--ink); }\n"
     "@media (max-width: 620px) { .layers li { grid-template-columns: minmax(0, 1fr); gap: 4px; } }\n"
     "/* Figures */\n"
     ".plate { background: var(--surface); border: 1px solid var(--rule); border-radius: 10px; overflow: hidden; margin: 0; display: grid; grid-template-columns: minmax(0, 1fr); }\n"
     ".plate-bar { padding: 12px 18px; border-bottom: 1px solid var(--rule); display: flex; flex-wrap: wrap; gap: 10px 16px; align-items: center; justify-content: space-between; }\n"
     ".plate-title { font-family: var(--display); font-size: 14.5px; font-weight: 600; color: var(--ink); }\n"
     ".plate-canvas { background: var(--canvas); padding: 20px; display: grid; place-items: center; }\n"
     ".plate-canvas img { display: block; width: 100%; height: auto; max-height: 620px; object-fit: contain; cursor: zoom-in; }\n"
     ".plate-cap { padding: 12px 18px; border-top: 1px solid var(--rule); font-size: 14px; color: var(--muted); display: flex; flex-wrap: wrap; gap: 8px 16px; justify-content: space-between; align-items: center; }\n"
     "/* Tabs & Filters */\n"
     ".tabs { display: flex; flex-wrap: wrap; gap: 8px; }\n"
     ".tab { font-family: var(--display); font-size: 13.5px; font-weight: 500; padding: 6px 13px; border-radius: 6px; border: 1px solid var(--rule); background: var(--ground); color: var(--muted); cursor: pointer; }\n"
     ".tab:hover { border-color: var(--accent); color: var(--ink); }\n"
     ".tab[aria-selected=\"true\"], .tab[aria-pressed=\"true\"] { background: var(--accent); color: var(--accent-ink); border-color: var(--accent); font-weight: 600; }\n"
     "[data-panel][hidden] { display: none; }\n"
     "/* Editorial tables */\n"
     ".table-wrap { background: var(--surface); border: 1px solid var(--rule); border-radius: 8px; overflow-x: auto; }\n"
     "table { width: 100%; border-collapse: collapse; font-size: 15px; }\n"
     "th, td { text-align: left; padding: 14px 16px; border-bottom: 1px solid var(--rule); vertical-align: top; }\n"
     "tr:last-child td { border-bottom: 0; }\n"
     "th { font-family: var(--mono); font-size: 11px; font-weight: 500; letter-spacing: 0.08em; text-transform: uppercase; color: var(--faint); background: var(--ground); }\n"
     "/* Numbered stages */\n"
     ".stages { list-style: none; margin: 0; padding: 0; display: grid; grid-template-columns: repeat(5, minmax(0, 1fr)); gap: 12px; }\n"
     "@media (max-width: 920px) { .stages { grid-template-columns: repeat(2, minmax(0, 1fr)); } }\n"
     "@media (max-width: 560px) { .stages { grid-template-columns: minmax(0, 1fr); } }\n"
     ".stages li { background: var(--surface); border: 1px solid var(--rule); border-radius: 8px; padding: 16px; display: grid; gap: 6px; align-content: start; }\n"
     ".stages .step-n { font-family: var(--mono); font-size: 11px; color: var(--accent); font-weight: 500; }\n"
     ".stages p { font-size: 14px; color: var(--muted); line-height: 1.5; }\n"
     ".status-note { font-family: var(--mono); font-size: 12px; color: var(--faint); }\n"
     "/* Lightbox */\n"
     ".lightbox { position: fixed; inset: 0; z-index: 100; background: var(--scrim); display: none; place-items: center; padding: 24px; }\n"
     ".lightbox.open { display: grid; }\n"
     ".lightbox-inner { max-width: min(1400px, 96vw); max-height: 92vh; display: grid; gap: 12px; justify-items: center; }\n"
     ".lightbox img { max-width: 100%; max-height: 82vh; background: var(--canvas); border-radius: 8px; padding: 12px; }\n"
     ".lightbox-bar { width: 100%; display: flex; justify-content: space-between; align-items: center; gap: 12px; color: var(--canvas); font-family: var(--display); font-size: 14px; }\n"
     "/* Footer */\n"
     "footer { border-top: 1px solid var(--rule); padding-top: 24px; font-family: var(--display); font-size: 13.5px; color: var(--muted); display: flex; flex-wrap: wrap; gap: 10px 24px; justify-content: space-between; }\n"
     "footer a { color: var(--muted); }\n"
     "footer a:hover { color: var(--accent); }\n")))

(def ^:private SITE-JS
  "(() => {
  const root = document.documentElement;
  const themeBtn = document.getElementById('theme-toggle');
  const setTheme = (mode) => {
    if (mode === 'dark') root.setAttribute('data-theme', 'dark');
    else root.removeAttribute('data-theme');
    if (themeBtn) themeBtn.textContent = mode === 'dark' ? 'Light' : 'Dark';
    localStorage.setItem('loyly-docs-theme', mode);
  };
  setTheme(localStorage.getItem('loyly-docs-theme') === 'dark' ? 'dark' : 'light');
  if (themeBtn) {
    themeBtn.addEventListener('click', () => {
      setTheme(root.getAttribute('data-theme') === 'dark' ? 'light' : 'dark');
    });
  }

  const tabs = document.querySelectorAll('[data-tab]');
  const panels = document.querySelectorAll('[data-panel]');
  tabs.forEach((t) => t.addEventListener('click', () => {
    const id = t.getAttribute('data-tab');
    tabs.forEach((x) => x.setAttribute('aria-selected', String(x === t)));
    panels.forEach((p) => { p.hidden = p.getAttribute('data-panel') !== id; });
  }));

  const fBtns = document.querySelectorAll('[data-filter]');
  const cards = document.querySelectorAll('[data-tier]');
  const status = document.getElementById('filter-status');
  fBtns.forEach((b) => b.addEventListener('click', () => {
    const f = b.getAttribute('data-filter');
    fBtns.forEach((x) => x.setAttribute('aria-pressed', String(x === b)));
    cards.forEach((c) => { c.hidden = f !== 'all' && c.getAttribute('data-tier') !== f; });
    if (status) status.textContent = 'Showing ' + f + ' modules.';
  }));

  const lb = document.getElementById('lightbox');
  const lbImg = document.getElementById('lightbox-img');
  const lbCap = document.getElementById('lightbox-caption');
  const lbClose = document.getElementById('lightbox-close');
  const openLb = (src, alt) => {
    if (!lb || !lbImg) return;
    lbImg.src = src; lbImg.alt = alt;
    if (lbCap) lbCap.textContent = alt;
    lb.classList.add('open');
    if (lbClose) lbClose.focus();
  };
  const closeLb = () => { if (!lb) return; lb.classList.remove('open'); if (lbImg) lbImg.src = ''; };
  document.querySelectorAll('img[data-zoom]').forEach((img) => img.addEventListener('click', () => openLb(img.src, img.alt)));
  document.querySelectorAll('[data-zoom-src]').forEach((btn) => btn.addEventListener('click', () => openLb(btn.getAttribute('data-zoom-src'), btn.getAttribute('data-zoom-alt'))));
  if (lbClose) lbClose.addEventListener('click', closeLb);
  if (lb) lb.addEventListener('click', (e) => { if (e.target === lb) closeLb(); });
  document.addEventListener('keydown', (e) => { if (e.key === 'Escape' && lb && lb.classList.contains('open')) closeLb(); });
})();\n")

(def ^:private NAV-ITEMS
  [["index.html" "Overview"]
   ["adopt.html" "Adopt"]
   ["architecture.html" "Architecture"]
   ["plugins.html" "Plugins"]
   ["method.html" "Method"]])

(defn- layout [current-page title body]
  (str
   "<!doctype html>\n"
   "<html lang=\"en\">\n"
   "<head>\n"
   "<meta charset=\"utf-8\">\n"
   "<title>" (esc title) "</title>\n"
   "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">\n"
   "<link rel=\"preconnect\" href=\"https://fonts.googleapis.com\">\n"
   "<link rel=\"preconnect\" href=\"https://fonts.gstatic.com\" crossorigin>\n"
   "<link rel=\"stylesheet\" href=\"https://fonts.googleapis.com/css2?family=Archivo:wght@500;600;700&amp;family=IBM+Plex+Mono:wght@400;500&amp;family=Source+Serif+4:opsz,wght@8..60,400;8..60,600&amp;display=swap\">\n"
   "<link rel=\"stylesheet\" href=\"assets/site.css\">\n"
   "</head>\n"
   "<body>\n"
   "<header class=\"topbar\">\n"
   "  <div class=\"topbar-inner\">\n"
   "    <a class=\"brand\" href=\"index.html\">Löyly</a>\n"
   "    <nav class=\"nav\" aria-label=\"Primary\">\n"
   (str/join "\n"
             (for [[href label] NAV-ITEMS]
               (str "      <a href=\"" href "\"" (when (= href current-page) " aria-current=\"page\"") ">" label "</a>")))
   "\n    </nav>\n"
   "    <div class=\"nav-right\">\n"
   "      <a class=\"ghost-btn\" href=\"https://github.com/scope-impact/loyly\" target=\"_blank\" rel=\"noreferrer\">GitHub ↗</a>\n"
   "      <button type=\"button\" class=\"ghost-btn\" id=\"theme-toggle\" data-tool=\"toggleTheme\" aria-label=\"Theme\">Dark</button>\n"
   "    </div>\n"
   "  </div>\n"
   "</header>\n"
   "<main class=\"page\">\n"
   body "\n"
   "  <footer>\n"
   "    <span>Löyly — documentation as source of truth, code as build product.</span>\n"
   "    <span><a href=\"https://github.com/scope-impact/loyly\" target=\"_blank\" rel=\"noreferrer\">Repository</a> · <a href=\"plugins.html\">Core &amp; Plugins</a> · <a href=\"build-manifest.json\">Provenance</a></span>\n"
   "  </footer>\n"
   "</main>\n"
   "<div class=\"lightbox\" id=\"lightbox\" role=\"dialog\" aria-modal=\"true\" aria-label=\"Diagram viewer\">\n"
   "  <div class=\"lightbox-inner\">\n"
   "    <div class=\"lightbox-bar\"><span id=\"lightbox-caption\"></span><button type=\"button\" class=\"ghost-btn\" id=\"lightbox-close\">Close (Esc)</button></div>\n"
   "    <img id=\"lightbox-img\" src=\"\" alt=\"\">\n"
   "  </div>\n"
   "</div>\n"
   "<script src=\"assets/site.js\"></script>\n"
   "</body>\n"
   "</html>\n"))

(defn- page-index [{:keys [core-count plugin-count]}]
  (layout
   "index.html"
   "Löyly — Documentation as Source of Truth"
   (str
    "  <section class=\"section first\">\n"
    "    <div>\n"
    "      <div class=\"eyebrow\">Specification-First Engineering</div>\n"
    "      <h1>Löyly</h1>\n"
    "      <p class=\"standfirst\">A working demonstration of building software where documentation is the source of truth and code is a disposable build product. Deleting and regenerating the implementation is not a catastrophe — it is a measurement.</p>\n"
    "      <div class=\"actions\">\n"
    "        <a class=\"btn primary\" href=\"adopt.html\">Adopt À La Carte →</a>\n"
    "        <a class=\"btn\" href=\"architecture.html\">Explore Architecture</a>\n"
    "        <a class=\"btn\" href=\"plugins.html\">Core vs. Plugins (" plugin-count ")</a>\n"
    "      </div>\n"
    "    </div>\n"
    "  </section>\n\n"
    "  <section class=\"section\">\n"
    "    <div class=\"two\">\n"
    "      <div class=\"story-box\">\n"
    "        <div class=\"eyebrow\">The Real Incident Behind the Repo</div>\n"
    "        <h2>Three representations, one cold sauna.</h2>\n"
    "        <p>In 2022, a resident of a Finnish housing cooperative booked a standing sauna slot, Tuesdays at 17:00. The booking became three things maintained by hand: a line on the posted slot list, a programme on the stove timer, and a charge on the monthly invoice.</p>\n"
    "        <p>Five months later two of the three had changed and one had not, and the resident stood in a cold sauna at a time they still believed was theirs. Nobody malfunctioned — the representations were never one thing, so they drifted.</p>\n"
    "      </div>\n"
    "      <div style=\"display:grid;gap:14px;\">\n"
    "        <div class=\"eyebrow\">The Six-Layer Funnel</div>\n"
    "        <h2>One domain language from raw mail to verified build.</h2>\n"
    "        <ol class=\"layers\">\n"
    "          <li><span class=\"l-name\">01 · Evidence</span><span class=\"l-desc\">Immutable <code>raw/</code> sources — never edited after capture.</span></li>\n"
    "          <li><span class=\"l-name\">02 · Domain Wiki</span><span class=\"l-desc\">Stack-free <code>docs/wiki/</code> citing raw evidence.</span></li>\n"
    "          <li><span class=\"l-name\">03 · Slice Specs</span><span class=\"l-desc\">Executable Gherkin scenarios, DTCG tokens &amp; UX affordances.</span></li>\n"
    "          <li><span class=\"l-name\">04 · Clean-Room</span><span class=\"l-desc\">Fresh builder generates disposable <code>impl/</code> from fenced specs.</span></li>\n"
    "          <li><span class=\"l-name\">05 · Independent</span><span class=\"l-desc\">Different-model grader, blind review, and " core-count " executable harness specs.</span></li>\n"
    "          <li><span class=\"l-name\">06 · Optional</span><span class=\"l-desc\">Layer any of " plugin-count " opt-in plugins only when they pay rent.</span></li>\n"
    "        </ol>\n"
    "      </div>\n"
    "    </div>\n"
    "  </section>\n\n"
    "  <section class=\"section\">\n"
    "    <div class=\"section-head\">\n"
    "      <div class=\"eyebrow\">Core Principles vs. Extensions</div>\n"
    "      <h2>Core Löyly works with zero plugins installed.</h2>\n"
    "      <p>Keep the irreducible core lean and framework-free; adopt supply-chain sealing, runtime probes, C4 modeling, or Bayesian calibration à la carte.</p>\n"
    "    </div>\n"
    "    <figure class=\"plate\">\n"
    "      <div class=\"plate-bar\">\n"
    "        <span class=\"plate-title\">Löyly Architecture — Core Principles vs. Optional Plugins</span>\n"
    "        <button type=\"button\" class=\"ghost-btn\" data-tool=\"inspectDiagram\" data-zoom-src=\"diagrams/core-vs-plugins-overview.jpg\" data-zoom-alt=\"Löyly Architecture — Core Principles vs. Optional Plugins\">Full size</button>\n"
    "      </div>\n"
    "      <div class=\"plate-canvas\"><img src=\"diagrams/core-vs-plugins-overview.jpg\" alt=\"Löyly Architecture — Core Principles vs. Optional Plugins\" loading=\"lazy\" data-zoom></div>\n"
    "      <figcaption class=\"plate-cap\"><span>Every optional plugin communicates over small versioned schemas.</span><a href=\"plugins.html\">Browse all " plugin-count " plugins →</a></figcaption>\n"
    "    </figure>\n"
    "  </section>\n\n"
    "  <section class=\"section\">\n"
    "    <div class=\"section-head\">\n"
    "      <div class=\"eyebrow\">Read Next</div>\n"
    "      <h2>Four focused entry points.</h2>\n"
    "    </div>\n"
    "    <div class=\"grid-2\">\n"
    "      <a class=\"card card-link card-accent\" href=\"adopt.html\">\n"
    "        <h3>Adopt À La Carte</h3>\n"
    "        <p>Start with the 60-second lean daily loop and choose only the modules that pay rent on your codebase.</p>\n"
    "        <span class=\"go\">Open adoption guide →</span>\n"
    "      </a>\n"
    "      <a class=\"card card-link card-accent\" href=\"architecture.html\">\n"
    "        <h3>Architecture</h3>\n"
    "        <p>System context, container views, schema interoperability bus, and the five-stage clean-room cycle.</p>\n"
    "        <span class=\"go\">View C4 diagrams →</span>\n"
    "      </a>\n"
    "      <a class=\"card card-link\" href=\"plugins.html\">\n"
    "        <h3>Core &amp; Plugins</h3>\n"
    "        <p>Exact boundary between immutable core foundations and " plugin-count " optional manifest-backed plugins.</p>\n"
    "        <span class=\"go\">Inspect catalog →</span>\n"
    "      </a>\n"
    "      <a class=\"card card-link\" href=\"method.html\">\n"
    "        <h3>Method &amp; Guides</h3>\n"
    "        <p>Qualitative discovery pipeline and three standalone essays on method flow and harness design.</p>\n"
    "        <span class=\"go\">Read essays →</span>\n"
    "      </a>\n"
    "    </div>\n"
    "  </section>")))

(defn- page-adopt []
  (layout
   "adopt.html"
   "Adopt À La Carte — Löyly"
   (str
    "  <section class=\"section first\">\n"
    "    <div>\n"
    "      <div class=\"eyebrow\">Practical Adoption</div>\n"
    "      <h1>Adopt À La Carte</h1>\n"
    "      <p class=\"standfirst\">Nothing in Löyly is all-or-nothing. Pick one standalone module, ignore the rest, run in-repo or from a side repository, and apply it to either a legacy or greenfield project.</p>\n"
    "    </div>\n"
    "  </section>\n\n"
    "  <section class=\"section\">\n"
    "    <div class=\"section-head\">\n"
    "      <div class=\"eyebrow\">Recommended Starting Point</div>\n"
    "      <h2>The 60-second lean daily loop.</h2>\n"
    "      <p>With strong frontier coding models, start with fast daily feedback and add heavier ceremony only when milestones or release compliance demand it.</p>\n"
    "    </div>\n"
    "    <div class=\"three\">\n"
    "      <article class=\"card card-accent\">\n"
    "        <div class=\"eyebrow\">Daily (~60s)</div>\n"
    "        <h3>Specs + Senses</h3>\n"
    "        <p>Keep slice specs, UX affordances, and DTCG tokens beside incremental edits; verify with an offline gate and fast runtime probes.</p>\n"
    "      </article>\n"
    "      <article class=\"card\">\n"
    "        <div class=\"eyebrow\">Milestones</div>\n"
    "        <h3>Clean-Room Rebuild</h3>\n"
    "        <p>Regenerate from zero at release cuts to prove the specification alone still carries the product without hidden patch debt.</p>\n"
    "      </article>\n"
    "      <article class=\"card card-warm\">\n"
    "        <div class=\"eyebrow\">Release &amp; Scale</div>\n"
    "        <h3>OCI &amp; Calibration</h3>\n"
    "        <p>Layer tamper-evident OCI 1.1 referrers, deep secret scanning, external RDM validation, and Bayesian score calibration.</p>\n"
    "      </article>\n"
    "    </div>\n"
    "  </section>\n\n"
    "  <section class=\"section\">\n"
    "    <div class=\"section-head\">\n"
    "      <div class=\"eyebrow\">Decision Tree</div>\n"
    "      <h2>Start with what pays rent today.</h2>\n"
    "    </div>\n"
    "    <figure class=\"plate\">\n"
    "      <div class=\"plate-bar\">\n"
    "        <span class=\"plate-title\">Löyly À La Carte Adoption Decision Tree</span>\n"
    "        <button type=\"button\" class=\"ghost-btn\" data-tool=\"inspectDiagram\" data-zoom-src=\"diagrams/adopt-decision-tree.svg\" data-zoom-alt=\"Löyly À La Carte Adoption Decision Tree\">Full size</button>\n"
    "      </div>\n"
    "      <div class=\"plate-canvas\"><img src=\"diagrams/adopt-decision-tree.svg\" alt=\"Löyly À La Carte Adoption Decision Tree\" loading=\"lazy\" data-zoom></div>\n"
    "    </figure>\n"
    "  </section>\n\n"
    "  <section class=\"section\">\n"
    "    <div class=\"section-head\">\n"
    "      <div class=\"eyebrow\">Six Standalone Modules</div>\n"
    "      <h2>What you bring vs. what you skip.</h2>\n"
    "    </div>\n"
    "    <div class=\"table-wrap\">\n"
    "      <table>\n"
    "        <thead><tr><th>Module</th><th>What You Bring</th><th>What You Can Skip</th><th>Entrypoint</th></tr></thead>\n"
    "        <tbody>\n"
    "          <tr><td><strong>A · Discovery</strong></td><td>Raw domain evidence (mail, interviews, rules, incidents)</td><td>Executable specs, harness, OCI, posterior</td><td><code>raw/ → docs/wiki/</code></td></tr>\n"
    "          <tr><td><strong>B · Slice Spec &amp; UX</strong></td><td>Slice specs, <code>affordances.yaml</code>, DTCG <code>tokens.json</code></td><td>Clean-room rebuilds, Pi, OCI, posterior</td><td><code>bin/loyly-clj affordances check</code></td></tr>\n"
    "          <tr><td><strong>C · Clean-Room Cycle</strong></td><td>Any spec format + any coding agent</td><td>Gherkin, Pi, OCI referrers, Bayesian model</td><td><code>skills/loyly-cycle/SKILL.md</code></td></tr>\n"
    "          <tr><td><strong>D · Layered Senses</strong></td><td>Running service or OCI image</td><td>Clean-room rebuilds, discovery wiki</td><td><code>bin/loyly-clj measure</code></td></tr>\n"
    "          <tr><td><strong>E · Evidence OCI 1.1</strong></td><td>Built image + Allure results</td><td>Pi worker, Bayesian posterior</td><td><code>bin/loyly-oci-scan</code></td></tr>\n"
    "          <tr><td><strong>F · Bayesian Posterior</strong></td><td>Scored multi-cycle run history</td><td>Everything else</td><td><code>bin/loyly-clj posterior-scicloj</code></td></tr>\n"
    "        </tbody>\n"
    "      </table>\n"
    "    </div>\n"
    "  </section>")))

(defn- page-architecture [{:keys [core-count]}]
  (layout
   "architecture.html"
   "Architecture — Löyly"
   (str
    "  <section class=\"section first\">\n"
    "    <div>\n"
    "      <div class=\"eyebrow\">C4 Views &amp; Schema Bus</div>\n"
    "      <h1>Architecture</h1>\n"
    "      <p class=\"standfirst\">Löyly separates durable domain truth from disposable implementations and communicates across layers through small, versioned JSON, Allure, and OCI 1.1 schemas.</p>\n"
    "    </div>\n"
    "  </section>\n\n"
    "  <section class=\"section\">\n"
    "    <div class=\"section-head\">\n"
    "      <div class=\"eyebrow\">C4 Level 1 · System Context</div>\n"
    "      <h2>How operators, repositories, models, and registries interact.</h2>\n"
    "    </div>\n"
    "    <figure class=\"plate\">\n"
    "      <div class=\"plate-bar\">\n"
    "        <span class=\"plate-title\">Löyly C4 System Context</span>\n"
    "        <button type=\"button\" class=\"ghost-btn\" data-tool=\"inspectDiagram\" data-zoom-src=\"diagrams/c4-context.svg\" data-zoom-alt=\"Löyly C4 System Context\">Full size</button>\n"
    "      </div>\n"
    "      <div class=\"plate-canvas\"><img src=\"diagrams/c4-context.svg\" alt=\"Löyly C4 System Context\" loading=\"lazy\" data-zoom></div>\n"
    "    </figure>\n"
    "  </section>\n\n"
    "  <section class=\"section\">\n"
    "    <div class=\"section-head\">\n"
    "      <div class=\"eyebrow\">C4 Level 2 · Container Views</div>\n"
    "      <h2>Core harness, optional plugins, and schema interoperability bus.</h2>\n"
    "    </div>\n"
    "    <div class=\"plate\">\n"
    "      <div class=\"plate-bar\">\n"
    "        <div class=\"tabs\" role=\"tablist\" aria-label=\"Architecture plate\" data-tool=\"switchArchitecturePlate\">\n"
    "          <button type=\"button\" class=\"tab\" role=\"tab\" aria-selected=\"true\" data-tab=\"containers-overview\">Overview Map</button>\n"
    "          <button type=\"button\" class=\"tab\" role=\"tab\" aria-selected=\"false\" data-tab=\"containers-technical\">Container Graph</button>\n"
    "          <button type=\"button\" class=\"tab\" role=\"tab\" aria-selected=\"false\" data-tab=\"containers-bus\">Schema Bus</button>\n"
    "        </div>\n"
    "        <span class=\"card-meta\">Click any diagram to inspect full size</span>\n"
    "      </div>\n"
    "      <div data-panel=\"containers-overview\">\n"
    "        <div class=\"plate-canvas\"><img src=\"diagrams/c4-containers-overview.jpg\" alt=\"C4 Container View — Core Harness &amp; Plugin Ecosystem\" loading=\"lazy\" data-zoom></div>\n"
    "        <div class=\"plate-cap\"><span>Core harness surrounded by opt-in plugins and zero-coupling external RDM validation.</span><a href=\"diagrams/c4-containers-overview.jpg\" target=\"_blank\" rel=\"noreferrer\">Open JPG ↗</a></div>\n"
    "      </div>\n"
    "      <div data-panel=\"containers-technical\" hidden>\n"
    "        <div class=\"plate-canvas\"><img src=\"diagrams/c4-containers-mermaid.png\" alt=\"C4 Container Graph (Technical)\" loading=\"lazy\" data-zoom></div>\n"
    "        <div class=\"plate-cap\"><span>Technical container graph showing data flows between Core CLI, Durable Worker, Sandboxes, SQLite, Plugins, and GHCR.</span><a href=\"diagrams/c4-containers-mermaid.png\" target=\"_blank\" rel=\"noreferrer\">Open PNG ↗</a></div>\n"
    "      </div>\n"
    "      <div data-panel=\"containers-bus\" hidden>\n"
    "        <div class=\"plate-canvas\"><img src=\"diagrams/c4-containers.svg\" alt=\"C4 Container View — Schema Interoperability Bus\" loading=\"lazy\" data-zoom></div>\n"
    "        <div class=\"plate-cap\"><span>Living-organism cellular factory communicating strictly over versioned contracts.</span><a href=\"diagrams/c4-containers.svg\" target=\"_blank\" rel=\"noreferrer\">Open SVG ↗</a></div>\n"
    "      </div>\n"
    "    </div>\n"
    "  </section>\n\n"
    "  <section class=\"section\">\n"
    "    <div class=\"section-head\">\n"
    "      <div class=\"eyebrow\">Dynamic View</div>\n"
    "      <h2>Five stages from pinned spec to external validation.</h2>\n"
    "    </div>\n"
    "    <figure class=\"plate\">\n"
    "      <div class=\"plate-bar\">\n"
    "        <span class=\"plate-title\">Clean-Room Cycle, Optional Plugins &amp; External Validation</span>\n"
    "        <button type=\"button\" class=\"ghost-btn\" data-tool=\"inspectDiagram\" data-zoom-src=\"diagrams/cycle-validation-flow.jpg\" data-zoom-alt=\"Clean-Room Cycle, Optional Plugins &amp; External Validation\">Full size</button>\n"
    "      </div>\n"
    "      <div class=\"plate-canvas\"><img src=\"diagrams/cycle-validation-flow.jpg\" alt=\"Clean-Room Cycle, Optional Plugins &amp; External Validation\" loading=\"lazy\" data-zoom></div>\n"
    "    </figure>\n"
    "    <ol class=\"stages\">\n"
    "      <li><span class=\"step-n\">01 · Prepare</span><h3>Formal Proof</h3><p>Pin 40-char SHAs, fence specs, prove formal invariants.</p></li>\n"
    "      <li><span class=\"step-n\">02 · Build</span><h3>Clean Room</h3><p>Fresh builder grows disposable <code>impl/</code> against offline gate.</p></li>\n"
    "      <li><span class=\"step-n\">03 · Grade</span><h3>Independent Audit</h3><p>Different-model grader, blind review, and Evidence Auditor.</p></li>\n"
    "      <li><span class=\"step-n\">04 · Seal</span><h3>OCI 1.1 &amp; Scan</h3><p>Optional provenance referrers and deep secret scan.</p></li>\n"
    "      <li><span class=\"step-n\">05 · Validate</span><h3>External RDM</h3><p>All " core-count " specs verified externally through SHACL and release-gate.</p></li>\n"
    "    </ol>\n"
    "  </section>")))

(defn- render-plugin-card [{:keys [id display_name summary owned_paths core_bindings]}]
  (let [primary-path (or (first core_bindings) (first owned_paths) (str "plugins/" id "/"))]
    (str "      <article class=\"card\" data-tier=\"plugin\" data-plugin-id=\"" (esc id) "\">\n"
         "        <div class=\"eyebrow\">Plugin · " (esc id) "</div>\n"
         "        <h3>" (esc (or display_name id)) "</h3>\n"
         "        <p>" (esc summary) "</p>\n"
         "        <div class=\"card-meta\"><code>" (esc primary-path) "</code> · <code>plugins/" (esc id) "/plugin.json</code></div>\n"
         "      </article>")))

(defn- page-plugins [{:keys [core-count legacy-count plugins]}]
  (layout
   "plugins.html"
   "Core & Plugins — Löyly"
   (str
    "  <section class=\"section first\">\n"
    "    <div>\n"
    "      <div class=\"eyebrow\">Physical Boundary</div>\n"
    "      <h1>Core &amp; Plugins</h1>\n"
    "      <p class=\"standfirst\">Core Löyly lives outside <code>plugins/</code> and runs standalone with zero extensions. Every optional capability below is discovered directly from its <code>loyly.plugin.v1</code> manifest.</p>\n"
    "    </div>\n"
    "  </section>\n\n"
    "  <section class=\"section\">\n"
    "    <div class=\"section-head\">\n"
    "      <div class=\"eyebrow\">Irreducible Foundation</div>\n"
    "      <h2>Core Löyly (not plugins)</h2>\n"
    "      <p>Verified by " core-count " executable cycle harness scenarios alongside " legacy-count " shared legacy oracle scenarios.</p>\n"
    "    </div>\n"
    "    <div class=\"table-wrap\">\n"
    "      <table>\n"
    "        <thead><tr><th>Core Layer</th><th>Location</th><th>Principle</th></tr></thead>\n"
    "        <tbody>\n"
    "          <tr><td><strong>Immutable Evidence</strong></td><td><code>raw/</code></td><td>Original domain material; never edited after capture.</td></tr>\n"
    "          <tr><td><strong>Domain Truth</strong></td><td><code>docs/wiki/</code></td><td>Source-cited domain knowledge with zero stack leakage.</td></tr>\n"
    "          <tr><td><strong>Slice Specifications</strong></td><td><code>docs/plan/</code></td><td>Stamped Gherkin scenarios, DTCG tokens, UX affordances, and decisions.</td></tr>\n"
    "          <tr><td><strong>Shared 3-Repo Oracle</strong></td><td><code>harness/*.{sh,clj}</code></td><td>Self-check, fencing, offline gate, deterministic scoring (" legacy-count " oracle scenarios).</td></tr>\n"
    "          <tr><td><strong>Core Cycle Harness</strong></td><td><code>harness/loyly-clj/</code></td><td>Clean-room orchestration, Malli formal spine, Evidence Auditor (" core-count " executable scenarios).</td></tr>\n"
    "        </tbody>\n"
    "      </table>\n"
    "    </div>\n"
    "  </section>\n\n"
    "  <section class=\"section\">\n"
    "    <div class=\"section-head\">\n"
    "      <div class=\"eyebrow\">Catalog · Derived Live From Manifests</div>\n"
    "      <h2>Optional Extensions (" (count plugins) ")</h2>\n"
    "    </div>\n"
    "    <div class=\"tabs\" role=\"group\" aria-label=\"Module tier\" data-tool=\"filterPlugins\">\n"
    "      <button type=\"button\" class=\"tab\" data-filter=\"all\" aria-pressed=\"true\">All (" (+ 2 (count plugins)) ")</button>\n"
    "      <button type=\"button\" class=\"tab\" data-filter=\"core\" aria-pressed=\"false\">Core (2)</button>\n"
    "      <button type=\"button\" class=\"tab\" data-filter=\"plugin\" aria-pressed=\"false\">Plugins (" (count plugins) ")</button>\n"
    "    </div>\n"
    "    <p class=\"status-note\" role=\"status\" id=\"filter-status\">Showing all modules.</p>\n"
    "    <div class=\"grid-2\">\n"
    "      <article class=\"card card-accent\" data-tier=\"core\">\n"
    "        <div class=\"eyebrow\">Core · Foundation</div>\n"
    "        <h3>Domain Truth &amp; Shared Oracle</h3>\n"
    "        <p>Immutable <code>raw/</code> corpus, stack-free <code>docs/wiki/</code>, and the 11 shared 3-repo oracle files (" legacy-count " scenarios).</p>\n"
    "        <div class=\"card-meta\"><code>raw/</code> · <code>docs/wiki/</code> · <code>harness/spec.feature</code></div>\n"
    "      </article>\n"
    "      <article class=\"card card-accent\" data-tier=\"core\">\n"
    "        <div class=\"eyebrow\">Core · Engine</div>\n"
    "        <h3>Clean-Room Cycle Harness</h3>\n"
    "        <p>Deterministic runner, Malli formal examiner, independent evidence auditor, and portable <code>loyly-cycle</code> skill (" core-count " executable scenarios).</p>\n"
    "        <div class=\"card-meta\"><code>harness/loyly-clj/</code> · <code>skills/loyly-cycle/</code></div>\n"
    "      </article>\n"
    (str/join "\n" (map render-plugin-card plugins))
    "\n    </div>\n"
    "  </section>")))

(defn- page-method [{:keys [guides]}]
  (layout
   "method.html"
   "Method & Guides — Löyly"
   (str
    "  <section class=\"section first\">\n"
    "    <div>\n"
    "      <div class=\"eyebrow\">Way of Working</div>\n"
    "      <h1>Method &amp; Guides</h1>\n"
    "      <p class=\"standfirst\">How Löyly turns raw evidence into executable specifications — plus three standalone essays on method flow, harness categories, and fitness functions.</p>\n"
    "    </div>\n"
    "  </section>\n\n"
    "  <section class=\"section\">\n"
    "    <div class=\"section-head\">\n"
    "      <div class=\"eyebrow\">Standalone Essays</div>\n"
    "      <h2>Long-form guides.</h2>\n"
    "    </div>\n"
    "    <div class=\"three\">\n"
    (str/join "\n"
              (for [{:keys [file title heading]} guides]
                (str "      <a class=\"card card-link card-accent\" href=\"guides/" (esc file) "\">\n"
                     "        <div class=\"eyebrow\">Essay</div>\n"
                     "        <h3>" (esc title) "</h3>\n"
                     "        <p>" (esc heading) "</p>\n"
                     "        <span class=\"go\">Read essay →</span>\n"
                     "      </a>")))
    "\n    </div>\n"
    "  </section>\n\n"
    "  <section class=\"section\">\n"
    "    <div class=\"section-head\">\n"
    "      <div class=\"eyebrow\">Upstream Discovery</div>\n"
    "      <h2>From raw evidence to domain wiki and slice plans.</h2>\n"
    "    </div>\n"
    "    <figure class=\"plate\">\n"
    "      <div class=\"plate-bar\">\n"
    "        <span class=\"plate-title\">Qualitative Discovery Pipeline</span>\n"
    "        <button type=\"button\" class=\"ghost-btn\" data-tool=\"inspectDiagram\" data-zoom-src=\"diagrams/discovery-pipeline.svg\" data-zoom-alt=\"Qualitative Discovery Pipeline\">Full size</button>\n"
    "      </div>\n"
    "      <div class=\"plate-canvas\"><img src=\"diagrams/discovery-pipeline.svg\" alt=\"Qualitative Discovery Pipeline\" loading=\"lazy\" data-zoom></div>\n"
    "    </figure>\n"
    "  </section>\n\n"
    "  <section class=\"section\">\n"
    "    <div class=\"section-head\">\n"
    "      <div class=\"eyebrow\">Repository Reference</div>\n"
    "      <h2>Source documents in <code>docs/wow/</code>.</h2>\n"
    "    </div>\n"
    "    <div class=\"grid-2\">\n"
    "      <a class=\"card card-link\" href=\"https://github.com/scope-impact/loyly/blob/master/docs/wow/way-of-working.md\" target=\"_blank\" rel=\"noreferrer\"><h3>Way of Working</h3><p>The layer pipeline, custody model, and anti-drift rules.</p><span class=\"go\">Open on GitHub ↗</span></a>\n"
    "      <a class=\"card card-link\" href=\"https://github.com/scope-impact/loyly/blob/master/docs/wow/invariants.md\" target=\"_blank\" rel=\"noreferrer\"><h3>System Invariants</h3><p>Every rule paired with its concrete enforcement point.</p><span class=\"go\">Open on GitHub ↗</span></a>\n"
    "      <a class=\"card card-link\" href=\"https://github.com/scope-impact/loyly/blob/master/docs/wow/discovery.md\" target=\"_blank\" rel=\"noreferrer\"><h3>Discovery Workflow</h3><p>Raw capture, Event Storming, Event Modeling, and C4 topology.</p><span class=\"go\">Open on GitHub ↗</span></a>\n"
    "      <a class=\"card card-link\" href=\"https://github.com/scope-impact/loyly/blob/master/docs/wow/harness.md\" target=\"_blank\" rel=\"noreferrer\"><h3>Harness Guide</h3><p>Fencing, clean-room regeneration, independent grading, and scoring.</p><span class=\"go\">Open on GitHub ↗</span></a>\n"
    "    </div>\n"
    "  </section>")))

(defn- write-manifest! [staging git-sha core-count legacy-count plugins diagrams guides]
  (let [files (->> (fs/glob staging "**")
                   (filter fs/regular-file?)
                   (map (fn [p]
                          {:path (str (fs/relativize staging p))
                           :bytes (fs/size p)
                           :sha256 (sha256-file p)}))
                   (sort-by :path)
                   vec)
        manifest {:schema "loyly.docs-site.manifest.v2"
                  :mode "greenfield-multipage"
                  :provenance {:git_sha git-sha
                               :core_scenario_count core-count
                               :legacy_oracle_scenario_count legacy-count
                               :plugin_ids (mapv :id plugins)
                               :diagram_count (count diagrams)
                               :guide_count (count guides)}
                  :files files}]
    (spit (str (fs/path staging "build-manifest.json"))
          (str (json/generate-string manifest {:pretty true}) "\n"))))

(defn -main [& argv]
  (try
    (let [{:keys [repo out]} (parse-args argv)]
      (when (or (str/blank? repo) (str/blank? out))
        (binding [*out* *err*] (println "usage: bb generate.clj --repo <repo> --out <out-dir>"))
        (System/exit 2))
      (let [repo-path (fs/canonicalize repo)
            legacy-path (require-file! repo-path "harness/spec.feature")
            cycle-a (require-file! repo-path "harness/specs/cycle.spec.feature")
            cycle-b (require-file! repo-path "harness/project/loyly/cycle.spec.feature")
            core-count (+ (count-scenarios cycle-a) (count-scenarios cycle-b))
            legacy-count (count-scenarios legacy-path)
            plugins (load-plugins repo-path)
            diagrams (load-diagrams repo-path)
            guides (load-guides repo-path)
            tokens (load-tokens repo-path)
            git-sha (git-short-sha repo-path)
            ctx {:core-count core-count :legacy-count legacy-count :plugin-count (count plugins)
                 :plugins plugins :diagrams diagrams :guides guides}
            staging (fs/create-temp-dir {:prefix "loyly-greenfield-site-"})]
        (try
          (fs/create-dirs (fs/path staging "assets"))
          (fs/create-dirs (fs/path staging "diagrams"))
          (fs/create-dirs (fs/path staging "guides"))
          (spit (str (fs/path staging ".nojekyll")) "")
          (spit (str (fs/path staging "assets/site.css")) (build-css tokens))
          (spit (str (fs/path staging "assets/site.js")) SITE-JS)
          (doseq [{:keys [file path]} diagrams]
            (fs/copy path (fs/path staging "diagrams" file) {:replace-existing true}))
          (doseq [{:keys [file path]} guides]
            (fs/copy path (fs/path staging "guides" file) {:replace-existing true}))
          (spit (str (fs/path staging "index.html")) (page-index ctx))
          (spit (str (fs/path staging "adopt.html")) (page-adopt))
          (spit (str (fs/path staging "architecture.html")) (page-architecture ctx))
          (spit (str (fs/path staging "plugins.html")) (page-plugins ctx))
          (spit (str (fs/path staging "method.html")) (page-method ctx))
          (write-manifest! staging git-sha core-count legacy-count plugins diagrams guides)
          (fs/create-dirs out)
          (fs/copy-tree staging out {:replace-existing true})
          (println (format "Generated greenfield docs-site in %s (5 pages, %d plugins, %d core scenarios, %d diagrams, %d guides, sha=%s)"
                           out (count plugins) core-count (count diagrams) (count guides) git-sha))
          (finally
            (fs/delete-tree staging)))))
    (catch Throwable t
      (binding [*out* *err*] (println "ERROR:" (.getMessage t)))
      (System/exit 1))))

(apply -main *command-line-args*)
