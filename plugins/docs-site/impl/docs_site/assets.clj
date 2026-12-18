(ns docs-site.assets
  (:require [babashka.fs :as fs]
            [clojure.string :as str]))

(def ^:private js-sources
  ["core.js" "cycles.js" "organism_dom.js" "organism_sim.js"])

(def ^:private css-defaults
  {"radii.sm" "6px" "radii.md" "8px" "radii.lg" "12px"
   "fonts.display" "\"Archivo\", \"Helvetica Neue\", Arial, sans-serif"
   "fonts.body" "\"Source Serif 4\", Georgia, \"Times New Roman\", serif"
   "fonts.mono" "\"IBM Plex Mono\", ui-monospace, \"SF Mono\", Menlo, monospace"
   "weights.regular" "400" "weights.medium" "500" "weights.semibold" "600" "weights.bold" "700"
   "sizes.eyebrow" "12px" "sizes.sm" "14px" "sizes.base" "17px" "sizes.lead" "19px"
   "sizes.h3" "18px" "sizes.h2" "28px" "sizes.h1" "48px"
   "leadings.tight" "1.06" "leadings.snug" "1.2" "leadings.normal" "1.55" "leadings.relaxed" "1.64"})

(defn tok [tokens k]
  (or (get (:color tokens) k)
      (throw (ex-info (str "missing colour token: " k) {:token k}))))

(defn- resolve-placeholder [tokens key-str]
  (let [[group k] (str/split key-str #"\." 2)]
    (if (= "color" group)
      (tok tokens k)
      (or (get-in tokens [(keyword group) k])
          (get css-defaults key-str)
          (throw (ex-info (str "unknown CSS token placeholder: " key-str) {:placeholder key-str}))))))

(defn build-css [assets-dir tokens]
  (let [template (slurp (str (fs/path assets-dir "styles.css")))]
    (str/replace template #"\{\{([^}]+)\}\}"
                 (fn [[_ key-str]] (resolve-placeholder tokens key-str)))))

(defn build-js [assets-dir]
  (str/join "\n" (map #(slurp (str (fs/path assets-dir %))) js-sources)))
