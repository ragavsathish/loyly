(ns docs-site.loader
  (:require [babashka.fs :as fs]
            [babashka.process :as proc]
            [cheshire.core :as json]
            [clojure.string :as str])
  (:import [java.security MessageDigest]))

(def ^:private flag-specs
  {"--repo"       {:key :repo       :arity 1}
   "--out"        {:key :out        :arity 1}
   "--allure-dir" {:key :allure-dir :arity 1}})

(defn- apply-flag [opts xs]
  (let [flag (first xs)
        spec (or (get flag-specs flag)
                 (throw (ex-info (str "Unknown option: " flag) {:arg flag})))]
    [(assoc opts (:key spec) (second xs)) (nnext xs)]))

(defn parse-args [argv]
  (loop [xs (seq argv) opts {}]
    (if-not xs
      opts
      (let [[next-opts rest-xs] (apply-flag opts xs)]
        (recur rest-xs next-opts)))))

(defn sha256-file [path]
  (let [md (MessageDigest/getInstance "SHA-256")]
    (.update md (fs/read-all-bytes path))
    (apply str (map #(format "%02x" (bit-and % 0xff)) (.digest md)))))

(defn require-file! [repo rel]
  (let [p (fs/path repo rel)]
    (when-not (fs/regular-file? p)
      (throw (ex-info (str "missing required source: " rel) {:path rel})))
    p))

(defn git-short-sha [repo]
  (let [res (proc/shell {:dir (str repo) :out :string :err :string :continue true}
                        "git" "rev-parse" "--short" "HEAD")]
    (if (zero? (:exit res)) (str/trim (:out res)) "unknown")))

(defn count-scenarios [path]
  (count (re-seq #"(?m)^\s*Scenario(?: Outline)?:" (slurp (str path)))))

(defn load-plugins [repo]
  (let [files (->> (fs/glob (fs/path repo "plugins") "*/plugin.json") (sort-by str))]
    (when (empty? files)
      (throw (ex-info "missing required source: plugins/*/plugin.json" {})))
    (mapv #(json/parse-string (slurp (str %)) true) files)))

(defn- extract-dim-map [section]
  (into {} (for [[k v] section
                 :let [val (get-in v [:$value :value]) unit (get-in v [:$value :unit])]]
             [(name k) (str val unit)])))

(defn- extract-val-map [section]
  (into {} (for [[k v] section :let [val (:$value v)] :when val]
             [(name k) (str val)])))

(defn- quote-font [f]
  (if (str/includes? f " ") (str "\"" f "\"") f))

(defn- extract-fonts [section]
  (into {} (for [[k v] section
                 :when (not= k :$extensions)
                 :let [xs (:$value v)] :when (seq xs)]
             [(name k) (str/join ", " (map quote-font xs))])))

(defn load-tokens [repo]
  (let [p (require-file! repo "docs/plan/tokens.json")
        doc (json/parse-string (slurp (str p)) true)]
    {:path p
     :color (into {} (for [[k v] (:color doc) :let [hex (get-in v [:$value :hex])] :when (string? hex)]
                       [(name k) hex]))
     :radii (extract-dim-map (:radii doc))
     :fonts (extract-fonts (:fontFamily doc))
     :font-stylesheet (get-in doc [:fontFamily :$extensions :com.scope-impact.stylesheet])
     :weights (extract-val-map (:fontWeight doc))
     :sizes (extract-dim-map (:fontSize doc))
     :leadings (extract-val-map (:lineHeight doc))}))

(defn load-diagrams [repo]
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

(defn load-guides [repo]
  (->> (fs/list-dir (fs/path repo "docs"))
       (filter #(str/ends-with? (fs/file-name %) ".html"))
       (sort-by fs/file-name)
       (mapv extract-html-meta)))

(defn- short-prefix [s n]
  (when s (subs s 0 (min n (count s)))))

(defn- normalize-cycle-item [it]
  {:id (:id it)
   :name (:name it)
   :rule (:rule it)
   :source (:source it)
   :verdict (:verdict it)
   :evidence (or (:evidence it) "")})

(defn- load-cycle-dir [d]
  (let [scores (json/parse-string (slurp (str (fs/path d "scores.json"))) true)
        oci-p (fs/path d "oci.json")
        oci (when (fs/regular-file? oci-p) (json/parse-string (slurp (str oci-p)) true))
        items (mapv normalize-cycle-item (:items scores))
        passed (count (filter #(= "pass" (:verdict %)) items))
        total (count items)]
    {:cycle (fs/file-name d)
     :slice (or (:slice oci) (if (<= total 11) "01-booking-core" "02-slot-lifecycle"))
     :total total
     :passed passed
     :failed (- total passed)
     :score (or (:score oci) (str passed "/" total))
     :panel_outcome (or (:panel_outcome oci) "recorded")
     :image (or (:image oci) "")
     :pushed (boolean (:pushed oci))
     :source_commit (short-prefix (:source_commit oci) 7)
     :candidate_sha256 (short-prefix (:candidate_sha256 oci) 12)
     :has_provenance (boolean (:provenance_manifest_digest oci))
     :has_infra_state (boolean (:infra_state_manifest_digest oci))
     :items items}))

(defn- require-dir! [repo rel]
  (let [p (fs/path repo rel)]
    (when-not (fs/directory? p)
      (throw (ex-info (str "missing required source: " rel) {:path rel})))
    p))

(defn- require-non-empty! [xs rel]
  (when (empty? xs)
    (throw (ex-info (str "missing required source: " rel) {:path rel})))
  xs)

(defn- cycle-dirs-in [dir]
  (->> (fs/list-dir dir)
       (filter #(and (fs/directory? %) (fs/regular-file? (fs/path % "scores.json"))))
       (sort-by fs/file-name)
       vec))

(defn load-cycles [repo]
  (let [dir (require-dir! repo "harness/cycles")
        dirs (require-non-empty! (cycle-dirs-in dir) "harness/cycles/*/scores.json")]
    (mapv load-cycle-dir dirs)))

(defn all-cycle-items [cycles]
  (let [entries (for [c cycles it (:items c)]
                  [(:id it) (select-keys it [:id :name :rule :source])])
        by-id (reduce (fn [m [id info]] (if (contains? m id) m (assoc m id info))) {} entries)]
    (vec (sort-by :id (vals by-id)))))

(defn load-repo-truth [repo-path]
  (let [legacy-path (require-file! repo-path "harness/spec.feature")
        cycle-a (require-file! repo-path "harness/specs/cycle.spec.feature")
        cycle-b (require-file! repo-path "harness/project/loyly/cycle.spec.feature")
        fp-path (require-file! repo-path "docs/wow/from-prototype.md")
        plugins (load-plugins repo-path)
        cycles (load-cycles repo-path)
        cycle-items (all-cycle-items cycles)
        git-sha (git-short-sha repo-path)
        cycles-payload {:schema "loyly.docs-site.cycles.v1"
                        :git_sha git-sha
                        :cycle_count (count cycles)
                        :item_count (count cycle-items)
                        :cycles cycles}]
    {:core-count (+ (count-scenarios cycle-a) (count-scenarios cycle-b))
     :legacy-count (count-scenarios legacy-path)
     :plugin-count (count plugins)
     :plugins plugins
     :diagrams (load-diagrams repo-path)
     :guides (load-guides repo-path)
     :cycles cycles
     :cycle-items cycle-items
     :cycles-json (str (json/generate-string cycles-payload {:pretty true}) "\n")
     :tokens (load-tokens repo-path)
     :git-sha git-sha
     :from-prototype-md (slurp (str fp-path))}))
