(ns docs-site.page-cycles
  (:require [clojure.string :as str]
            [docs-site.html :as html]))

(defn- gen-button [latest c]
  (let [pct (if (pos? (:total c)) (int (Math/round (* 100.0 (/ (:passed c) (:total c))))) 0)
        fail-cls (if (pos? (:failed c)) " has-fail" "")
        pressed (if (= (:cycle c) (:cycle latest)) "true" "false")]
    (str "        <button type=\"button\" class=\"gen-btn" fail-cls "\" data-cycle-btn=\"" (html/esc (:cycle c)) "\" aria-pressed=\"" pressed "\">"
         "<span class=\"gen-id\">Cycle " (html/esc (:cycle c)) "</span>"
         "<span class=\"gen-score\">" (html/esc (:score c)) "</span>"
         "<span class=\"gen-bar\"><i style=\"width:" pct "%\"></i></span></button>")))

(defn- latest-item-row [it]
  (let [pill (if (= "pass" (:verdict it)) "pass" "fail")]
    (str "            <tr class=\"item-row\" data-item-row=\"" (html/esc (:id it)) "\">"
         "<td><code>" (html/esc (:id it)) "</code></td>"
         "<td><span class=\"v-pill " pill "\">" (html/esc (:verdict it)) "</span></td>"
         "<td><details><summary class=\"item-summary\">" (html/esc (:name it)) "</summary>"
         "<div class=\"ev-detail\">" (html/esc (:evidence it)) "</div></details></td></tr>")))

(defn- matrix-cell [cid item-id verdict]
  (if-not verdict
    "<td><span class=\"m-cell none\" title=\"Not yet in slice\">·</span></td>"
    (let [cls (if (= "pass" verdict) "pass" "fail")
          sym (if (= "pass" verdict) "✓" "×")]
      (str "<td><button type=\"button\" class=\"m-cell " cls "\" data-jump-cycle=\"" (html/esc cid)
           "\" data-jump-item=\"" (html/esc item-id) "\" title=\"Cycle " (html/esc cid) " · "
           (html/esc item-id) ": " (html/esc verdict) "\">" sym "</button></td>"))))

(defn- matrix-row [cycles by-cycle-item {:keys [id name]}]
  (let [verdicts (keep #(get-in by-cycle-item [(:cycle %) id]) cycles)
        p-cnt (count (filter #(= "pass" %) verdicts))
        cells (apply str (map #(matrix-cell (:cycle %) id (get-in by-cycle-item [(:cycle %) id])) cycles))]
    (str "          <tr><td><code>" (html/esc id) "</code></td><td>" (html/esc name) "</td>"
         cells "<td><code>" p-cnt "/" (count verdicts) "</code></td></tr>")))

(defn- cycle-option [selected-id c]
  (str "<option value=\"" (html/esc (:cycle c)) "\""
       (when (= (:cycle c) selected-id) " selected")
       ">Cycle " (html/esc (:cycle c)) " (" (html/esc (:score c)) ")</option>"))

(defn- replay-section [cycles latest]
  (str
   "  <section class=\"section\">\n    <div class=\"replay-shell\">\n      <div class=\"replay-controls\">\n"
   "        <div class=\"tabs\" role=\"group\" aria-label=\"Generation replay controls\" data-tool=\"replayCycle\">\n"
   "          <button type=\"button\" class=\"btn\" id=\"replay-prev\">← Prev</button>\n"
   "          <button type=\"button\" class=\"btn primary\" id=\"replay-play\">Play Replay</button>\n"
   "          <button type=\"button\" class=\"btn\" id=\"replay-next\">Next →</button>\n"
   "        </div>\n"
   "        <span class=\"status-note\" role=\"status\" id=\"replay-status\">Showing generation " (html/esc (:cycle latest)) " (" (html/esc (:score latest)) ", " (html/esc (:slice latest)) ").</span>\n"
   "      </div>\n      <div class=\"gen-strip\" role=\"group\" aria-label=\"Select generation\">\n"
   (str/join "\n" (map #(gen-button latest %) cycles))
   "\n      </div>\n      <div class=\"four\" id=\"cycle-summary\"></div>\n"
   "      <div class=\"delta-banner\" id=\"cycle-delta\"></div>\n"
   "      <div class=\"tabs\" role=\"group\" aria-label=\"Verdict filter\">\n"
   "        <button type=\"button\" class=\"tab\" data-vfilter=\"all\" aria-pressed=\"true\">All items</button>\n"
   "        <button type=\"button\" class=\"tab\" data-vfilter=\"fail\" aria-pressed=\"false\">Failed only</button>\n"
   "        <button type=\"button\" class=\"tab\" data-vfilter=\"changed\" aria-pressed=\"false\">Changed vs previous</button>\n"
   "      </div>\n      <div class=\"table-wrap\">\n        <table>\n"
   "          <thead><tr><th style=\"width:92px;\">Item</th><th style=\"width:130px;\">Verdict</th><th>Requirement &amp; Grader Evidence (click to expand)</th></tr></thead>\n"
   "          <tbody id=\"cycle-items-body\">\n"
   (str/join "\n" (map latest-item-row (:items latest)))
   "\n          </tbody>\n        </table>\n      </div>\n    </div>\n  </section>"))

(defn- matrix-section [cycles cycle-items by-cycle-item]
  (str
   "  <section class=\"section\">\n    <div class=\"section-head\">\n"
   "      <div class=\"eyebrow\">Cross-Generation Stability</div>\n"
   "      <h2>Every requirement across all " (count cycles) " generations.</h2>\n"
   "      <p>Click any cell to jump directly to that generation and expand the grader's evidence for that requirement.</p>\n"
   "    </div>\n    <div class=\"table-wrap\">\n      <table class=\"matrix-table\" id=\"cycle-matrix\">\n"
   "        <thead><tr><th>Item</th><th>Scenario</th>"
   (apply str (map #(str "<th>" (html/esc (:cycle %)) "</th>") cycles))
   "<th>Rate</th></tr></thead>\n        <tbody>\n"
   (str/join "\n" (map #(matrix-row cycles by-cycle-item %) cycle-items))
   "\n        </tbody>\n      </table>\n    </div>\n  </section>"))

(defn- diff-section [cycles prev latest]
  (let [prev-id (:cycle (or prev (first cycles)))]
    (str
     "  <section class=\"section\" id=\"cycle-diff\">\n    <div class=\"section-head\">\n"
     "      <div class=\"eyebrow\">Side-by-Side Comparison</div>\n"
     "      <h2>Compare any two generations.</h2>\n"
     "      <p>Inspect exactly which requirements changed verdict and compare their verbatim evidence side by side.</p>\n"
     "    </div>\n    <div class=\"diff-bar\" data-tool=\"compareCycles\">\n"
     "      <label>Baseline <select id=\"diff-from\" aria-label=\"Baseline generation\">"
     (apply str (map #(cycle-option prev-id %) cycles))
     "</select></label>\n"
     "      <label>Target <select id=\"diff-to\" aria-label=\"Target generation\">"
     (apply str (map #(cycle-option (:cycle latest) %) cycles))
     "</select></label>\n"
     "      <span class=\"status-note\" role=\"status\" id=\"diff-status\"></span>\n"
     "    </div>\n    <div class=\"table-wrap\">\n      <table>\n"
     "        <thead><tr><th style=\"width:24%;\">Item</th><th style=\"width:38%;\">Baseline Evidence</th><th style=\"width:38%;\">Target Evidence</th></tr></thead>\n"
     "        <tbody id=\"diff-body\"></tbody>\n      </table>\n    </div>\n"
     "    <p class=\"card-meta\">Raw structured dataset: <a href=\"data/cycles.json\">data/cycles.json</a></p>\n"
     "  </section>")))

(defn- allure-banner [cycles]
  (str
   "  <section class=\"section\">\n"
   "    <div class=\"card\">\n"
   "      <div class=\"eyebrow\">Allure 3 Confidence &amp; Gaps · " (count cycles) " Replayed Generations</div>\n"
   "      <h2>Inspect the live Allure 3 multi-cycle report</h2>\n"
   "      <p>Native Allure 3 split-pane explorer, 5-layer verification pyramid, pillar blocker heatmap, 15-cycle history, inline Ash Mermaid &amp; CodeScene viewers, and cross-cycle file diff.</p>\n"
   "      <div class=\"tabs\" role=\"group\" aria-label=\"Allure 3 live report links\">\n"
   "        <a class=\"btn primary\" href=\"allure/index.html\">Allure 3 Portal ↗</a>\n"
   "        <a class=\"btn\" href=\"allure/awesome/index.html\">Awesome Split View &amp; History ↗</a>\n"
   "        <a class=\"btn\" href=\"allure/dashboard/index.html\">Confidence &amp; Gaps Dashboard ↗</a>\n"
   "        <a class=\"btn\" href=\"allure/loylyGaps/index.html\">Gap Register &amp; CodeScene Diff ↗</a>\n"
   "      </div>\n"
   "    </div>\n"
   "  </section>\n\n"))

(defn page-cycles [{:keys [cycles cycle-items cycles-json has-allure?]}]
  (let [total-verdicts (reduce + 0 (map :total cycles))
        latest (last cycles)
        prev (when (> (count cycles) 1) (nth cycles (- (count cycles) 2)))
        by-cycle-item (into {} (map (fn [c] [(:cycle c) (into {} (map (juxt :id :verdict) (:items c)))]) cycles))]
    (html/layout
     "cycles.html"
     "Oracle Cycles — Cross-Generation Replay — Löyly"
     (str
      "  <section class=\"section first\">\n    <div>\n"
      "      <div class=\"eyebrow\">Clean-Room Generations · Derived From harness/cycles/</div>\n"
      "      <h1>Oracle Cycles</h1>\n"
      "      <p class=\"standfirst\">Replay " (count cycles) " filed clean-room generations (" (html/esc (:cycle (first cycles))) " through " (html/esc (:cycle latest)) ", " total-verdicts " verdicts). Inspect every requirement's verbatim grader evidence, see what carried across rebuilds, and diff any two generations side by side.</p>\n"
      "    </div>\n  </section>\n\n"
      (when has-allure? (allure-banner cycles))
      (replay-section cycles latest) "\n\n"
      (matrix-section cycles cycle-items by-cycle-item) "\n\n"
      (diff-section cycles prev latest) "\n"
      "  <script id=\"cycles-data\" type=\"application/json\">" (html/esc-json-script cycles-json) "</script>"))))
