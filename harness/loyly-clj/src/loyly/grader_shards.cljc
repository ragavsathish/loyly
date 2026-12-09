(ns loyly.grader-shards
  "Port of partitionByRule (+ prepareShards) from harness/pi-durable/grader-shards.ts (.cljc)."
  (:require [loyly.allure-results :as allure]
            [loyly.digest :as d]
            [loyly.grading-room :as room]
            [loyly.hjson :as hjson]
            [loyly.platform :as plat]
            [loyly.project.loyly :as loyly]))

(defn copy-safe-tree
  "Recursive copy without following symlinks (port of grader-shards copySafeTree)."
  [from to]
  (let [from (plat/path from)
        kind (plat/lstat-kind from)]
    (case kind
      :file
      (do
        (when-let [parent (plat/parent to)]
          (plat/create-dirs parent))
        (plat/copy from to))

      :dir
      (do
        (plat/create-dirs to)
        (doseq [child (plat/list-dir from)]
          (let [name (plat/file-name child)]
            (copy-safe-tree (plat/path from name) (plat/path to name)))))

      (throw (ex-info (str "grader evidence contains a symlink or special file: " from)
                      {:from (str from)})))))

(defn- check!
  ([ok? msg] (check! ok? msg {}))
  ([ok? msg data] (when-not ok? (throw (ex-info msg data)))))

(defn- item-rule-key [item]
  (let [source (re-matches #"docs/plan/(\d\d-[a-z][a-z0-9-]*)/spec\.feature:\d+"
                           (or (get item "source") ""))
        id (get item "id")
        rule (get item "rule")]
    (check! (and (some? id) (some? rule) (some? source)
                 (= (subs (second source) 0 2) (subs id 0 2)))
            "grading scope needs item ID, numbered plan source and rule" {:id id})
    (str (second source) "\0" rule)))

(defn- group-items-by-rule [items]
  (reduce (fn [[order groups] item]
            (let [key (item-rule-key item)]
              (if (contains? groups key)
                [order (update groups key conj item)]
                [(conj order key) (assoc groups key [item])])))
          [[] {}]
          items))

(defn- assign-groups-to-shards [order groups shard-count]
  (let [n (min shard-count (count order))]
    (reduce (fn [shards key]
              (let [idx (apply min-key #(count (nth shards %)) (range (count shards)))]
                (update shards idx into (get groups key))))
            (vec (repeat n []))
            order)))

(defn partition-by-rule
  "Balance rule-groups across up to `shard-count` shards (1..16)."
  [items shard-count]
  (check! (and (integer? shard-count) (<= 1 shard-count 16))
          "grader shards must be 1..16" {:count shard-count})
  (check! (and (vector? items) (seq items)) "empty grader checklist")
  (let [[order groups] (group-items-by-rule items)
        shards (assign-groups-to-shards order groups shard-count)]
    (mapv (fn [i shard-items]
            {:id (str "shard-" (plat/pad-left-zero (inc i) 2))
             :items (vec shard-items)})
          (range) shards)))

(defn- write-shard-checklist! [id checklist-file items]
  (let [payload (array-map "items" items "counts" (array-map "total" (count items)))
        bytes (str (hjson/compact-json payload) "\n")]
    (plat/create-dirs (plat/parent checklist-file))
    (if (plat/regular-file? checklist-file)
      (check! (= (plat/read-text checklist-file) bytes)
              (str "grader shard selection changed: " id) {:id id})
      (hjson/spit-utf8 checklist-file bytes))
    (d/file-sha256 checklist-file)))

(defn- materialize-shard
  [{:keys [grading-room source-room scratch schema-file candidate-sha256 schema-sha256
           project blind-review]}
   {:keys [id items]}]
  (let [base (plat/path scratch "grader-shards" id)
        checklist-file (plat/path base "inputs" "checklist.json")
        out (plat/path base (str "grading-" id))
        checklist-sha (write-shard-checklist! id checklist-file items)
        args {:source-room source-room
              :candidate-room grading-room
              :checklist-file (str (plat/absolutize checklist-file))
              :schema-file schema-file
              :out (str (plat/absolutize out))
              :candidate-sha256 candidate-sha256
              :checklist-sha256 checklist-sha
              :schema-sha256 schema-sha256
              :project project
              :blind-review blind-review}]
    (if (plat/exists? out)
      (room/verify-grading-room args)
      (room/prepare-grading-room args))
    {:id id
     :items (mapv #(get % "id") items)
     :out (str (plat/absolutize out))
     :checklist-sha256 checklist-sha
     :args args}))

(defn prepare-shards
  "Partition checklist and materialize per-shard grading rooms.
  Pass `:shard-count` (preferred) or `:count` for the partition size."
  [{:keys [grading-room shard-count project blind-review]
    :or {project loyly/PROJECT_ID}
    :as opts}]
  (let [resolved-count (or shard-count (:count opts))
        resolved-blind (if (nil? blind-review) (loyly/defaults-blind-review project) blind-review)
        full (hjson/read-json (plat/read-text (plat/path grading-room "checklist.json")))
        partitions (partition-by-rule (get full "items") resolved-count)
        ctx (assoc opts :project project :blind-review resolved-blind)]
    (mapv #(materialize-shard ctx %) partitions)))

(defn- validate-shard-coverage! [grading-room shards]
  (let [full (hjson/read-json (plat/read-text (plat/path grading-room "checklist.json")))
        selected (mapv #(get % "id") (get full "items"))
        seen (vec (mapcat :items shards))
        seen-set (set seen)]
    (check! (and (= (count seen) (count selected))
                 (= (count seen-set) (count selected))
                 (every? #(contains? seen-set %) selected))
            "grader shards do not cover the approved checklist exactly once")))

(defn- copy-shard-allure! [shard-out combined]
  (let [source (plat/path shard-out "work" "allure-results")]
    (doseq [name (map plat/file-name (plat/list-dir source))
            :let [dest (plat/path combined name)]]
      (check! (not (plat/exists? dest)) (str "Allure filename collision: " name) {:name name})
      (plat/copy (plat/path source name) dest))))

(defn- shard-evidence-entry? [source-path name]
  (and (not= name "allure-results")
       (not= name "surprises.json")
       (not (and (re-matches #"runtime-.*" name)
                 (plat/directory? source-path)))))

(defn- copy-shard-evidence! [shard-id shard-out shards-dir]
  (let [evidence (plat/path shards-dir shard-id)
        work-dir (plat/path shard-out "work")]
    (plat/create-dirs evidence)
    (doseq [name (map plat/file-name (plat/list-dir work-dir))
            :let [source-path (plat/path work-dir name)]
            :when (shard-evidence-entry? source-path name)]
      (copy-safe-tree source-path (plat/path evidence name)))))

(defn- rewrite-shard-surprises [shard-id surprises]
  (map (fn [s]
         (assoc s "evidence_file"
                (str "work/shards/" shard-id "/" (subs (get s "evidence_file") 5))))
       surprises))

(defn- merge-single-shard!
  [{:keys [candidate-sha256 schema-sha256 room-meta combined shards-dir]} shard]
  (room/verify-grading-room
   (array-map
    :out (:out shard)
    :candidate-sha256 candidate-sha256
    :checklist-sha256 (:checklist-sha256 shard)
    :schema-sha256 schema-sha256
    :project (or (get room-meta "project") "loyly")
    :blind-review (if (contains? room-meta "blindReview") (get room-meta "blindReview") true)))
  (let [judged (allure/read-allure-results (:out shard))]
    (check! (= (count (:verdicts judged)) (count (:items shard)))
            (str "incomplete " (:id shard)) {:id (:id shard)})
    (copy-shard-allure! (:out shard) combined)
    (copy-shard-evidence! (:id shard) (:out shard) shards-dir)
    (rewrite-shard-surprises (:id shard) (:surprises judged))))

(defn combine-shards
  "Merge shard grading rooms into one collector view (port of combineShards)."
  [{:keys [grading-room shards candidate-sha256 schema-sha256]}]
  (validate-shard-coverage! grading-room shards)
  (let [work (plat/path grading-room "work")
        combined (plat/path work "allure-results")
        shards-dir (plat/path work "shards")
        room-meta (hjson/read-json (plat/read-text (plat/path grading-room ".grading-room.json")))]
    (doseq [d [combined shards-dir]]
      (when (plat/exists? d) (plat/delete-tree d))
      (plat/create-dirs d))
    (let [ctx {:candidate-sha256 candidate-sha256 :schema-sha256 schema-sha256
               :room-meta room-meta :combined combined :shards-dir shards-dir}
          surprises (vec (mapcat #(merge-single-shard! ctx %) shards))]
      (hjson/spit-utf8 (plat/path work "surprises.json") (hjson/compact-json surprises))
      (allure/read-allure-results grading-room))))
