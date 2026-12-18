(ns docs-site.markdown
  (:require [clojure.string :as str]
            [docs-site.html :as html]))

(defn- render-inline-part [p]
  (if (and (str/starts-with? p "`") (str/ends-with? p "`") (>= (count p) 2))
    (str "<code>" (html/esc (subs p 1 (dec (count p)))) "</code>")
    (str/replace (html/esc p) #"\*\*([^*]+)\*\*" "<strong>$1</strong>")))

(defn- render-inline-plain [s]
  (apply str (map render-inline-part (re-seq #"`[^`]+`|[^`]+" (str s)))))

(defn- resolve-wow-href [href]
  (cond
    (or (str/starts-with? href "http://") (str/starts-with? href "https://")) href
    (re-find #"\.md(#|$)" href) (str "https://github.com/scope-impact/loyly/blob/master/docs/wow/" href)
    :else href))

(defn- render-md-link [label raw-href]
  (let [href (resolve-wow-href raw-href)
        ext? (or (str/starts-with? href "http://") (str/starts-with? href "https://"))]
    (str "<a href=\"" (html/esc href) "\""
         (when ext? " target=\"_blank\" rel=\"noreferrer\"")
         ">" (render-inline-plain label) "</a>")))

(defn render-inline [s]
  (let [text (str s)
        m (re-matcher #"\[([^\]]+)\]\(([^)]+)\)" text)
        sb (StringBuilder.)]
    (loop [pos 0]
      (if-not (.find m)
        (str (.append sb (render-inline-plain (subs text pos))))
        (do (.append sb (render-inline-plain (subs text pos (.start m))))
            (.append sb (render-md-link (.group m 1) (.group m 2)))
            (recur (.end m)))))))

(defn- parse-table-cells [line]
  (let [t (str/trim line)
        inner (-> t (str/replace #"^\|" "") (str/replace #"\|$" ""))]
    (mapv str/trim (str/split inner #"\|" -1))))

(defn- table-start? [lines i]
  (let [t (str/trim (nth lines i))]
    (and (str/starts-with? t "|")
         (< (inc i) (count lines))
         (boolean (re-matches #"^\|[\s|:-]+\|$" (str/trim (nth lines (inc i))))))))

(defn- block-boundary? [line]
  (let [t (str/trim line)]
    (or (str/blank? t) (= t "---")
        (some #(str/starts-with? t %) ["#" "```" ">" "|"])
        (boolean (re-find #"^(?:-|\d+\.)\s+" line)))))

(defn- parse-fenced [lines i]
  (let [body (take-while #(not (str/starts-with? (str/trim %) "```")) (subvec lines (inc i)))
        next-i (min (count lines) (+ i 2 (count body)))]
    [next-i (str "<pre class=\"ascii-diagram\"><code>" (html/esc (str/join "\n" body)) "</code></pre>")]))

(defn- parse-blockquote [lines i]
  (let [bq (take-while #(str/starts-with? (str/trim %) ">") (subvec lines i))
        cleaned (map #(str/trim (str/replace-first (str/trim %) #"^>\s?" "")) bq)]
    [(+ i (count bq))
     (str "<blockquote class=\"prose-callout\"><p>" (render-inline (str/join " " cleaned)) "</p></blockquote>")]))

(defn- render-table-row [tag cells]
  (str "<tr>" (apply str (map #(str "<" tag ">" (render-inline %) "</" tag ">") cells)) "</tr>"))

(defn- parse-table [lines i]
  (let [header (parse-table-cells (nth lines i))
        raw-rows (take-while #(str/starts-with? (str/trim %) "|") (subvec lines (+ i 2)))
        rows (map parse-table-cells raw-rows)]
    [(+ i 2 (count raw-rows))
     (str "<div class=\"table-wrap\"><table><thead>"
          (render-table-row "th" header)
          "</thead><tbody>"
          (apply str (map #(render-table-row "td" %) rows))
          "</tbody></table></div>")]))

(defn- step-list-line [items line marker-re]
  (cond
    (nil? line) nil
    (re-find marker-re line) (conj items (str/replace-first line marker-re ""))
    (and (seq items) (re-find #"^\s+\S" line)) (conj (pop items) (str (peek items) " " (str/trim line)))
    :else nil))

(defn- collect-list-items [lines i marker-re]
  (loop [k i items []]
    (if-let [updated (step-list-line items (get lines k) marker-re)]
      (recur (inc k) updated)
      [k items])))

(defn- parse-list [lines i marker-re tag]
  (let [[next-i items] (collect-list-items lines i marker-re)]
    [next-i (str "<" tag " class=\"prose-list\">"
                 (apply str (map #(str "<li>" (render-inline %) "</li>") items))
                 "</" tag ">")]))

(defn- parse-paragraph [lines i]
  (let [plines (take-while #(not (block-boundary? %)) (subvec lines i))
        text (str/join " " (map str/trim plines))]
    [(+ i (max 1 (count plines))) (str "<p>" (render-inline text) "</p>")]))

(defn- parse-next-block [lines i]
  (let [line (nth lines i)
        t (str/trim line)]
    (cond
      (or (str/blank? t) (str/starts-with? t "# ")) [(inc i) nil]
      (= t "---") [(inc i) "<hr class=\"prose-rule\">"]
      (str/starts-with? t "## ") [(inc i) (str "<h2>" (render-inline (subs t 3)) "</h2>")]
      (str/starts-with? t "```") (parse-fenced lines i)
      (str/starts-with? t ">") (parse-blockquote lines i)
      (table-start? lines i) (parse-table lines i)
      (re-find #"^-\s+" line) (parse-list lines i #"^-\s+" "ul")
      (re-find #"^\d+\.\s+" line) (parse-list lines i #"^\d+\.\s+" "ol")
      :else (parse-paragraph lines i))))

(defn- conj-some [acc x]
  (if x (conj acc x) acc))

(defn render-markdown-blocks [md-text]
  (let [lines (vec (str/split-lines md-text))
        n (count lines)]
    (loop [i 0 out []]
      (if (>= i n)
        (str/join "\n" out)
        (let [[next-i block] (parse-next-block lines i)]
          (recur next-i (conj-some out block)))))))
