#!/usr/bin/env bb
;; Spec-driven, deterministic static documentation site generator for Löyly.
;; Cites: ../docs/plan.md, ../docs/decisions.md, ../docs/affordances.yaml,
;;        ../docs/tokens.json, ../docs/spec.feature.
(ns docs-site.generate
  (:require [babashka.fs :as fs]
            [babashka.process :as proc]
            [cheshire.core :as json]
            [clj-yaml.core :as yaml]
            [clojure.string :as str])
  (:import [java.security MessageDigest]))

(defn- parse-args [argv]
  (loop [xs (vec argv) opts {}]
    (if (empty? xs)
      opts
      (case (first xs)
        "--repo" (recur (nnext xs) (assoc opts :repo (second xs)))
        "--out" (recur (nnext xs) (assoc opts :out (second xs)))
        "--archive-dir" (recur (nnext xs) (assoc opts :archive-dir (second xs)))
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
    (if (zero? (:exit res))
      (str/trim (:out res))
      "unknown")))

(defn- parse-feature-stats [cycle-paths legacy-path]
  (let [count-fn (fn [p] (count (re-seq #"(?m)^\s*Scenario(?: Outline)?:" (slurp (str p)))))
        core-count (reduce + 0 (map count-fn cycle-paths))
        legacy-count (count-fn legacy-path)]
    {:scenario-count core-count
     :legacy-count legacy-count}))

(defn- load-plugins [repo]
  (let [files (->> (fs/glob (fs/path repo "plugins") "*/plugin.json")
                   (sort-by str))]
    (when (empty? files)
      (throw (ex-info "missing required source: plugins/*/plugin.json" {})))
    (mapv #(json/parse-string (slurp (str %)) true) files)))

(defn- load-tokens [repo]
  (let [p (require-file! repo "plugins/docs-site/docs/tokens.json")
        doc (json/parse-string (slurp (str p)) true)
        colors (:color doc)]
    (into {}
          (for [[k v] colors
                :let [hex (get-in v [:$value :hex])]
                :when (string? hex)]
            [(name k) hex]))))

(defn- load-affordances [repo]
  (let [p (require-file! repo "plugins/docs-site/docs/affordances.yaml")]
    (yaml/parse-string (slurp (str p)) :keywords false)))

(defn- extract-html-meta [path]
  (let [txt (slurp (str path))
        title (some-> (re-find #"(?is)<title>(.*?)</title>" txt) second str/trim)
        h1 (some-> (re-find #"(?is)<h1[^>]*>(.*?)</h1>" txt) second
                   (str/replace #"<[^>]+>" "")
                   (str/replace #"\s+" " ")
                   str/trim)]
    {:file (fs/file-name path)
     :title (or title (fs/file-name path))
     :heading (or h1 title (fs/file-name path))}))

(defn- load-diagrams [repo]
  (let [dir (fs/path repo "docs/wow/diagrams")]
    (when-not (fs/directory? dir)
      (throw (ex-info "missing required source: docs/wow/diagrams" {})))
    (require-file! repo "docs/wow/diagrams/core-vs-plugins-overview.jpg")
    (->> (fs/list-dir dir)
         (filter #(re-find #"\.(jpg|png|svg)$" (fs/file-name %)))
         (sort-by fs/file-name)
         (mapv (fn [p] {:file (fs/file-name p) :path p})))))

(defn- load-guides [repo]
  (let [dir (fs/path repo "docs")]
    (when-not (fs/directory? dir)
      (throw (ex-info "missing required source: docs" {})))
    (->> (fs/list-dir dir)
         (filter #(str/ends-with? (fs/file-name %) ".html"))
         (sort-by fs/file-name)
         (mapv (fn [p] (assoc (extract-html-meta p) :path p))))))

(defn- tok [tokens k]
  (or (get tokens k)
      (throw (ex-info (str "missing colour token in tokens.json: " k) {:token k}))))

(defn- build-theme-vars [tokens prefix]
  (let [keys-order ["bg" "surface" "surface-2" "fg" "muted" "line"
                    "accent" "accent-ink" "accent-soft"
                    "cmd" "cmd-ink" "rm" "rm-ink" "proc" "proc-ink" "scr" "scr-ink"]]
    (str/join "\n"
              (for [k keys-order]
                (str "  --" k ": " (tok tokens (str prefix k)) ";")))))

(defn- build-css [tokens]
  (str
   ":root {\n"
   (build-theme-vars tokens "") "\n"
   "  --canvas: " (tok tokens "canvas") ";\n"
   "  --scrim: " (tok tokens "scrim") ";\n"
   "  --font-display: \"Familjen Grotesk\", \"Helvetica Neue\", Arial, sans-serif;\n"
   "  --font-body: \"Instrument Sans\", system-ui, -apple-system, \"Segoe UI\", sans-serif;\n"
   "  --font-mono: \"JetBrains Mono\", ui-monospace, \"SF Mono\", Menlo, monospace;\n"
   "}\n"
   "@media (prefers-color-scheme: dark) {\n"
   "  :root:not([data-theme=\"light\"]) {\n"
   (build-theme-vars tokens "dark-") "\n"
   "    color-scheme: dark;\n"
   "  }\n"
   "}\n"
   ":root[data-theme=\"dark\"] {\n"
   (build-theme-vars tokens "dark-") "\n"
   "  color-scheme: dark;\n"
   "}\n"
   "* { box-sizing: border-box; }\n"
   "html { scroll-behavior: smooth; background: var(--bg); }\n"
   "body { margin: 0; background: var(--bg); color: var(--fg); font-family: var(--font-body); font-size: 15px; line-height: 1.55; padding: 0 max(16px, env(safe-area-inset-right, 0px)) 72px max(16px, env(safe-area-inset-left, 0px)); }\n"
   ".wrap { max-width: 1180px; margin: 0 auto; display: grid; grid-template-columns: minmax(0, 1fr); gap: 36px; }\n"
   ".wrap * { min-width: 0; }\n"
   "h1, h2, h3 { font-family: var(--font-display); text-wrap: balance; margin: 0; line-height: 1.15; }\n"
   "h1 { font-size: clamp(30px, 4.4vw, 44px); font-weight: 700; letter-spacing: -0.015em; }\n"
   "h2 { font-size: clamp(22px, 2.5vw, 27px); font-weight: 600; }\n"
   "h3 { font-size: 16.5px; font-weight: 600; }\n"
   "p { margin: 0; max-width: 76ch; }\n"
   "code, .mono { font-family: var(--font-mono); font-size: 0.86em; }\n"
   "a { color: var(--accent); text-underline-offset: 2px; }\n"
   ".muted { color: var(--muted); }\n"
   ".eyebrow { font-family: var(--font-mono); font-size: 11.5px; letter-spacing: 0.08em; text-transform: uppercase; color: var(--accent); font-weight: 500; }\n"
   ".site { display: flex; flex-wrap: wrap; gap: 8px 18px; font-size: 12.5px; padding-top: 14px; align-items: center; }\n"
   ".site .grp { display: flex; flex-wrap: wrap; gap: 5px 6px; align-items: center; }\n"
   ".site .lbl { font-family: var(--font-mono); font-size: 10.5px; letter-spacing: 0.06em; text-transform: uppercase; color: var(--muted); }\n"
   ".site a { color: var(--fg); text-decoration: none; padding: 3px 8px; border: 1px solid var(--line); border-radius: 5px; background: var(--surface); }\n"
   ".site a:hover, .site a:focus-visible { border-color: var(--accent); outline: none; }\n"
   ".site a[aria-current=\"page\"] { background: var(--accent); color: var(--accent-ink); border-color: var(--accent); font-weight: 600; }\n"
   ".bar { position: sticky; top: 0; z-index: 20; background: var(--bg); padding-block: 10px; border-bottom: 1px solid var(--line); display: flex; flex-wrap: wrap; gap: 8px 16px; align-items: center; justify-content: space-between; }\n"
   ".toc { display: flex; flex-wrap: wrap; gap: 4px 8px; font-size: 13px; }\n"
   ".toc a { color: var(--muted); text-decoration: none; padding: 4px 9px; border-radius: 5px; font-weight: 500; }\n"
   ".toc a:hover, .toc a:focus-visible { color: var(--fg); background: var(--surface); outline: none; }\n"
   ".theme-btn { font: 500 12px var(--font-mono); padding: 5px 10px; border-radius: 5px; border: 1px solid var(--line); background: var(--surface); color: var(--fg); cursor: pointer; }\n"
   ".theme-btn:hover, .theme-btn:focus-visible { border-color: var(--accent); outline: none; }\n"
   ".hero { display: grid; grid-template-columns: minmax(0, 1fr); gap: 18px; padding: 26px 28px; background: var(--surface); border: 1px solid var(--line); border-radius: 12px; }\n"
   ".hero-lede { font-size: 16.5px; max-width: 78ch; }\n"
   ".cta-row { display: flex; flex-wrap: wrap; gap: 8px 10px; align-items: center; }\n"
   ".btn { display: inline-flex; align-items: center; gap: 7px; font: 600 13.5px var(--font-body); padding: 8px 14px; border-radius: 6px; text-decoration: none; border: 1px solid var(--line); background: var(--surface-2); color: var(--fg); }\n"
   ".btn:hover, .btn:focus-visible { border-color: var(--accent); outline: none; }\n"
   ".btn.primary { background: var(--accent); color: var(--accent-ink); border-color: var(--accent); }\n"
   ".kpis { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(160px, 100%), 1fr)); gap: 10px; }\n"
   ".kpi { background: var(--surface-2); border: 1px solid var(--line); border-radius: 8px; padding: 12px 14px; display: grid; gap: 3px; align-content: start; }\n"
   ".kpi .val { font-family: var(--font-display); font-size: 24px; font-weight: 700; font-variant-numeric: tabular-nums; line-height: 1.15; }\n"
   ".kpi.ok .val { color: var(--accent); }\n"
   ".kpi .k-lbl { font-family: var(--font-mono); font-size: 10.5px; letter-spacing: 0.05em; text-transform: uppercase; color: var(--muted); }\n"
   ".kpi .k-sub { font-size: 12px; color: var(--muted); }\n"
   "section.block { display: grid; grid-template-columns: minmax(0, 1fr); gap: 16px; scroll-margin-top: 64px; }\n"
   ".sec-head { display: grid; gap: 6px; }\n"
   ".sec-head p { font-size: 14.5px; color: var(--muted); }\n"
   ".fig { background: var(--surface); border: 1px solid var(--line); border-radius: 10px; overflow: hidden; display: grid; grid-template-columns: minmax(0, 1fr); margin: 0; }\n"
   ".fig-bar { display: flex; flex-wrap: wrap; gap: 8px 14px; align-items: center; justify-content: space-between; padding: 10px 14px; border-bottom: 1px solid var(--line); background: var(--surface-2); }\n"
   ".fig-title { font: 600 13.5px var(--font-display); }\n"
   ".fig-canvas { background: var(--canvas); padding: 14px; display: grid; place-items: center; overflow-x: auto; }\n"
   ".fig-canvas img { display: block; width: 100%; height: auto; max-height: 660px; object-fit: contain; cursor: zoom-in; border-radius: 4px; }\n"
   ".fig-canvas img.svg-diag { max-height: 520px; }\n"
   ".fig-cap { padding: 10px 14px; font-size: 12.5px; color: var(--muted); border-top: 1px solid var(--line); display: flex; flex-wrap: wrap; gap: 6px 14px; justify-content: space-between; align-items: center; }\n"
   ".pills { display: flex; flex-wrap: wrap; gap: 6px; }\n"
   ".pill { font: 500 12.5px var(--font-body); padding: 5px 11px; border-radius: 999px; border: 1px solid var(--line); background: var(--surface); color: var(--fg); cursor: pointer; }\n"
   ".pill:hover, .pill:focus-visible { border-color: var(--accent); outline: none; }\n"
   ".pill[aria-pressed=\"true\"], .pill[aria-selected=\"true\"] { background: var(--accent); color: var(--accent-ink); border-color: var(--accent); font-weight: 600; }\n"
   ".grid-cards { display: grid; grid-template-columns: repeat(auto-fill, minmax(min(320px, 100%), 1fr)); gap: 12px; }\n"
   ".card { background: var(--surface); border: 1px solid var(--line); border-radius: 9px; padding: 15px 16px; display: grid; gap: 9px; align-content: start; }\n"
   ".card.core-card { border-left: 4px solid var(--accent); }\n"
   ".card-h { display: flex; flex-wrap: wrap; gap: 6px 10px; justify-content: space-between; align-items: baseline; }\n"
   ".card p { font-size: 13.5px; color: var(--muted); }\n"
   ".badge { font-family: var(--font-mono); font-size: 10.5px; padding: 2px 7px; border-radius: 999px; white-space: nowrap; font-weight: 500; }\n"
   ".badge.core { background: var(--accent-soft); color: var(--accent); }\n"
   ".badge.plugin { background: var(--cmd); color: var(--cmd-ink); }\n"
   ".badge.ok { background: var(--rm); color: var(--rm-ink); }\n"
   ".badge.tag { background: var(--scr); color: var(--scr-ink); }\n"
   ".meta-row { display: flex; flex-wrap: wrap; gap: 5px; align-items: center; }\n"
   ".path-code { font-family: var(--font-mono); font-size: 11.5px; color: var(--fg); background: var(--surface-2); border: 1px solid var(--line); border-radius: 4px; padding: 2px 6px; overflow-wrap: anywhere; }\n"
   ".two { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 14px; }\n"
   "@media (max-width: 820px) { .two { grid-template-columns: 1fr; } }\n"
   ".stages { display: grid; grid-template-columns: repeat(auto-fit, minmax(205px, 1fr)); gap: 10px; }\n"
   ".stage { background: var(--surface); border: 1px solid var(--line); border-radius: 9px; padding: 14px; display: grid; gap: 7px; align-content: start; }\n"
   ".stage.optional { border-style: dashed; }\n"
   ".stage .num { font-family: var(--font-mono); font-size: 11px; font-weight: 600; color: var(--accent); }\n"
   ".stage p { font-size: 13px; color: var(--muted); }\n"
   "a.link-card { text-decoration: none; color: var(--fg); background: var(--surface); border: 1px solid var(--line); border-radius: 9px; padding: 15px 16px; display: grid; gap: 6px; align-content: start; }\n"
   "a.link-card:hover, a.link-card:focus-visible { border-color: var(--accent); outline: none; }\n"
   "a.link-card .go { font-size: 12.5px; font-weight: 600; color: var(--accent); margin-top: 2px; }\n"
   ".callout { background: var(--surface); border: 1px solid var(--line); border-left: 4px solid var(--accent); border-radius: 0 9px 9px 0; padding: 14px 18px; display: grid; gap: 8px; }\n"
   ".callout ul { margin: 0; padding-left: 18px; display: grid; gap: 5px; font-size: 13.5px; }\n"
   ".status-line { font-family: var(--font-mono); font-size: 12px; color: var(--muted); }\n"
   "[data-panel][hidden] { display: none; }\n"
   ".lightbox { position: fixed; inset: 0; z-index: 100; background: var(--scrim); display: none; place-items: center; padding: 24px; }\n"
   ".lightbox.open { display: grid; }\n"
   ".lightbox-inner { max-width: min(1400px, 96vw); max-height: 92vh; display: grid; gap: 10px; justify-items: center; }\n"
   ".lightbox img { max-width: 100%; max-height: 82vh; background: var(--canvas); border-radius: 8px; padding: 8px; }\n"
   ".lightbox-bar { display: flex; gap: 12px; align-items: center; justify-content: space-between; width: 100%; color: var(--canvas); font-size: 13px; }\n"
   ".lightbox-close { font: 600 12.5px var(--font-mono); padding: 5px 12px; border-radius: 5px; border: 1px solid var(--line); background: var(--surface); color: var(--fg); cursor: pointer; }\n"
   "footer { border-top: 1px solid var(--line); padding-top: 18px; font-size: 12.5px; color: var(--muted); display: flex; flex-wrap: wrap; gap: 8px 18px; justify-content: space-between; }\n"
   "@media (max-width: 640px) { .hero { padding: 18px; } .bar { position: static; } }\n"))

(defn- render-plugin-card [{:keys [id display_name summary owned_paths core_bindings specs]}]
  (let [paths (vec (take 2 (or owned_paths [])))
        bindings (vec (take 1 (or core_bindings [])))
        spec-tags (vec (take 4 (or specs [])))]
    (str "      <article class=\"card\" data-tier=\"plugin\" data-plugin-id=\"" (esc id) "\">\n"
         "        <div class=\"card-h\">\n"
         "          <h3><code>" (esc id) "</code></h3>\n"
         "          <span class=\"badge plugin\">plugin</span>\n"
         "        </div>\n"
         "        <p class=\"muted\" style=\"font-size:12.5px;font-weight:600;\">" (esc (or display_name id)) "</p>\n"
         "        <p>" (esc summary) "</p>\n"
         "        <div class=\"meta-row\">\n"
         (str/join "\n" (map #(str "          <span class=\"path-code\">" (esc %) "</span>") (concat paths bindings)))
         (when (seq spec-tags) "\n")
         (str/join "\n" (map #(str "          <span class=\"badge tag\">" (esc %) "</span>") spec-tags))
         "\n        </div>\n"
         "      </article>")))

(defn- render-guide-card [{:keys [file title heading]}]
  (str "      <a class=\"link-card\" href=\"guides/" (esc file) "\">\n"
       "        <span class=\"eyebrow\">Guide</span>\n"
       "        <h3>" (esc title) "</h3>\n"
       "        <p class=\"muted\" style=\"font-size:13.5px;\">" (esc heading) "</p>\n"
       "        <span class=\"go\">Read guide →</span>\n"
       "      </a>"))

(defn- render-archive-nav [archives]
  (let [runs (:replay archives)
        evals (:eval archives)]
    (str
     (when (:spec-v2? archives)
       "      <a href=\"spec-v2.html\">Spec v2 Event Model</a>\n")
     "    </span>\n"
     (when (seq runs)
       (str "    <span class=\"grp\"><span class=\"lbl\">Runs</span>\n"
            (str/join "\n" (map #(str "      <a href=\"replay/" (esc (:file %)) "\">" (esc (:title %)) "</a>") runs))
            "\n    </span>\n"))
     (when (seq evals)
       (str "    <span class=\"grp\"><span class=\"lbl\">Eval</span>\n"
            (str/join "\n" (map #(str "      <a href=\"eval/" (esc (:file %)) "\">" (esc (:title %)) "</a>") evals))
            "\n    </span>\n")))))

(defn- render-archive-cards [archives]
  (let [cards (concat
               (when (:spec-v2? archives)
                 [{:href "spec-v2.html" :eyebrow "Interactive Board · Spec v2"
                   :title "Löyly spec v2 — event model"
                   :desc "Preserved interactive event storm, Allium rules, Grain schemas, C4, and review board."}])
               (for [{:keys [file title heading]} (:replay archives)]
                 {:href (str "replay/" file) :eyebrow "Recorded Run" :title title :desc heading})
               (for [{:keys [file title heading]} (:eval archives)]
                 {:href (str "eval/" file) :eyebrow "Evaluation" :title title :desc heading}))]
    (if (empty? cards)
      "    <p class=\"muted\">No historical archive directory supplied for this build.</p>"
      (str "    <div class=\"grid-cards\">\n"
           (str/join "\n"
                     (for [{:keys [href eyebrow title desc]} cards]
                       (str "      <a class=\"link-card\" href=\"" (esc href) "\">\n"
                            "        <span class=\"eyebrow\">" (esc eyebrow) "</span>\n"
                            "        <h3>" (esc title) "</h3>\n"
                            "        <p class=\"muted\" style=\"font-size:13.5px;\">" (esc desc) "</p>\n"
                            "        <span class=\"go\">Open archive →</span>\n"
                            "      </a>")))
           "\n    </div>"))))

(defn- arch-plates [diagrams]
  (let [by-name (set (map :file diagrams))
        specs [{:id "containers-overview" :label "Evergreen Container Map" :file "c4-containers-overview.jpg" :svg? false
                :cap "Visual C4 Container map: Core Harness surrounded by optional plugins and external RDM validation."}
               {:id "containers-technical" :label "C4 Container (Mermaid PNG)" :file "c4-containers-mermaid.png" :svg? false
                :cap "High-resolution technical container diagram rendered from Mermaid source."}
               {:id "containers-bus" :label "Schema Bus (SVG)" :file "c4-containers.svg" :svg? true
                :cap "Cellular factory and versioned schema interoperability bus from docs/wow/architecture.md."}
               {:id "system-context" :label "System Context (SVG)" :file "c4-context.svg" :svg? true
                :cap "C4 System Context: Operator, DNA Git repository, distinct model providers, and OCI registry."}]]
    (vec (filter #(contains? by-name (:file %)) specs))))

(defn- render-index [{:keys [git-sha feature-stats plugins diagrams guides archives tokens affordances]}]
  (let [plates (arch-plates diagrams)
        core-count (:scenario-count feature-stats)
        plugin-count (count plugins)
        diagram-count (count diagrams)
        guide-count (count guides)
        heading (get-in affordances ["screens" "Overview" "must" "heading"]
                        "Documentation is the source of truth; code is a disposable build product.")
        has-file? (fn [f] (some #(= f (:file %)) diagrams))]
    (str
     "<!doctype html>\n"
     "<html lang=\"en\">\n"
     "<head>\n"
     "<meta charset=\"utf-8\">\n"
     "<title>Löyly — Core Harness, Optional Plugins &amp; Spec-Driven Docs</title>\n"
     "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1,viewport-fit=cover\">\n"
     "<link rel=\"preconnect\" href=\"https://fonts.googleapis.com\">\n"
     "<link rel=\"preconnect\" href=\"https://fonts.gstatic.com\" crossorigin>\n"
     "<link rel=\"stylesheet\" href=\"https://fonts.googleapis.com/css2?family=Familjen+Grotesk:wght@500;600;700&amp;family=Instrument+Sans:wght@400;500;600&amp;family=JetBrains+Mono:wght@400;500&amp;display=swap\">\n"
     "<style>\n" (build-css tokens) "</style>\n"
     "</head>\n"
     "<body>\n"
     "<div class=\"wrap\">\n"
     "  <nav aria-label=\"Pages\" class=\"site\">\n"
     "    <span class=\"grp\">\n"
     "      <span class=\"lbl\">Site</span>\n"
     "      <a href=\"index.html\" aria-current=\"page\">Overview &amp; Plugins</a>\n"
     (render-archive-nav archives)
     "    <span class=\"grp\"><span class=\"lbl\">Guides</span>\n"
     (str/join "\n" (map #(str "      <a href=\"guides/" (esc (:file %)) "\">" (esc (:title %)) "</a>") guides))
     "\n    </span>\n"
     "  </nav>\n\n"
     "  <div class=\"bar\">\n"
     "    <nav aria-label=\"On this page\" class=\"toc\">\n"
     "      <a href=\"#catalog\">Core vs. Plugins</a>\n"
     "      <a href=\"#architecture\">Architecture Plates</a>\n"
     "      <a href=\"#lifecycle\">Clean-Room Cycle</a>\n"
     "      <a href=\"#adopt\">Adopt À La Carte</a>\n"
     "      <a href=\"#verification\">Verification &amp; Archives</a>\n"
     "    </nav>\n"
     "    <button type=\"button\" class=\"theme-btn\" id=\"theme-toggle\" data-tool=\"toggleTheme\" aria-label=\"Color theme\">Theme: Auto</button>\n"
     "  </div>\n\n"
     "  <header class=\"hero\">\n"
     "    <div class=\"eyebrow\">Löyly · Generated from Repository Truth · Revision " (esc git-sha) "</div>\n"
     "    <h1>" (esc heading) "</h1>\n"
     "    <p class=\"hero-lede\">Löyly demonstrates clean-room specification engineering where immutable evidence (<code>raw/</code>), stack-free domain truth (<code>docs/wiki/</code>), and stamped executable scenarios (<code>docs/plan/</code>, <code>harness/spec.feature</code>) drive disposable builds. Every count, plugin manifest, diagram plate, and guide on this page is derived directly from the repository at revision <code>" (esc git-sha) "</code>.</p>\n"
     "    <div class=\"cta-row\">\n"
     (when (:spec-v2? archives)
       "      <a class=\"btn primary\" href=\"spec-v2.html\">Open Spec v2 Event Model →</a>\n")
     "      <a class=\"btn\" href=\"https://github.com/scope-impact/loyly/pull/7\" target=\"_blank\" rel=\"noreferrer\">PR #7 · Core vs. plugins/</a>\n"
     "      <a class=\"btn\" href=\"https://github.com/scope-impact/rdm/pull/79\" target=\"_blank\" rel=\"noreferrer\">PR #79 · RDM CSV-CLJ-001</a>\n"
     "      <a class=\"btn\" href=\"build-manifest.json\">Build Provenance Manifest</a>\n"
     "    </div>\n"
     "    <div class=\"kpis\" aria-label=\"Repository-derived metrics\">\n"
     "      <div class=\"kpi ok\"><span class=\"k-lbl\">Core Spec Suite</span><span class=\"val\">" core-count " scenarios</span><span class=\"k-sub\">Parsed from <code>cycle.spec.feature</code> (+ " (:legacy-count feature-stats) " oracle specs)</span></div>\n"
     "      <div class=\"kpi\"><span class=\"k-lbl\">Optional Extensions</span><span class=\"val\">" plugin-count " plugins</span><span class=\"k-sub\">Discovered from <code>plugins/*/plugin.json</code></span></div>\n"
     "      <div class=\"kpi\"><span class=\"k-lbl\">Diagram Plates</span><span class=\"val\">" diagram-count " plates</span><span class=\"k-sub\">Published from <code>docs/wow/diagrams/</code></span></div>\n"
     "      <div class=\"kpi\"><span class=\"k-lbl\">Editorial Guides</span><span class=\"val\">" guide-count " guides</span><span class=\"k-sub\">Published from <code>docs/*.html</code></span></div>\n"
     "      <div class=\"kpi ok\"><span class=\"k-lbl\">Source Revision</span><span class=\"val\"><code>" (esc git-sha) "</code></span><span class=\"k-sub\">Pinned via <code>build-manifest.json</code></span></div>\n"
     "    </div>\n"
     "  </header>\n\n"
     "  <section id=\"catalog\" class=\"block\">\n"
     "    <div class=\"sec-head\">\n"
     "      <span class=\"eyebrow\">01 · Architectural Boundary</span>\n"
     "      <h2>Core vs. Optional Extensions</h2>\n"
     "      <p>Core Löyly works standalone with zero plugins. Optional capabilities live under <code>plugins/</code>, each declared by a machine-readable <code>loyly.plugin.v1</code> manifest.</p>\n"
     "    </div>\n"
     "    <figure class=\"fig\">\n"
     "      <div class=\"fig-bar\"><span class=\"fig-title\">Löyly Architecture — Core Principles vs. Optional Plugins</span><button type=\"button\" class=\"pill\" data-tool=\"inspectDiagram\" data-zoom-src=\"diagrams/core-vs-plugins-overview.jpg\" data-zoom-alt=\"Löyly Architecture — Core Principles vs. Optional Plugins\">Inspect full size</button></div>\n"
     "      <div class=\"fig-canvas\"><img src=\"diagrams/core-vs-plugins-overview.jpg\" alt=\"Löyly Architecture — Core Principles vs. Optional Plugins\" loading=\"lazy\" data-zoom></div>\n"
     "      <figcaption class=\"fig-cap\"><span>Derived from <code>docs/wow/diagrams/core-vs-plugins-overview.jpg</code>.</span><a href=\"diagrams/core-vs-plugins-overview.jpg\" target=\"_blank\" rel=\"noreferrer\">Open JPG ↗</a></figcaption>\n"
     "    </figure>\n"
     "    <div class=\"pills\" role=\"group\" aria-label=\"Catalog tier\" data-tool=\"filterCatalog\">\n"
     "      <button type=\"button\" class=\"pill\" data-filter=\"all\" aria-pressed=\"true\">All (" (+ 2 plugin-count) ")</button>\n"
     "      <button type=\"button\" class=\"pill\" data-filter=\"core\" aria-pressed=\"false\">Core (2)</button>\n"
     "      <button type=\"button\" class=\"pill\" data-filter=\"plugin\" aria-pressed=\"false\">Plugins (" plugin-count ")</button>\n"
     "    </div>\n"
     "    <p class=\"status-line\" role=\"status\" id=\"catalog-status\">Showing matching catalog entries for all.</p>\n"
     "    <div class=\"grid-cards\" id=\"module-cards\">\n"
     "      <article class=\"card core-card\" data-tier=\"core\">\n"
     "        <div class=\"card-h\"><h3>Core — Immutable Evidence &amp; Domain Truth</h3><span class=\"badge core\">core</span></div>\n"
     "        <p>Immutable <code>raw/</code> evidence, stack-free <code>docs/wiki/</code> domain knowledge, and the shared 3-repo oracle scripts (<code>harness/*.sh</code>, <code>harness/*.clj</code>).</p>\n"
     "        <div class=\"meta-row\"><span class=\"path-code\">raw/</span><span class=\"path-code\">docs/wiki/</span><span class=\"path-code\">harness/spec.feature</span></div>\n"
     "      </article>\n"
     "      <article class=\"card core-card\" data-tier=\"core\">\n"
     "        <div class=\"card-h\"><h3>Core — Clean-Room Cycle Harness</h3><span class=\"badge core\">core · " core-count " specs</span></div>\n"
     "        <p>Slice specs, DTCG tokens and UX affordance checks, clean-room builder/grader orchestration, Malli formal spine, and independent evidence auditor.</p>\n"
     "        <div class=\"meta-row\"><span class=\"path-code\">docs/plan/</span><span class=\"path-code\">harness/loyly-clj/</span><span class=\"path-code\">skills/loyly-cycle/</span></div>\n"
     "      </article>\n"
     (str/join "\n" (map render-plugin-card plugins))
     "\n    </div>\n"
     "  </section>\n\n"
     "  <section id=\"architecture\" class=\"block\">\n"
     "    <div class=\"sec-head\">\n"
     "      <span class=\"eyebrow\">02 · System Architecture</span>\n"
     "      <h2>Architecture Plates</h2>\n"
     "      <p>Switch between published C4 architecture plates derived from <code>docs/wow/diagrams/</code>.</p>\n"
     "    </div>\n"
     "    <div class=\"fig\">\n"
     "      <div class=\"fig-bar\">\n"
     "        <div class=\"pills\" role=\"tablist\" aria-label=\"Architecture plate\" data-tool=\"switchArchitectureView\">\n"
     (str/join "\n"
               (map-indexed
                (fn [i {:keys [id label]}]
                  (str "          <button type=\"button\" class=\"pill\" role=\"tab\" aria-selected=\"" (if (zero? i) "true" "false") "\" data-tab=\"" (esc id) "\">" (esc label) "</button>"))
                plates))
     "\n        </div>\n"
     "        <span class=\"muted mono\" style=\"font-size:11.5px;\">Click plate to inspect</span>\n"
     "      </div>\n"
     (str/join "\n"
               (map-indexed
                (fn [i {:keys [id label file svg? cap]}]
                  (str "      <div data-panel=\"" (esc id) "\"" (when (pos? i) " hidden") ">\n"
                       "        <div class=\"fig-canvas\"><img" (when svg? " class=\"svg-diag\"") " src=\"diagrams/" (esc file) "\" alt=\"" (esc label) "\" loading=\"lazy\" data-zoom></div>\n"
                       "        <div class=\"fig-cap\"><span>" (esc cap) "</span><a href=\"diagrams/" (esc file) "\" target=\"_blank\" rel=\"noreferrer\">Open original ↗</a></div>\n"
                       "      </div>"))
                plates))
     "\n    </div>\n"
     "  </section>\n\n"
     "  <section id=\"lifecycle\" class=\"block\">\n"
     "    <div class=\"sec-head\">\n"
     "      <span class=\"eyebrow\">03 · Dynamic Flow</span>\n"
     "      <h2>Clean-Room Cycle</h2>\n"
     "      <p>Pinned SHA preparation and formal proof, clean-room generation, independent grading and audit, optional supply-chain sealing, and external RDM validation.</p>\n"
     "    </div>\n"
     (when (has-file? "cycle-validation-flow.jpg")
       (str "    <figure class=\"fig\">\n"
            "      <div class=\"fig-bar\"><span class=\"fig-title\">Clean-Room Cycle, Optional Plugins &amp; External Validation</span><span class=\"muted mono\" style=\"font-size:11.5px;\">Click plate to inspect</span></div>\n"
            "      <div class=\"fig-canvas\"><img src=\"diagrams/cycle-validation-flow.jpg\" alt=\"Clean-Room Cycle, Optional Plugins &amp; External Validation\" loading=\"lazy\" data-zoom></div>\n"
            "      <figcaption class=\"fig-cap\"><span>Stages 01–03 run standalone in Core; stages 04–05 layer optional plugins and external RDM validation.</span><a href=\"diagrams/cycle-validation-flow.jpg\" target=\"_blank\" rel=\"noreferrer\">Open JPG ↗</a></figcaption>\n"
            "    </figure>\n"))
     "    <div class=\"stages\">\n"
     "      <article class=\"stage\"><span class=\"num\">01 · CORE</span><h3>Prepare &amp; Formal Proof</h3><p>Pin 40-char SHAs, fence specs, and check formal invariants.</p><span class=\"path-code\">bin/loyly-clj formal</span></article>\n"
     "      <article class=\"stage\"><span class=\"num\">02 · CORE</span><h3>Clean-Room Build</h3><p>Fresh builder generates disposable implementation against fenced specs and offline gate.</p><span class=\"path-code\">bin/loyly-cycle --run</span></article>\n"
     "      <article class=\"stage\"><span class=\"num\">03 · CORE</span><h3>Independent Grade</h3><p>Different-model grader, blind reviewer, specialist probes, and Evidence Auditor.</p><span class=\"path-code\">loyly-clj audit-evidence</span></article>\n"
     "      <article class=\"stage optional\"><span class=\"num\">04 · PLUGIN</span><h3>OCI 1.1 Seal &amp; Scan</h3><p>Attach provenance, infra-state, and study referrers; deep-scan layers for secrets.</p><span class=\"path-code\">bin/loyly-oci-scan</span></article>\n"
     "      <article class=\"stage optional\"><span class=\"num\">05 · EXTERNAL</span><h3>RDM Validation</h3><p>External Allure bridge executes all " core-count " specs unchanged through SHACL and release-gate.</p><span class=\"path-code\">rdm story release-gate</span></article>\n"
     "    </div>\n"
     "  </section>\n\n"
     "  <section id=\"adopt\" class=\"block\">\n"
     "    <div class=\"sec-head\">\n"
     "      <span class=\"eyebrow\">04 · Practical Adoption</span>\n"
     "      <h2>Adopt A La Carte</h2>\n"
     "      <p>Start with the ~60s lean daily loop (slice specs, UX affordances, and fast runtime senses) and layer regeneration, supply-chain sealing, or Bayesian calibration only when they pay rent.</p>\n"
     "    </div>\n"
     "    <div class=\"callout\">\n"
     "      <h3>Lean Daily Loop (~60 seconds, incremental)</h3>\n"
     "      <ul>\n"
     "        <li><strong>Daily:</strong> Slice specs + DTCG tokens &amp; UX affordances + offline gate &amp; runtime senses.</li>\n"
     "        <li><strong>Milestones:</strong> Clean-room regeneration proving specs alone rebuild the product.</li>\n"
     "        <li><strong>Release / scale:</strong> OCI 1.1 referrers, deep secret scanning, and Bayesian calibration.</li>\n"
     "      </ul>\n"
     "    </div>\n"
     "    <div class=\"two\">\n"
     (when (has-file? "adopt-decision-tree.svg")
       "      <figure class=\"fig\"><div class=\"fig-bar\"><span class=\"fig-title\">Adoption Decision Tree</span><a href=\"diagrams/adopt-decision-tree.svg\" target=\"_blank\" rel=\"noreferrer\" class=\"mono\" style=\"font-size:11.5px;\">SVG ↗</a></div><div class=\"fig-canvas\"><img class=\"svg-diag\" src=\"diagrams/adopt-decision-tree.svg\" alt=\"Adoption Decision Tree\" loading=\"lazy\" data-zoom></div></figure>\n")
     (when (has-file? "discovery-pipeline.svg")
       "      <figure class=\"fig\"><div class=\"fig-bar\"><span class=\"fig-title\">Qualitative Discovery Pipeline</span><a href=\"diagrams/discovery-pipeline.svg\" target=\"_blank\" rel=\"noreferrer\" class=\"mono\" style=\"font-size:11.5px;\">SVG ↗</a></div><div class=\"fig-canvas\"><img class=\"svg-diag\" src=\"diagrams/discovery-pipeline.svg\" alt=\"Qualitative Discovery Pipeline\" loading=\"lazy\" data-zoom></div></figure>\n")
     "    </div>\n"
     "    <div class=\"grid-cards\">\n"
     (str/join "\n" (map render-guide-card guides))
     "\n    </div>\n"
     "  </section>\n\n"
     "  <section id=\"verification\" class=\"block\">\n"
     "    <div class=\"sec-head\">\n"
     "      <span class=\"eyebrow\">05 · Provenance &amp; Continuity</span>\n"
     "      <h2>Verification and Archives</h2>\n"
     "      <p>Generated deterministically by <code>plugins/docs-site/</code>; all prior event-model, evaluation, and grading playback publications remain linked below.</p>\n"
     "    </div>\n"
     (render-archive-cards archives) "\n"
     "  </section>\n\n"
     "  <footer>\n"
     "    <span>Löyly · Spec-driven site built from revision <code>" (esc git-sha) "</code> · " core-count " core scenarios · " plugin-count " optional plugins</span>\n"
     "    <span><a href=\"build-manifest.json\">build-manifest.json</a>"
     (when (:spec-v2? archives) " · <a href=\"spec-v2.html\">Spec v2 Event Model</a>")
     "</span>\n"
     "  </footer>\n"
     "</div>\n\n"
     "<div class=\"lightbox\" id=\"lightbox\" role=\"dialog\" aria-modal=\"true\" aria-label=\"Full size diagram plate viewer\">\n"
     "  <div class=\"lightbox-inner\">\n"
     "    <div class=\"lightbox-bar\"><span id=\"lightbox-caption\"></span><button type=\"button\" class=\"lightbox-close\" id=\"lightbox-close\">Close (Esc)</button></div>\n"
     "    <img id=\"lightbox-img\" src=\"\" alt=\"\">\n"
     "  </div>\n"
     "</div>\n\n"
     "<script>\n"
     "(() => {\n"
     "  const root = document.documentElement;\n"
     "  const themeBtn = document.getElementById('theme-toggle');\n"
     "  const modes = ['auto', 'light', 'dark'];\n"
     "  let mIdx = Math.max(0, modes.indexOf(localStorage.getItem('loyly-theme') || 'auto'));\n"
     "  const applyTheme = () => {\n"
     "    const m = modes[mIdx];\n"
     "    if (m === 'auto') root.removeAttribute('data-theme'); else root.setAttribute('data-theme', m);\n"
     "    themeBtn.textContent = 'Theme: ' + m[0].toUpperCase() + m.slice(1);\n"
     "    localStorage.setItem('loyly-theme', m);\n"
     "  };\n"
     "  applyTheme();\n"
     "  themeBtn.addEventListener('click', () => { mIdx = (mIdx + 1) % modes.length; applyTheme(); });\n"
     "  const fBtns = document.querySelectorAll('[data-filter]');\n"
     "  const cards = document.querySelectorAll('#module-cards [data-tier]');\n"
     "  const status = document.getElementById('catalog-status');\n"
     "  fBtns.forEach((b) => b.addEventListener('click', () => {\n"
     "    const f = b.getAttribute('data-filter');\n"
     "    fBtns.forEach((x) => x.setAttribute('aria-pressed', String(x === b)));\n"
     "    cards.forEach((c) => { c.hidden = f !== 'all' && c.getAttribute('data-tier') !== f; });\n"
     "    if (status) status.textContent = 'Showing matching catalog entries for ' + f + '.';\n"
     "  }));\n"
     "  const tabs = document.querySelectorAll('[data-tab]');\n"
     "  const panels = document.querySelectorAll('[data-panel]');\n"
     "  tabs.forEach((t) => t.addEventListener('click', () => {\n"
     "    const target = t.getAttribute('data-tab');\n"
     "    tabs.forEach((x) => x.setAttribute('aria-selected', String(x === t)));\n"
     "    panels.forEach((p) => { p.hidden = p.getAttribute('data-panel') !== target; });\n"
     "  }));\n"
     "  const lb = document.getElementById('lightbox');\n"
     "  const lbImg = document.getElementById('lightbox-img');\n"
     "  const lbCap = document.getElementById('lightbox-caption');\n"
     "  const lbClose = document.getElementById('lightbox-close');\n"
     "  const openLb = (src, alt) => { lbImg.src = src; lbImg.alt = alt; lbCap.textContent = alt; lb.classList.add('open'); lbClose.focus(); };\n"
     "  const closeLb = () => { lb.classList.remove('open'); lbImg.src = ''; };\n"
     "  document.querySelectorAll('img[data-zoom]').forEach((img) => img.addEventListener('click', () => openLb(img.src, img.alt)));\n"
     "  document.querySelectorAll('[data-zoom-src]').forEach((btn) => btn.addEventListener('click', () => openLb(btn.getAttribute('data-zoom-src'), btn.getAttribute('data-zoom-alt'))));\n"
     "  lbClose.addEventListener('click', closeLb);\n"
     "  lb.addEventListener('click', (e) => { if (e.target === lb) closeLb(); });\n"
     "  document.addEventListener('keydown', (e) => { if (e.key === 'Escape' && lb.classList.contains('open')) closeLb(); });\n"
     "})();\n"
     "</script>\n"
     "</body>\n"
     "</html>\n")))

(defn- copy-archive! [archive-dir staging]
  (let [info (atom {:spec-v2? false :eval [] :replay []})]
    (when archive-dir
      (let [arch (fs/canonicalize archive-dir)
            nojekyll (fs/path arch ".nojekyll")
            legacy-spec (or (when (fs/regular-file? (fs/path arch "spec-v2.html"))
                              (fs/path arch "spec-v2.html"))
                            (when (fs/regular-file? (fs/path arch "index.html"))
                              (fs/path arch "index.html")))]
        (when (fs/regular-file? nojekyll)
          (fs/copy nojekyll (fs/path staging ".nojekyll") {:replace-existing true}))
        (when legacy-spec
          (let [raw (slurp (str legacy-spec))
                injected (if (str/includes? raw "href=\"index.html\"")
                           raw
                           (str/replace-first
                            raw
                            "<nav aria-label=\"Pages\" class=\"site\">"
                            "<nav aria-label=\"Pages\" class=\"site\"><span class=\"grp\"><span class=\"lbl\">Site</span><a href=\"index.html\">Overview &amp; Plugins</a></span>"))]
            (spit (str (fs/path staging "spec-v2.html")) injected)
            (swap! info assoc :spec-v2? true)))
        (doseq [[k dir-name] [[:eval "eval"] [:replay "replay"]]]
          (let [src-sub (fs/path arch dir-name)]
            (when (fs/directory? src-sub)
              (fs/copy-tree src-sub (fs/path staging dir-name) {:replace-existing true})
              (let [entries (->> (fs/list-dir (fs/path staging dir-name))
                                 (filter #(str/ends-with? (fs/file-name %) ".html"))
                                 (sort-by fs/file-name)
                                 (mapv extract-html-meta))]
                (swap! info assoc k entries)))))))
    @info))

(defn- write-manifest! [staging git-sha feature-stats plugins diagrams guides]
  (let [files (->> (fs/glob staging "**")
                   (filter fs/regular-file?)
                   (map (fn [p]
                          (let [rel (str (fs/relativize staging p))]
                            {:path rel :bytes (fs/size p) :sha256 (sha256-file p)})))
                   (sort-by :path)
                   vec)
        manifest {:schema "loyly.docs-site.manifest.v1"
                  :provenance {:git_sha git-sha
                               :core_scenario_count (:scenario-count feature-stats)
                               :legacy_oracle_scenario_count (:legacy-count feature-stats)
                               :plugin_ids (mapv :id plugins)
                               :diagram_count (count diagrams)
                               :guide_count (count guides)}
                  :files files}]
    (spit (str (fs/path staging "build-manifest.json"))
          (str (json/generate-string manifest {:pretty true}) "\n"))))

(defn -main [& argv]
  (try
    (let [{:keys [repo out archive-dir]} (parse-args argv)]
      (when (or (str/blank? repo) (str/blank? out))
        (binding [*out* *err*]
          (println "usage: bb generate.clj --repo <repo> --out <out-dir> [--archive-dir <gh-pages-dir>]"))
        (System/exit 2))
      (let [repo-path (fs/canonicalize repo)
            legacy-path (require-file! repo-path "harness/spec.feature")
            cycle-paths [(require-file! repo-path "harness/specs/cycle.spec.feature")
                         (require-file! repo-path "harness/project/loyly/cycle.spec.feature")]
            feature-stats (parse-feature-stats cycle-paths legacy-path)
            plugins (load-plugins repo-path)
            diagrams (load-diagrams repo-path)
            guides (load-guides repo-path)
            tokens (load-tokens repo-path)
            affordances (load-affordances repo-path)
            git-sha (git-short-sha repo-path)
            staging (fs/create-temp-dir {:prefix "loyly-docs-site-build-"})]
        (try
          (fs/create-dirs (fs/path staging "diagrams"))
          (fs/create-dirs (fs/path staging "guides"))
          (when-not (fs/exists? (fs/path staging ".nojekyll"))
            (spit (str (fs/path staging ".nojekyll")) ""))
          (doseq [{:keys [file path]} diagrams]
            (fs/copy path (fs/path staging "diagrams" file) {:replace-existing true}))
          (doseq [{:keys [file path]} guides]
            (fs/copy path (fs/path staging "guides" file) {:replace-existing true}))
          (let [archives (copy-archive! archive-dir staging)
                index-html (render-index {:git-sha git-sha
                                          :feature-stats feature-stats
                                          :plugins plugins
                                          :diagrams diagrams
                                          :guides guides
                                          :archives archives
                                          :tokens tokens
                                          :affordances affordances})]
            (spit (str (fs/path staging "index.html")) index-html)
            (write-manifest! staging git-sha feature-stats plugins diagrams guides)
            (fs/create-dirs out)
            (fs/copy-tree staging out {:replace-existing true})
            (println (format "Generated docs-site in %s (%d plugins, %d core scenarios, %d diagrams, %d guides, sha=%s)"
                             out (count plugins) (:scenario-count feature-stats)
                             (count diagrams) (count guides) git-sha)))
          (finally
            (fs/delete-tree staging)))))
    (catch Throwable t
      (binding [*out* *err*]
        (println "ERROR:" (.getMessage t)))
      (System/exit 1))))

(apply -main *command-line-args*)
