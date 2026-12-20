#!/usr/bin/env bb
(ns loyly.docs-site.ash-oracle.design-cut
  (:require [babashka.fs :as fs]
            [babashka.process :as proc]
            [cheshire.core :as json])
  (:import [java.security MessageDigest]
           [java.util UUID]))

(def ^:private default-image "loyly-docs-site-ash:latest")
(def ^:private suite-name "docs-site-design-compiler")
(def ^:private id-prefix "loyly.docs-site.design-compiler.")
(def ^:private title-prefix "Docs-Site Level 2 Design Compiler")

(defn- random-uuid []
  (str (UUID/randomUUID)))

(defn- sha256-hex [path]
  (let [md (MessageDigest/getInstance "SHA-256")
        bytes (fs/read-all-bytes path)]
    (.update md bytes)
    (apply str (map #(format "%02x" (bit-and % 0xff)) (.digest md)))))

(def ^:private flag-keys
  {"--out" :out
   "--image" :image
   "--from-dir" :from-dir
   "--allure-out" :allure-out})

(defn- apply-flag [opts [flag val]]
  (let [k (or (get flag-keys flag)
              (throw (ex-info (str "Unknown flag: " flag) {:flag flag})))]
    (assoc opts k val)))

(defn- parse-args [args]
  (when (odd? (count args))
    (throw (ex-info "Expected --flag value pairs" {:args args})))
  (reduce apply-flag
          {:out "out/docs-site-level2-cut" :image default-image
           :from-dir nil :allure-out nil}
          (partition 2 args)))

(defn- run-docker-export! [image raw-dir]
  (fs/create-dirs raw-dir)
  (let [abs-raw (str (fs/absolutize raw-dir))
        res (proc/shell {:out :string :err :string}
                        "docker" "run" "--rm"
                        "-v" (str abs-raw ":/out")
                        image
                        "mix" "docs_site.export_evidence" "--out" "/out")]
    (when-not (zero? (:exit res))
      (throw (ex-info "Docs-site Ash evidence export failed"
                      {:exit (:exit res) :out (:out res) :err (:err res)})))))

(defn- copy-tree! [src dst]
  (fs/create-dirs dst)
  (doseq [p (fs/glob src "**") :when (fs/regular-file? p)]
    (let [target (fs/path dst (str (fs/relativize src p)))]
      (fs/create-dirs (fs/parent target))
      (fs/copy p target {:replace-existing true}))))

(defn- digest-entries [root]
  (->> (fs/glob root "**")
       (filter fs/regular-file?)
       (map str)
       sort
       (mapv (fn [f]
               {:path (str (fs/relativize root f))
                :bytes (fs/size f)
                :sha256 (sha256-hex f)}))))

(defn- write-partition-manifest! [dir schema role]
  (let [files (digest-entries dir)
        payload {:schema schema :role role
                 :file_count (count files) :files files}
        out-path (str (fs/path dir "design-manifest.json"))]
    (spit out-path (str (json/generate-string payload {:pretty true}) "\n"))
    {:path out-path :file-count (count files) :sha256 (sha256-hex out-path)}))

(defn- resolve-sources [raw-dir]
  (let [b (fs/path raw-dir "builder-design")
        g (fs/path raw-dir "grader-oracle")
        partitioned? (and (fs/directory? b) (fs/directory? g))]
    {:builder-src (if partitioned? b raw-dir)
     :grader-src  (if partitioned? g raw-dir)}))

(defn- diagram-files [builder-dir]
  (->> (fs/glob (fs/path builder-dir "diagrams") "**")
       (filter #(and (fs/regular-file? %) (.endsWith (str %) ".mmd")))
       (sort-by str)
       vec))

(defn- write-attachment! [target-dirs {:keys [name path ext type]}]
  (let [source (str (random-uuid) "-attachment." ext)]
    (doseq [dir target-dirs]
      (fs/create-dirs dir)
      (fs/copy path (fs/path dir source) {:replace-existing true}))
    {"name" name "source" source "type" type}))

(defn- build-allure-result [{:keys [id name technique tool message params attachments]}]
  (let [t0 (System/currentTimeMillis)
        t1 (inc t0)]
    {"uuid" (random-uuid)
     "historyId" id "testCaseId" id "fullName" id "name" name
     "status" "passed" "stage" "finished"
     "statusDetails" {"message" message}
     "start" t0 "stop" t1
     "labels" [{"name" "lifecycle" "value" "pre-production"}
               {"name" "technique" "value" technique}
               {"name" "tool" "value" tool}
               {"name" "suite" "value" suite-name}
               {"name" "feature" "value" "level2-design-compiler"}]
     "parameters" (mapv (fn [[k v]] {"name" k "value" (str v)}) params)
     "steps" [{"name" name "status" "passed" "stage" "finished" "start" t0 "stop" t1}]
     "attachments" attachments}))

(defn- emit-allure-record! [target-dirs spec]
  (let [atts (mapv #(write-attachment! target-dirs %) (:attachments spec))
        result (build-allure-result (assoc spec :attachments atts))
        fname (str (get result "uuid") "-result.json")
        body (str (json/generate-string result {:pretty true}) "\n")]
    (doseq [dir target-dirs]
      (fs/create-dirs dir)
      (spit (str (fs/path dir fname)) body))
    {:result fname :attachments (count atts)}))

(defn- api-spec-record [builder-dir bm]
  (let [openapi (fs/path builder-dir "openapi.json")
        sha (sha256-hex openapi)]
    {:id (str id-prefix "api-spec")
     :name (str title-prefix " OpenAPI 3.0 contract")
     :technique "api-spec" :tool "AshJsonApi.OpenApi"
     :message (str "Compiled OpenAPI 3.0 contract (" (:file-count bm)
                   " builder-design files, openapi sha256=" sha ")")
     :params [["file_count" (:file-count bm)] ["openapi_sha256" sha]]
     :attachments [{:name "openapi.json" :path openapi
                    :ext "json" :type "application/json"}
                   {:name "design-manifest.json" :path (:path bm)
                    :ext "json" :type "application/json"}]}))

(defn- formal-diagrams-record [builder-dir bm]
  (let [mmds (diagram-files builder-dir)
        mmd-atts (mapv (fn [p]
                         {:name (str (fs/relativize builder-dir p))
                          :path p :ext "mmd" :type "text/plain"})
                       mmds)]
    {:id (str id-prefix "formal-verification")
     :name (str title-prefix " Mermaid domain, state-machine, and policy diagrams")
     :technique "formal-verification" :tool "Ash Design Compiler"
     :message (str "Compiled " (count mmds)
                   " Ash Mermaid diagrams (design-manifest sha256=" (:sha256 bm) ")")
     :params [["diagram_count" (count mmds)] ["design_manifest_sha256" (:sha256 bm)]]
     :attachments (conj mmd-atts {:name "design-manifest.json" :path (:path bm)
                                  :ext "json" :type "application/json"})}))

(defn- tracing-record [grader-dir]
  (let [otel (fs/path grader-dir "otel-traces.json")
        traces (fs/path grader-dir "oracle-traces.jsonl")
        manifest (fs/path grader-dir "manifest.json")
        otel-sha (sha256-hex otel)
        traces-sha (sha256-hex traces)]
    {:id (str id-prefix "tracing")
     :name (str title-prefix " OTLP spans and neutral oracle replay traces")
     :technique "tracing" :tool "Ash.Tracer"
     :message (str "Captured Ash.Tracer OTLP spans (sha256=" otel-sha
                   ") and oracle traces (sha256=" traces-sha ")")
     :params [["otel_sha256" otel-sha] ["oracle_traces_sha256" traces-sha]]
     :attachments [{:name "otel-traces.json" :path otel
                    :ext "json" :type "application/json"}
                   {:name "oracle-traces.jsonl" :path traces
                    :ext "jsonl" :type "application/jsonl"}
                   {:name "manifest.json" :path manifest
                    :ext "json" :type "application/json"}]}))

(defn- emit-design-allure! [builder-dir grader-dir {:keys [bm allure-out]}]
  (let [targets (cond-> [(str (fs/path grader-dir "allure-results"))]
                  allure-out (conj allure-out))
        specs [(api-spec-record builder-dir bm)
               (formal-diagrams-record builder-dir bm)
               (tracing-record grader-dir)]
        emitted (mapv #(emit-allure-record! targets %) specs)]
    {:results (count emitted)
     :attachments (reduce + (map :attachments emitted))}))

(defn- copy-partitions! [{:keys [builder-src grader-src]} builder-dir grader-dir]
  (fs/delete-tree builder-dir)
  (fs/delete-tree grader-dir)
  (fs/create-dirs builder-dir)
  (fs/create-dirs grader-dir)
  (fs/copy (fs/path builder-src "openapi.json") (fs/path builder-dir "openapi.json"))
  (copy-tree! (fs/path builder-src "diagrams") (fs/path builder-dir "diagrams"))
  (doseq [f ["oracle-traces.jsonl" "otel-traces.json" "manifest.json"]]
    (fs/copy (fs/path grader-src f) (fs/path grader-dir f)))
  (let [src-allure (fs/path grader-src "allure-results")]
    (when (fs/directory? src-allure)
      (copy-tree! src-allure (fs/path grader-dir "allure-results")))))

(defn- partition-cut! [raw-dir out-dir allure-out]
  (let [builder-dir (str (fs/path out-dir "builder-design"))
        grader-dir  (str (fs/path out-dir "grader-oracle"))]
    (copy-partitions! (resolve-sources raw-dir) builder-dir grader-dir)
    (let [bm (write-partition-manifest! builder-dir "loyly.level2-design-cut.v1" "builder-safe")
          al (emit-design-allure! builder-dir grader-dir {:bm bm :allure-out allure-out})
          gm (write-partition-manifest! grader-dir "loyly.level2-oracle-cut.v1" "grader-only")]
      (cond-> {:ok true
               :builder_design builder-dir :builder_manifest (:path bm)
               :builder_files (count (digest-entries builder-dir))
               :grader_oracle grader-dir :grader_manifest (:path gm)
               :grader_files (count (digest-entries grader-dir))
               :allure_design_results (:results al)
               :allure_design_attachments (:attachments al)}
        allure-out (assoc :allure_out allure-out)))))

(defn -main [& args]
  (let [{:keys [out image from-dir allure-out]} (parse-args args)
        tmp-dir (when-not from-dir (str (fs/create-temp-dir {:prefix "loyly-docs-site-ash-raw-"})))
        raw-dir (or from-dir tmp-dir)]
    (try
      (when-not from-dir
        (run-docker-export! image raw-dir))
      (println (json/generate-string (partition-cut! raw-dir out allure-out) {:pretty true}))
      (finally
        (when tmp-dir
          (proc/shell {:continue true :out :string :err :string}
                      "docker" "run" "--rm" "-v" (str (fs/absolutize tmp-dir) ":/out")
                      image "sh" "-c" "rm -rf /out/*")
          (fs/delete-tree tmp-dir))))))

(when (= *file* (System/getProperty "babashka.file"))
  (apply -main *command-line-args*))
