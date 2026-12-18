#!/usr/bin/env bb
(ns loyly.docs-site.ash-oracle.design-cut
  (:require [babashka.fs :as fs]
            [babashka.process :as proc]
            [cheshire.core :as json])
  (:import [java.security MessageDigest]))

(def ^:private default-image "loyly-docs-site-ash:latest")

(defn- sha256-hex [path]
  (let [md (MessageDigest/getInstance "SHA-256")
        bytes (fs/read-all-bytes path)]
    (.update md bytes)
    (apply str (map #(format "%02x" (bit-and % 0xff)) (.digest md)))))

(def ^:private flag-keys
  {"--out" :out "--image" :image "--from-dir" :from-dir})

(defn- apply-flag [opts [flag val]]
  (let [k (or (get flag-keys flag)
              (throw (ex-info (str "Unknown flag: " flag) {:flag flag})))]
    (assoc opts k val)))

(defn- parse-args [args]
  (reduce apply-flag
          {:out "out/docs-site-level2-cut" :image default-image :from-dir nil}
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
  (doseq [p (fs/glob src "**")]
    (when (fs/regular-file? p)
      (let [rel (str (fs/relativize src p))
            target (fs/path dst rel)]
        (fs/create-dirs (fs/parent target))
        (fs/copy p target {:replace-existing true})))))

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
        payload {:schema schema
                 :role role
                 :file_count (count files)
                 :files files}
        out-path (str (fs/path dir "design-manifest.json"))]
    (spit out-path (str (json/generate-string payload {:pretty true}) "\n"))
    out-path))

(defn- partition-cut! [raw-dir out-dir]
  (let [builder-dir (str (fs/path out-dir "builder-design"))
        grader-dir  (str (fs/path out-dir "grader-oracle"))]
    (fs/delete-tree builder-dir)
    (fs/delete-tree grader-dir)
    (fs/create-dirs builder-dir)
    (fs/create-dirs grader-dir)
    ;; Builder-safe Level 2 Design Document: OpenAPI + Mermaid diagrams ONLY
    (fs/copy (fs/path raw-dir "openapi.json") (fs/path builder-dir "openapi.json"))
    (copy-tree! (fs/path raw-dir "diagrams") (fs/path builder-dir "diagrams"))
    ;; Grader-only Level 2 Oracle Truth: OTLP spans + neutral replay traces + Allure 3
    (doseq [f ["oracle-traces.jsonl" "otel-traces.json" "manifest.json"]]
      (fs/copy (fs/path raw-dir f) (fs/path grader-dir f)))
    (copy-tree! (fs/path raw-dir "allure-results") (fs/path grader-dir "allure-results"))
    (let [bm (write-partition-manifest! builder-dir "loyly.level2-design-cut.v1" "builder-safe")
          gm (write-partition-manifest! grader-dir "loyly.level2-oracle-cut.v1" "grader-only")]
      {:ok true
       :builder_design builder-dir
       :builder_manifest bm
       :builder_files (count (digest-entries builder-dir))
       :grader_oracle grader-dir
       :grader_manifest gm
       :grader_files (count (digest-entries grader-dir))})))

(defn -main [& args]
  (let [{:keys [out image from-dir]} (parse-args args)
        tmp-dir (when-not from-dir (str (fs/create-temp-dir {:prefix "loyly-docs-site-ash-raw-"})))
        raw-dir (or from-dir tmp-dir)]
    (try
      (when-not from-dir
        (run-docker-export! image raw-dir))
      (let [summary (partition-cut! raw-dir out)]
        (println (json/generate-string summary {:pretty true})))
      (finally
        (when tmp-dir
          (proc/shell {:continue true :out :string :err :string}
                      "docker" "run" "--rm" "-v" (str (fs/absolutize tmp-dir) ":/out")
                      image "sh" "-c" "rm -rf /out/*")
          (fs/delete-tree tmp-dir))))))

(when (= *file* (System/getProperty "babashka.file"))
  (apply -main *command-line-args*))
