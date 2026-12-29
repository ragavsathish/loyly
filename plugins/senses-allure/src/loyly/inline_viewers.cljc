(ns loyly.inline-viewers
  "Self-contained zero-CDN offline text/html preview generators for Löyly schemas
   (CodeScene health, OpenTelemetry spans, W3C DTCG tokens, affordances, OpenAPI,
   and Ash Mermaid diagrams) with Playwright-style one-click redirects to Mermaid Live,
   Swagger UI/Editor, and static-site artifact viewers (.cljc)."
  (:require [clojure.string :as str]
            [loyly.hjson :as hjson])
  #?(:clj (:import [java.io ByteArrayOutputStream]
                   [java.net URLEncoder]
                   [java.util Base64]
                   [java.util.zip Deflater])))

(defn esc
  "Escape HTML special characters."
  [s]
  (-> (str (or s ""))
      (str/replace "&" "&amp;")
      (str/replace "<" "&lt;")
      (str/replace ">" "&gt;")
      (str/replace "\"" "&quot;")))

(defn safe-script-json
  "Serialize data for safe embedding inside an inline <script> tag."
  [v]
  (-> (hjson/compact-json v)
      (str/replace "<" "\\u003c")
      (str/replace ">" "\\u003e")))

(def ^:private FAVICON
  "<link rel=\"icon\" href=\"data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 16 16'%3E%3Ccircle cx='8' cy='8' r='7' fill='%23C94C18'/%3E%3C/svg%3E\">")

(def ^:private BASE-CSS
  (str ":root{--bg:#FFFDFB;--card:#FFFFFF;--surface:#F7F0EB;--sunken:#F0E6DF;--fg:#190F0A;--muted:#725E55;"
       "--primary:#C94C18;--ember-bg:#F9ECE1;--success:#1F6B46;--success-bg:#E1F2E7;--danger:#E7000B;--danger-bg:#FFEAE7;"
       "--border:#E6DCD4;--border-strong:#CBBAAF;--font:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;"
       "--mono:ui-monospace,SFMono-Regular,Menlo,monospace}"
       "@media(prefers-color-scheme:dark){:root{--bg:#1C1C1E;--card:#262321;--surface:#2F2A27;--sunken:#1E1A18;--fg:#F5EDE8;--muted:#B8A79E;"
       "--primary:#EB713B;--ember-bg:#3B2014;--success:#6EE7B7;--success-bg:#143524;--danger:#FCA5A5;--danger-bg:#3D1517;"
       "--border:#3D3530;--border-strong:#5A4E47}}"
       ":root.dark{--bg:#1C1C1E;--card:#262321;--surface:#2F2A27;--sunken:#1E1A18;--fg:#F5EDE8;--muted:#B8A79E;"
       "--primary:#EB713B;--ember-bg:#3B2014;--success:#6EE7B7;--success-bg:#143524;--danger:#FCA5A5;--danger-bg:#3D1517;"
       "--border:#3D3530;--border-strong:#5A4E47}"
       "*{box-sizing:border-box}body{margin:0;padding:10px;background:var(--bg);color:var(--fg);font-family:var(--font);font-size:12px;line-height:1.4}"
       "h1,h2,h3{margin:0 0 6px;font-weight:700;color:var(--fg)}h1{font-size:15px;display:flex;align-items:center;gap:6px;flex-wrap:wrap}"
       "h3{font-size:12.5px;margin-top:8px}"
       ".meta{color:var(--muted);font-size:11.5px;margin-bottom:8px}"
       ".kpis{display:grid;grid-template-columns:repeat(auto-fit,minmax(100px,1fr));gap:6px;margin-bottom:8px}"
       ".kpi{background:var(--surface);border:1px solid var(--border);border-radius:8px;padding:6px 8px;color:var(--fg)}"
       ".kpi .l{font-size:10px;color:var(--muted);text-transform:uppercase}.kpi .v{font-size:15px;font-weight:700;margin-top:1px;color:var(--fg)}"
       ".pill{display:inline-flex;padding:1px 7px;border-radius:999px;font-size:10.5px;font-weight:700;white-space:nowrap}"
       ".pill.ok{background:var(--success-bg);color:var(--success)}.pill.bad{background:var(--danger-bg);color:var(--danger)}"
       ".pill.ember{background:var(--ember-bg);color:var(--primary)}.pill.muted{background:var(--sunken);color:var(--muted)}"
       ".tbl-wrap{overflow-x:auto;-webkit-overflow-scrolling:touch;border:1px solid var(--border);border-radius:8px;background:var(--card);margin-bottom:8px}"
       "table{width:100%;border-collapse:collapse;background:var(--card);color:var(--fg)}"
       "th,td{text-align:left;padding:5px 8px;border-bottom:1px solid var(--border);vertical-align:top;color:var(--fg)}"
       "th{background:var(--surface);font-size:10px;text-transform:uppercase;color:var(--muted);white-space:nowrap}"
       ".nw{white-space:nowrap}code,pre{font-family:var(--mono);font-size:11px;color:var(--fg)}"
       "pre{background:var(--sunken);border:1px solid var(--border);border-radius:6px;padding:8px;overflow:auto;margin:6px 0 0;max-height:240px}"
       ".card{background:var(--card);color:var(--fg);border:1px solid var(--border);border-radius:8px;padding:9px;margin-bottom:8px}"
       ".bar{display:flex;gap:6px;flex-wrap:wrap;align-items:center;margin:6px 0 8px}"
       ".sticky-bar{position:sticky;top:0;z-index:2;background:var(--bg);padding:5px 0;margin-bottom:8px;border-bottom:1px solid var(--border)}"
       ".btn{display:inline-flex;align-items:center;gap:4px;padding:4px 8px;border-radius:7px;border:1px solid var(--border-strong);background:var(--card);color:var(--fg);text-decoration:none;font-size:11px;font-weight:600;cursor:pointer;white-space:nowrap}"
       ".btn:hover,.btn.act{background:var(--ember-bg);border-color:var(--primary);color:var(--primary)}"
       ".btn.pri{background:var(--primary);color:#FFF9F4;border-color:var(--primary)}.btn.pri:hover{color:#FFF9F4}"
       ".swatches{display:grid;grid-template-columns:repeat(auto-fill,minmax(115px,1fr));gap:7px;margin-bottom:10px}"
       ".sw{border:1px solid var(--border);border-radius:8px;overflow:hidden;background:var(--card);color:var(--fg)}"
       ".sw-c{height:28px;border-bottom:1px solid var(--border)}.sw-m{padding:5px 7px;font-size:11px;color:var(--fg)}"))

(def ^:private DARK-SYNC-JS
  "(function(){var m=getComputedStyle(document.body).backgroundColor.match(/\\d+/g);if(m&&(+m[0]*299+ +m[1]*587+ +m[2]*114)/1000<128)document.documentElement.classList.add('dark');})();")

(defn page-html
  "Wrap body and optional inline JS in a self-contained zero-CDN HTML document."
  ([title body] (page-html title body nil))
  ([title body script-js]
   (str "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">"
        "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
        FAVICON "<title>" (esc title) "</title><style>" BASE-CSS "</style></head><body>"
        body "<script>" DARK-SYNC-JS (or script-js "") "</script></body></html>")))

(defn url-encode
  "Percent-encode a URL query value."
  [s]
  #?(:clj (URLEncoder/encode (str (or s "")) "UTF-8")
     :cljs (js/encodeURIComponent (str (or s "")))))

(defn- zlib-deflate-bytes [^bytes input]
  #?(:clj (let [def (Deflater. Deflater/BEST_COMPRESSION)
                out (ByteArrayOutputStream.)
                buf (byte-array 1024)]
            (.setInput def input)
            (.finish def)
            (while (not (.finished def))
              (let [n (.deflate def buf)]
                (when (pos? n) (.write out buf 0 n))))
            (.end def)
            (.toByteArray out))
     :cljs input))

(defn mermaid-live-url
  "Encode Mermaid source into a Mermaid Live #pako: URL (mode: \"edit\" or \"view\")."
  ([source] (mermaid-live-url source "edit"))
  ([source mode]
   (let [payload (hjson/compact-json {"code" (str (or source ""))
                                      "mermaid" {"theme" "default"}
                                      "autoSync" true
                                      "updateDiagram" true})
         encoded #?(:clj (.encodeToString (.withoutPadding (Base64/getUrlEncoder))
                                          (zlib-deflate-bytes (.getBytes payload "UTF-8")))
                    :cljs (js/btoa payload))]
     (str "https://mermaid.live/" mode "#pako:" encoded))))

(defn- join-public-url [base rel]
  (when (and (string? base) (not (str/blank? base)))
    (str (str/replace base #"/+$" "") "/" (str/replace rel #"^/+" ""))))

(defn swagger-ui-url
  "Return Swagger UI viewer redirect URL for a public OpenAPI JSON/YAML URL."
  [spec-url]
  (when spec-url (str "https://petstore.swagger.io/?url=" (url-encode spec-url))))

(defn swagger-editor-url
  "Return Swagger Editor redirect URL for a public OpenAPI JSON/YAML URL."
  [spec-url]
  (when spec-url (str "https://editor.swagger.io/?url=" (url-encode spec-url))))

(defn jsoncrack-url
  "Return JSON Crack visual graph redirect URL for a public JSON or YAML URL."
  [asset-url]
  (when asset-url (str "https://jsoncrack.com/editor?json=" (url-encode asset-url))))

(defn- ext-btn [href label primary?]
  (when href
    (str "<a class=\"btn" (if primary? " pri" "") "\" href=\"" (esc href)
         "\" target=\"_blank\" rel=\"noopener noreferrer\">" (esc label) "</a>")))

(defn- link-bar [buttons]
  (let [rendered (remove nil? buttons)]
    (when (seq rendered)
      (str "<div class=\"bar\">" (apply str rendered) "</div>"))))

(defn- kpi-box [label value]
  (str "<div class=\"kpi\"><div class=\"l\">" (esc label) "</div><div class=\"v\">" (esc value) "</div></div>"))

(defn- format-findings [findings]
  (let [joined (str/join "; " (map #(if (string? %) % (or (get % "title") (get % "category") ""))
                                   (or findings [])))]
    (if (str/blank? joined) "—" joined)))

(defn- code-health-row [floor f]
  (let [score (double (or (get f "score") 0))
        ok? (>= score floor)]
    (str "<tr><td class=\"nw\"><code>" (esc (get f "path")) "</code></td>"
         "<td class=\"nw\"><strong>" (format "%.2f" score) "</strong></td>"
         "<td class=\"nw\"><span class=\"pill " (if ok? "ok" "bad") "\">" (if ok? "10.00 OK" "BELOW") "</span></td>"
         "<td>" (esc (format-findings (get f "findings"))) "</td></tr>")))

(defn- code-health-kpis [data files floor]
  (let [passed-n (or (get data "passed_count")
                     (count (filter #(>= (double (or (get % "score") 0)) floor) files)))
        min-obs (double (or (get data "min_observed") 0))]
    (str (kpi-box "Files Checked" (count files))
         (kpi-box "At / Above Floor" (str passed-n "/" (count files)))
         (kpi-box "Min Observed" (format "%.2f" min-obs))
         (kpi-box "Below Floor" (count (or (get data "below_floor") []))))))

(defn render-code-health-html
  "Render a zero-CDN interactive CodeScene health heatmap HTML document."
  ([data] (render-code-health-html data nil))
  ([data {:keys [public-base-url]}]
   (let [files (sort-by (juxt #(double (or (get % "score") 0)) #(str (get % "path"))) (or (get data "files") []))
         floor (double (or (get data "min_score") 10))
         passed? (boolean (get data "passed"))
         raw-url (join-public-url public-base-url "artifacts/code-health.json")
         bar (link-bar [(ext-btn (jsoncrack-url raw-url) "Visualize in JSON Crack ↗" true)
                        (ext-btn raw-url "Raw code-health.json ↗" false)])]
     (page-html "CodeScene Health Viewer"
                (str "<h1>CodeScene Code Health <span class=\"pill " (if passed? "ok" "bad") "\">"
                     (if passed? "PASSED" "BELOW FLOOR") "</span></h1>"
                     "<div class=\"meta\">Cycle " (esc (get data "cycle")) " · Floor >= " (format "%.2f" floor) "</div>"
                     bar
                     "<div class=\"kpis\">" (code-health-kpis data files floor) "</div>"
                     "<div class=\"tbl-wrap\"><table><thead><tr><th>File</th><th>Score</th><th>Status</th><th>Findings</th></tr></thead><tbody>"
                     (apply str (map #(code-health-row floor %) files)) "</tbody></table></div>")))))

(defn- percentile [sorted-nums p]
  (if (empty? sorted-nums)
    0.0
    (nth sorted-nums (min (dec (count sorted-nums)) (int (Math/floor (* (dec (count sorted-nums)) p)))))))

(defn- status-pill-class [st]
  (cond (nil? st) "muted" (>= st 500) "bad" (>= st 400) "ember" :else "ok"))

(defn- span-row [max-dur s]
  (let [dur (double (or (get s "durationMs") (get s "duration_ms") 0))
        st (get-in s ["attributes" "http.status_code"])
        w (max 6.0 (min 100.0 (* 100.0 (/ dur max-dur))))
        tid (let [t (str (get s "traceId"))] (subs t 0 (min 10 (count t))))]
    (str "<tr><td class=\"nw\"><strong>" (esc (or (get s "name") "span")) "</strong> <code>" (esc tid) "</code></td>"
         "<td class=\"nw\"><span class=\"pill " (status-pill-class st) "\">" (esc (or st "ok")) "</span></td>"
         "<td class=\"nw\"><code>" (format "%.2f ms" dur) "</code></td>"
         "<td style=\"min-width:90px\"><div style=\"background:var(--sunken);height:8px;border-radius:999px;overflow:hidden\">"
         "<div style=\"height:100%;width:" (format "%.1f" w) "%;background:var(--primary)\"></div></div></td></tr>")))

(defn render-otel-waterfall-html
  "Render a zero-CDN OpenTelemetry span waterfall HTML document."
  [spans title]
  (let [durs (vec (sort (map #(double (or (get % "durationMs") (get % "duration_ms") 0)) spans)))
        max-dur (max 1.0 (if (seq durs) (peek durs) 1.0))
        errs (count (filter #(>= (long (or (get-in % ["attributes" "http.status_code"]) 200)) 500) spans))
        heading (or title "OpenTelemetry Trace Waterfall")]
    (page-html heading
               (str "<h1>" (esc heading) " <span class=\"pill ember\">" (count spans) " spans</span></h1>"
                    "<div class=\"kpis\">"
                    (kpi-box "Spans" (count spans))
                    (kpi-box "p50" (format "%.2f ms" (percentile durs 0.5)))
                    (kpi-box "p95" (format "%.2f ms" (percentile durs 0.95)))
                    (kpi-box "5xx" errs)
                    "</div><div class=\"tbl-wrap\"><table><thead><tr><th>Span</th><th>HTTP</th><th>Dur</th><th>Timeline</th></tr></thead><tbody>"
                    (apply str (map #(span-row max-dur %) (take 200 spans))) "</tbody></table></div>"))))

(defn- swatch-card [[k v]]
  (let [hex (or (get-in v ["$value" "hex"]) "")]
    (str "<div class=\"sw\"><div class=\"sw-c\" style=\"background:" (esc hex) "\"></div>"
         "<div class=\"sw-m\"><div><strong>" (esc k) "</strong></div>"
         "<div><code>" (esc hex) "</code></div></div></div>")))

(defn- short-desc [txt]
  (when (and (string? txt) (not (str/blank? txt)))
    (let [s (str/trim txt)]
      (if (> (count s) 110) (str (subs s 0 107) "...") s))))

(defn render-tokens-html
  "Render a zero-CDN W3C DTCG design-token swatch board."
  ([tokens] (render-tokens-html tokens nil))
  ([tokens {:keys [public-base-url]}]
   (let [colors (sort-by key (or (get tokens "color") {}))
         light (remove #(str/starts-with? (key %) "dark-") colors)
         dark (filter #(str/starts-with? (key %) "dark-") colors)
         raw-url (join-public-url public-base-url "artifacts/tokens.json")
         bar (link-bar [(ext-btn (jsoncrack-url raw-url) "JSON Crack ↗" true)
                        (ext-btn raw-url "Raw tokens.json ↗" false)])]
     (page-html "Löyly DTCG Design Tokens"
                (str "<h1>W3C DTCG Design Tokens <span class=\"pill ember\">" (count colors) " colors</span></h1>"
                     (when-let [d (short-desc (get tokens "$description"))]
                       (str "<div class=\"meta\">" (esc d) "</div>"))
                     bar
                     "<h3>Light Surface Palette</h3><div class=\"swatches\">" (apply str (map swatch-card light)) "</div>"
                     "<h3>Dark Timber Palette</h3><div class=\"swatches\">" (apply str (map swatch-card dark)) "</div>")))))

(defn- extract-yaml-values [yaml-text re]
  (->> (re-seq re (str (or yaml-text ""))) (map second) distinct (take 8) vec))

(defn- affordance-summary-row [s]
  (let [yml (get s "yaml")
        screens (extract-yaml-values yml #"(?m)^\s*-\s+id:\s*([^\s#]+)")
        actions (extract-yaml-values yml #"(?m)^\s*-\s+name:\s*([^\s#]+)")]
    (str "<tr><td class=\"nw\"><strong>" (esc (get s "slice")) "</strong></td>"
         "<td class=\"nw\"><span class=\"pill ember\">" (esc (get s "screen_count")) "s · "
         (esc (get s "action_count")) "a</span></td>"
         "<td><code>" (esc (if (seq screens) (str/join ", " screens) "—")) "</code></td>"
         "<td><code>" (esc (if (seq actions) (str/join ", " actions) "—")) "</code></td></tr>")))

(defn- affordance-card [public-base-url s]
  (let [sl (get s "slice")
        raw-url (join-public-url public-base-url (str "artifacts/affordances/" sl "-affordances.yaml"))
        bar (link-bar [(ext-btn (jsoncrack-url raw-url) "JSON Crack ↗" true)
                       (ext-btn raw-url "Raw YAML ↗" false)])]
    (str "<div class=\"card\"><strong>" (esc sl) "</strong> "
         "<span class=\"pill ember\">" (esc (get s "screen_count")) " screens · "
         (esc (get s "action_count")) " actions</span>" bar
         "<details><summary style=\"cursor:pointer;color:var(--muted);font-size:11px\">Raw affordances.yaml</summary>"
         "<pre>" (esc (get s "yaml")) "</pre></details></div>")))

(defn render-affordances-html
  "Render a zero-CDN Level 1 affordances screen & action matrix."
  ([slices] (render-affordances-html slices nil))
  ([slices {:keys [public-base-url]}]
   (page-html "Löyly Affordances Matrix"
              (str "<h1>Level 1 Affordances <span class=\"pill ember\">" (count slices) " slices</span></h1>"
                   "<div class=\"tbl-wrap\"><table><thead><tr><th>Slice</th><th>Size</th><th>Screens</th><th>Actions</th></tr></thead><tbody>"
                   (apply str (map affordance-summary-row slices)) "</tbody></table></div>"
                   (apply str (map #(affordance-card public-base-url %) slices))))))

(def ^:private HTTP-METHODS #{"get" "post" "put" "patch" "delete"})

(defn- openapi-ops [spec]
  (for [[p methods] (sort-by key (or (get spec "paths") {}))
        [m op] (sort-by key (if (map? methods) methods {}))
        :let [ml (str/lower-case (str m))]
        :when (contains? HTTP-METHODS ml)]
    {"method" (str/upper-case ml)
     "path" (str p)
     "summary" (str (or (get op "summary") (get op "operationId") "—"))
     "responses" (str/join ", " (sort (keys (or (get op "responses") {}))))}))

(defn- openapi-redirect-bar [public-base-url]
  (let [raw-url (join-public-url public-base-url "artifacts/openapi.json")]
    (if raw-url
      (link-bar [(ext-btn (swagger-ui-url raw-url) "Open in Swagger UI ↗" true)
                 (ext-btn (swagger-editor-url raw-url) "Open in Swagger Editor ↗" false)
                 (ext-btn (jsoncrack-url raw-url) "Visualize in JSON Crack ↗" false)
                 (ext-btn raw-url "Raw openapi.json ↗" false)])
      (link-bar [(ext-btn "https://editor.swagger.io/" "Open Swagger Editor ↗" false)]))))

(defn render-openapi-html
  "Render a zero-CDN OpenAPI endpoint explorer with Swagger UI/Editor redirects."
  ([spec] (render-openapi-html spec nil))
  ([spec {:keys [public-base-url]}]
   (let [ops (vec (openapi-ops spec))
         rows (for [o ops]
                (str "<tr><td class=\"nw\"><span class=\"pill ember\">" (esc (get o "method")) "</span></td>"
                     "<td class=\"nw\"><code>" (esc (get o "path")) "</code></td>"
                     "<td>" (esc (get o "summary")) "</td>"
                     "<td class=\"nw\"><code>" (esc (get o "responses")) "</code></td></tr>"))]
     (page-html "OpenAPI Explorer"
                (str "<h1>OpenAPI " (esc (or (get spec "openapi") "3.x")) " — "
                     (esc (or (get-in spec ["info" "title"]) "API"))
                     " <span class=\"pill ok\">" (count ops) " ops</span></h1>"
                     (openapi-redirect-bar public-base-url)
                     "<div class=\"tbl-wrap\"><table><thead><tr><th>Method</th><th>Path</th><th>Summary</th><th>Resp</th></tr></thead><tbody>"
                     (apply str rows) "</tbody></table></div>")))))

(defn mermaid->svg
  "Offline preformatted Mermaid fallback (Allure 3 renders application/vnd.allure.diagrams.mermaid natively)."
  [mmd]
  (str "<pre class=\"mmd\">" (esc (str mmd)) "</pre>"))

(defn diagram-category
  "Classify a Mermaid diagram filename into a display category and sort priority."
  [nm]
  (let [s (str/lower-case (str (or nm "")))]
    (cond
      (str/starts-with? s "c4_") {:cat "C4" :rank 0}
      (str/includes? s "_er.") {:cat "ER" :rank 1}
      (str/includes? s "state_machine") {:cat "State" :rank 2}
      (str/includes? s "policy") {:cat "Policy" :rank 3}
      (str/includes? s "_class.") {:cat "Class" :rank 4}
      :else {:cat "Diagram" :rank 5})))

(defn sort-diagrams
  "Order diagrams for immediate readability: C4, ER, State Machines, Policies, then Class."
  [diagrams]
  (vec (sort-by (fn [d] [(:rank (diagram-category (get d "name"))) (str (get d "name"))]) diagrams)))

(defn- mermaid-filter-bar [diagrams]
  (let [counts (frequencies (map #(:cat (diagram-category (get % "name"))) diagrams))
        cats (filter #(pos? (get counts % 0)) ["C4" "ER" "State" "Policy" "Class" "Diagram"])]
    (when (> (count cats) 1)
      (str "<div class=\"bar sticky-bar\" id=\"mmd-filters\">"
           "<button type=\"button\" class=\"btn act\" data-cat=\"all\">All (" (count diagrams) ")</button>"
           (apply str (map #(str "<button type=\"button\" class=\"btn\" data-cat=\"" (esc %) "\">"
                                 (esc %) " (" (get counts %) ")</button>")
                           cats))
           "</div>"))))

(def ^:private MERMAID-FILTER-JS
  (str "document.querySelectorAll('#mmd-filters .btn').forEach(function(b){"
       "b.addEventListener('click',function(){"
       "var c=b.dataset.cat;"
       "document.querySelectorAll('#mmd-filters .btn').forEach(function(x){x.classList.toggle('act',x===b);});"
       "document.querySelectorAll('.mmd-card').forEach(function(el){el.style.display=(c==='all'||el.dataset.cat===c)?'':'none';});"
       "});});"))

(defn- c4-meta-card [{:keys [scope audience assumptions]}]
  (when scope
    (str "<div class=\"card\"><strong>C4 Architecture Scope</strong>"
         "<div class=\"meta\" style=\"margin-top:4px\"><strong>System:</strong> " (esc scope)
         (when audience (str " · <strong>Audience:</strong> " (esc audience))) "</div>"
         (when assumptions (str "<div class=\"meta\" style=\"margin:0\"><strong>Assumptions:</strong> " (esc assumptions) "</div>"))
         "</div>")))

(defn- mermaid-card [public-base-url d]
  (let [nm (get d "name")
        src (get d "source")
        cat (:cat (diagram-category nm))
        raw-url (join-public-url public-base-url (str "artifacts/diagrams/" nm))
        bar (link-bar [(ext-btn (mermaid-live-url src "edit") "Mermaid Live ↗" true)
                       (ext-btn (mermaid-live-url src "view") "View ↗" false)
                       (ext-btn raw-url "Raw .mmd ↗" false)])]
    (str "<div class=\"card mmd-card\" data-cat=\"" (esc cat) "\"><strong>" (esc nm) "</strong> "
         "<span class=\"pill ember\">" (esc cat) "</span>"
         bar (mermaid->svg src)
         "<details><summary style=\"cursor:pointer;color:var(--muted);font-size:11px\">Raw .mmd</summary>"
         "<pre>" (esc src) "</pre></details></div>")))

(defn render-mermaid-html
  "Render Mermaid diagrams with sticky category filter, Mermaid Live #pako: redirects, and offline SVG."
  ([diagrams] (render-mermaid-html diagrams nil))
  ([diagrams {:keys [public-base-url title c4-meta]}]
   (let [ordered (sort-diagrams diagrams)
         heading (or title "Ash Design Compiler Diagrams")]
     (page-html heading
                (str "<h1>" (esc heading) " <span class=\"pill ok\">" (count ordered) " diagrams</span></h1>"
                     (c4-meta-card c4-meta)
                     (mermaid-filter-bar ordered)
                     (apply str (map #(mermaid-card public-base-url %) ordered)))
                MERMAID-FILTER-JS))))
