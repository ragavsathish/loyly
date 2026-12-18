(ns docs-site.html
  (:require [clojure.string :as str]))

(def nav-items
  [["index.html" "Philosophy"]
   ["adopt.html" "Adopt"]
   ["architecture.html" "Architecture"]
   ["cycles.html" "Cycles"]
   ["plugins.html" "Plugins"]
   ["method.html" "Method"]])

(def ^:dynamic *font-stylesheet*
  "https://fonts.googleapis.com/css2?family=Archivo:wght@500;600;700&family=IBM+Plex+Mono:wght@400;500&family=Source+Serif+4:opsz,wght@8..60,400;8..60,600&display=swap")

(def ^:dynamic *favicon-href* "")

(defn esc [s]
  (-> (str s)
      (str/replace "&" "&amp;")
      (str/replace "<" "&lt;")
      (str/replace ">" "&gt;")
      (str/replace "\"" "&quot;")))

(defn esc-json-script [s]
  (str/replace s "</" "<\\/"))

(defn favicon-uri [bg-hex fg-hex]
  (let [bg (str/replace bg-hex "#" "%23")
        fg (str/replace fg-hex "#" "%23")]
    (str "data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 32 32'%3E"
         "%3Crect width='32' height='32' rx='8' fill='" bg "'/%3E"
         "%3Cpath d='M10 8h4v13h8v3H10z' fill='" fg "'/%3E%3C/svg%3E")))

(defn- nav-link [current-page [href label]]
  (str "      <a href=\"" href "\""
       (when (= href current-page) " aria-current=\"page\"")
       ">" label "</a>"))

(defn- head-html [title]
  (str
   "<!doctype html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n"
   "<title>" (esc title) "</title>\n"
   "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">\n"
   (when-not (str/blank? *favicon-href*)
     (str "<link rel=\"icon\" type=\"image/svg+xml\" href=\"" *favicon-href* "\">\n"))
   "<link rel=\"preconnect\" href=\"https://fonts.googleapis.com\">\n"
   "<link rel=\"preconnect\" href=\"https://fonts.gstatic.com\" crossorigin>\n"
   "<link rel=\"stylesheet\" href=\"" (esc *font-stylesheet*) "\">\n"
   "<link rel=\"stylesheet\" href=\"assets/site.css\">\n</head>\n"))

(defn- header-html [current-page]
  (str
   "<header class=\"topbar\">\n  <div class=\"topbar-inner\">\n"
   "    <a class=\"brand\" href=\"index.html\">Löyly</a>\n"
   "    <nav class=\"nav\" aria-label=\"Primary\">\n"
   (str/join "\n" (map #(nav-link current-page %) nav-items))
   "\n    </nav>\n    <div class=\"nav-right\">\n"
   "      <a class=\"ghost-btn\" href=\"https://github.com/scope-impact/loyly\" target=\"_blank\" rel=\"noreferrer\">GitHub ↗</a>\n"
   "      <button type=\"button\" class=\"ghost-btn\" id=\"theme-toggle\" data-tool=\"toggleTheme\" aria-label=\"Theme\">Dark</button>\n"
   "    </div>\n  </div>\n</header>\n"))

(defn- footer-and-lightbox-html []
  (str
   "  <footer>\n"
   "    <span>Löyly — documentation as source of truth, code as build product.</span>\n"
   "    <span><a href=\"adopt.html\">Adopt</a> · <a href=\"architecture.html\">Architecture</a> · <a href=\"cycles.html\">Oracle Cycles</a> · <a href=\"from-prototype.html\">From Prototype</a> · <a href=\"plugins.html\">Core &amp; Plugins</a> · <a href=\"tokens.json\">Brand Tokens</a> · <a href=\"build-manifest.json\">Provenance</a></span>\n"
   "  </footer>\n</main>\n"
   "<div class=\"lightbox\" id=\"lightbox\" role=\"dialog\" aria-modal=\"true\" aria-label=\"Diagram viewer\">\n"
   "  <div class=\"lightbox-inner\">\n"
   "    <div class=\"lightbox-bar\"><span id=\"lightbox-caption\"></span><button type=\"button\" class=\"ghost-btn\" id=\"lightbox-close\">Close (Esc)</button></div>\n"
   "    <div class=\"lightbox-stage\"><img id=\"lightbox-img\" alt=\"\"></div>\n"
   "  </div>\n</div>\n"
   "<script src=\"assets/site.js\"></script>\n</body>\n</html>\n"))

(defn layout [current-page title body]
  (str (head-html title)
       "<body>\n"
       (header-html current-page)
       "<main class=\"page\">\n"
       body "\n"
       (footer-and-lightbox-html)))

(defn render-plate [{:keys [title src alt portrait? caption-html]}]
  (let [img-cls (if portrait? "class=\"portrait-img\" " "")]
    (str
     "    <figure class=\"plate\">\n"
     "      <div class=\"plate-bar\">\n"
     "        <span class=\"plate-title\">" (esc title) "</span>\n"
     "        <button type=\"button\" class=\"ghost-btn\" data-tool=\"inspectDiagram\" data-zoom-src=\"" (esc src) "\" data-zoom-alt=\"" (esc alt) "\">Full size</button>\n"
     "      </div>\n"
     "      <div class=\"plate-canvas\"><img " img-cls "src=\"" (esc src) "\" alt=\"" (esc alt) "\" data-zoom></div>\n"
     (when-not portrait?
       "      <div class=\"plate-hint\">Swipe diagram ↔ or tap Full size to inspect</div>\n")
     (when caption-html
       (str "      <figcaption class=\"plate-cap\">" caption-html "</figcaption>\n"))
     "    </figure>")))

(defn- vocab-cell [[label content]]
  (if label
    (str "<td data-label=\"" (esc label) "\">" content "</td>")
    (str "<td>" content "</td>")))

(defn render-vocab-table [headers rows]
  (str
   "    <div class=\"table-wrap\">\n      <table class=\"vocab-table\">\n"
   "        <thead><tr>" (apply str (map #(str "<th>" % "</th>") headers)) "</tr></thead>\n"
   "        <tbody>\n"
   (str/join "\n" (map #(str "          <tr>" (apply str (map vocab-cell %)) "</tr>") rows))
   "\n        </tbody>\n      </table>\n    </div>"))
