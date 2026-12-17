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
  (let [p (require-file! repo "docs/plan/tokens.json")
        doc (json/parse-string (slurp (str p)) true)]
    {:path p
     :color (into {} (for [[k v] (:color doc) :let [hex (get-in v [:$value :hex])] :when (string? hex)]
                       [(name k) hex]))
     :radii (into {} (for [[k v] (:radii doc) :let [val (get-in v [:$value :value]) unit (get-in v [:$value :unit])]]
                       [(name k) (str val unit)]))
     :fonts (into {} (for [[k v] (:fontFamily doc)
                           :when (not= k :$extensions)
                           :let [xs (:$value v)] :when (seq xs)]
                       [(name k) (str/join ", " (map #(if (str/includes? % " ") (str "\"" % "\"") %) xs))]))
     :font-stylesheet (get-in doc [:fontFamily :$extensions :com.scope-impact.stylesheet])
     :weights (into {} (for [[k v] (:fontWeight doc) :let [w (:$value v)] :when w]
                         [(name k) (str w)]))
     :sizes (into {} (for [[k v] (:fontSize doc) :let [val (get-in v [:$value :value]) unit (get-in v [:$value :unit])]]
                       [(name k) (str val unit)]))
     :leadings (into {} (for [[k v] (:lineHeight doc) :let [lh (:$value v)] :when lh]
                          [(name k) (str lh)]))}))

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
  (or (get (:color tokens) k)
      (throw (ex-info (str "missing colour token: " k) {:token k}))))

(defn- build-css [tokens]
  (let [r-sm (get-in tokens [:radii "sm"] "6px")
        r-md (get-in tokens [:radii "md"] "8px")
        r-lg (get-in tokens [:radii "lg"] "12px")
        f-display (get-in tokens [:fonts "display"] "\"Archivo\", \"Helvetica Neue\", Arial, sans-serif")
        f-body    (get-in tokens [:fonts "body"]    "\"Source Serif 4\", Georgia, \"Times New Roman\", serif")
        f-mono    (get-in tokens [:fonts "mono"]    "\"IBM Plex Mono\", ui-monospace, \"SF Mono\", Menlo, monospace")
        w-reg     (get-in tokens [:weights "regular"]  "400")
        w-med     (get-in tokens [:weights "medium"]   "500")
        w-semi    (get-in tokens [:weights "semibold"] "600")
        w-bold    (get-in tokens [:weights "bold"]     "700")
        s-eye     (get-in tokens [:sizes "eyebrow"] "12px")
        s-sm      (get-in tokens [:sizes "sm"]      "14px")
        s-base    (get-in tokens [:sizes "base"]    "17px")
        s-lead    (get-in tokens [:sizes "lead"]    "19px")
        s-h3      (get-in tokens [:sizes "h3"]      "18px")
        s-h2      (get-in tokens [:sizes "h2"]      "28px")
        s-h1      (get-in tokens [:sizes "h1"]      "48px")
        l-tight   (get-in tokens [:leadings "tight"]   "1.06")
        l-snug    (get-in tokens [:leadings "snug"]    "1.2")
        l-norm    (get-in tokens [:leadings "normal"]  "1.55")
        l-relax   (get-in tokens [:leadings "relaxed"] "1.64")]
    (str
     ":root {\n"
     "  --ground: "      (tok tokens "muted") ";\n"
     "  --surface: "     (tok tokens "card") ";\n"
     "  --sunken: "      (tok tokens "surface-sunken") ";\n"
     "  --ink: "         (tok tokens "foreground") ";\n"
     "  --muted: "       (tok tokens "muted-foreground") ";\n"
     "  --faint: "       (tok tokens "muted-foreground") ";\n"
     "  --rule: "        (tok tokens "border") ";\n"
     "  --rule-hi: "     (tok tokens "border-strong") ";\n"
     "  --accent: "      (tok tokens "primary") ";\n"
     "  --accent-ink: "  (tok tokens "primary-foreground") ";\n"
     "  --accent-wash: " (tok tokens "secondary") ";\n"
     "  --warm: "        (tok tokens "destructive") ";\n"
     "  --warm-wash: "   (tok tokens "destructive-subtle") ";\n"
     "  --ok: "          (tok tokens "success") ";\n"
     "  --ok-wash: "     (tok tokens "success-subtle") ";\n"
     "  --ring: "        (tok tokens "ring") ";\n"
     "  --canvas: "      (tok tokens "background") ";\n"
     "  --scrim: "       (tok tokens "scrim") ";\n"
     "  --radius-sm: "   r-sm ";\n"
     "  --radius-md: "   r-md ";\n"
     "  --radius-lg: "   r-lg ";\n"
     "  --display: "     f-display ";\n"
     "  --body: "        f-body ";\n"
     "  --mono: "        f-mono ";\n"
     "  --weight-regular: "  w-reg ";\n"
     "  --weight-medium: "   w-med ";\n"
     "  --weight-semibold: " w-semi ";\n"
     "  --weight-bold: "     w-bold ";\n"
     "  --text-eyebrow: " s-eye ";\n"
     "  --text-sm: "      s-sm ";\n"
     "  --text-base: "    s-base ";\n"
     "  --text-lead: "    s-lead ";\n"
     "  --text-h3: "      s-h3 ";\n"
     "  --text-h2: "      s-h2 ";\n"
     "  --text-h1: "      s-h1 ";\n"
     "  --leading-tight: "   l-tight ";\n"
     "  --leading-snug: "    l-snug ";\n"
     "  --leading-normal: "  l-norm ";\n"
     "  --leading-relaxed: " l-relax ";\n"
     "}\n"
     ":root[data-theme=\"dark\"] {\n"
     "  --ground: "      (tok tokens "dark-background") ";\n"
     "  --surface: "     (tok tokens "dark-card") ";\n"
     "  --sunken: "      (tok tokens "dark-surface-sunken") ";\n"
     "  --ink: "         (tok tokens "dark-foreground") ";\n"
     "  --muted: "       (tok tokens "dark-muted-foreground") ";\n"
     "  --faint: "       (tok tokens "dark-muted-foreground") ";\n"
     "  --rule: "        (tok tokens "dark-border") ";\n"
     "  --rule-hi: "     (tok tokens "dark-border-strong") ";\n"
     "  --accent: "      (tok tokens "dark-primary") ";\n"
     "  --accent-ink: "  (tok tokens "dark-primary-foreground") ";\n"
     "  --accent-wash: " (tok tokens "dark-secondary") ";\n"
     "  --warm: "        (tok tokens "dark-destructive") ";\n"
     "  --warm-wash: "   (tok tokens "dark-destructive-subtle") ";\n"
     "  --ok: "          (tok tokens "dark-success") ";\n"
     "  --ok-wash: "     (tok tokens "dark-success-subtle") ";\n"
     "  color-scheme: dark;\n"
     "}\n"
     "* { box-sizing: border-box; }\n"
     "html { background: var(--ground); scroll-behavior: smooth; }\n"
     "body { margin: 0; background: var(--ground); color: var(--ink); font-family: var(--body); font-size: var(--text-base); font-weight: var(--weight-regular); line-height: var(--leading-relaxed); -webkit-font-smoothing: antialiased; }\n"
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
     ".eyebrow { font-family: var(--mono); font-size: var(--text-eyebrow); letter-spacing: 0.13em; text-transform: uppercase; color: var(--faint); font-weight: var(--weight-medium); }\n"
     "h1 { font-family: var(--display); font-weight: var(--weight-bold); font-size: clamp(34px, 5vw, var(--text-h1)); line-height: var(--leading-tight); letter-spacing: -0.025em; margin: 10px 0 0; text-wrap: balance; }\n"
     "h2 { font-family: var(--display); font-weight: var(--weight-semibold); font-size: clamp(23px, 2.8vw, var(--text-h2)); line-height: var(--leading-snug); letter-spacing: -0.015em; margin: 0; }\n"
     "h3 { font-family: var(--display); font-weight: var(--weight-semibold); font-size: var(--text-h3); line-height: var(--leading-snug); margin: 0; }\n"
     "p { margin: 0; max-width: 66ch; }\n"
     ".standfirst { max-width: 62ch; color: var(--muted); font-size: var(--text-lead); line-height: var(--leading-normal); margin-top: 18px; }\n"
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
     "@media (max-width: 900px) { .four { grid-template-columns: repeat(2, minmax(0, 1fr)); } .three { grid-template-columns: repeat(2, minmax(0, 1fr)); } }\n"
     "@media (max-width: 720px) { .two, .three, .grid-2 { grid-template-columns: minmax(0, 1fr); } }\n"
     "@media (max-width: 520px) { .four { grid-template-columns: minmax(0, 1fr); } }\n"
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
     ".plate-canvas { background: var(--canvas); padding: 10px; display: grid; place-items: center; }\n"
     ".plate-canvas img { display: block; width: 100%; height: auto; max-height: 820px; object-fit: contain; cursor: zoom-in; }\n"
     ".plate-hint { display: none; padding: 6px 14px; border-top: 1px solid var(--rule); background: var(--ground); font-family: var(--mono); font-size: 11px; color: var(--faint); text-align: center; }\n"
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
     ".gen-bar i { display: block; height: 100%; background: var(--ok); }\n"
     ".gen-btn.has-fail .gen-bar i { background: var(--warm); }\n"
     ".stat-box { background: var(--ground); border: 1px solid var(--rule); border-radius: 7px; padding: 14px 16px; display: grid; gap: 3px; }\n"
     ".stat-val { font-family: var(--display); font-size: 22px; font-weight: 700; font-variant-numeric: tabular-nums; color: var(--ink); }\n"
     ".stat-val.ok { color: var(--ok); }\n"
     ".stat-val.warn { color: var(--warm); }\n"
     ".delta-banner { background: var(--ok-wash); border: 1px solid var(--rule); border-left: 3px solid var(--ok); border-radius: 0 7px 7px 0; padding: 12px 16px; font-size: 14.5px; color: var(--ink); }\n"
     ".delta-banner.warn { background: var(--warm-wash); border-left-color: var(--warm); }\n"
     ".v-pill { display: inline-block; font-family: var(--mono); font-size: 11px; font-weight: 500; padding: 2px 8px; border-radius: 999px; text-transform: uppercase; letter-spacing: 0.04em; }\n"
     ".v-pill.pass { background: var(--ok-wash); color: var(--ok); }\n"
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
     ".m-cell.pass { background: var(--ok-wash); color: var(--ok); }\n"
     ".m-cell.fail { background: var(--warm-wash); color: var(--warm); border-color: var(--warm); }\n"
     ".m-cell.none { background: var(--sunken); color: var(--faint); cursor: default; }\n"
     ".m-cell:not(.none):hover { border-color: var(--ink); }\n"
     "/* Diff controls */\n"
     ".diff-bar { display: flex; flex-wrap: wrap; gap: 12px 16px; align-items: center; background: var(--surface); border: 1px solid var(--rule); border-radius: 8px; padding: 14px 18px; }\n"
     ".diff-bar label { font-family: var(--mono); font-size: 12px; color: var(--muted); display: inline-flex; gap: 8px; align-items: center; }\n"
     ".diff-bar select { font-family: var(--mono); font-size: 13px; padding: 6px 10px; border-radius: 5px; border: 1px solid var(--rule-hi); background: var(--ground); color: var(--ink); }\n"
     ".lightbox { position: fixed; inset: 0; z-index: 100; background: var(--scrim); display: none; place-items: center; padding: 24px; }\n"
     ".lightbox.open { display: grid; }\n"
     ".lightbox-inner { max-width: min(1400px, 96vw); max-height: 92vh; width: 100%; display: grid; gap: 12px; justify-items: center; }\n"
     ".lightbox-stage { max-width: 100%; max-height: 82vh; overflow: auto; -webkit-overflow-scrolling: touch; border-radius: 8px; background: var(--canvas); display: grid; place-items: center; }\n"
     ".lightbox img { display: block; max-width: 100%; max-height: 80vh; background: var(--canvas); padding: 12px; }\n"
     ".lightbox-bar { width: 100%; display: flex; justify-content: space-between; align-items: center; gap: 12px; color: var(--canvas); font-family: var(--display); font-size: 14px; }\n"
     ".lightbox-bar .ghost-btn { white-space: nowrap; flex: 0 0 auto; }\n"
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
     "/* Living Organism Biology Animation (philosophy.html) */\n"
     ".bio-shell { background: var(--surface); border: 1px solid var(--rule); border-radius: var(--radius-lg); padding: 22px 24px; display: grid; gap: 18px; }\n"
     ".bio-bar { display: flex; flex-wrap: wrap; gap: 10px 12px; align-items: center; justify-content: space-between; }\n"
     ".bio-stage { background: var(--surface); border: 1px solid var(--rule); border-radius: var(--radius-md); overflow: hidden; }\n"
     ".bio-svg { display: block; width: 100%; height: auto; }\n"
     ".bio-svg text { font-family: var(--display); fill: var(--ink); user-select: none; }\n"
     ".bio-svg .bio-mono { font-family: var(--mono); }\n"
     ".bio-pan-hint { display: none; font-family: var(--mono); font-size: 11px; color: var(--faint); text-align: center; padding: 6px 10px 0; }\n"
     ".bio-zone { transition: opacity 0.35s ease; }\n"
     ".bio-zone[data-zone-stage] { cursor: pointer; }\n"
     ".bio-zone[data-zone-stage]:focus { outline: none; }\n"
     ".bio-zone.dim { opacity: 0.24; }\n"
     ".bio-organ rect { transition: stroke-width 0.2s ease, fill 0.2s ease; }\n"
     ".bio-organ.firing rect { stroke-width: 2.3; }\n"
     ".bio-caption { background: var(--ground); border: 1px solid var(--rule); border-left: 3px solid var(--accent); border-radius: 0 var(--radius-md) var(--radius-md) 0; padding: 16px 20px; display: grid; gap: 6px; transition: border-color 0.25s ease; }\n"
     ".bio-caption h3 { font-size: 19px; color: var(--ink); }\n"
     ".bio-caption p { font-size: 16px; color: var(--muted); max-width: 72ch; }\n"
     ".bio-meta-row { display: flex; flex-wrap: wrap; gap: 8px 12px; align-items: center; }\n"
     ".bio-badge { display: inline-flex; align-items: center; gap: 6px; padding: 3px 10px; border-radius: 999px; background: var(--accent-wash); color: var(--accent); font-family: var(--mono); font-size: 11.5px; font-weight: 500; width: fit-content; }\n"
     ".bio-badge.ok { background: var(--ok-wash); color: var(--ok); }\n"
     "@media (max-width: 980px) and (min-width: 761px) {\n"
     "  .bio-bar .btn { padding: 8px 12px; font-size: 13.5px; }\n"
     "  .bio-bar .tabs { gap: 7px; }\n"
     "}\n"
     "@media (max-width: 760px) {\n"
     "  .topbar-inner { padding: 10px 16px; gap: 8px 12px; }\n"
     "  .brand { order: 1; font-size: 18px; }\n"
     "  .nav-right { order: 2; margin-left: auto; gap: 6px; }\n"
     "  .nav { order: 3; width: 100%; flex-wrap: nowrap; overflow-x: auto; -webkit-overflow-scrolling: touch; gap: 16px; padding-bottom: 2px; scrollbar-width: none; font-size: 14px; }\n"
     "  .nav::-webkit-scrollbar { display: none; }\n"
     "  .nav a { white-space: nowrap; flex: 0 0 auto; padding: 4px 0; }\n"
     "  .page { padding: 28px 16px 64px; gap: 36px; }\n"
     "  .section { padding-top: 28px; gap: 16px; }\n"
     "  .standfirst { font-size: 16.5px; margin-top: 12px; }\n"
     "  .bio-shell { padding: 14px; gap: 12px; }\n"
     "  .bio-bar { gap: 8px; }\n"
     "  .bio-bar .tabs { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); width: 100%; gap: 8px; }\n"
     "  .bio-bar .btn { justify-content: center; text-align: center; padding: 9px 10px; font-size: 13px; }\n"
     "  .bio-meta-row { width: 100%; justify-content: flex-end; }\n"
     "  .bio-stage { overflow-x: auto; -webkit-overflow-scrolling: touch; }\n"
     "  .bio-svg { min-width: 700px; }\n"
     "  .bio-pan-hint { display: block; }\n"
     "  .bio-stages { flex-wrap: nowrap; overflow-x: auto; -webkit-overflow-scrolling: touch; scrollbar-width: none; padding-bottom: 2px; }\n"
     "  .bio-stages::-webkit-scrollbar { display: none; }\n"
     "  .bio-stages .tab { white-space: nowrap; flex: 0 0 auto; }\n"
     "  .bio-caption { padding: 14px 16px; }\n"
     "  .bio-caption h3 { font-size: 17px; }\n"
     "  .bio-caption p { font-size: 15px; }\n"
     "  .replay-shell { padding: 14px; gap: 14px; }\n"
     "  .replay-controls .btn { padding: 8px 12px; font-size: 13.5px; }\n"
     "  .story-box, .card { padding: 18px; }\n"
     "  .plate-bar { padding: 10px 14px; flex-wrap: nowrap; gap: 10px; }\n"
     "  .plate-bar:has(.tabs) { flex-wrap: wrap; }\n"
     "  .plate-title { font-size: 13px; line-height: 1.3; flex: 1 1 auto; }\n"
     "  .plate-bar .ghost-btn { white-space: nowrap; flex: 0 0 auto; }\n"
     "  .plate-canvas { padding: 10px 8px; display: block; overflow-x: auto; -webkit-overflow-scrolling: touch; }\n"
     "  .plate-canvas img { width: 660px; min-width: 660px; max-width: none; max-height: none; height: auto; }\n"
     "  .plate-canvas img.portrait-img { width: 100%; min-width: 0; max-width: 100%; }\n"
     "  .plate-hint { display: block; }\n"
     "  .plate-cap { padding: 10px 14px; font-size: 13px; }\n"
     "  .lightbox { padding: 12px; }\n"
     "  .lightbox-stage { width: 100%; max-height: 82vh; display: block; }\n"
     "  .lightbox img { width: 1080px; max-width: none; max-height: none; height: auto; padding: 10px; }\n"
     "  .vocab-table thead { display: none; }\n"
     "  .vocab-table, .vocab-table tbody, .vocab-table tr, .vocab-table td { display: block; width: 100%; }\n"
     "  .vocab-table tr { padding: 14px 16px; border-bottom: 1px solid var(--rule); display: grid; gap: 6px; }\n"
     "  .vocab-table tr:last-child { border-bottom: 0; }\n"
     "  .vocab-table td { padding: 0; border: 0; font-size: 14.5px; }\n"
     "  .vocab-table td[data-label]::before { content: attr(data-label) ': '; font-family: var(--mono); font-size: 11px; text-transform: uppercase; letter-spacing: 0.08em; color: var(--faint); }\n"
     "}\n"
     "@media (prefers-reduced-motion: reduce) { .bio-zone, .bio-organ rect, .bio-caption { transition: none; } }\n"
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
  const closeLb = () => { if (!lb) return; lb.classList.remove('open'); if (lbImg) lbImg.removeAttribute('src'); };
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

  // Living Organism Biological Philosophy Animation (philosophy.html)
  const bioSvg = document.getElementById('bio-canvas');
  if (bioSvg) {
    const reduced = window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    const stages = [
      { id: 'dna', badge: 'Stage 01 · Germline DNA', title: 'Specifications are the genome — code is never the source of truth.',
        body: 'In biology, DNA endures across generations while tissues turn over. In Löyly, immutable raw/ evidence, stack-free docs/wiki/, Gherkin traces, Allium 3 models, affordances.yaml, and brand tokens.json form one pinned genome. One representation eliminates drift.',
        zones: ['zone-dna'] },
      { id: 'fence', badge: 'Stage 02 · Weismann Barrier (Clean-Room Fence)', title: 'Information flows one way: DNA transcribes the cell, never the reverse.',
        body: 'August Weismann showed that changes in somatic cells cannot rewrite germline DNA. harness/fence.sh and export-design-cut.bb enforce the same barrier: read-only transcription carries specs into the room, while reverse patches from impl/ bounce cleanly off the membrane.',
        zones: ['zone-dna', 'zone-fence'] },
      { id: 'cell', badge: 'Stage 03 · Disposable Cellular Turnover', title: 'Shedding impl/ and regrowing a fresh cell is measurement, not disaster.',
        body: 'A slice implementation (impl/ -> :cycle-NN) is a disposable somatic cell. Deleting it and growing a new cell from the exact same pinned DNA proves whether the specification carries the product — without accumulated patch debt or tribal folklore.',
        zones: ['zone-fence', 'zone-cell'] },
      { id: 'senses', badge: 'Stage 04 · Innate Immunity & Organism Organs', title: 'Enduring sensory organs outlive every cell they observe.',
        body: 'Two immune layers observe every living cell: universal Innate Immunity (26 domain-agnostic physics probes — fuzz, chaos, SIGKILL, EROFS) and Organism Organs (UX affordances, slot-race, blind refusal, libfaketime). When a cell dissolves, the organs remain alive and fire Allure 3 nerve impulses.',
        zones: ['zone-cell', 'zone-senses', 'zone-nerves'] },
      { id: 'brain', badge: 'Stage 05 · Bayesian Brain & OCI Fossil Record', title: 'Evolution happens deliberately across immutable generations.',
        body: 'Allure 3 nerve signals feed the Bayesian Brain (Scicloj Dawid-Skene / IRT 3PL posterior), separating heritable spec gaps (g_i) from noisy builder draws (delta_t). Each sealed generation settles into GHCR as an immutable OCI 1.1 fossil stratum, while humans revise the DNA for the next cycle.',
        zones: ['zone-nerves', 'zone-brain', 'zone-fossil', 'zone-return'] }
    ];

    let activeStage = -1; // -1 = full living organism overview
    let tourTimer = null;
    let paused = false;
    let speedMult = 1.0;
    let simSec = 0;
    let cellGen = 11;
    let specRev = 0;
    let giLevel = 0.28; // spec gap posterior mean (shrinks on human evolution)
    let dtLevel = 0.72; // build noise separation
    let regenState = { active: false, t: 0, phase: 'idle', seed: 0, fossilStamped: false };
    let bounceState = { active: false, t: 0, impactTime: -10, shards: [] };
    let evolveState = { active: false, t: 0, upgraded: false };
    let dnaUpgradeWave = -1; // 0..1 wave travelling up the helix
    let fossilFlash = 0;

    const stageBtns = document.querySelectorAll('[data-bio-stage]');
    const playBtn = document.getElementById('bio-play');
    const regenBtn = document.getElementById('bio-regen');
    const bounceBtn = document.getElementById('bio-bounce');
    const evolveBtn = document.getElementById('bio-evolve');
    const pauseBtn = document.getElementById('bio-pause');
    const speedBtn = document.getElementById('bio-speed');
    const titleEl = document.getElementById('bio-cap-title');
    const bodyEl = document.getElementById('bio-cap-body');
    const badgeEl = document.getElementById('bio-cap-badge');
    const statusEl = document.getElementById('bio-status');
    const genLabel = document.getElementById('bio-cell-gen');
    const dnaPinEl = document.getElementById('bio-dna-pin');
    const fossilLatest = document.getElementById('bio-fossil-latest');
    const fossilPrev = document.getElementById('bio-fossil-prev');
    const fossilOlder = document.getElementById('bio-fossil-older');
    const fossilFlashRect = document.getElementById('bio-fossil-flash');
    const barGi = document.getElementById('bar-gi');
    const barDt = document.getElementById('bar-dt');
    const brainMeta = document.getElementById('bio-brain-meta');
    const postCurve = document.getElementById('bio-post-curve');
    const postArea = document.getElementById('bio-post-area');
    const organEls = [0, 1, 2, 3].map((i) => document.getElementById('organ-' + i));

    const zoneEls = Array.from(bioSvg.querySelectorAll('.bio-zone'));
    const stageBox = bioSvg.parentElement;
    const panStage = (idx) => {
      if (!stageBox) return;
      const maxX = Math.max(0, stageBox.scrollWidth - stageBox.clientWidth);
      if (maxX <= 8) return;
      const ratios = { '-1': 0.48, '0': 0.0, '1': 0.16, '2': 0.50, '3': 0.50, '4': 1.0 };
      const target = Math.round(maxX * (ratios[String(idx)] ?? 0.5));
      stageBox.scrollTo({ left: target, behavior: reduced ? 'auto' : 'smooth' });
    };
    const applyStage = (idx) => {
      activeStage = idx;
      stageBtns.forEach((b) => {
        const bi = Number(b.getAttribute('data-bio-stage'));
        b.setAttribute('aria-pressed', String(bi === idx));
      });
      panStage(idx);
      if (idx < 0) {
        zoneEls.forEach((z) => z.classList.remove('dim'));
        if (badgeEl) badgeEl.textContent = 'Living Organism · Full Cycle';
        if (titleEl) titleEl.textContent = 'DNA endures. Cells turn over. Organs remember. Generations evolve.';
        if (bodyEl) bodyEl.textContent = 'Click any biological region in the diagram, play the guided tour, shed and regrow the cell, test a reverse patch against Weismann\\'s Fence, or evolve the spec one-way.';
        if (statusEl) statusEl.textContent = 'Showing full living organism (Generation #' + cellGen + ' · spec rev ' + specRev + ').';
      } else {
        const st = stages[idx];
        zoneEls.forEach((z) => z.classList.toggle('dim', !st.zones.includes(z.id)));
        if (badgeEl) badgeEl.textContent = st.badge;
        if (titleEl) titleEl.textContent = st.title;
        if (bodyEl) bodyEl.textContent = st.body;
        if (statusEl) statusEl.textContent = st.badge + ' — ' + st.title;
        if (idx === 1) triggerBounce();
        if (idx === 2) triggerRegen();
        if (idx === 4) triggerEvolve();
      }
    };

    const stopTour = () => {
      if (tourTimer) { clearInterval(tourTimer); tourTimer = null; }
      if (playBtn) playBtn.textContent = 'Play Guided Tour';
    };

    const triggerRegen = () => {
      if (regenState.active) return;
      regenState = { active: true, t: 0, phase: 'bleb', seed: Math.random() * 6.28, fossilStamped: false };
      if (statusEl) statusEl.textContent = 'Phase 1/4 Apoptosis: cell #' + cellGen + ' blebbing and sealing into OCI 1.1 fossil record...';
    };

    const triggerBounce = () => {
      const shards = Array.from({ length: 7 }, (_, i) => ({
        vx: 55 + Math.random() * 95,
        vy: -75 + (i / 6) * 150 + (Math.random() - 0.5) * 24,
        r: 2.2 + Math.random() * 2.2
      }));
      bounceState = { active: true, t: 0, impactTime: -10, shards };
      if (statusEl) statusEl.textContent = 'Weismann Barrier: somatic reverse patch launched toward DNA — watching barrier deflection...';
    };

    const triggerEvolve = () => {
      if (evolveState.active) return;
      evolveState = { active: true, t: 0, upgraded: false };
      if (statusEl) statusEl.textContent = 'One-Way Human Spec Revision: Bayesian posterior insight travelling back to Germline DNA...';
    };

    stageBtns.forEach((b) => b.addEventListener('click', () => {
      stopTour();
      applyStage(Number(b.getAttribute('data-bio-stage')));
    }));
    bioSvg.querySelectorAll('[data-zone-stage]').forEach((z) => {
      const pick = () => {
        stopTour();
        const stIdx = Number(z.getAttribute('data-zone-stage'));
        applyStage(activeStage === stIdx ? -1 : stIdx);
      };
      z.addEventListener('click', pick);
      z.addEventListener('keydown', (e) => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); pick(); } });
    });
    const ensureRunning = () => {
      if (paused) {
        paused = false;
        if (pauseBtn) { pauseBtn.textContent = 'Pause'; pauseBtn.setAttribute('aria-pressed', 'false'); }
      }
    };
    if (regenBtn) regenBtn.addEventListener('click', () => { stopTour(); ensureRunning(); triggerRegen(); });
    if (bounceBtn) bounceBtn.addEventListener('click', () => { stopTour(); ensureRunning(); triggerBounce(); });
    if (evolveBtn) evolveBtn.addEventListener('click', () => { stopTour(); ensureRunning(); triggerEvolve(); });
    if (pauseBtn) pauseBtn.addEventListener('click', () => {
      paused = !paused;
      pauseBtn.textContent = paused ? 'Resume' : 'Pause';
      pauseBtn.setAttribute('aria-pressed', String(paused));
    });
    if (speedBtn) speedBtn.addEventListener('click', () => {
      speedMult = speedMult === 1.0 ? 0.5 : 1.0;
      speedBtn.textContent = speedMult === 0.5 ? '0.5× Slow' : '1× Speed';
      speedBtn.setAttribute('aria-pressed', String(speedMult === 0.5));
    });
    if (playBtn) playBtn.addEventListener('click', () => {
      if (tourTimer) { stopTour(); return; }
      paused = false;
      if (pauseBtn) { pauseBtn.textContent = 'Pause'; pauseBtn.setAttribute('aria-pressed', 'false'); }
      let next = activeStage < 0 || activeStage >= stages.length - 1 ? 0 : activeStage + 1;
      applyStage(next);
      playBtn.textContent = 'Pause Tour';
      tourTimer = setInterval(() => {
        next += 1;
        if (next >= stages.length) { stopTour(); applyStage(-1); return; }
        applyStage(next);
      }, 5200);
    });

    // Procedural SVG helpers
    const ns = 'http://www.w3.org/2000/svg';
    const mk = (tag, attrs) => {
      const el = document.createElementNS(ns, tag);
      Object.entries(attrs || {}).forEach(([k, v]) => el.setAttribute(k, v));
      return el;
    };

    // 1. 3D Double Helix with z-depth beads + RNA Polymerase transcription ring
    const dnaG = document.getElementById('dna-helix-dyn');
    const rungs = [];
    const backG = mk('g', {});
    const strandB = mk('path', { fill: 'none', stroke: 'var(--ink)', 'stroke-width': '2.4', 'stroke-linecap': 'round' });
    const strandA = mk('path', { fill: 'none', stroke: 'var(--accent)', 'stroke-width': '3', 'stroke-linecap': 'round' });
    const frontG = mk('g', {});
    const polyRing = mk('ellipse', { rx: '34', ry: '11', fill: 'var(--accent-wash)', stroke: 'var(--accent)', 'stroke-width': '1.6', opacity: '0.75', filter: 'url(#bio-glow)' });
    for (let i = 0; i < 12; i++) {
      const line = mk('line', { stroke: 'var(--rule-hi)', 'stroke-width': '2', 'stroke-linecap': 'round' });
      const dotA = mk('circle', { r: '4', fill: 'var(--accent)' });
      const dotB = mk('circle', { r: '3.6', fill: 'var(--ink)' });
      rungs.push({ line, dotA, dotB });
      backG.appendChild(line);
      frontG.appendChild(dotA);
      frontG.appendChild(dotB);
    }
    if (dnaG) {
      dnaG.appendChild(polyRing);
      dnaG.appendChild(backG);
      dnaG.appendChild(strandB);
      dnaG.appendChild(strandA);
      dnaG.appendChild(frontG);
    }

    // 2. mRNA transcription vesicles (ambient + burst pool during stem-cell rebirth)
    const mrnaG = document.getElementById('mrna-particles');
    const mrnaDots = Array.from({ length: 9 }, (_, i) => {
      const halo = mk('circle', { r: '6.5', fill: 'var(--accent)', opacity: '0.18' });
      const core = mk('circle', { r: '3.4', fill: 'var(--accent)', opacity: '0.9' });
      if (mrnaG) { mrnaG.appendChild(halo); mrnaG.appendChild(core); }
      return { halo, core, phase: i / 9, burstOnly: i >= 5 };
    });

    // 3. Living Cell organic membrane, cytoskeleton, organelles, apoptotic blebs & fossil capsule
    const cellMem = document.getElementById('bio-cell-membrane');
    const cellInner = document.getElementById('bio-cell-inner');
    const cellCore = document.getElementById('bio-cell-core');
    const cellGroup = document.getElementById('bio-cell-body');
    const blebG = document.getElementById('bio-blebs');
    const fossilCap = document.getElementById('bio-fossil-capsule');
    const orgDots = Array.from({ length: 5 }, (_, i) => {
      const c = mk('circle', { r: i % 2 === 0 ? '4.4' : '3.4', fill: i % 2 === 0 ? 'var(--accent)' : 'var(--ring)', opacity: '0.82' });
      if (cellGroup && cellCore) cellGroup.insertBefore(c, cellCore);
      return { el: c, angle: (i * Math.PI * 2) / 5 + 0.3, rad: 60 + (i % 2) * 5 };
    });
    const blebs = Array.from({ length: 8 }, (_, i) => {
      const c = mk('circle', { r: (4 + (i % 3) * 1.8).toFixed(1), fill: 'var(--accent-wash)', stroke: 'var(--accent)', 'stroke-width': '1.4', opacity: '0' });
      if (blebG) blebG.appendChild(c);
      return { el: c, angle: (i / 8) * Math.PI * 2 + 0.2, dist: 28 + (i % 3) * 16 };
    });

    // 4. Innate immunity orbiting leukocytes (with trailing wakes) + Organism Organ scan tethers
    const probeRing = document.getElementById('bio-probe-orbits');
    const probeDots = Array.from({ length: 6 }, (_, i) => {
      const trails = [0.16, 0.10, 0.05].map((lag, j) => {
        const t = mk('circle', { r: (1.6 + j * 0.7).toFixed(1), fill: 'var(--ok)', opacity: (0.16 + j * 0.14).toFixed(2) });
        if (probeRing) probeRing.appendChild(t);
        return { el: t, lag };
      });
      const head = mk('circle', { r: '4.0', fill: 'var(--ok)', opacity: '0.92' });
      if (probeRing) probeRing.appendChild(head);
      return { head, trails, angle: (i * Math.PI * 2) / 6 };
    });
    const scanG = document.getElementById('bio-scan-beams');
    const organAnchors = [
      { x: 486, y: 106, tx: 486, ty: 152 }, // top UX Affordances
      { x: 398, y: 224, tx: 414, ty: 224 }, // left Blind Judge
      { x: 568, y: 224, tx: 558, ty: 224 }, // right Slot-Race
      { x: 486, y: 342, tx: 486, ty: 296 }  // bottom 26 Physics Probes
    ];
    const scanBeams = organAnchors.map((a, i) => {
      const ln = mk('line', { x1: a.x, y1: a.y, x2: a.tx, y2: a.ty, stroke: 'var(--ok)', 'stroke-width': '1.6', 'stroke-dasharray': '3 3', opacity: '0.2' });
      const dot = mk('circle', { cx: a.tx, cy: a.ty, r: '3.2', fill: 'var(--ok)', opacity: '0.2' });
      if (scanG) { scanG.appendChild(ln); scanG.appendChild(dot); }
      return { ln, dot, anchor: a, phase: i * 0.25 };
    });

    // 5. Luminous Action-Potential Comets along Allure 3 axons + Synaptic dock ripples
    const nerveG = document.getElementById('bio-nerve-pulses');
    const nervePaths = [
      document.getElementById('axon-1'),
      document.getElementById('axon-2'),
      document.getElementById('axon-3')
    ].filter(Boolean);
    const synRings = [0, 1, 2].map((i) => document.getElementById('synapse-' + i));
    const nerveComets = nervePaths.map((p, i) => {
      const nodes = [0, 1, 2, 3].map((k) => {
        const r = k === 0 ? 4.6 : (3.6 - k * 0.75);
        const op = k === 0 ? 0.96 : (0.55 - k * 0.14);
        const c = mk('circle', { r: r.toFixed(1), fill: 'var(--ok)', opacity: op.toFixed(2), filter: k === 0 ? 'url(#bio-glow)' : '' });
        if (nerveG) nerveG.appendChild(c);
        return c;
      });
      return { nodes, path: p, phase: i * 0.33, organIdx: i === 0 ? 0 : (i === 1 ? 2 : 3) };
    });

    // 6. One-Way Human Spec Revision comet + Evolution surge comet
    const revPath = document.getElementById('return-arc');
    const revNodes = [0, 1, 2].map((k) => {
      const c = mk('circle', { r: (4.8 - k * 1.1).toFixed(1), fill: 'var(--accent)', opacity: (0.95 - k * 0.28).toFixed(2), filter: k === 0 ? 'url(#bio-glow)' : '' });
      if (nerveG && revPath) nerveG.appendChild(c);
      return c;
    });
    const evoNodes = [0, 1, 2, 3].map((k) => {
      const c = mk('circle', { r: (6.2 - k * 1.2).toFixed(1), fill: 'var(--accent)', opacity: '0', filter: k === 0 ? 'url(#bio-glow)' : '' });
      if (nerveG && revPath) nerveG.appendChild(c);
      return c;
    });

    // 7. Reactive Weismann Fence paths + shatter shards
    const fenceA = document.getElementById('fence-line-a');
    const fenceB = document.getElementById('fence-line-b');
    const bounceOrb = document.getElementById('weismann-bounce-orb');
    const bounceRing1 = document.getElementById('weismann-shock-ring');
    const bounceRing2 = document.getElementById('weismann-shock-ring-2');
    const bounceLbl = document.getElementById('weismann-refused-lbl');
    const shardG = document.getElementById('weismann-shards');
    const shardEls = Array.from({ length: 7 }, () => {
      const c = mk('circle', { r: '3', fill: 'var(--warm)', opacity: '0' });
      if (shardG) shardG.appendChild(c);
      return c;
    });

    // Helper: Update Bayesian Brain posterior density curve & bars
    const renderPosterior = (sec, pulseBoost) => {
      if (barGi) barGi.setAttribute('width', Math.max(8, Math.round(giLevel * 82)).toString());
      if (barDt) barDt.setAttribute('width', Math.max(12, Math.round(dtLevel * 82)).toString());
      if (brainMeta) brainMeta.textContent = '54 specs · gen #' + cellGen + ' · g_i=' + giLevel.toFixed(2);
      if (postCurve && postArea) {
        // Draw smooth unimodal posterior bell inside x:[752..926], y:[192..214]
        const mean = 0.22 + giLevel * 0.55;
        const sigma = 0.12 + Math.sin(sec * 1.6) * 0.008 - pulseBoost * 0.012;
        const pts = [];
        for (let i = 0; i <= 26; i++) {
          const u = i / 26;
          const x = 752 + u * 174;
          const z = (u - mean) / Math.max(0.06, sigma);
          const h = Math.exp(-0.5 * z * z) * (18 + pulseBoost * 4);
          const y = 212 - h;
          pts.push((i === 0 ? 'M' : 'L') + x.toFixed(1) + ',' + y.toFixed(1));
        }
        const dLine = pts.join(' ');
        postCurve.setAttribute('d', dLine);
        postArea.setAttribute('d', dLine + ' L926,212 L752,212 Z');
      }
    };

    const drawFrame = (sec, dt) => {
      // 1. 3D Double Helix + RNA Polymerase gliding fork + DNA Upgrade Wave
      const polyU = (sec * 0.16) % 1;
      const polyY = 88 + polyU * 276;
      if (polyRing) {
        polyRing.setAttribute('cx', '152');
        polyRing.setAttribute('cy', polyY.toFixed(1));
        polyRing.setAttribute('opacity', (regenState.active ? 0.92 : 0.52).toFixed(2));
      }
      if (dnaUpgradeWave >= 0) {
        dnaUpgradeWave += dt * 0.95;
        if (dnaUpgradeWave > 1.3) dnaUpgradeWave = -1;
      }

      const ptsA = [], ptsB = [];
      for (let i = 0; i <= 42; i++) {
        const u = i / 42;
        const y = 84 + u * 284;
        const a = u * Math.PI * 3.2 + sec * 1.05;
        const unzip = Math.exp(-Math.pow((u - polyU) / 0.08, 2)) * 5.5;
        const amp = 27 + unzip;
        const xA = 152 + Math.sin(a) * amp;
        const xB = 152 - Math.sin(a) * amp;
        ptsA.push((i === 0 ? 'M' : 'L') + xA.toFixed(1) + ',' + y.toFixed(1));
        ptsB.push((i === 0 ? 'M' : 'L') + xB.toFixed(1) + ',' + y.toFixed(1));
      }
      strandA.setAttribute('d', ptsA.join(' '));
      strandB.setAttribute('d', ptsB.join(' '));
      rungs.forEach((r, i) => {
        const u = (i + 0.5) / rungs.length;
        const y = 84 + u * 284;
        const a = u * Math.PI * 3.2 + sec * 1.05;
        const unzip = Math.exp(-Math.pow((u - polyU) / 0.08, 2)) * 5.5;
        const amp = 27 + unzip;
        const xA = 152 + Math.sin(a) * amp;
        const xB = 152 - Math.sin(a) * amp;
        const depth = (Math.cos(a) + 1) * 0.5;
        const waveU = 1 - u; // wave travels bottom -> top
        const waveHit = dnaUpgradeWave >= 0 ? Math.exp(-Math.pow((waveU - dnaUpgradeWave) / 0.14, 2)) : 0;
        r.line.setAttribute('x1', xA.toFixed(1)); r.line.setAttribute('y1', y.toFixed(1));
        r.line.setAttribute('x2', xB.toFixed(1)); r.line.setAttribute('y2', y.toFixed(1));
        r.line.setAttribute('stroke', waveHit > 0.35 ? 'var(--accent)' : 'var(--rule-hi)');
        r.line.setAttribute('stroke-width', (1.8 + waveHit * 2.2).toFixed(1));
        r.line.setAttribute('opacity', Math.min(1, 0.32 + depth * 0.55 + waveHit * 0.5).toFixed(2));
        r.dotA.setAttribute('cx', xA.toFixed(1)); r.dotA.setAttribute('cy', y.toFixed(1));
        r.dotA.setAttribute('r', (2.8 + depth * 2.1 + waveHit * 2.4).toFixed(1));
        r.dotB.setAttribute('cx', xB.toFixed(1)); r.dotB.setAttribute('cy', y.toFixed(1));
        r.dotB.setAttribute('r', (2.8 + (1 - depth) * 2.1 + waveHit * 1.8).toFixed(1));
      });

      // 2. mRNA transcription vesicles (bursts heavily during Phase 2 of regeneration)
      const isBurst = regenState.active && regenState.t >= 0.7 && regenState.t <= 1.85;
      const mSpeed = isBurst ? 0.62 : 0.22;
      mrnaDots.forEach((d, i) => {
        if (d.burstOnly && !isBurst) {
          d.halo.setAttribute('opacity', '0');
          d.core.setAttribute('opacity', '0');
          return;
        }
        const p = (sec * mSpeed + d.phase) % 1;
        const x = 182 + p * 230;
        const startY = 128 + (i % 5) * 46;
        const y = startY * (1 - p) + 224 * p + Math.sin(p * Math.PI * 2 + i) * 7;
        const op = Math.sin(p * Math.PI);
        d.halo.setAttribute('cx', x.toFixed(1)); d.halo.setAttribute('cy', y.toFixed(1));
        d.halo.setAttribute('opacity', (op * (isBurst ? 0.35 : 0.2)).toFixed(2));
        d.core.setAttribute('cx', x.toFixed(1)); d.core.setAttribute('cy', y.toFixed(1));
        d.core.setAttribute('opacity', (op * 0.92).toFixed(2));
      });

      // 3. 4-Phase Living Cell Lifecycle (Apoptosis blebs -> Fossil Seal -> mRNA Burst -> Spring Mitosis -> Immune Handshake)
      let scale = 1.0, opacity = 1.0, blebAmt = 0, shakeBoost = 1.0, immuneVolley = 0;
      if (regenState.active) {
        regenState.t += dt;
        const rt = regenState.t;
        if (rt < 0.85) {
          // Phase 1: Apoptosis blebbing + fossil capsule launches to OCI stack
          const k = rt / 0.85;
          shakeBoost = 1.0 + k * 2.4;
          scale = 1 - k * 0.72;
          opacity = 1 - k * 0.88;
          blebAmt = Math.sin(k * Math.PI);
          if (fossilCap) {
            const fx = 486 + k * 353;
            const fy = 224 + k * 72 - Math.sin(k * Math.PI) * 34;
            fossilCap.setAttribute('cx', fx.toFixed(1));
            fossilCap.setAttribute('cy', fy.toFixed(1));
            fossilCap.setAttribute('opacity', Math.sin(k * Math.PI).toFixed(2));
          }
        } else if (rt < 1.55) {
          // Phase 2: Chamber clear, fossil sealed, mRNA transcription burst pours in
          if (!regenState.fossilStamped) {
            regenState.fossilStamped = true;
            const oldGen = cellGen;
            cellGen += 1;
            fossilFlash = 1.0;
            if (genLabel) genLabel.textContent = 'impl/ · :cycle-' + cellGen;
            if (fossilLatest) fossilLatest.textContent = ':cycle-' + oldGen + ' · 23/23 sealed';
            if (fossilPrev) fossilPrev.textContent = ':cycle-' + (oldGen - 1) + ' · :cycle-' + (oldGen - 2) + ' · :cycle-' + (oldGen - 3);
            if (fossilOlder) fossilOlder.textContent = 'provenance · infra · QDPX';
            if (statusEl) statusEl.textContent = 'Phase 2/4 Transcription: :cycle-' + oldGen + ' fossilized in GHCR; enduring organs stay online while mRNA seeds cell #' + cellGen + '...';
          }
          if (fossilCap) fossilCap.setAttribute('opacity', '0');
          scale = 0.16;
          opacity = 0.14;
        } else if (rt < 2.55) {
          // Phase 3: Spring-overshoot stem-cell mitosis
          if (regenState.phase !== 'grow') {
            regenState.phase = 'grow';
            if (statusEl) statusEl.textContent = 'Phase 3/4 Mitosis: fresh disposable cell #' + cellGen + ' regrowing cleanly from untouched DNA...';
          }
          const k = (rt - 1.55) / 1.0;
          // Damped spring overshoot: settles cleanly to 1.0 with slight elastic bloom
          const spring = 1 - Math.exp(-5.2 * k) * Math.cos(k * Math.PI * 2.1);
          scale = 0.16 + spring * 0.84;
          opacity = Math.min(1, 0.2 + k * 0.95);
        } else if (rt < 3.25) {
          // Phase 4: Synchronized immune handshake + posterior update
          if (regenState.phase !== 'handshake') {
            regenState.phase = 'handshake';
            dtLevel = Math.min(0.86, Math.max(0.58, dtLevel + (Math.random() - 0.45) * 0.08));
            if (statusEl) statusEl.textContent = 'Phase 4/4 Immune Handshake: enduring organs verify cell #' + cellGen + ' and fire Allure 3 nerve signals.';
          }
          immuneVolley = Math.sin(((rt - 2.55) / 0.7) * Math.PI);
          scale = 1.0;
          opacity = 1.0;
        } else {
          regenState.active = false;
          if (statusEl) statusEl.textContent = 'Regenerated fresh cell #' + cellGen + ' from untouched DNA (spec rev ' + specRev + '). Enduring organs never stopped.';
        }
      } else if (fossilCap) {
        fossilCap.setAttribute('opacity', '0');
      }

      // Draw organic breathing cell membrane + inner cytoskeleton
      if (cellMem) {
        const pts = [], innerPts = [];
        const N = 32;
        for (let i = 0; i < N; i++) {
          const th = (i / N) * Math.PI * 2;
          const wobble = (Math.sin(th * 3 + sec * 1.45 + regenState.seed) * 4.2 + Math.cos(th * 5 - sec * 0.95) * 2.4) * shakeBoost;
          const rad = (76 + wobble) * scale;
          const x = 486 + Math.cos(th) * rad;
          const y = 224 + Math.sin(th) * rad;
          pts.push((i === 0 ? 'M' : 'L') + x.toFixed(1) + ',' + y.toFixed(1));
          const irad = (66 + wobble * 0.5) * scale;
          innerPts.push((i === 0 ? 'M' : 'L') + (486 + Math.cos(th) * irad).toFixed(1) + ',' + (224 + Math.sin(th) * irad).toFixed(1));
        }
        cellMem.setAttribute('d', pts.join(' ') + ' Z');
        cellMem.setAttribute('opacity', opacity.toFixed(2));
        if (cellInner) {
          cellInner.setAttribute('d', innerPts.join(' ') + ' Z');
          cellInner.setAttribute('opacity', (opacity * 0.45).toFixed(2));
        }
      }
      if (cellCore) {
        cellCore.setAttribute('rx', (54 * scale + Math.sin(sec * 2) * 1.2).toFixed(1));
        cellCore.setAttribute('ry', (29 * scale + Math.sin(sec * 2) * 0.8).toFixed(1));
        cellCore.setAttribute('opacity', opacity.toFixed(2));
      }
      orgDots.forEach((d, i) => {
        const ang = d.angle + sec * (0.42 + i * 0.07) + regenState.seed;
        d.el.setAttribute('cx', (486 + Math.cos(ang) * d.rad * scale).toFixed(1));
        d.el.setAttribute('cy', (224 + Math.sin(ang) * d.rad * scale).toFixed(1));
        d.el.setAttribute('opacity', (opacity * 0.82).toFixed(2));
      });
      blebs.forEach((b) => {
        if (blebAmt > 0.02) {
          const dist = 58 + blebAmt * b.dist;
          b.el.setAttribute('cx', (486 + Math.cos(b.angle) * dist).toFixed(1));
          b.el.setAttribute('cy', (224 + Math.sin(b.angle) * dist).toFixed(1));
          b.el.setAttribute('opacity', (blebAmt * 0.9).toFixed(2));
        } else {
          b.el.setAttribute('opacity', '0');
        }
      });

      // 4. Innate Immunity orbiting leukocytes (with trailing wakes) + Active Organ Scan Beams
      probeDots.forEach((d) => {
        const ang = d.angle + sec * (regenState.active ? 0.9 : 0.52);
        d.head.setAttribute('cx', (486 + Math.cos(ang) * 126).toFixed(1));
        d.head.setAttribute('cy', (224 + Math.sin(ang) * 126).toFixed(1));
        d.trails.forEach((tr) => {
          const ta = ang - tr.lag;
          tr.el.setAttribute('cx', (486 + Math.cos(ta) * 126).toFixed(1));
          tr.el.setAttribute('cy', (224 + Math.sin(ta) * 126).toFixed(1));
        });
      });
      scanBeams.forEach((sb, i) => {
        const ping = Math.max(immuneVolley, Math.pow(Math.max(0, Math.sin((sec * 1.4 + sb.phase * Math.PI * 2))), 6));
        sb.ln.setAttribute('opacity', (0.16 + ping * 0.72).toFixed(2));
        sb.dot.setAttribute('opacity', (0.18 + ping * 0.82).toFixed(2));
        sb.dot.setAttribute('r', (2.6 + ping * 2.4).toFixed(1));
        if (organEls[i]) organEls[i].classList.toggle('firing', ping > 0.55);
      });

      // 5. Luminous Action-Potential Comets along Allure 3 Axons + Synaptic Dock Ripples
      let synBoost = immuneVolley;
      nerveComets.forEach((nc, idx) => {
        const len = nc.path.getTotalLength();
        const headP = (sec * (0.34 + immuneVolley * 0.25) + nc.phase) % 1;
        nc.nodes.forEach((node, k) => {
          const p = (headP - k * 0.036 + 1) % 1;
          const pt = nc.path.getPointAtLength(p * len);
          node.setAttribute('cx', pt.x.toFixed(1));
          node.setAttribute('cy', pt.y.toFixed(1));
        });
        // Ripple synaptic dock when comet arrives near end (headP > 0.86 or < 0.14)
        const dock = headP > 0.86 ? (headP - 0.86) / 0.14 : (headP < 0.16 ? 1 - headP / 0.16 : 0);
        if (dock > synBoost) synBoost = dock;
        const sr = synRings[idx];
        if (sr) {
          sr.setAttribute('r', (4 + dock * 11).toFixed(1));
          sr.setAttribute('opacity', (dock * 0.85).toFixed(2));
        }
      });

      // 6. Live Bayesian Brain Posterior + Fossil Flash
      renderPosterior(sec, synBoost);
      if (fossilFlash > 0) {
        fossilFlash = Math.max(0, fossilFlash - dt * 1.1);
        if (fossilFlashRect) fossilFlashRect.setAttribute('opacity', (fossilFlash * 0.45).toFixed(2));
      }

      // 7. One-Way Human Spec Revision ambient comet + triggered Evolution surge
      if (revPath) {
        const rlen = revPath.getTotalLength();
        const baseP = (sec * 0.14) % 1;
        revNodes.forEach((n, k) => {
          const p = (baseP - k * 0.02 + 1) % 1;
          const pt = revPath.getPointAtLength(p * rlen);
          n.setAttribute('cx', pt.x.toFixed(1));
          n.setAttribute('cy', pt.y.toFixed(1));
        });

        if (evolveState.active) {
          evolveState.t += dt;
          const ep = Math.min(1, evolveState.t / 1.45);
          evoNodes.forEach((n, k) => {
            const p = Math.max(0, ep - k * 0.025);
            const pt = revPath.getPointAtLength(p * rlen);
            n.setAttribute('cx', pt.x.toFixed(1));
            n.setAttribute('cy', pt.y.toFixed(1));
            n.setAttribute('opacity', (ep < 1 ? (1 - k * 0.22) : 0).toFixed(2));
          });
          if (ep >= 1 && !evolveState.upgraded) {
            evolveState.upgraded = true;
            specRev += 1;
            giLevel = Math.max(0.08, giLevel * 0.68);
            dnaUpgradeWave = 0;
            if (dnaPinEl) dnaPinEl.textContent = 'pinned SHA · rev +' + specRev;
            if (statusEl) statusEl.textContent = 'DNA Evolved (rev +' + specRev + '): spec gap g_i dropped to ' + giLevel.toFixed(2) + ' — triggering clean-room cell regeneration!';
            setTimeout(() => { if (!regenState.active) triggerRegen(); }, 450);
          }
          if (evolveState.t > 1.7) {
            evolveState.active = false;
            evoNodes.forEach((n) => n.setAttribute('opacity', '0'));
          }
        }
      }

      // 8. Reactive Elastic Weismann Fence + Shatter Physics on Reverse Patch
      let fenceBow = 0;
      if (bounceState.active) {
        bounceState.t += dt;
        const bt = bounceState.t;
        if (bt < 0.42) {
          // Projectile racing left from cell toward fence
          const k = bt / 0.42;
          const ease = k * k;
          if (bounceOrb) {
            bounceOrb.setAttribute('cx', (406 - ease * 144).toFixed(1));
            bounceOrb.setAttribute('cy', (292 - Math.sin(k * Math.PI) * 14).toFixed(1));
            bounceOrb.setAttribute('opacity', '1');
          }
          if (bounceRing1) bounceRing1.setAttribute('opacity', '0');
          if (bounceRing2) bounceRing2.setAttribute('opacity', '0');
          if (bounceLbl) bounceLbl.setAttribute('opacity', '0');
          shardEls.forEach((s) => s.setAttribute('opacity', '0'));
        } else if (bt < 1.55) {
          // Elastic barrier impact, bow oscillation, double shockwave & 7 rebounding shards!
          const tImp = bt - 0.42;
          const k = tImp / 1.13;
          fenceBow = -18 * Math.exp(-5.5 * tImp) * Math.cos(tImp * 26);
          if (bounceOrb) bounceOrb.setAttribute('opacity', '0');
          if (bounceRing1) {
            bounceRing1.setAttribute('r', (6 + k * 34).toFixed(1));
            bounceRing1.setAttribute('opacity', Math.max(0, 1 - k * 1.15).toFixed(2));
          }
          if (bounceRing2) {
            const k2 = Math.max(0, k - 0.12);
            bounceRing2.setAttribute('r', (4 + k2 * 44).toFixed(1));
            bounceRing2.setAttribute('opacity', Math.max(0, 0.85 - k2 * 1.1).toFixed(2));
          }
          if (bounceLbl) {
            bounceLbl.setAttribute('opacity', (k < 0.78 ? 1 : Math.max(0, (1 - k) * 4.5)).toFixed(2));
          }
          shardEls.forEach((s, i) => {
            const sh = bounceState.shards[i];
            if (!sh) return;
            const sx = 262 + sh.vx * tImp;
            const sy = 292 + sh.vy * tImp + 68 * tImp * tImp;
            s.setAttribute('cx', sx.toFixed(1));
            s.setAttribute('cy', sy.toFixed(1));
            s.setAttribute('r', sh.r.toFixed(1));
            s.setAttribute('opacity', Math.max(0, 1 - k * 1.25).toFixed(2));
          });
          if (tImp < 0.06 && statusEl) {
            statusEl.textContent = 'Weismann Barrier: reverse patch from impl/ deflected cleanly (EROFS / fence.sh) — germline DNA untouched.';
          }
        } else {
          bounceState.active = false;
          if (bounceOrb) bounceOrb.setAttribute('opacity', '0');
          if (bounceRing1) bounceRing1.setAttribute('opacity', '0');
          if (bounceRing2) bounceRing2.setAttribute('opacity', '0');
          if (bounceLbl) bounceLbl.setAttribute('opacity', '0');
          shardEls.forEach((s) => s.setAttribute('opacity', '0'));
        }
      }
      if (fenceA && fenceB) {
        const bx = (250 + fenceBow).toFixed(1);
        const bx2 = (258 + fenceBow * 0.85).toFixed(1);
        fenceA.setAttribute('d', 'M 250 42 L 250 220 Q ' + bx + ' 292 250 364 L 250 396');
        fenceB.setAttribute('d', 'M 258 42 L 258 220 Q ' + bx2 + ' 292 258 364 L 258 396');
      }
    };

    const qStage = new URLSearchParams(window.location.search).get('stage');
    const qIdx = qStage ? stages.findIndex((s) => s.id === qStage) : -1;
    applyStage(qIdx);
    if (reduced) {
      drawFrame(1.4, 0);
    } else {
      let lastNow = performance.now();
      const loop = (now) => {
        const rawDt = Math.min(0.05, Math.max(0, (now - lastNow) / 1000));
        lastNow = now;
        const dt = paused ? 0 : rawDt * speedMult;
        simSec += dt;
        drawFrame(simSec, dt);
        requestAnimationFrame(loop);
      };
      requestAnimationFrame(loop);
    }
  }
})();\n")

(def ^:private NAV-ITEMS
  [["index.html" "Philosophy"]
   ["adopt.html" "Adopt"]
   ["architecture.html" "Architecture"]
   ["cycles.html" "Cycles"]
   ["plugins.html" "Plugins"]
   ["method.html" "Method"]])

(def ^:dynamic *font-stylesheet*
  "https://fonts.googleapis.com/css2?family=Archivo:wght@500;600;700&family=IBM+Plex+Mono:wght@400;500&family=Source+Serif+4:opsz,wght@8..60,400;8..60,600&display=swap")

(def ^:dynamic *favicon-href* "")

(defn- layout [current-page title body]
  (str
   "<!doctype html>\n"
   "<html lang=\"en\">\n"
   "<head>\n"
   "<meta charset=\"utf-8\">\n"
   "<title>" (esc title) "</title>\n"
   "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">\n"
   (when-not (str/blank? *favicon-href*)
     (str "<link rel=\"icon\" type=\"image/svg+xml\" href=\"" *favicon-href* "\">\n"))
   "<link rel=\"preconnect\" href=\"https://fonts.googleapis.com\">\n"
   "<link rel=\"preconnect\" href=\"https://fonts.gstatic.com\" crossorigin>\n"
   "<link rel=\"stylesheet\" href=\"" (esc *font-stylesheet*) "\">\n"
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
   "    <span><a href=\"adopt.html\">Adopt</a> · <a href=\"architecture.html\">Architecture</a> · <a href=\"cycles.html\">Oracle Cycles</a> · <a href=\"from-prototype.html\">From Prototype</a> · <a href=\"plugins.html\">Core &amp; Plugins</a> · <a href=\"tokens.json\">Brand Tokens</a> · <a href=\"build-manifest.json\">Provenance</a></span>\n"
   "  </footer>\n"
   "</main>\n"
   "<div class=\"lightbox\" id=\"lightbox\" role=\"dialog\" aria-modal=\"true\" aria-label=\"Diagram viewer\">\n"
   "  <div class=\"lightbox-inner\">\n"
   "    <div class=\"lightbox-bar\"><span id=\"lightbox-caption\"></span><button type=\"button\" class=\"ghost-btn\" id=\"lightbox-close\">Close (Esc)</button></div>\n"
   "    <div class=\"lightbox-stage\"><img id=\"lightbox-img\" alt=\"\"></div>\n"
   "  </div>\n"
   "</div>\n"
   "<script src=\"assets/site.js\"></script>\n"
   "</body>\n"
   "</html>\n"))

(defn- page-index [{:keys [core-count plugin-count cycles]}]
  (let [latest (last cycles)]
    (layout
     "index.html"
     "Löyly — The Living Organism · Documentation as Source of Truth"
     (str
      "  <section class=\"section first\">\n"
      "    <div>\n"
      "      <div class=\"eyebrow\">Specification-First Engineering · The Living Organism</div>\n"
      "      <h1>Löyly</h1>\n"
      "      <p class=\"standfirst\">Most software treats code as the permanent body and documentation as an afterthought that rots. Biology works the opposite way: <strong>DNA endures across generations while individual cells are shed and regrown</strong>. Deleting and regenerating the implementation is not a catastrophe — it is a measurement.</p>\n"
      "    </div>\n"
      "    <div class=\"bio-shell\" data-tool=\"explorePhilosophy\">\n"
      "      <div class=\"bio-bar\">\n"
      "        <div class=\"tabs\" role=\"group\" aria-label=\"Living organism controls\">\n"
      "          <button type=\"button\" class=\"btn primary\" id=\"bio-play\">Play Guided Tour</button>\n"
      "          <button type=\"button\" class=\"btn\" id=\"bio-regen\">Shed &amp; Regenerate Cell</button>\n"
      "          <button type=\"button\" class=\"btn\" id=\"bio-bounce\">Test Reverse Patch</button>\n"
      "          <button type=\"button\" class=\"btn\" id=\"bio-evolve\">Evolve Spec (One-Way)</button>\n"
      "        </div>\n"
      "        <div class=\"bio-meta-row\">\n"
      "          <button type=\"button\" class=\"tab\" id=\"bio-speed\" aria-pressed=\"false\">1× Speed</button>\n"
      "          <button type=\"button\" class=\"tab\" id=\"bio-pause\" aria-pressed=\"false\">Pause</button>\n"
      "        </div>\n"
      "      </div>\n"
      "      <span class=\"status-note\" role=\"status\" id=\"bio-status\">Showing full living organism.</span>\n\n"
      "      <div class=\"bio-stage\">\n"
      "        <svg id=\"bio-canvas\" class=\"bio-svg\" viewBox=\"0 0 980 490\" role=\"img\" aria-label=\"Interactive biological diagram of Löyly: Germline DNA, Weismann Fence, Disposable Cell, Organism Organs, Innate Immunity, Bayesian Brain, and Fossil Record\">\n"
      "          <defs>\n"
      "            <filter id=\"bio-glow\" x=\"-40%\" y=\"-40%\" width=\"180%\" height=\"180%\"><feGaussianBlur stdDeviation=\"2.2\" result=\"b\"/><feMerge><feMergeNode in=\"b\"/><feMergeNode in=\"SourceGraphic\"/></feMerge></filter>\n"
      "            <marker id=\"bio-arr-ok\" viewBox=\"0 0 10 10\" refX=\"8\" refY=\"5\" markerWidth=\"6\" markerHeight=\"6\" orient=\"auto\"><path d=\"M 0 1.5 L 9 5 L 0 8.5 z\" fill=\"var(--ok)\"/></marker>\n"
      "            <marker id=\"bio-arr-acc\" viewBox=\"0 0 10 10\" refX=\"8\" refY=\"5\" markerWidth=\"6\" markerHeight=\"6\" orient=\"auto\"><path d=\"M 0 1.5 L 9 5 L 0 8.5 z\" fill=\"var(--accent)\"/></marker>\n"
      "          </defs>\n"
      "          <!-- Subtle architectural zones -->\n"
      "          <rect x=\"18\" y=\"22\" width=\"210\" height=\"388\" rx=\"12\" fill=\"var(--ground)\" stroke=\"var(--rule)\" stroke-width=\"1.2\"/>\n"
      "          <rect x=\"278\" y=\"22\" width=\"416\" height=\"388\" rx=\"12\" fill=\"var(--surface)\" stroke=\"var(--rule)\" stroke-width=\"1.2\"/>\n"
      "          <rect x=\"716\" y=\"22\" width=\"246\" height=\"388\" rx=\"12\" fill=\"var(--ground)\" stroke=\"var(--rule)\" stroke-width=\"1.2\"/>\n"
      "\n"
      "          <!-- ZONE 1: Germline DNA -->\n"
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
      "\n"
      "          <!-- ZONE 2: Weismann Barrier / Clean-Room Fence -->\n"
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
      "          </g>\n"
      "\n"
      "          <!-- ZONE 4: Enduring Organism Organs & Innate Immunity -->\n"
      "          <g id=\"zone-senses\" class=\"bio-zone\" data-zone-stage=\"3\" tabindex=\"0\" role=\"button\" aria-label=\"Focus Stage 04: Innate Immunity &amp; Organism Organs\">\n"
      "            <text x=\"486\" y=\"48\" text-anchor=\"middle\" font-size=\"13.5\" font-weight=\"700\">STERILE CELL CHAMBER</text>\n"
      "            <text x=\"486\" y=\"64\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"10.5\" fill=\"var(--muted)\">disposable soma · enduring organism organs</text>\n"
      "            <circle cx=\"486\" cy=\"224\" r=\"126\" fill=\"none\" stroke=\"var(--ok)\" stroke-width=\"1.2\" stroke-dasharray=\"4 5\" opacity=\"0.55\"/>\n"
      "            <g id=\"bio-scan-beams\"></g>\n"
      "            <g id=\"bio-probe-orbits\"></g>\n"
      "            <!-- 4 Organism Organs that survive cellular turnover -->\n"
      "            <g id=\"organ-0\" class=\"bio-organ\">\n"
      "              <rect x=\"414\" y=\"82\" width=\"144\" height=\"24\" rx=\"12\" fill=\"var(--ok-wash)\" stroke=\"var(--ok)\" stroke-width=\"1.3\"/>\n"
      "              <text x=\"486\" y=\"98\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"10\" fill=\"var(--ok)\">UX Affordances Organ</text>\n"
      "            </g>\n"
      "            <g id=\"organ-1\" class=\"bio-organ\">\n"
      "              <rect x=\"294\" y=\"212\" width=\"104\" height=\"24\" rx=\"12\" fill=\"var(--ok-wash)\" stroke=\"var(--ok)\" stroke-width=\"1.3\"/>\n"
      "              <text x=\"346\" y=\"228\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"10\" fill=\"var(--ok)\">Blind Judge</text>\n"
      "            </g>\n"
      "            <g id=\"organ-2\" class=\"bio-organ\">\n"
      "              <rect x=\"568\" y=\"212\" width=\"118\" height=\"24\" rx=\"12\" fill=\"var(--ok-wash)\" stroke=\"var(--ok)\" stroke-width=\"1.3\"/>\n"
      "              <text x=\"627\" y=\"228\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"10\" fill=\"var(--ok)\">Slot-Race / Clock</text>\n"
      "            </g>\n"
      "            <g id=\"organ-3\" class=\"bio-organ\">\n"
      "              <rect x=\"424\" y=\"342\" width=\"124\" height=\"24\" rx=\"12\" fill=\"var(--ok-wash)\" stroke=\"var(--ok)\" stroke-width=\"1.3\"/>\n"
      "              <text x=\"486\" y=\"358\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"10\" fill=\"var(--ok)\">26 Physics Probes</text>\n"
      "            </g>\n"
      "          </g>\n"
      "\n"
      "          <!-- ZONE 3: Disposable Living Cell -->\n"
      "          <g id=\"zone-cell\" class=\"bio-zone\" data-zone-stage=\"2\" tabindex=\"0\" role=\"button\" aria-label=\"Focus Stage 03: Disposable Cell\">\n"
      "            <g id=\"bio-blebs\"></g>\n"
      "            <g id=\"bio-cell-body\">\n"
      "              <path id=\"bio-cell-membrane\" d=\"M 562,224 A 76,76 0 1,0 410,224 A 76,76 0 1,0 562,224 Z\" fill=\"var(--accent-wash)\" stroke=\"var(--accent)\" stroke-width=\"2.4\"/>\n"
      "              <path id=\"bio-cell-inner\" d=\"M 552,224 A 66,66 0 1,0 420,224 A 66,66 0 1,0 552,224 Z\" fill=\"none\" stroke=\"var(--ring)\" stroke-width=\"1\" stroke-dasharray=\"3 4\"/>\n"
      "              <ellipse id=\"bio-cell-core\" cx=\"486\" cy=\"224\" rx=\"54\" ry=\"29\" fill=\"var(--surface)\" stroke=\"var(--accent)\" stroke-width=\"1.4\"/>\n"
      "            </g>\n"
      "            <text x=\"486\" y=\"220\" text-anchor=\"middle\" font-size=\"12\" font-weight=\"700\">Disposable Cell</text>\n"
      "            <text id=\"bio-cell-gen\" x=\"486\" y=\"236\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"9.5\" fill=\"var(--accent)\">impl/ · :cycle-" (esc (:cycle latest)) "</text>\n"
      "            <circle id=\"bio-fossil-capsule\" cx=\"486\" cy=\"224\" r=\"6.5\" fill=\"var(--ok)\" opacity=\"0\" filter=\"url(#bio-glow)\"/>\n"
      "          </g>\n"
      "\n"
      "          <!-- Nerve Signal Bus (Allure 3 axons) -->\n"
      "          <g id=\"zone-nerves\" class=\"bio-zone\">\n"
      "            <path id=\"axon-1\" d=\"M 558 94 C 650 94, 674 130, 734 130\" fill=\"none\" stroke=\"var(--ok)\" stroke-width=\"1.6\" marker-end=\"url(#bio-arr-ok)\"/>\n"
      "            <path id=\"axon-2\" d=\"M 686 224 L 734 162\" fill=\"none\" stroke=\"var(--ok)\" stroke-width=\"1.6\" marker-end=\"url(#bio-arr-ok)\"/>\n"
      "            <path id=\"axon-3\" d=\"M 548 354 C 656 354, 676 194, 734 194\" fill=\"none\" stroke=\"var(--ok)\" stroke-width=\"1.6\" marker-end=\"url(#bio-arr-ok)\"/>\n"
      "            <circle id=\"synapse-0\" cx=\"736\" cy=\"130\" r=\"5\" fill=\"none\" stroke=\"var(--ok)\" stroke-width=\"1.6\" opacity=\"0\"/>\n"
      "            <circle id=\"synapse-1\" cx=\"736\" cy=\"162\" r=\"5\" fill=\"none\" stroke=\"var(--ok)\" stroke-width=\"1.6\" opacity=\"0\"/>\n"
      "            <circle id=\"synapse-2\" cx=\"736\" cy=\"194\" r=\"5\" fill=\"none\" stroke=\"var(--ok)\" stroke-width=\"1.6\" opacity=\"0\"/>\n"
      "            <g id=\"bio-nerve-pulses\"></g>\n"
      "          </g>\n"
      "\n"
      "          <!-- ZONE 5A: Bayesian Brain -->\n"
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
      "            <!-- Live Posterior Density Sparkline -->\n"
      "            <rect x=\"750\" y=\"174\" width=\"178\" height=\"40\" rx=\"6\" fill=\"var(--ground)\" stroke=\"var(--rule)\"/>\n"
      "            <path id=\"bio-post-area\" d=\"M752,212 L926,212 Z\" fill=\"var(--ok-wash)\" opacity=\"0.85\"/>\n"
      "            <path id=\"bio-post-curve\" d=\"M752,212 L926,212\" fill=\"none\" stroke=\"var(--ok)\" stroke-width=\"1.8\"/>\n"
      "            <text id=\"bio-brain-meta\" x=\"839\" y=\"227\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"9.5\" fill=\"var(--muted)\">54 specs · gen #11 · g_i=0.28</text>\n"
      "          </g>\n"
      "\n"
      "          <!-- ZONE 5B: OCI Fossil Record -->\n"
      "          <g id=\"zone-fossil\" class=\"bio-zone\" data-zone-stage=\"4\" tabindex=\"0\" role=\"button\" aria-label=\"Focus Stage 05: OCI 1.1 Fossil Record\">\n"
      "            <rect x=\"736\" y=\"248\" width=\"206\" height=\"142\" rx=\"10\" fill=\"var(--surface)\" stroke=\"var(--rule-hi)\" stroke-width=\"1.6\"/>\n"
      "            <text x=\"839\" y=\"271\" text-anchor=\"middle\" font-size=\"13.5\" font-weight=\"700\">OCI 1.1 Fossil Record</text>\n"
      "            <rect x=\"752\" y=\"284\" width=\"174\" height=\"24\" rx=\"5\" fill=\"var(--ok-wash)\" stroke=\"var(--ok)\" stroke-width=\"1\"/>\n"
      "            <rect id=\"bio-fossil-flash\" x=\"752\" y=\"284\" width=\"174\" height=\"24\" rx=\"5\" fill=\"var(--ok)\" opacity=\"0\"/>\n"
      "            <text id=\"bio-fossil-latest\" x=\"839\" y=\"300\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"10.5\" fill=\"var(--ok)\">:cycle-" (esc (:cycle latest)) " · " (esc (:score latest)) " sealed</text>\n"
      "            <rect x=\"752\" y=\"315\" width=\"174\" height=\"22\" rx=\"5\" fill=\"var(--ground)\" stroke=\"var(--rule)\"/>\n"
      "            <text id=\"bio-fossil-prev\" x=\"839\" y=\"330\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"10\" fill=\"var(--muted)\">:cycle-10 · :cycle-09 · :cycle-08</text>\n"
      "            <rect x=\"752\" y=\"344\" width=\"174\" height=\"22\" rx=\"5\" fill=\"var(--sunken)\" stroke=\"var(--rule)\"/>\n"
      "            <text id=\"bio-fossil-older\" x=\"839\" y=\"359\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"10\" fill=\"var(--muted)\">provenance · infra · QDPX</text>\n"
      "          </g>\n"
      "\n"
      "          <!-- One-Way Human Spec Revision Arc -->\n"
      "          <g id=\"zone-return\" class=\"bio-zone\">\n"
      "            <path id=\"return-arc\" d=\"M 839 390 L 839 448 Q 839 464 820 464 L 142 464 Q 123 464 123 448 L 123 414\" fill=\"none\" stroke=\"var(--accent)\" stroke-width=\"2\" stroke-dasharray=\"6 5\" marker-end=\"url(#bio-arr-acc)\"/>\n"
      "            <rect x=\"354\" y=\"450\" width=\"272\" height=\"24\" rx=\"12\" fill=\"var(--accent-wash)\" stroke=\"var(--accent)\" stroke-width=\"1.2\"/>\n"
      "            <text x=\"490\" y=\"466\" text-anchor=\"middle\" class=\"bio-mono\" font-size=\"10.5\" font-weight=\"500\" fill=\"var(--accent)\">ONE-WAY HUMAN SPEC REVISION (EVOLUTION)</text>\n"
      "          </g>\n"
      "        </svg>\n"
      "      </div>\n"
      "      <div class=\"bio-pan-hint\">Swipe diagram ↔ or tap a stage pill to pan</div>\n\n"
      "      <div class=\"tabs bio-stages\" role=\"group\" aria-label=\"Biological layer stages\">\n"
      "        <button type=\"button\" class=\"tab\" data-bio-stage=\"-1\" aria-pressed=\"true\">Full Organism</button>\n"
      "        <button type=\"button\" class=\"tab\" data-bio-stage=\"0\" aria-pressed=\"false\">01 · Germline DNA</button>\n"
      "        <button type=\"button\" class=\"tab\" data-bio-stage=\"1\" aria-pressed=\"false\">02 · Weismann Fence</button>\n"
      "        <button type=\"button\" class=\"tab\" data-bio-stage=\"2\" aria-pressed=\"false\">03 · Disposable Cell</button>\n"
      "        <button type=\"button\" class=\"tab\" data-bio-stage=\"3\" aria-pressed=\"false\">04 · Senses &amp; Organs</button>\n"
      "        <button type=\"button\" class=\"tab\" data-bio-stage=\"4\" aria-pressed=\"false\">05 · Brain &amp; Fossils</button>\n"
      "      </div>\n\n"
      "      <div class=\"bio-caption\">\n"
      "        <span class=\"bio-badge\" id=\"bio-cap-badge\">Living Organism · Full Cycle</span>\n"
      "        <h3 id=\"bio-cap-title\">DNA endures. Cells turn over. Organs remember. Generations evolve.</h3>\n"
      "        <p id=\"bio-cap-body\">Click any biological region in the diagram, play the guided tour, shed and regrow the cell, test a reverse patch against Weismann's Fence, or evolve the spec one-way.</p>\n"
      "      </div>\n"
      "    </div>\n"
      "    <div class=\"actions\">\n"
      "      <a class=\"btn primary\" href=\"adopt.html\">Adopt À La Carte →</a>\n"
      "      <a class=\"btn\" href=\"architecture.html\">View Architecture</a>\n"
      "      <a class=\"btn\" href=\"cycles.html\">Replay " (count cycles) " Fossil Generations</a>\n"
      "    </div>\n"
      "  </section>\n\n"
      "  <section class=\"section\">\n"
      "    <div class=\"section-head\">\n"
      "      <div class=\"eyebrow\">Biological Vocabulary · docs/wow/architecture.md §1</div>\n"
      "      <h2>How every biological role maps to the repository.</h2>\n"
      "      <p>The metaphor is not decorative — every layer below has a concrete lifespan and an exact physical location in the repository.</p>\n"
      "    </div>\n"
      "    <div class=\"table-wrap\">\n"
      "      <table class=\"vocab-table\">\n"
      "        <thead><tr><th>Biological Layer</th><th>Role in Löyly</th><th>Lifespan</th><th>Location</th></tr></thead>\n"
      "        <tbody>\n"
      "          <tr><td><strong>Organism</strong></td><td data-label=\"Role\">The living system — enduring identity, users, state, senses, and lineage.</td><td data-label=\"Lifespan\">Stays alive continuously</td><td data-label=\"Location\">Repo root + GHCR <code>:cycle-NN</code></td></tr>\n"
      "          <tr><td><strong>Germline DNA</strong></td><td data-label=\"Role\">Stack-free multimodal source of truth pinned by git SHA (wiki, Gherkin, Allium 3, affordances, brand tokens).</td><td data-label=\"Lifespan\">Evolves deliberately</td><td data-label=\"Location\"><code>raw/</code>, <code>docs/wiki/</code>, <code>docs/plan/</code></td></tr>\n"
      "          <tr><td><strong>Disposable Cell</strong></td><td data-label=\"Role\">Implementation grown fresh per slice and replaced cleanly in circulation.</td><td data-label=\"Lifespan\">Disposable (cellular turnover)</td><td data-label=\"Location\"><code>impl/</code> → <code>:cycle-NN</code> OCI</td></tr>\n"
      "          <tr><td><strong>Innate Immunity</strong></td><td data-label=\"Role\">Universal physics senses true for any service (fuzz, chaos, SIGKILL, EROFS, coverage).</td><td data-label=\"Lifespan\">Universal across cells</td><td data-label=\"Location\"><code>loyly.probes.*</code></td></tr>\n"
      "          <tr><td><strong>Organism Organs</strong></td><td data-label=\"Role\">Domain senses belonging to the organism (UX affordances, slot-race, blind refusal, guest clock).</td><td data-label=\"Lifespan\">Outlives any cell</td><td data-label=\"Location\"><code>harness/project/&lt;org&gt;/</code></td></tr>\n"
      "          <tr><td><strong>Nerve Signal Bus</strong></td><td data-label=\"Role\">Versioned schemas connecting DNA contracts and sensory organs without coupling.</td><td data-label=\"Lifespan\">Stable contracts</td><td data-label=\"Location\"><code>checklist.json</code>, Allure 3, OCI 1.1</td></tr>\n"
      "          <tr><td><strong>Bayesian Brain</strong></td><td data-label=\"Role\">Hierarchical posterior separating spec gaps (<code>g_i</code>) from noisy draws (<code>δ_t</code>).</td><td data-label=\"Lifespan\">Post-cycle, strictly one-way</td><td data-label=\"Location\"><code>bin/loyly-clj posterior-scicloj</code></td></tr>\n"
      "        </tbody>\n"
      "      </table>\n"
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
      "      <div class=\"plate-canvas\"><img src=\"diagrams/core-vs-plugins-overview.jpg\" alt=\"Löyly Architecture — Core Principles vs. Optional Plugins\" data-zoom></div>\n"
      "      <div class=\"plate-hint\">Swipe diagram ↔ or tap Full size to inspect</div>\n"
      "      <figcaption class=\"plate-cap\"><span>Every optional plugin communicates over small versioned schemas.</span><a href=\"plugins.html\">Browse all " plugin-count " plugins →</a></figcaption>\n"
      "    </figure>\n"
      "  </section>\n\n"
      "  <section class=\"section\">\n"
      "    <div class=\"section-head\">\n"
      "      <div class=\"eyebrow\">Read Next</div>\n"
      "      <h2>Explore by role or question.</h2>\n"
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
      "      <a class=\"card card-link card-warm\" href=\"cycles.html\">\n"
      "        <h3>Oracle Cycles (" (count cycles) " Generations)</h3>\n"
      "        <p>Step through filed clean-room generations (" (esc (:cycle (first cycles))) "–" (esc (:cycle latest)) "), inspect verbatim grader evidence, and diff any two generations side by side.</p>\n"
      "        <span class=\"go\">Launch cycle replay →</span>\n"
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
    "      <div class=\"plate-canvas\"><img src=\"diagrams/adopt-decision-tree.svg\" alt=\"Löyly À La Carte Adoption Decision Tree\" data-zoom></div>\n"
    "      <div class=\"plate-hint\">Swipe diagram ↔ or tap Full size to inspect</div>\n"
    "    </figure>\n"
    "  </section>\n\n"
    "  <section class=\"section\">\n"
    "    <div class=\"section-head\">\n"
    "      <div class=\"eyebrow\">Six Standalone Modules</div>\n"
    "      <h2>What you bring vs. what you skip.</h2>\n"
    "    </div>\n"
    "    <div class=\"table-wrap\">\n"
    "      <table class=\"vocab-table\">\n"
    "        <thead><tr><th>Module</th><th>What You Bring</th><th>What You Can Skip</th><th>Entrypoint</th></tr></thead>\n"
    "        <tbody>\n"
    "          <tr><td><strong>A · Discovery</strong></td><td data-label=\"Bring\">Raw domain evidence (mail, interviews, rules, incidents)</td><td data-label=\"Skip\">Executable specs, harness, OCI, posterior</td><td data-label=\"Entrypoint\"><code>raw/ → docs/wiki/</code></td></tr>\n"
    "          <tr><td><strong>B · Slice Spec &amp; UX</strong></td><td data-label=\"Bring\">Slice specs, <code>affordances.yaml</code>, DTCG <code>tokens.json</code></td><td data-label=\"Skip\">Clean-room rebuilds, Pi, OCI, posterior</td><td data-label=\"Entrypoint\"><code>bin/loyly-clj affordances check</code></td></tr>\n"
    "          <tr><td><strong>C · Clean-Room Cycle</strong></td><td data-label=\"Bring\">Any spec format + any coding agent</td><td data-label=\"Skip\">Gherkin, Pi, OCI referrers, Bayesian model</td><td data-label=\"Entrypoint\"><code>skills/loyly-cycle/SKILL.md</code></td></tr>\n"
    "          <tr><td><strong>D · Layered Senses</strong></td><td data-label=\"Bring\">Running service or OCI image</td><td data-label=\"Skip\">Clean-room rebuilds, discovery wiki</td><td data-label=\"Entrypoint\"><code>bin/loyly-clj measure</code></td></tr>\n"
    "          <tr><td><strong>E · Evidence OCI 1.1</strong></td><td data-label=\"Bring\">Built image + Allure results</td><td data-label=\"Skip\">Pi worker, Bayesian posterior</td><td data-label=\"Entrypoint\"><code>bin/loyly-oci-scan</code></td></tr>\n"
    "          <tr><td><strong>F · Bayesian Posterior</strong></td><td data-label=\"Bring\">Scored multi-cycle run history</td><td data-label=\"Skip\">Everything else</td><td data-label=\"Entrypoint\"><code>bin/loyly-clj posterior-scicloj</code></td></tr>\n"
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
    "      <div class=\"plate-canvas\"><img src=\"diagrams/three-level-spec-design-cycle.jpg\" alt=\"Löyly Human-Centered Clean-Room Architecture (ISO 9241-210 + Design Compiler)\" data-zoom></div>\n"
    "      <div class=\"plate-hint\">Swipe diagram ↔ or tap Full size to inspect</div>\n"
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
    "      <div class=\"plate-canvas\"><img src=\"diagrams/c4-context.svg\" alt=\"Löyly C4 System Context\" data-zoom></div>\n"
    "      <div class=\"plate-hint\">Swipe diagram ↔ or tap Full size to inspect</div>\n"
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
    "        <div class=\"plate-canvas\"><img src=\"diagrams/c4-containers-overview.jpg\" alt=\"C4 Container View — Core Harness &amp; Plugin Ecosystem\" data-zoom></div>\n"
    "        <div class=\"plate-hint\">Swipe diagram ↔ or tap image to inspect</div>\n"
    "        <div class=\"plate-cap\"><span>Core harness surrounded by opt-in plugins and zero-coupling external RDM validation.</span><a href=\"diagrams/c4-containers-overview.jpg\" target=\"_blank\" rel=\"noreferrer\">Open JPG ↗</a></div>\n"
    "      </div>\n"
    "      <div data-panel=\"containers-technical\" hidden>\n"
    "        <div class=\"plate-canvas\"><img src=\"diagrams/c4-containers-mermaid.png\" alt=\"C4 Container Graph (Technical)\" data-zoom></div>\n"
    "        <div class=\"plate-hint\">Swipe diagram ↔ or tap image to inspect</div>\n"
    "        <div class=\"plate-cap\"><span>Technical container graph showing data flows between Core CLI, Durable Worker, Sandboxes, SQLite, Plugins, and GHCR.</span><a href=\"diagrams/c4-containers-mermaid.png\" target=\"_blank\" rel=\"noreferrer\">Open PNG ↗</a></div>\n"
    "      </div>\n"
    "      <div data-panel=\"containers-bus\" hidden>\n"
    "        <div class=\"plate-canvas\"><img src=\"diagrams/c4-containers.svg\" alt=\"C4 Container View — Schema Interoperability Bus\" data-zoom></div>\n"
    "        <div class=\"plate-hint\">Swipe diagram ↔ or tap image to inspect</div>\n"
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
    "      <div class=\"plate-canvas\"><img src=\"diagrams/cycle-validation-flow.jpg\" alt=\"Clean-Room Cycle, Optional Plugins &amp; External Validation\" data-zoom></div>\n"
    "      <div class=\"plate-hint\">Swipe diagram ↔ or tap Full size to inspect</div>\n"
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
    "      <table class=\"vocab-table\">\n"
    "        <thead><tr><th>Core Layer</th><th>Location</th><th>Principle</th></tr></thead>\n"
    "        <tbody>\n"
    "          <tr><td><strong>Immutable Evidence</strong></td><td data-label=\"Location\"><code>raw/</code></td><td data-label=\"Principle\">Original domain material; never edited after capture.</td></tr>\n"
    "          <tr><td><strong>Domain Truth</strong></td><td data-label=\"Location\"><code>docs/wiki/</code></td><td data-label=\"Principle\">Source-cited domain knowledge with zero stack leakage.</td></tr>\n"
    "          <tr><td><strong>Slice Specifications</strong></td><td data-label=\"Location\"><code>docs/plan/</code></td><td data-label=\"Principle\">Stamped Gherkin scenarios, stack-free Allium 3 models, DTCG tokens, UX affordances, and decisions.</td></tr>\n"
    "          <tr><td><strong>Shared 3-Repo Oracle</strong></td><td data-label=\"Location\"><code>harness/*.{sh,clj}</code></td><td data-label=\"Principle\">Self-check, fencing, offline gate, deterministic scoring (" legacy-count " oracle scenarios).</td></tr>\n"
    "          <tr><td><strong>Core Cycle Harness</strong></td><td data-label=\"Location\"><code>harness/loyly-clj/</code></td><td data-label=\"Principle\">Clean-room orchestration, Malli formal spine, Evidence Auditor (" core-count " executable scenarios).</td></tr>\n"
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
    "      <div class=\"plate-canvas\"><img class=\"portrait-img\" src=\"diagrams/discovery-pipeline.svg\" alt=\"Qualitative Discovery Pipeline\" data-zoom></div>\n"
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
          (fs/copy (:path tokens) (fs/path staging "tokens.json") {:replace-existing true})
          (spit (str (fs/path staging "data/cycles.json")) cycles-json)
          (doseq [{:keys [file path]} diagrams]
            (fs/copy path (fs/path staging "diagrams" file) {:replace-existing true}))
          (doseq [{:keys [file path]} guides]
            (fs/copy path (fs/path staging "guides" file) {:replace-existing true}))
          (let [fav-bg (str/replace (tok tokens "primary") "#" "%23")
                fav-fg (str/replace (tok tokens "primary-foreground") "#" "%23")
                fav-uri (str "data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 32 32'%3E%3Crect width='32' height='32' rx='8' fill='" fav-bg "'/%3E%3Cpath d='M10 8h4v13h8v3H10z' fill='" fav-fg "'/%3E%3C/svg%3E")]
            (binding [*font-stylesheet* (or (:font-stylesheet tokens) *font-stylesheet*)
                      *favicon-href* fav-uri]
              (spit (str (fs/path staging "index.html")) (page-index ctx))
              (spit (str (fs/path staging "cycles.html")) (page-cycles ctx))
              (spit (str (fs/path staging "adopt.html")) (page-adopt))
              (spit (str (fs/path staging "architecture.html")) (page-architecture ctx))
              (spit (str (fs/path staging "plugins.html")) (page-plugins ctx))
              (spit (str (fs/path staging "method.html")) (page-method ctx))
              (spit (str (fs/path staging "from-prototype.html")) (page-from-prototype ctx))))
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
