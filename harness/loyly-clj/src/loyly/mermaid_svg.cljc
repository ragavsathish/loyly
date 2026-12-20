(ns loyly.mermaid-svg
  "Zero-CDN offline SVG renderer for Mermaid erDiagram, classDiagram, stateDiagram, and flowchart (.cljc)."
  (:require [clojure.string :as str]))

(defn- esc [s]
  (-> (str (or s ""))
      (str/replace "&" "&amp;")
      (str/replace "<" "&lt;")
      (str/replace ">" "&gt;")
      (str/replace "\"" "&quot;")))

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
