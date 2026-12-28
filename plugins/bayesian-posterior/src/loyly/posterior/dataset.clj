(ns loyly.posterior.dataset
  "Cycle dataset ingestion, plate inference, Allure tool observations, and NumPyro export."
  (:require [babashka.fs :as fs]
            [cheshire.core :as json]
            [clojure.string :as str]))

(defn- load-optional-json [p]
  (when (and p (fs/regular-file? p))
    (json/parse-string (slurp (str p)))))

(defn- match-component-index [comps iid]
  (or (first (for [[ki comp] (map-indexed vector comps)
                   :let [pfx (get comp "item_prefix")]
                   :when (and pfx (str/starts-with? iid pfx))]
               ki))
      0))

(defn- infer-model-plates [item-ids model]
  (let [containers (vec (get model "containers"))
        comps (vec (for [[ci c] (map-indexed vector containers)
                         comp (get c "components")]
                     (assoc comp :c-idx ci)))]
    {:containers (mapv #(get % "id") containers)
     :components (mapv #(get % "id") comps)
     :c-of-k (mapv :c-idx comps)
     :k-of-i (mapv #(match-component-index comps %) item-ids)
     :nondet-items (set (mapcat #(get % "nondeterministic_items") comps))}))

(defn- infer-prefix-plates [item-ids]
  (let [prefixes (vec (sort (distinct (map #(first (str/split % #"-")) item-ids))))
        p-idx (into {} (map-indexed (fn [idx p] [p idx]) prefixes))]
    {:containers ["app"]
     :components (mapv #(str "slice-" %) prefixes)
     :c-of-k (vec (repeat (count prefixes) 0))
     :k-of-i (mapv #(get p-idx (first (str/split % #"-")) 0) item-ids)
     :nondet-items #{}}))

(defn- infer-plate-maps [item-ids model]
  (if model
    (infer-model-plates item-ids model)
    (infer-prefix-plates item-ids)))

(defn- normalize-goldens [m]
  (when (map? m)
    (into {}
          (for [[k v] m :when (map? v)]
            [(name k)
             {:a (double (or (:a v) (get v "a") 9.0))
              :b (double (or (:b v) (get v "b") 1.0))
              :c (double (or (:c v) (get v "c") 1.0))
              :d (double (or (:d v) (get v "d") 9.0))}]))))

(defn- anchor-value [v]
  (if (pos? (double v)) 1.0 0.0))

(defn- normalize-anchors [m]
  (when (map? m)
    (reduce-kv
     (fn [acc k v]
       (cond
         (vector? k) (assoc acc [(str (first k)) (str (second k))] (anchor-value v))
         (map? v) (reduce-kv (fn [a2 cyc z] (assoc a2 [(name k) (name cyc)] (anchor-value z))) acc v)
         :else (assoc acc (name k) (anchor-value v))))
     {} m)))

(defn- result-json-file? [^java.io.File f]
  (and (.isFile f) (str/ends-with? (.getName f) "-result.json")))

(defn- result-json-files [dirs]
  (for [d dirs
        :when (and d (fs/directory? d))
        f (file-seq (fs/file d))
        :when (result-json-file? f)]
    f))

(defn- strip-item-prefix [tag]
  (cond
    (str/starts-with? tag "@item-") (subs tag 6)
    (str/starts-with? tag "@") (subs tag 1)
    :else tag))

(defn- merge-tool-run [prev pass?]
  (if prev
    {:pass? (and (:pass? prev) pass?) :runs (inc (:runs prev))}
    {:pass? pass? :runs 1}))

(defn- record-result-tags [acc {:keys [i-index ti tool pass? tags]}]
  (reduce
   (fn [a2 tag]
     (if-let [i (get i-index (strip-item-prefix tag))]
       (update a2 [i tool ti] merge-tool-run pass?)
       a2))
   acc tags))

(defn- ingest-allure-file [acc f i-index ti]
  (try
    (let [doc (json/parse-string (slurp (str f)))
          labels (get doc "labels")
          tool (some #(when (= "tool" (get % "name")) (get % "value")) labels)
          tags (keep #(when (= "tag" (get % "name")) (get % "value")) labels)
          pass? (= "passed" (str/lower-case (str (get doc "status"))))]
      (if (and tool (seq tags))
        (record-result-tags acc {:i-index i-index :ti ti :tool tool :pass? pass? :tags tags})
        acc))
    (catch Exception _ acc)))

(defn- extract-allure-tool-obs
  "Scan optional Allure *-result.json directories for cycle `t` and deduplicate
   repeated runs of the same (item, tool, cycle) into one observation (fail-closed)."
  [dirs i-index ti]
  (let [grouped (reduce #(ingest-allure-file %1 %2 i-index ti) {} (result-json-files dirs))]
    (for [[[i tool t] {:keys [pass? runs]}] grouped]
      {:i i :tool tool :t t :r (if pass? 1 0) :runs runs})))

(defn- read-cycle-dir [d]
  (let [scores (json/parse-string (slurp (str (fs/path d "scores.json"))))
        oci (load-optional-json (fs/path d "oci.json"))]
    {:cycle (fs/file-name d)
     :dir d
     :items (get scores "items")
     :oci oci
     :grader (or (get-in oci ["models" "grader"]) (get oci "driver") "default-grader")}))

(defn- load-scored-cycles [cycles-dir]
  (let [dirs (->> (fs/list-dir cycles-dir)
                  (filter fs/directory?)
                  (filter #(fs/regular-file? (fs/path % "scores.json")))
                  (sort-by fs/file-name))
        cycles (mapv read-cycle-dir dirs)]
    (when (empty? cycles)
      (throw (ex-info (str "no scored cycles found in " cycles-dir) {:cycles-dir cycles-dir})))
    cycles))

(defn- build-verdict-obs [cycles i-index g-index]
  (vec (for [[ti c] (map-indexed vector cycles)
             it (:items c)
             :let [ev (str (get it "evidence"))
                   unreached? (str/starts-with? (str/lower-case (str/trim ev)) "not reached:")
                   verdict (if (and (= "pass" (get it "verdict")) (not unreached?)) 1 0)]]
         {:i (get i-index (get it "id"))
          :t ti
          :g (get g-index (:grader c))
          :v verdict
          :unreached? unreached?})))

(defn- build-tool-obs [cycles results-dir i-index]
  (let [raw (vec (mapcat (fn [[ti c]]
                           (let [scan-dirs (cond-> [(fs/path (:dir c) "results")
                                                    (fs/path (:dir c) "allure-results")]
                                             results-dir (conj (fs/path results-dir (:cycle c))))]
                             (extract-allure-tool-obs scan-dirs i-index ti)))
                         (map-indexed vector cycles)))
        tool-ids (vec (sort (distinct (map :tool raw))))
        j-index (into {} (map-indexed (fn [idx tid] [tid idx]) tool-ids))]
    {:tool-ids tool-ids
     :tool-obs (mapv #(-> % (assoc :j (get j-index (:tool %))) (dissoc :tool)) raw)}))

(defn- build-anchor-map [cycles item-ids nondet merged-anchors]
  (into {}
        (for [[ti c] (map-indexed vector cycles)
              [i iid] (map-indexed vector item-ids)
              :when (not (contains? nondet iid))
              :let [z (or (get merged-anchors [iid (:cycle c)])
                          (get merged-anchors iid))]
              :when (some? z)]
          [[i ti] (double z)])))

(defn load-cycle-dataset
  "Read filed cycles under `cycles-dir` into the index arrays used by both the
   Clojure posterior sampler and external MCMC backends."
  [{:keys [cycles-dir model-path results-dir det-anchors judge-goldens
           oracle-pass oracle-total]
    :or {oracle-pass 114 oracle-total 114}}]
  (let [cycles (load-scored-cycles cycles-dir)
        item-ids (vec (sort (distinct (for [c cycles it (:items c)] (get it "id")))))
        i-index (into {} (map-indexed (fn [idx id] [id idx]) item-ids))
        grader-ids (vec (sort (distinct (map :grader cycles))))
        g-index (into {} (map-indexed (fn [idx gid] [gid idx]) grader-ids))
        plates (infer-plate-maps item-ids (load-optional-json model-path))
        {:keys [tool-ids tool-obs]} (build-tool-obs cycles results-dir i-index)
        file-anchors (normalize-anchors (load-optional-json (fs/path cycles-dir "anchors.json")))
        anchor-map (build-anchor-map cycles item-ids (:nondet-items plates)
                                     (merge file-anchors (normalize-anchors det-anchors)))
        file-goldens (normalize-goldens (load-optional-json (fs/path cycles-dir "judge-goldens.json")))
        merged-goldens (merge file-goldens (normalize-goldens judge-goldens))]
    {:cycles (mapv :cycle cycles)
     :item-ids item-ids
     :grader-ids grader-ids
     :tool-ids tool-ids
     :containers (:containers plates)
     :components (:components plates)
     :c-of-k (:c-of-k plates)
     :k-of-i (:k-of-i plates)
     :nondet-items (:nondet-items plates)
     :obs (build-verdict-obs cycles i-index g-index)
     :tool-obs tool-obs
     :anchor-map anchor-map
     :grader-goldens (mapv #(get merged-goldens %) grader-ids)
     :oracle-pass oracle-pass
     :oracle-total oracle-total}))

(defn export-numpyro-data
  "Export exact index arrays matching Harness_Posterior.html's NumPyro model."
  [dataset]
  (let [{:keys [cycles item-ids grader-ids tool-ids containers components c-of-k k-of-i
                nondet-items obs tool-obs anchor-map grader-goldens oracle-pass oracle-total]} dataset
        det-idx (vec (for [[idx iid] (map-indexed vector item-ids)
                           :when (not (contains? nondet-items iid))]
                       idx))
        t-obs (or tool-obs [])]
    {:cycles cycles
     :item_ids item-ids
     :grader_ids grader-ids
     :tool_ids (or tool-ids [])
     :containers containers
     :components components
     :c_of_k c-of-k
     :k_of_i k-of-i
     :det_items det-idx
     :anchored_cells (vec (for [[[i t] z] (sort anchor-map)] {:i i :t t :z_det z}))
     :grader_goldens (mapv #(or % {}) (or grader-goldens []))
     :r (mapv :r t-obs)
     :j_of_r (mapv :j t-obs)
     :i_of_r (mapv :i t-obs)
     :t_of_r (mapv :t t-obs)
     :v (mapv :v obs)
     :g_of_v (mapv :g obs)
     :i_of_v (mapv :i obs)
     :t_of_v (mapv :t obs)
     :o (vec (concat (repeat oracle-pass 1) (repeat (max 0 (- oracle-total oracle-pass)) 0)))}))
