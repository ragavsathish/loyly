#!/usr/bin/env bb
;; Greenfield, spec-driven 7-page static documentation site generator for Löyly
;; with interactive Oracle Cycle Replay & Cross-Generation Diff UX and From-Prototype chapter.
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

(defn- esc-json-script [s]
  (str/replace s "</" "<\\/"))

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

(defn- load-cycles [repo]
  (let [dir (fs/path repo "harness/cycles")]
    (when-not (fs/directory? dir)
      (throw (ex-info "missing required source: harness/cycles" {})))
    (let [cycle-dirs (->> (fs/list-dir dir)
                          (filter fs/directory?)
                          (filter #(fs/regular-file? (fs/path % "scores.json")))
                          (sort-by fs/file-name))]
      (when (empty? cycle-dirs)
        (throw (ex-info "missing required source: harness/cycles/*/scores.json" {})))
      (mapv (fn [d]
              (let [cid (fs/file-name d)
                    scores (json/parse-string (slurp (str (fs/path d "scores.json"))) true)
                    oci-path (fs/path d "oci.json")
                    oci (when (fs/regular-file? oci-path)
                          (json/parse-string (slurp (str oci-path)) true))
                    items (mapv (fn [it]
                                  {:id (:id it)
                                   :name (:name it)
                                   :rule (:rule it)
                                   :source (:source it)
                                   :verdict (:verdict it)
                                   :evidence (or (:evidence it) "")})
                                (:items scores))
                    passed (count (filter #(= "pass" (:verdict %)) items))
                    failed (- (count items) passed)]
                {:cycle cid
                 :slice (or (:slice oci) (if (<= (count items) 11) "01-booking-core" "02-slot-lifecycle"))
                 :total (count items)
                 :passed passed
                 :failed failed
                 :score (or (:score oci) (str passed "/" (count items)))
                 :panel_outcome (or (:panel_outcome oci) "recorded")
                 :image (or (:image oci) "")
                 :pushed (boolean (:pushed oci))
                 :source_commit (when-let [c (:source_commit oci)] (subs c 0 (min 7 (count c))))
                 :candidate_sha256 (when-let [c (:candidate_sha256 oci)] (subs c 0 (min 12 (count c))))
                 :has_provenance (boolean (:provenance_manifest_digest oci))
                 :has_infra_state (boolean (:infra_state_manifest_digest oci))
                 :items items}))
            cycle-dirs))))

(defn- all-cycle-items [cycles]
  (let [by-id (reduce (fn [acc c]
                        (reduce (fn [m it]
                                  (if (contains? m (:id it))
                                    m
                                    (assoc m (:id it) {:id (:id it) :name (:name it) :rule (:rule it) :source (:source it)})))
                                acc (:items c)))
                      {} cycles)]
    (vec (sort-by :id (vals by-id)))))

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
     ".page { max-width: 1080px; margin: 0 auto; padding: 56px 24px 96px; display: grid; grid-template-columns: minmax(0, 1fr); gap: 56px; }\n"
     ".page * { min-width: 0; }\n"
     ".eyebrow { font-family: var(--mono); font-size: 11.5px; letter-spacing: 0.13em; text-transform: uppercase; color: var(--faint); font-weight: 500; }\n"
     "h1 { font-family: var(--display); font-weight: 700; font-size: clamp(34px, 5vw, 52px); line-height: 1.06; letter-spacing: -0.025em; margin: 10px 0 0; text-wrap: balance; }\n"
     "h2 { font-family: var(--display); font-weight: 600; font-size: clamp(23px, 2.8vw, 30px); line-height: 1.18; letter-spacing: -0.015em; margin: 0; }\n"
     "h3 { font-family: var(--display); font-weight: 600; font-size: 18px; line-height: 1.25; margin: 0; }\n"
     "p { margin: 0; max-width: 66ch; }\n"
     ".standfirst { max-width: 62ch; color: var(--muted); font-size: 19px; line-height: 1.55; margin-top: 18px; }\n"
     ".actions { display: flex; flex-wrap: wrap; gap: 10px 12px; margin-top: 26px; }\n"
     ".btn { display: inline-flex; align-items: center; gap: 8px; font-family: var(--display); font-weight: 600; font-size: 14.5px; padding: 10px 18px; border-radius: 6px; text-decoration: none; border: 1px solid var(--rule-hi); background: var(--surface); color: var(--ink); cursor: pointer; }\n"
     ".btn:hover { border-color: var(--accent); color: var(--accent); }\n"
     ".btn.primary { background: var(--accent); color: var(--accent-ink); border-color: var(--accent); }\n"
     ".btn.primary:hover { color: var(--accent-ink); opacity: 0.92; }\n"
     ".section { display: grid; grid-template-columns: minmax(0, 1fr); gap: 22px; padding-top: 40px; border-top: 1px solid var(--rule); }\n"
     ".section.first { border-top: 0; padding-top: 0; }\n"
     ".section-head { display: grid; gap: 8px; }\n"
     ".section-head p { color: var(--muted); font-size: 16px; }\n"
     ".two { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 28px; align-items: start; }\n"
     ".three { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 18px; }\n"
     ".four { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 14px; }\n"
     ".grid-2 { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 18px; }\n"
     "@media (max-width: 820px) { .two, .three, .four, .grid-2 { grid-template-columns: minmax(0, 1fr); } }\n"
     ".card { background: var(--surface); border: 1px solid var(--rule); border-radius: 8px; padding: 22px 24px; display: grid; gap: 10px; align-content: start; }\n"
     ".card p { font-size: 15.5px; color: var(--muted); }\n"
     ".card-link { text-decoration: none; color: inherit; transition: border-color 0.14s ease; }\n"
     ".card-link:hover { border-color: var(--accent); }\n"
     ".card-link .go { font-family: var(--display); font-size: 14px; font-weight: 600; color: var(--accent); margin-top: 4px; }\n"
     ".card-accent { border-top: 3px solid var(--accent); }\n"
     ".card-warm { border-top: 3px solid var(--warm); }\n"
     ".card-meta { font-family: var(--mono); font-size: 12px; color: var(--faint); overflow-wrap: anywhere; }\n"
     ".story-box { background: var(--surface); border: 1px solid var(--rule); border-left: 3px solid var(--warm); border-radius: 0 8px 8px 0; padding: 24px 28px; display: grid; gap: 14px; }\n"
     ".story-box p { font-size: 16.5px; max-width: 64ch; }\n"
     ".layers { list-style: none; margin: 0; padding: 0; display: grid; gap: 10px; }\n"
     ".layers li { display: grid; grid-template-columns: 150px minmax(0, 1fr); gap: 14px; align-items: baseline; background: var(--surface); border: 1px solid var(--rule); border-radius: 6px; padding: 12px 16px; }\n"
     ".layers .l-name { font-family: var(--mono); font-size: 11.5px; font-weight: 500; letter-spacing: 0.08em; text-transform: uppercase; color: var(--accent); }\n"
     ".layers .l-desc { font-size: 15.5px; color: var(--ink); }\n"
     "@media (max-width: 620px) { .layers li { grid-template-columns: minmax(0, 1fr); gap: 4px; } }\n"
     ".plate { background: var(--surface); border: 1px solid var(--rule); border-radius: 10px; overflow: hidden; margin: 0; display: grid; grid-template-columns: minmax(0, 1fr); }\n"
     ".plate-bar { padding: 12px 18px; border-bottom: 1px solid var(--rule); display: flex; flex-wrap: wrap; gap: 10px 16px; align-items: center; justify-content: space-between; }\n"
     ".plate-title { font-family: var(--display); font-size: 14.5px; font-weight: 600; color: var(--ink); }\n"
     ".plate-canvas { background: var(--canvas); padding: 20px; display: grid; place-items: center; }\n"
     ".plate-canvas img { display: block; width: 100%; height: auto; max-height: 620px; object-fit: contain; cursor: zoom-in; }\n"
     ".plate-cap { padding: 12px 18px; border-top: 1px solid var(--rule); font-size: 14px; color: var(--muted); display: flex; flex-wrap: wrap; gap: 8px 16px; justify-content: space-between; align-items: center; }\n"
     ".tabs { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; }\n"
     ".tab { font-family: var(--display); font-size: 13.5px; font-weight: 500; padding: 6px 13px; border-radius: 6px; border: 1px solid var(--rule); background: var(--ground); color: var(--muted); cursor: pointer; }\n"
     ".tab:hover { border-color: var(--accent); color: var(--ink); }\n"
     ".tab[aria-selected=\"true\"], .tab[aria-pressed=\"true\"] { background: var(--accent); color: var(--accent-ink); border-color: var(--accent); font-weight: 600; }\n"
     "[data-panel][hidden] { display: none; }\n"
     ".table-wrap { background: var(--surface); border: 1px solid var(--rule); border-radius: 8px; overflow-x: auto; }\n"
     "table { width: 100%; border-collapse: collapse; font-size: 15px; }\n"
     "th, td { text-align: left; padding: 12px 14px; border-bottom: 1px solid var(--rule); vertical-align: top; }\n"
     "tr:last-child td { border-bottom: 0; }\n"
     "th { font-family: var(--mono); font-size: 11px; font-weight: 500; letter-spacing: 0.08em; text-transform: uppercase; color: var(--faint); background: var(--ground); }\n"
     ".stages { list-style: none; margin: 0; padding: 0; display: grid; grid-template-columns: repeat(5, minmax(0, 1fr)); gap: 12px; }\n"
     "@media (max-width: 920px) { .stages { grid-template-columns: repeat(2, minmax(0, 1fr)); } }\n"
     "@media (max-width: 560px) { .stages { grid-template-columns: minmax(0, 1fr); } }\n"
     ".stages li { background: var(--surface); border: 1px solid var(--rule); border-radius: 8px; padding: 16px; display: grid; gap: 6px; align-content: start; }\n"
     ".stages .step-n { font-family: var(--mono); font-size: 11px; color: var(--accent); font-weight: 500; }\n"
     ".stages p { font-size: 14px; color: var(--muted); line-height: 1.5; }\n"
     ".status-note { font-family: var(--mono); font-size: 12px; color: var(--faint); }\n"
     "/* Oracle Cycle Replay UX */\n"
     ".replay-shell { background: var(--surface); border: 1px solid var(--rule); border-radius: 10px; padding: 20px 22px; display: grid; gap: 18px; }\n"
     ".replay-controls { display: flex; flex-wrap: wrap; gap: 10px 14px; align-items: center; justify-content: space-between; }\n"
     ".gen-strip { display: grid; grid-template-columns: repeat(auto-fit, minmax(76px, 1fr)); gap: 8px; }\n"
     ".gen-btn { background: var(--ground); border: 1px solid var(--rule); border-radius: 7px; padding: 10px 8px; display: grid; gap: 5px; justify-items: center; cursor: pointer; color: var(--ink); font-family: var(--display); }\n"
     ".gen-btn:hover { border-color: var(--accent); }\n"
     ".gen-btn[aria-pressed=\"true\"] { background: var(--accent-wash); border-color: var(--accent); box-shadow: inset 0 0 0 1px var(--accent); }\n"
     ".gen-btn.has-fail { border-bottom: 3px solid var(--warm); }\n"
     ".gen-id { font-family: var(--mono); font-size: 12px; font-weight: 500; color: var(--muted); }\n"
     ".gen-score { font-size: 15px; font-weight: 700; font-variant-numeric: tabular-nums; }\n"
     ".gen-bar { width: 100%; height: 5px; background: var(--sunken); border-radius: 3px; overflow: hidden; }\n"
     ".gen-bar i { display: block; height: 100%; background: var(--accent); }\n"
     ".gen-btn.has-fail .gen-bar i { background: var(--warm); }\n"
     ".stat-box { background: var(--ground); border: 1px solid var(--rule); border-radius: 7px; padding: 14px 16px; display: grid; gap: 3px; }\n"
     ".stat-val { font-family: var(--display); font-size: 22px; font-weight: 700; font-variant-numeric: tabular-nums; color: var(--ink); }\n"
     ".stat-val.ok { color: var(--accent); }\n"
     ".stat-val.warn { color: var(--warm); }\n"
     ".delta-banner { background: var(--accent-wash); border: 1px solid var(--rule); border-left: 3px solid var(--accent); border-radius: 0 7px 7px 0; padding: 12px 16px; font-size: 14.5px; color: var(--ink); }\n"
     ".delta-banner.warn { background: var(--warm-wash); border-left-color: var(--warm); }\n"
     ".v-pill { display: inline-block; font-family: var(--mono); font-size: 11px; font-weight: 500; padding: 2px 8px; border-radius: 999px; text-transform: uppercase; letter-spacing: 0.04em; }\n"
     ".v-pill.pass { background: var(--accent-wash); color: var(--accent); }\n"
     ".v-pill.fail { background: var(--warm-wash); color: var(--warm); }\n"
     ".v-pill.none { background: var(--sunken); color: var(--faint); }\n"
     ".ev-detail { margin-top: 6px; padding: 10px 12px; background: var(--ground); border: 1px solid var(--rule); border-radius: 6px; font-family: var(--mono); font-size: 12.5px; line-height: 1.5; color: var(--ink); overflow-wrap: anywhere; }\n"
     ".item-summary { cursor: pointer; font-weight: 600; font-family: var(--display); font-size: 15px; }\n"
     ".item-row.highlight { background: var(--accent-wash); }\n"
     "/* Stability matrix */\n"
     ".matrix-table th, .matrix-table td { padding: 7px 8px; font-size: 13px; text-align: center; }\n"
     ".matrix-table th:first-child, .matrix-table td:first-child { text-align: left; font-family: var(--mono); font-size: 12px; white-space: nowrap; }\n"
     ".matrix-table th:nth-child(2), .matrix-table td:nth-child(2) { text-align: left; min-width: 240px; }\n"
     ".m-cell { width: 28px; height: 24px; border-radius: 4px; border: 1px solid transparent; font-family: var(--mono); font-size: 12px; font-weight: 600; cursor: pointer; display: inline-grid; place-items: center; }\n"
     ".m-cell.pass { background: var(--accent-wash); color: var(--accent); }\n"
     ".m-cell.fail { background: var(--warm-wash); color: var(--warm); border-color: var(--warm); }\n"
     ".m-cell.none { background: var(--sunken); color: var(--faint); cursor: default; }\n"
     ".m-cell:not(.none):hover { border-color: var(--ink); }\n"
     "/* Diff controls */\n"
     ".diff-bar { display: flex; flex-wrap: wrap; gap: 12px 16px; align-items: center; background: var(--surface); border: 1px solid var(--rule); border-radius: 8px; padding: 14px 18px; }\n"
     ".diff-bar label { font-family: var(--mono); font-size: 12px; color: var(--muted); display: inline-flex; gap: 8px; align-items: center; }\n"
     ".diff-bar select { font-family: var(--mono); font-size: 13px; padding: 6px 10px; border-radius: 5px; border: 1px solid var(--rule-hi); background: var(--ground); color: var(--ink); }\n"
     ".lightbox { position: fixed; inset: 0; z-index: 100; background: var(--scrim); display: none; place-items: center; padding: 24px; }\n"
     ".lightbox.open { display: grid; }\n"
     ".lightbox-inner { max-width: min(1400px, 96vw); max-height: 92vh; display: grid; gap: 12px; justify-items: center; }\n"
     ".lightbox img { max-width: 100%; max-height: 82vh; background: var(--canvas); border-radius: 8px; padding: 12px; }\n"
     ".lightbox-bar { width: 100%; display: flex; justify-content: space-between; align-items: center; gap: 12px; color: var(--canvas); font-family: var(--display); font-size: 14px; }\n"
     "/* Long-form prose chapter (from-prototype.html) */\n"
     ".prose { display: grid; gap: 18px; max-width: 78ch; }\n"
     ".prose h2 { margin-top: 22px; padding-top: 8px; }\n"
     ".prose p { max-width: 68ch; }\n"
     ".prose-callout { margin: 0; background: var(--surface); border: 1px solid var(--rule); border-left: 3px solid var(--accent); border-radius: 0 8px 8px 0; padding: 18px 22px; color: var(--muted); font-size: 16px; max-width: 68ch; }\n"
     ".prose-rule { border: 0; border-top: 1px solid var(--rule); margin: 10px 0; }\n"
     ".prose-list { margin: 0; padding-left: 22px; display: grid; gap: 10px; max-width: 66ch; }\n"
     ".prose-list li { padding-left: 4px; }\n"
     ".ascii-diagram { margin: 4px 0; background: var(--surface); border: 1px solid var(--rule); border-radius: 8px; padding: 18px 20px; overflow-x: auto; font-family: var(--mono); font-size: 13px; line-height: 1.55; color: var(--ink); }\n"
     ".ascii-diagram code { background: transparent; padding: 0; font-size: inherit; }\n"
     ".breadcrumb { display: flex; flex-wrap: wrap; gap: 8px 14px; align-items: center; font-family: var(--mono); font-size: 12px; color: var(--faint); margin-bottom: 10px; }\n"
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

  // Interactive Oracle Cycle Replay & Diff
  const dataEl = document.getElementById('cycles-data');
  if (dataEl) {
    const payload = JSON.parse(dataEl.textContent);
    const cycles = payload.cycles || [];
    const byId = new Map(cycles.map((c) => [c.cycle, c]));
    const esc = (s) => String(s ?? '').replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/\"/g, '&quot;');

    const params = new URLSearchParams(location.search);
    let activeIdx = Math.max(0, cycles.findIndex((c) => c.cycle === params.get('cycle')));
    if (!params.get('cycle')) activeIdx = Math.max(0, cycles.length - 1);
    let vFilter = 'all';
    let highlightItem = null;
    let timer = null;

    const genBtns = document.querySelectorAll('[data-cycle-btn]');
    const playBtn = document.getElementById('replay-play');
    const prevBtn = document.getElementById('replay-prev');
    const nextBtn = document.getElementById('replay-next');
    const vBtns = document.querySelectorAll('[data-vfilter]');
    const summaryEl = document.getElementById('cycle-summary');
    const deltaEl = document.getElementById('cycle-delta');
    const tbodyEl = document.getElementById('cycle-items-body');
    const statusEl = document.getElementById('replay-status');

    const diffStats = (prev, cur) => {
      if (!prev) return { fixed: [], regressed: [], added: cur.items.map((i) => i.id) };
      const pm = new Map(prev.items.map((i) => [i.id, i.verdict]));
      const fixed = [], regressed = [], added = [];
      cur.items.forEach((it) => {
        if (!pm.has(it.id)) added.push(it.id);
        else if (pm.get(it.id) !== 'pass' && it.verdict === 'pass') fixed.push(it.id);
        else if (pm.get(it.id) === 'pass' && it.verdict !== 'pass') regressed.push(it.id);
      });
      return { fixed, regressed, added };
    };

    const renderActive = () => {
      const cur = cycles[activeIdx];
      const prev = activeIdx > 0 ? cycles[activeIdx - 1] : null;
      const d = diffStats(prev, cur);
      const changedSet = new Set([...d.fixed, ...d.regressed, ...d.added]);

      genBtns.forEach((b) => b.setAttribute('aria-pressed', String(b.getAttribute('data-cycle-btn') === cur.cycle)));
      if (statusEl) statusEl.textContent = 'Showing generation ' + cur.cycle + ' (' + cur.score + ', ' + cur.slice + ').';

      if (summaryEl) {
        const scoreCls = cur.failed === 0 ? 'ok' : 'warn';
        const ociInfo = cur.image ? cur.image.split('/').pop() + (cur.pushed ? ' · pushed' : ' · local') : 'recorded';
        summaryEl.innerHTML =
          '<div class=\"stat-box\"><span class=\"eyebrow\">Generation ' + esc(cur.cycle) + '</span><span class=\"stat-val ' + scoreCls + '\">' + esc(cur.score) + '</span><span class=\"card-meta\">' + cur.passed + ' pass · ' + cur.failed + ' fail</span></div>' +
          '<div class=\"stat-box\"><span class=\"eyebrow\">Slice</span><span class=\"stat-val\" style=\"font-size:17px;\"><code>' + esc(cur.slice) + '</code></span><span class=\"card-meta\">Commit ' + esc(cur.source_commit || '—') + '</span></div>' +
          '<div class=\"stat-box\"><span class=\"eyebrow\">Panel Outcome</span><span class=\"stat-val\" style=\"font-size:17px;\">' + esc(cur.panel_outcome) + '</span><span class=\"card-meta\">' + (cur.has_provenance ? 'Provenance SQLite' : 'Core scores') + (cur.has_infra_state ? ' + Infra state' : '') + '</span></div>' +
          '<div class=\"stat-box\"><span class=\"eyebrow\">OCI Artifact</span><span class=\"stat-val\" style=\"font-size:16px;\"><code>' + esc(ociInfo) + '</code></span><span class=\"card-meta\">Candidate ' + esc(cur.candidate_sha256 || '—') + '</span></div>';
      }

      if (deltaEl) {
        const parts = [];
        if (!prev) parts.push('Baseline filed generation (' + cur.total + ' items).');
        else {
          if (d.fixed.length) parts.push('Fixed vs cycle ' + prev.cycle + ': ' + d.fixed.join(', '));
          if (d.regressed.length) parts.push('Regressed vs cycle ' + prev.cycle + ': ' + d.regressed.join(', '));
          if (d.added.length) parts.push('New slice items (+' + d.added.length + '): ' + d.added.slice(0, 4).join(', ') + (d.added.length > 4 ? '…' : ''));
          if (!parts.length) parts.push('No verdict changes vs cycle ' + prev.cycle + ' (' + cur.score + ' held steady).');
        }
        deltaEl.className = 'delta-banner' + (d.regressed.length || cur.failed > 0 ? ' warn' : '');
        deltaEl.textContent = parts.join(' · ');
      }

      if (tbodyEl) {
        const pm = prev ? new Map(prev.items.map((i) => [i.id, i.verdict])) : new Map();
        const rows = cur.items.filter((it) => {
          if (vFilter === 'fail') return it.verdict !== 'pass';
          if (vFilter === 'changed') return changedSet.has(it.id);
          return true;
        });
        if (!rows.length) {
          tbodyEl.innerHTML = '<tr><td colspan=\"3\" class=\"card-meta\">No items match this filter in generation ' + esc(cur.cycle) + '.</td></tr>';
        } else {
          tbodyEl.innerHTML = rows.map((it) => {
            const openAttr = (it.verdict !== 'pass' || it.id === highlightItem) ? ' open' : '';
            const hiCls = it.id === highlightItem ? ' item-row highlight' : ' item-row';
            const prevV = pm.get(it.id);
            const changeNote = prev && prevV && prevV !== it.verdict ? ' <span class=\"card-meta\">(was ' + esc(prevV) + ')</span>' : '';
            return '<tr class=\"' + hiCls + '\" data-item-row=\"' + esc(it.id) + '\">' +
              '<td><code>' + esc(it.id) + '</code></td>' +
              '<td><span class=\"v-pill ' + (it.verdict === 'pass' ? 'pass' : 'fail') + '\">' + esc(it.verdict) + '</span>' + changeNote + '</td>' +
              '<td><details' + openAttr + '><summary class=\"item-summary\">' + esc(it.name) + '</summary>' +
              '<div class=\"ev-detail\">' + esc(it.evidence) + '</div>' +
              '<div class=\"card-meta\" style=\"margin-top:6px;\">Rule: ' + esc(it.rule || '—') + ' · <code>' + esc(it.source || '') + '</code></div></details></td>' +
              '</tr>';
          }).join('');
        }
      }
    };

    const stopPlay = () => {
      if (timer) { clearInterval(timer); timer = null; }
      if (playBtn) playBtn.textContent = 'Play Replay';
    };

    genBtns.forEach((b) => b.addEventListener('click', () => {
      stopPlay();
      highlightItem = null;
      activeIdx = Math.max(0, cycles.findIndex((c) => c.cycle === b.getAttribute('data-cycle-btn')));
      renderActive();
    }));

    if (prevBtn) prevBtn.addEventListener('click', () => { stopPlay(); highlightItem = null; activeIdx = (activeIdx - 1 + cycles.length) % cycles.length; renderActive(); });
    if (nextBtn) nextBtn.addEventListener('click', () => { stopPlay(); highlightItem = null; activeIdx = (activeIdx + 1) % cycles.length; renderActive(); });
    if (playBtn) playBtn.addEventListener('click', () => {
      if (timer) { stopPlay(); return; }
      if (activeIdx >= cycles.length - 1) activeIdx = 0;
      renderActive();
      playBtn.textContent = 'Pause';
      timer = setInterval(() => {
        if (activeIdx >= cycles.length - 1) { stopPlay(); return; }
        activeIdx += 1;
        highlightItem = null;
        renderActive();
      }, 1500);
    });

    vBtns.forEach((b) => b.addEventListener('click', () => {
      vFilter = b.getAttribute('data-vfilter');
      vBtns.forEach((x) => x.setAttribute('aria-pressed', String(x === b)));
      renderActive();
    }));

    document.querySelectorAll('[data-jump-cycle]').forEach((cell) => {
      cell.addEventListener('click', () => {
        stopPlay();
        const cid = cell.getAttribute('data-jump-cycle');
        const iid = cell.getAttribute('data-jump-item');
        activeIdx = Math.max(0, cycles.findIndex((c) => c.cycle === cid));
        vFilter = 'all';
        vBtns.forEach((x) => x.setAttribute('aria-pressed', String(x.getAttribute('data-vfilter') === 'all')));
        highlightItem = iid;
        renderActive();
        const row = document.querySelector('[data-item-row=\"' + iid + '\"]');
        if (row) row.scrollIntoView({ behavior: 'smooth', block: 'center' });
      });
    });

    // Side-by-side generation diff
    const fromSel = document.getElementById('diff-from');
    const toSel = document.getElementById('diff-to');
    const diffBody = document.getElementById('diff-body');
    const diffStatus = document.getElementById('diff-status');
    const renderDiff = () => {
      if (!fromSel || !toSel || !diffBody) return;
      const a = byId.get(fromSel.value);
      const b = byId.get(toSel.value);
      if (!a || !b) return;
      const am = new Map(a.items.map((i) => [i.id, i]));
      const bm = new Map(b.items.map((i) => [i.id, i]));
      const ids = Array.from(new Set([...am.keys(), ...bm.keys()])).sort();
      const changed = ids.filter((id) => {
        const ia = am.get(id), ib = bm.get(id);
        return !ia || !ib || ia.verdict !== ib.verdict;
      });
      if (diffStatus) diffStatus.textContent = 'Comparing generation ' + a.cycle + ' (' + a.score + ') to ' + b.cycle + ' (' + b.score + ') — ' + changed.length + ' verdict change(s).';
      if (!changed.length) {
        diffBody.innerHTML = '<tr><td colspan=\"3\" class=\"card-meta\">Identical item verdicts between generation ' + esc(a.cycle) + ' and generation ' + esc(b.cycle) + '.</td></tr>';
      } else {
        diffBody.innerHTML = changed.map((id) => {
          const ia = am.get(id), ib = bm.get(id);
          const name = (ib || ia).name;
          const cell = (it) => it
            ? '<span class=\"v-pill ' + (it.verdict === 'pass' ? 'pass' : 'fail') + '\">' + esc(it.verdict) + '</span><div class=\"ev-detail\">' + esc(it.evidence) + '</div>'
            : '<span class=\"v-pill none\">not in slice</span>';
          return '<tr><td><code>' + esc(id) + '</code><div class=\"card-meta\" style=\"margin-top:4px;\">' + esc(name) + '</div></td><td>' + cell(ia) + '</td><td>' + cell(ib) + '</td></tr>';
        }).join('');
      }
    };
    if (fromSel && toSel) {
      if (params.get('from') && byId.has(params.get('from'))) fromSel.value = params.get('from');
      if (params.get('to') && byId.has(params.get('to'))) toSel.value = params.get('to');
      fromSel.addEventListener('change', renderDiff);
      toSel.addEventListener('change', renderDiff);
      renderDiff();
    }
    renderActive();
  }
})();\n")

(def ^:private NAV-ITEMS
  [["index.html" "Overview"]
   ["cycles.html" "Cycles"]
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
   "    <span><a href=\"cycles.html\">Oracle Cycles</a> · <a href=\"from-prototype.html\">From Prototype</a> · <a href=\"plugins.html\">Core &amp; Plugins</a> · <a href=\"build-manifest.json\">Provenance</a></span>\n"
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

(defn- page-index [{:keys [core-count plugin-count cycles]}]
  (let [latest (last cycles)]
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
      "        <a class=\"btn primary\" href=\"cycles.html\">Replay " (count cycles) " Oracle Cycles →</a>\n"
      "        <a class=\"btn\" href=\"adopt.html\">Adopt À La Carte</a>\n"
      "        <a class=\"btn\" href=\"architecture.html\">Architecture</a>\n"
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
      "          <li><span class=\"l-name\">03 · Slice Specs</span><span class=\"l-desc\">Executable Gherkin scenarios, stack-free Allium 3 models, DTCG tokens &amp; UX affordances.</span></li>\n"
      "          <li><span class=\"l-name\">04 · Clean-Room</span><span class=\"l-desc\">Fresh builder generates disposable <code>impl/</code> (" (count cycles) " filed generations, latest " (esc (:score latest)) ").</span></li>\n"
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
      "      <h2>Explore by role or question.</h2>\n"
      "    </div>\n"
      "    <div class=\"grid-2\">\n"
      "      <a class=\"card card-link card-warm\" href=\"cycles.html\">\n"
      "        <h3>Oracle Cycles (" (count cycles) " Generations)</h3>\n"
      "        <p>Step through filed clean-room generations (" (esc (:cycle (first cycles))) "–" (esc (:cycle latest)) "), inspect verbatim grader evidence, and diff any two generations side by side.</p>\n"
      "        <span class=\"go\">Launch cycle replay →</span>\n"
      "      </a>\n"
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
      "    </div>\n"
      "  </section>"))))

(defn- page-cycles [{:keys [cycles cycle-items cycles-json]}]
  (let [total-verdicts (reduce + 0 (map :total cycles))
        latest (last cycles)
        prev (when (> (count cycles) 1) (nth cycles (- (count cycles) 2)))
        by-cycle-item (into {}
                            (for [c cycles]
                              [(:cycle c) (into {} (for [it (:items c)] [(:id it) (:verdict it)]))]))]
    (layout
     "cycles.html"
     "Oracle Cycles — Cross-Generation Replay — Löyly"
     (str
      "  <section class=\"section first\">\n"
      "    <div>\n"
      "      <div class=\"eyebrow\">Clean-Room Generations · Derived From harness/cycles/</div>\n"
      "      <h1>Oracle Cycles</h1>\n"
      "      <p class=\"standfirst\">Replay " (count cycles) " filed clean-room generations (" (esc (:cycle (first cycles))) " through " (esc (:cycle latest)) ", " total-verdicts " verdicts). Inspect every requirement's verbatim grader evidence, see what carried across rebuilds, and diff any two generations side by side.</p>\n"
      "    </div>\n"
      "  </section>\n\n"
      "  <section class=\"section\">\n"
      "    <div class=\"replay-shell\">\n"
      "      <div class=\"replay-controls\">\n"
      "        <div class=\"tabs\" role=\"group\" aria-label=\"Generation replay controls\" data-tool=\"replayCycle\">\n"
      "          <button type=\"button\" class=\"btn\" id=\"replay-prev\">← Prev</button>\n"
      "          <button type=\"button\" class=\"btn primary\" id=\"replay-play\">Play Replay</button>\n"
      "          <button type=\"button\" class=\"btn\" id=\"replay-next\">Next →</button>\n"
      "        </div>\n"
      "        <span class=\"status-note\" role=\"status\" id=\"replay-status\">Showing generation " (esc (:cycle latest)) " (" (esc (:score latest)) ", " (esc (:slice latest)) ").</span>\n"
      "      </div>\n"
      "      <div class=\"gen-strip\" role=\"group\" aria-label=\"Select generation\">\n"
      (str/join "\n"
                (for [c cycles
                      :let [pct (if (pos? (:total c)) (int (Math/round (* 100.0 (/ (:passed c) (:total c))))) 0)
                            fail-cls (if (pos? (:failed c)) " has-fail" "")
                            pressed (if (= (:cycle c) (:cycle latest)) "true" "false")]]
                  (str "        <button type=\"button\" class=\"gen-btn" fail-cls "\" data-cycle-btn=\"" (esc (:cycle c)) "\" aria-pressed=\"" pressed "\">"
                       "<span class=\"gen-id\">Cycle " (esc (:cycle c)) "</span>"
                       "<span class=\"gen-score\">" (esc (:score c)) "</span>"
                       "<span class=\"gen-bar\"><i style=\"width:" pct "%\"></i></span>"
                       "</button>")))
      "\n      </div>\n"
      "      <div class=\"four\" id=\"cycle-summary\"></div>\n"
      "      <div class=\"delta-banner\" id=\"cycle-delta\"></div>\n"
      "      <div class=\"tabs\" role=\"group\" aria-label=\"Verdict filter\">\n"
      "        <button type=\"button\" class=\"tab\" data-vfilter=\"all\" aria-pressed=\"true\">All items</button>\n"
      "        <button type=\"button\" class=\"tab\" data-vfilter=\"fail\" aria-pressed=\"false\">Failed only</button>\n"
      "        <button type=\"button\" class=\"tab\" data-vfilter=\"changed\" aria-pressed=\"false\">Changed vs previous</button>\n"
      "      </div>\n"
      "      <div class=\"table-wrap\">\n"
      "        <table>\n"
      "          <thead><tr><th style=\"width:92px;\">Item</th><th style=\"width:130px;\">Verdict</th><th>Requirement &amp; Grader Evidence (click to expand)</th></tr></thead>\n"
      "          <tbody id=\"cycle-items-body\">\n"
      (str/join "\n"
                (for [it (:items latest)]
                  (str "            <tr class=\"item-row\" data-item-row=\"" (esc (:id it)) "\"><td><code>" (esc (:id it)) "</code></td><td><span class=\"v-pill " (if (= "pass" (:verdict it)) "pass" "fail") "\">" (esc (:verdict it)) "</span></td><td><details><summary class=\"item-summary\">" (esc (:name it)) "</summary><div class=\"ev-detail\">" (esc (:evidence it)) "</div></details></td></tr>")))
      "\n          </tbody>\n"
      "        </table>\n"
      "      </div>\n"
      "    </div>\n"
      "  </section>\n\n"
      "  <section class=\"section\">\n"
      "    <div class=\"section-head\">\n"
      "      <div class=\"eyebrow\">Cross-Generation Stability</div>\n"
      "      <h2>Every requirement across all " (count cycles) " generations.</h2>\n"
      "      <p>Click any cell to jump directly to that generation and expand the grader's evidence for that requirement.</p>\n"
      "    </div>\n"
      "    <div class=\"table-wrap\">\n"
      "      <table class=\"matrix-table\" id=\"cycle-matrix\">\n"
      "        <thead><tr><th>Item</th><th>Scenario</th>"
      (str/join "" (for [c cycles] (str "<th>" (esc (:cycle c)) "</th>")))
      "<th>Rate</th></tr></thead>\n"
      "        <tbody>\n"
      (str/join "\n"
                (for [{:keys [id name]} cycle-items
                      :let [verdicts (keep #(get-in by-cycle-item [(:cycle %) id]) cycles)
                            p-cnt (count (filter #(= "pass" %) verdicts))
                            t-cnt (count verdicts)]]
                  (str "          <tr><td><code>" (esc id) "</code></td><td>" (esc name) "</td>"
                       (str/join ""
                                 (for [c cycles
                                       :let [v (get-in by-cycle-item [(:cycle c) id])]]
                                   (if v
                                     (str "<td><button type=\"button\" class=\"m-cell " (if (= "pass" v) "pass" "fail") "\" data-jump-cycle=\"" (esc (:cycle c)) "\" data-jump-item=\"" (esc id) "\" title=\"Cycle " (esc (:cycle c)) " · " (esc id) ": " (esc v) "\">" (if (= "pass" v) "✓" "×") "</button></td>")
                                     "<td><span class=\"m-cell none\" title=\"Not yet in slice\">·</span></td>")))
                       "<td><code>" p-cnt "/" t-cnt "</code></td></tr>")))
      "\n        </tbody>\n"
      "      </table>\n"
      "    </div>\n"
      "  </section>\n\n"
      "  <section class=\"section\" id=\"cycle-diff\">\n"
      "    <div class=\"section-head\">\n"
      "      <div class=\"eyebrow\">Side-by-Side Comparison</div>\n"
      "      <h2>Compare any two generations.</h2>\n"
      "      <p>Inspect exactly which requirements changed verdict and compare their verbatim evidence side by side.</p>\n"
      "    </div>\n"
      "    <div class=\"diff-bar\" data-tool=\"compareCycles\">\n"
      "      <label>Baseline <select id=\"diff-from\" aria-label=\"Baseline generation\">"
      (str/join "" (for [c cycles] (str "<option value=\"" (esc (:cycle c)) "\"" (when (= (:cycle c) (:cycle (or prev (first cycles)))) " selected") ">Cycle " (esc (:cycle c)) " (" (esc (:score c)) ")</option>")))
      "</select></label>\n"
      "      <label>Target <select id=\"diff-to\" aria-label=\"Target generation\">"
      (str/join "" (for [c cycles] (str "<option value=\"" (esc (:cycle c)) "\"" (when (= (:cycle c) (:cycle latest)) " selected") ">Cycle " (esc (:cycle c)) " (" (esc (:score c)) ")</option>")))
      "</select></label>\n"
      "      <span class=\"status-note\" role=\"status\" id=\"diff-status\"></span>\n"
      "    </div>\n"
      "    <div class=\"table-wrap\">\n"
      "      <table>\n"
      "        <thead><tr><th style=\"width:24%;\">Item</th><th style=\"width:38%;\">Baseline Evidence</th><th style=\"width:38%;\">Target Evidence</th></tr></thead>\n"
      "        <tbody id=\"diff-body\"></tbody>\n"
      "      </table>\n"
      "    </div>\n"
      "    <p class=\"card-meta\">Raw structured dataset: <a href=\"data/cycles.json\">data/cycles.json</a></p>\n"
      "  </section>\n"
      "  <script id=\"cycles-data\" type=\"application/json\">" (esc-json-script cycles-json) "</script>"))))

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
    "    <a class=\"card card-link card-warm\" href=\"from-prototype.html\">\n"
    "      <div class=\"eyebrow\">Already Have a Running Prototype?</div>\n"
    "      <h3>From prototype: the prototype as the oracle</h3>\n"
    "      <p>Use an existing vibe-coded demo or legacy script as read-only evidence — reproduce stored runs first, move findings into the spec before building, and judge every rebuild against neutral goldens.</p>\n"
    "      <span class=\"go\">Read the prototype-as-oracle chapter →</span>\n"
    "    </a>\n"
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
    "      <div class=\"eyebrow\">Four-Tier HCD &amp; Design Compiler · ISO 9241-210</div>\n"
    "      <h2>From human evidence to compiled design cuts and clean-room evaluation.</h2>\n"
    "      <p>Pairs Level 0 qualitative discovery and Level 1 stack-free Gherkin + Allium 3 specifications with an optional Level 2 Design Compiler that splits builder-safe design cuts (OpenAPI + Mermaid) from grader-only oracle truth (OTLP spans + Allure 3).</p>\n"
    "    </div>\n"
    "    <figure class=\"plate\">\n"
    "      <div class=\"plate-bar\">\n"
    "        <span class=\"plate-title\">Löyly Human-Centered Clean-Room Architecture (ISO 9241-210 + Design Compiler)</span>\n"
    "        <button type=\"button\" class=\"ghost-btn\" data-tool=\"inspectDiagram\" data-zoom-src=\"diagrams/three-level-spec-design-cycle.jpg\" data-zoom-alt=\"Löyly Human-Centered Clean-Room Architecture (ISO 9241-210 + Design Compiler)\">Full size</button>\n"
    "      </div>\n"
    "      <div class=\"plate-canvas\"><img src=\"diagrams/three-level-spec-design-cycle.jpg\" alt=\"Löyly Human-Centered Clean-Room Architecture (ISO 9241-210 + Design Compiler)\" loading=\"lazy\" data-zoom></div>\n"
    "      <figcaption class=\"plate-cap\"><span>See <code>plugins/design-compiler/</code> and <code>docs/research/2026-12-design-compiler-hcd-synthesis.md</code>.</span><a href=\"plugins.html\">Inspect Design Compiler plugin →</a></figcaption>\n"
    "    </figure>\n"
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
    "          <tr><td><strong>Slice Specifications</strong></td><td><code>docs/plan/</code></td><td>Stamped Gherkin scenarios, stack-free Allium 3 models, DTCG tokens, UX affordances, and decisions.</td></tr>\n"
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
    "    <a class=\"card card-link card-warm\" href=\"from-prototype.html\">\n"
    "      <div class=\"eyebrow\">New Chapter · Rendered Live From docs/wow/from-prototype.md</div>\n"
    "      <h3>From prototype: the prototype as the oracle</h3>\n"
    "      <p>Extends way-of-working.md §5: run a pinned prototype read-only beside the rebuild, reproduce stored runs before trusting verdicts, replay recorded AI replies, and separate evidence OCI images from cycle images.</p>\n"
    "      <span class=\"go\">Read chapter →</span>\n"
    "    </a>\n"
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
    "      <a class=\"card card-link card-warm\" href=\"from-prototype.html\"><h3>From Prototype (Oracle)</h3><p>Using an existing running prototype as read-only evidence alongside slice-by-slice rebuilds.</p><span class=\"go\">Read chapter →</span></a>\n"
    "    </div>\n"
    "  </section>")))

(defn- render-inline-plain [s]
  (let [parts (re-seq #"`[^`]+`|[^`]+" (str s))]
    (apply str
           (for [p parts]
             (if (and (str/starts-with? p "`") (str/ends-with? p "`") (>= (count p) 2))
               (str "<code>" (esc (subs p 1 (dec (count p)))) "</code>")
               (-> (esc p)
                   (str/replace #"\*\*([^*]+)\*\*" "<strong>$1</strong>")))))))

(defn- resolve-wow-href [href]
  (cond
    (or (str/starts-with? href "http://") (str/starts-with? href "https://")) href
    (re-find #"\.md(#|$)" href) (str "https://github.com/scope-impact/loyly/blob/master/docs/wow/" href)
    :else href))

(defn- render-inline [s]
  (let [matcher (re-matcher #"\[([^\]]+)\]\(([^)]+)\)" (str s))
        sb (StringBuilder.)]
    (loop [last-end 0]
      (if (.find matcher)
        (do
          (.append sb (render-inline-plain (subs s last-end (.start matcher))))
          (let [label (.group matcher 1)
                href (resolve-wow-href (.group matcher 2))
                ext? (or (str/starts-with? href "http://") (str/starts-with? href "https://"))]
            (.append sb (str "<a href=\"" (esc href) "\""
                             (when ext? " target=\"_blank\" rel=\"noreferrer\"")
                             ">" (render-inline-plain label) "</a>")))
          (recur (.end matcher)))
        (do
          (.append sb (render-inline-plain (subs s last-end)))
          (.toString sb))))))

(defn- parse-table-cells [line]
  (let [trimmed (str/trim line)
        inner (cond-> trimmed
                (str/starts-with? trimmed "|") (subs 1)
                (str/ends-with? trimmed "|") (#(subs % 0 (dec (count %)))))]
    (mapv str/trim (str/split inner #"\|" -1))))

(defn- render-markdown-blocks [md-text]
  (let [lines (vec (str/split-lines md-text))
        n (count lines)
        out (atom [])]
    (loop [i 0]
      (if (>= i n)
        (str/join "\n" @out)
        (let [line (nth lines i)
              trimmed (str/trim line)]
          (cond
            (str/blank? trimmed)
            (recur (inc i))

            (str/starts-with? trimmed "# ")
            (recur (inc i)) ;; H1 rendered in hero

            (= trimmed "---")
            (do (swap! out conj "<hr class=\"prose-rule\">")
                (recur (inc i)))

            (str/starts-with? trimmed "## ")
            (do (swap! out conj (str "<h2>" (render-inline (subs trimmed 3)) "</h2>"))
                (recur (inc i)))

            (str/starts-with? trimmed "```")
            (let [j (loop [k (inc i) acc []]
                      (if (or (>= k n) (str/starts-with? (str/trim (nth lines k)) "```"))
                        [k acc]
                        (recur (inc k) (conj acc (nth lines k)))))
                  [end-idx code-lines] j]
              (swap! out conj (str "<pre class=\"ascii-diagram\"><code>"
                                   (esc (str/join "\n" code-lines))
                                   "</code></pre>"))
              (recur (min n (inc end-idx))))

            (str/starts-with? trimmed ">")
            (let [[end-idx bq-lines]
                  (loop [k i acc []]
                    (if (and (< k n) (str/starts-with? (str/trim (nth lines k)) ">"))
                      (recur (inc k) (conj acc (str/trim (str/replace-first (str/trim (nth lines k)) #"^>\s?" ""))))
                      [k acc]))]
              (swap! out conj (str "<blockquote class=\"prose-callout\"><p>"
                                   (render-inline (str/join " " bq-lines))
                                   "</p></blockquote>"))
              (recur end-idx))

            (and (str/starts-with? trimmed "|")
                 (< (inc i) n)
                 (re-matches #"^\|[\s|:-]+\|$" (str/trim (nth lines (inc i)))))
            (let [header (parse-table-cells line)
                  [end-idx body-rows]
                  (loop [k (+ i 2) acc []]
                    (if (and (< k n) (str/starts-with? (str/trim (nth lines k)) "|"))
                      (recur (inc k) (conj acc (parse-table-cells (nth lines k))))
                      [k acc]))]
              (swap! out conj
                     (str "<div class=\"table-wrap\"><table><thead><tr>"
                          (apply str (for [h header] (str "<th>" (render-inline h) "</th>")))
                          "</tr></thead><tbody>"
                          (apply str (for [row body-rows]
                                       (str "<tr>" (apply str (for [cell row] (str "<td>" (render-inline cell) "</td>"))) "</tr>")))
                          "</tbody></table></div>"))
              (recur end-idx))

            (re-find #"^-\s+" line)
            (let [[end-idx items]
                  (loop [k i items []]
                    (if (>= k n)
                      [k items]
                      (let [l (nth lines k)]
                        (cond
                          (re-find #"^-\s+" l)
                          (recur (inc k) (conj items (str/replace-first l #"^-\s+" "")))
                          (and (seq items) (re-find #"^\s+\S" l))
                          (recur (inc k) (conj (pop items) (str (peek items) " " (str/trim l))))
                          :else [k items]))))]
              (swap! out conj
                     (str "<ul class=\"prose-list\">"
                          (apply str (for [it items] (str "<li>" (render-inline it) "</li>")))
                          "</ul>"))
              (recur end-idx))

            (re-find #"^\d+\.\s+" line)
            (let [[end-idx items]
                  (loop [k i items []]
                    (if (>= k n)
                      [k items]
                      (let [l (nth lines k)]
                        (cond
                          (re-find #"^\d+\.\s+" l)
                          (recur (inc k) (conj items (str/replace-first l #"^\d+\.\s+" "")))
                          (and (seq items) (re-find #"^\s+\S" l))
                          (recur (inc k) (conj (pop items) (str (peek items) " " (str/trim l))))
                          :else [k items]))))]
              (swap! out conj
                     (str "<ol class=\"prose-list\">"
                          (apply str (for [it items] (str "<li>" (render-inline it) "</li>")))
                          "</ol>"))
              (recur end-idx))

            :else
            (let [[end-idx para-lines]
                  (loop [k i acc []]
                    (if (>= k n)
                      [k acc]
                      (let [l (nth lines k)
                            t (str/trim l)]
                        (if (or (str/blank? t)
                                (= t "---")
                                (str/starts-with? t "#")
                                (str/starts-with? t "```")
                                (str/starts-with? t ">")
                                (str/starts-with? t "|")
                                (re-find #"^-\s+" l)
                                (re-find #"^\d+\.\s+" l))
                          [k acc]
                          (recur (inc k) (conj acc t))))))]
              (swap! out conj (str "<p>" (render-inline (str/join " " para-lines)) "</p>"))
              (recur end-idx))))))))

(defn- page-from-prototype [{:keys [from-prototype-md]}]
  (let [h1 (or (some-> (re-find #"(?m)^#\s+(.+)$" from-prototype-md) second str/trim)
               "From prototype: the prototype as the oracle")]
    (layout
     "method.html"
     (str h1 " — Löyly")
     (str
      "  <section class=\"section first\">\n"
      "    <div>\n"
      "      <div class=\"breadcrumb\"><a href=\"method.html\">← Method &amp; Guides</a><span>·</span><span>docs/wow/from-prototype.md</span></div>\n"
      "      <div class=\"eyebrow\">Way of Working · Prototype as Oracle</div>\n"
      "      <h1>" (esc h1) "</h1>\n"
      "      <div class=\"actions\">\n"
      "        <a class=\"btn primary\" href=\"cycles.html\">Replay Oracle Cycles →</a>\n"
      "        <a class=\"btn\" href=\"adopt.html\">Adopt À La Carte</a>\n"
      "      </div>\n"
      "    </div>\n"
      "  </section>\n\n"
      "  <section class=\"section\">\n"
      "    <article class=\"prose\">\n"
      (render-markdown-blocks from-prototype-md)
      "\n    </article>\n"
      "  </section>\n\n"
      "  <section class=\"section\">\n"
      "    <div class=\"story-box\">\n"
      "      <div class=\"eyebrow\">Dogfooded On This Site</div>\n"
      "      <h3>This documentation site is verified by its own prototype oracle.</h3>\n"
      "      <p>Before this page was built, a read-only neutral oracle driver (<code>plugins/docs-site/oracle/driver.clj</code>) reproduced the prior site's stored output 10/10, filed its findings in <code>plugins/docs-site/raw/run/oracle-docs-site.md</code> with <code>raw/SHA256SUMS</code>, updated the slice specification, and verified this rebuild against <code>oracle/golden.json</code>.</p>\n"
      "    </div>\n"
      "  </section>"))))

(defn- write-manifest! [staging git-sha core-count legacy-count plugins diagrams guides cycles]
  (let [files (->> (fs/glob staging "**")
                   (filter fs/regular-file?)
                   (map (fn [p]
                          {:path (str (fs/relativize staging p))
                           :bytes (fs/size p)
                           :sha256 (sha256-file p)}))
                   (sort-by :path)
                   vec)
        manifest {:schema "loyly.docs-site.manifest.v3"
                  :mode "greenfield-multipage"
                  :provenance {:git_sha git-sha
                               :core_scenario_count core-count
                               :legacy_oracle_scenario_count legacy-count
                               :cycle_count (count cycles)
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
            from-prototype-path (require-file! repo-path "docs/wow/from-prototype.md")
            from-prototype-md (slurp (str from-prototype-path))
            core-count (+ (count-scenarios cycle-a) (count-scenarios cycle-b))
            legacy-count (count-scenarios legacy-path)
            plugins (load-plugins repo-path)
            diagrams (load-diagrams repo-path)
            guides (load-guides repo-path)
            cycles (load-cycles repo-path)
            cycle-items (all-cycle-items cycles)
            tokens (load-tokens repo-path)
            git-sha (git-short-sha repo-path)
            cycles-payload {:schema "loyly.docs-site.cycles.v1"
                            :git_sha git-sha
                            :cycle_count (count cycles)
                            :item_count (count cycle-items)
                            :cycles cycles}
            cycles-json (str (json/generate-string cycles-payload {:pretty true}) "\n")
            ctx {:core-count core-count :legacy-count legacy-count :plugin-count (count plugins)
                 :plugins plugins :diagrams diagrams :guides guides
                 :cycles cycles :cycle-items cycle-items :cycles-json cycles-json
                 :from-prototype-md from-prototype-md}
            staging (fs/create-temp-dir {:prefix "loyly-greenfield-site-"})]
        (try
          (fs/create-dirs (fs/path staging "assets"))
          (fs/create-dirs (fs/path staging "data"))
          (fs/create-dirs (fs/path staging "diagrams"))
          (fs/create-dirs (fs/path staging "guides"))
          (spit (str (fs/path staging ".nojekyll")) "")
          (spit (str (fs/path staging "assets/site.css")) (build-css tokens))
          (spit (str (fs/path staging "assets/site.js")) SITE-JS)
          (spit (str (fs/path staging "data/cycles.json")) cycles-json)
          (doseq [{:keys [file path]} diagrams]
            (fs/copy path (fs/path staging "diagrams" file) {:replace-existing true}))
          (doseq [{:keys [file path]} guides]
            (fs/copy path (fs/path staging "guides" file) {:replace-existing true}))
          (spit (str (fs/path staging "index.html")) (page-index ctx))
          (spit (str (fs/path staging "cycles.html")) (page-cycles ctx))
          (spit (str (fs/path staging "adopt.html")) (page-adopt))
          (spit (str (fs/path staging "architecture.html")) (page-architecture ctx))
          (spit (str (fs/path staging "plugins.html")) (page-plugins ctx))
          (spit (str (fs/path staging "method.html")) (page-method ctx))
          (spit (str (fs/path staging "from-prototype.html")) (page-from-prototype ctx))
          (write-manifest! staging git-sha core-count legacy-count plugins diagrams guides cycles)
          (fs/create-dirs out)
          (fs/copy-tree staging out {:replace-existing true})
          (println (format "Generated greenfield docs-site in %s (7 pages, %d cycles, %d plugins, %d core scenarios, sha=%s)"
                           out (count cycles) (count plugins) core-count git-sha))
          (finally
            (fs/delete-tree staging)))))
    (catch Throwable t
      (binding [*out* *err*] (println "ERROR:" (.getMessage t)))
      (System/exit 1))))

(apply -main *command-line-args*)
