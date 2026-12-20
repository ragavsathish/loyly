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
  (str ":root{--bg:#FFFDFB;--surface:#F7F0EB;--sunken:#F0E6DF;--fg:#190F0A;--muted:#725E55;"
       "--primary:#C94C18;--success:#1F6B46;--success-bg:#E1F2E7;--danger:#E7000B;--danger-bg:#FFEAE7;"
       "--border:#E6DCD4;--border-strong:#CBBAAF;--font:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;"
       "--mono:ui-monospace,SFMono-Regular,Menlo,monospace}"
       "*{box-sizing:border-box}body{margin:0;padding:16px;background:var(--bg);color:var(--fg);font-family:var(--font);font-size:13px;line-height:1.45}"
       "h1,h2,h3{margin:0 0 8px;font-weight:700}h1{font-size:17px;display:flex;align-items:center;gap:8px;flex-wrap:wrap}"
       ".meta{color:var(--muted);font-size:12px;margin-bottom:12px}"
       ".kpis{display:grid;grid-template-columns:repeat(auto-fit,minmax(125px,1fr));gap:10px;margin-bottom:12px}"
       ".kpi{background:var(--surface);border:1px solid var(--border);border-radius:10px;padding:10px 12px}"
       ".kpi .l{font-size:11px;color:var(--muted);text-transform:uppercase}.kpi .v{font-size:19px;font-weight:700;margin-top:2px}"
       ".pill{display:inline-flex;padding:2px 8px;border-radius:999px;font-size:11px;font-weight:700}"
       ".pill.ok{background:var(--success-bg);color:var(--success)}.pill.bad{background:var(--danger-bg);color:var(--danger)}"
       ".pill.ember{background:#F9ECE1;color:var(--primary)}.pill.muted{background:var(--sunken);color:var(--muted)}"
       "table{width:100%;border-collapse:collapse;background:#fff;border:1px solid var(--border);border-radius:10px;overflow:hidden}"
       "th,td{text-align:left;padding:7px 10px;border-bottom:1px solid var(--border);vertical-align:top}"
       "th{background:var(--surface);font-size:11px;text-transform:uppercase;color:var(--muted)}"
       "code,pre{font-family:var(--mono);font-size:11.5px}"
       "pre{background:var(--sunken);border:1px solid var(--border);border-radius:8px;padding:10px;overflow:auto;margin:6px 0 0}"
       ".card{background:#fff;border:1px solid var(--border);border-radius:10px;padding:12px;margin-bottom:12px}"
       ".bar{display:flex;gap:8px;flex-wrap:wrap;align-items:center;margin:8px 0 12px}"
       ".btn{display:inline-flex;align-items:center;gap:5px;padding:5px 10px;border-radius:8px;border:1px solid var(--border-strong);background:#fff;color:var(--fg);text-decoration:none;font-size:12px;font-weight:600}"
       ".btn:hover{background:#F9ECE1;border-color:var(--primary)}.btn.pri{background:var(--primary);color:#FFF9F4;border-color:var(--primary)}"
       ".swatches{display:grid;grid-template-columns:repeat(auto-fill,minmax(155px,1fr));gap:10px;margin-bottom:14px}"
       ".sw{border:1px solid var(--border);border-radius:10px;overflow:hidden;background:#fff}"
       ".sw-c{height:40px;border-bottom:1px solid var(--border)}.sw-m{padding:7px 9px}"))

(defn page-html
  "Wrap body and optional inline JS in a self-contained zero-CDN HTML document."
  ([title body] (page-html title body nil))
  ([title body script-js]
   (str "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">"
        "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
        FAVICON "<title>" (esc title) "</title><style>" BASE-CSS "</style></head><body>"
        body (when (seq script-js) (str "<script>" script-js "</script>")) "</body></html>")))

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
    (str "<tr><td><code>" (esc (get f "path")) "</code></td>"
         "<td><strong>" (format "%.2f" score) "</strong></td>"
         "<td><span class=\"pill " (if ok? "ok" "bad") "\">" (if ok? "10.00 OK" "BELOW") "</span></td>"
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
                     "<table><thead><tr><th>File</th><th>Score</th><th>Status</th><th>Findings</th></tr></thead><tbody>"
                     (apply str (map #(code-health-row floor %) files)) "</tbody></table>")))))

(defn- percentile [sorted-nums p]
  (if (empty? sorted-nums)
    0.0
    (nth sorted-nums (min (dec (count sorted-nums)) (int (Math/floor (* (dec (count sorted-nums)) p)))))))

(defn- status-pill-class [st]
  (cond (nil? st) "muted" (>= st 500) "bad" (>= st 400) "ember" :else "ok"))

(defn- span-row [max-dur s]
  (let [dur (double (or (get s "durationMs") (get s "duration_ms") 0))
        st (get-in s ["attributes" "http.status_code"])
        w (max 4.0 (min 100.0 (* 100.0 (/ dur max-dur))))
        tid (let [t (str (get s "traceId"))] (subs t 0 (min 12 (count t))))]
    (str "<tr><td><strong>" (esc (or (get s "name") "span")) "</strong> <code>" (esc tid) "</code></td>"
         "<td><span class=\"pill " (status-pill-class st) "\">" (esc (or st "ok")) "</span></td>"
         "<td><code>" (format "%.2f ms" dur) "</code></td>"
         "<td style=\"min-width:150px\"><div style=\"background:var(--sunken);height:9px;border-radius:999px;overflow:hidden\">"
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
                    (kpi-box "Total Spans" (count spans))
                    (kpi-box "p50 Latency" (format "%.2f ms" (percentile durs 0.5)))
                    (kpi-box "p95 Latency" (format "%.2f ms" (percentile durs 0.95)))
                    (kpi-box "5xx Errors" errs)
                    "</div><table><thead><tr><th>Span</th><th>HTTP</th><th>Duration</th><th>Timeline</th></tr></thead><tbody>"
                    (apply str (map #(span-row max-dur %) (take 200 spans))) "</tbody></table>"))))

(defn- swatch-card [[k v]]
  (let [hex (or (get-in v ["$value" "hex"]) "")]
    (str "<div class=\"sw\"><div class=\"sw-c\" style=\"background:" (esc hex) "\"></div>"
         "<div class=\"sw-m\"><div><strong>" (esc k) "</strong></div>"
         "<div><code>" (esc hex) "</code></div></div></div>")))

(defn render-tokens-html
  "Render a zero-CDN W3C DTCG design-token swatch board."
  ([tokens] (render-tokens-html tokens nil))
  ([tokens {:keys [public-base-url]}]
   (let [colors (sort-by key (or (get tokens "color") {}))
         light (remove #(str/starts-with? (key %) "dark-") colors)
         dark (filter #(str/starts-with? (key %) "dark-") colors)
         raw-url (join-public-url public-base-url "artifacts/tokens.json")
         bar (link-bar [(ext-btn (jsoncrack-url raw-url) "Visualize Tokens in JSON Crack ↗" true)
                        (ext-btn raw-url "Raw tokens.json ↗" false)])]
     (page-html "Löyly DTCG Design Tokens"
                (str "<h1>W3C DTCG Design Tokens <span class=\"pill ember\">" (count colors) " colors</span></h1>"
                     "<div class=\"meta\">" (esc (get tokens "$description")) "</div>" bar
                     "<h3>Light Surface Palette</h3><div class=\"swatches\">" (apply str (map swatch-card light)) "</div>"
                     "<h3>Dark Timber Palette</h3><div class=\"swatches\">" (apply str (map swatch-card dark)) "</div>")))))

(defn- affordance-card [public-base-url s]
  (let [sl (get s "slice")
        raw-url (join-public-url public-base-url (str "artifacts/affordances/" sl "-affordances.yaml"))
        bar (link-bar [(ext-btn (jsoncrack-url raw-url) "Inspect YAML in JSON Crack ↗" true)
                       (ext-btn raw-url "Raw affordances.yaml ↗" false)])]
    (str "<div class=\"card\"><strong>" (esc sl) "</strong> "
         "<span class=\"pill ember\">" (esc (get s "screen_count")) " screens · "
         (esc (get s "action_count")) " actions</span>" bar
         "<pre>" (esc (get s "yaml")) "</pre></div>")))

(defn render-affordances-html
  "Render a zero-CDN Level 1 affordances screen & action matrix."
  ([slices] (render-affordances-html slices nil))
  ([slices {:keys [public-base-url]}]
   (page-html "Löyly Affordances Matrix"
              (str "<h1>Level 1 Affordances (Screens & Composed Actions)</h1>"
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
  "Render a zero-CDN OpenAPI 3.1 endpoint explorer with Swagger UI/Editor redirects."
  ([spec] (render-openapi-html spec nil))
  ([spec {:keys [public-base-url]}]
   (let [ops (vec (openapi-ops spec))
         rows (for [o ops]
                (str "<tr><td><span class=\"pill ember\">" (esc (get o "method")) "</span></td>"
                     "<td><code>" (esc (get o "path")) "</code></td>"
                     "<td>" (esc (get o "summary")) "</td>"
                     "<td><code>" (esc (get o "responses")) "</code></td></tr>"))]
     (page-html "OpenAPI Explorer"
                (str "<h1>OpenAPI " (esc (or (get spec "openapi") "3.x")) " — "
                     (esc (or (get-in spec ["info" "title"]) "API"))
                     " <span class=\"pill ok\">" (count ops) " operations</span></h1>"
                     (openapi-redirect-bar public-base-url)
                     "<table><thead><tr><th>Method</th><th>Path</th><th>Summary</th><th>Responses</th></tr></thead><tbody>"
                     (apply str rows) "</tbody></table>")))))

(def ^:private BLOCK-RE #"^(?:class\s+)?[\"`]?([A-Za-z0-9_.\-:]+)[\"`]?\s*\{$")
(def ^:private EDGE-RE
  #"^[\"`]?([A-Za-z0-9_.\-:\[\]\*]+)[\"`]?(?:\[([^\]]+)\])?\s*(?:-->|--o|\.\.>|==>|\|\|--\|\||\|\|--o\{|\}o--\|\||\|\|--\|\{|\}o--o\{|--\*|--)\s*(?:\|([^|]+)\|)?\s*[\"`]?([A-Za-z0-9_.\-:\[\]\*]+)[\"`]?(?:\[([^\]]+)\])?(?:\s*:\s*(.+))?$")
(def ^:private NODE-RE #"^([A-Za-z0-9_.\-]+)\s*[\[\(\{]([^\]\)\}]+)[\]\)\}]$")

(defn- clip [s n]
  (let [t (str (or s ""))]
    (subs t 0 (min n (count t)))))

(defn- upsert-node [state id lbl]
  (let [clean (str/trim (str/replace (str id) #"[\"`]" ""))]
    (if (str/blank? clean)
      state
      (update-in state [:nodes clean]
                 (fn [prev]
                   (let [base (or prev {:id clean :label clean :fields []})]
                     (if (and (seq lbl) (not= lbl clean)) (assoc base :label lbl) base)))))))

(defn- parse-edge-match [state [_ a a-lbl pipe b b-lbl colon]]
  (let [lbl (str/trim (str/replace (or pipe colon "") #"^\"|\"$" ""))]
    (-> state
        (upsert-node a (or a-lbl a))
        (upsert-node b (or b-lbl b))
        (update :edges conj {:from a :to b :label (clip lbl 28)}))))

(defn- parse-mermaid-statement [state line]
  (or (when-let [[_ b-id] (re-matches BLOCK-RE line)]
        (-> (upsert-node state b-id b-id) (assoc :block b-id)))
      (when-let [em (re-matches EDGE-RE line)]
        (parse-edge-match state em))
      (when-let [[_ nid nlbl] (re-matches NODE-RE line)]
        (upsert-node state nid (str/replace nlbl #"^\"|\"$" "")))
      state))

(defn- parse-mermaid-line [state line]
  (cond
    (= "}" line) (assoc state :block nil)
    (:block state) (update-in state [:nodes (:block state) :fields]
                              conj (clip (str/replace line #"\s+" " ") 38))
    :else (parse-mermaid-statement state line)))

(defn- node-height [n]
  (+ 46 (* 15 (min 6 (count (:fields n))))))

(defn- place-row [pos row y]
  (into pos
        (map-indexed
         (fn [c n] [(:id n) {:x (+ 28 (* c 266)) :y y :w 210 :h (node-height n)}])
         row)))

(defn- layout-nodes [nodes]
  (let [cols (min 3 (max 1 (int (Math/ceil (Math/sqrt (count nodes))))))
        rows (partition-all cols nodes)
        {:keys [pos y]} (reduce (fn [{:keys [pos y]} r]
                                  {:pos (place-row pos r y)
                                   :y (+ y (apply max (map node-height r)) 44)})
                                {:pos {} :y 54}
                                rows)]
    {:pos pos :width (+ 56 (* cols 210) (* (dec cols) 56)) :height (max 160 y)}))

(defn- edge-label-svg [mx my label]
  (when (seq label)
    (str "<rect x=\"" (- mx 54) "\" y=\"" (- my 9) "\" width=\"108\" height=\"17\" rx=\"4\" fill=\"#FFFDFB\" stroke=\"#E6DCD4\"/>"
         "<text x=\"" mx "\" y=\"" (+ my 3) "\" text-anchor=\"middle\" font-size=\"10\" fill=\"#725E55\">" (esc label) "</text>")))

(defn- svg-edge [pos {:keys [from to label]}]
  (let [a (get pos from) b (get pos to)]
    (when (and a b)
      (let [x1 (+ (:x a) (/ (:w a) 2)) y1 (+ (:y a) (:h a))
            x2 (+ (:x b) (/ (:w b) 2)) y2 (:y b)
            mx (/ (+ x1 x2) 2) my (/ (+ y1 y2) 2)]
        (str "<path d=\"M" x1 "," y1 " C" x1 "," my " " x2 "," my " " x2 "," y2
             "\" fill=\"none\" stroke=\"#C94C18\" stroke-width=\"1.6\" marker-end=\"url(#arr)\"/>"
             (edge-label-svg mx my label))))))

(defn- field-line-svg [x y idx text]
  (str "<text x=\"" (+ x 10) "\" y=\"" (+ y 40 (* idx 15))
       "\" font-size=\"10.5\" font-family=\"ui-monospace,monospace\" fill=\"#725E55\">" (esc text) "</text>"))

(defn- svg-node [pos {:keys [id label fields]}]
  (let [{:keys [x y w h]} (get pos id)
        shown (take 6 fields)]
    (str "<g><rect x=\"" x "\" y=\"" y "\" width=\"" w "\" height=\"" h
         "\" rx=\"10\" fill=\"#FFFDFB\" stroke=\"#CBBAAF\" stroke-width=\"1.4\"/>"
         "<text x=\"" (+ x 10) "\" y=\"" (+ y 22) "\" font-size=\"12\" font-weight=\"700\" fill=\"#190F0A\">"
         (esc (clip label 28)) "</text>"
         (when (seq shown) (str "<line x1=\"" x "\" y1=\"" (+ y 28) "\" x2=\"" (+ x w) "\" y2=\"" (+ y 28) "\" stroke=\"#E6DCD4\"/>"))
         (apply str (map-indexed #(field-line-svg x y %1 %2) shown)) "</g>")))

(defn- empty-mermaid-svg [header line-count]
  (str "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 640 100\" width=\"100%\">"
       "<rect x=\"2\" y=\"2\" width=\"636\" height=\"96\" rx=\"10\" fill=\"#F7F0EB\" stroke=\"#E6DCD4\"/>"
       "<text x=\"20\" y=\"38\" fill=\"#190F0A\" font-size=\"13\" font-weight=\"700\">" (esc header) "</text>"
       "<text x=\"20\" y=\"64\" fill=\"#725E55\" font-size=\"12\">" line-count " lines</text></svg>"))

(defn mermaid->svg
  "Render Mermaid erDiagram, classDiagram, stateDiagram, or flowchart to an offline SVG."
  [mmd]
  (let [lines (->> (str/split-lines (str (or mmd ""))) (map str/trim)
                   (remove #(or (str/blank? %) (str/starts-with? % "%%"))) vec)
        header (or (first lines) "Mermaid Diagram")
        {:keys [nodes edges]} (reduce parse-mermaid-line {:nodes {} :edges [] :block nil} (rest lines))
        arr (vec (vals nodes))]
    (if (empty? arr)
      (empty-mermaid-svg header (count lines))
      (let [{:keys [pos width height]} (layout-nodes arr)]
        (str "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 " width " " height "\" width=\"100%\" "
             "style=\"background:#F7F0EB;border:1px solid #E6DCD4;border-radius:10px\">"
             "<defs><marker id=\"arr\" viewBox=\"0 0 10 10\" refX=\"8\" refY=\"5\" markerWidth=\"6\" markerHeight=\"6\" orient=\"auto-start-reverse\">"
             "<path d=\"M 0 1 L 10 5 L 0 9 z\" fill=\"#C94C18\"/></marker></defs>"
             "<text x=\"28\" y=\"20\" font-size=\"11\" font-weight=\"600\" fill=\"#725E55\">" (esc header) "</text>"
             (apply str (map #(svg-edge pos %) edges))
             (apply str (map #(svg-node pos %) arr)) "</svg>")))))

(defn- mermaid-card [public-base-url d]
  (let [nm (get d "name")
        src (get d "source")
        raw-url (join-public-url public-base-url (str "artifacts/diagrams/" nm))
        bar (link-bar [(ext-btn (mermaid-live-url src "edit") "Open in Mermaid Live ↗" true)
                       (ext-btn (mermaid-live-url src "view") "Mermaid View ↗" false)
                       (ext-btn raw-url (str "Raw " nm " ↗") false)])]
    (str "<div class=\"card\"><strong>" (esc nm) "</strong> "
         "<span class=\"pill ember\">Mermaid · Offline SVG + Live Redirect</span>"
         bar (mermaid->svg src)
         "<details><summary style=\"cursor:pointer;color:var(--muted);font-size:12px\">Raw .mmd</summary>"
         "<pre>" (esc src) "</pre></details></div>")))

(defn render-mermaid-html
  "Render Mermaid diagrams with instant Mermaid Live #pako: redirects and offline SVG fallback."
  ([diagrams] (render-mermaid-html diagrams nil))
  ([diagrams {:keys [public-base-url]}]
   (page-html "Ash Mermaid Architecture Diagrams"
              (str "<h1>Ash Design Compiler Diagrams <span class=\"pill ok\">" (count diagrams) " diagrams</span></h1>"
                   (apply str (map #(mermaid-card public-base-url %) diagrams))))))
