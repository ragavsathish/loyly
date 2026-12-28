#!/usr/bin/env bash
set -euo pipefail
DIR="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$DIR/../.." && pwd)"
cd "$DIR"
bb -e "
(require '[babashka.fs :as fs]
         '[babashka.process :as p]
         '[clojure.string :as str]
         '[loyly.cycle-oci :as cycle-oci]
         '[loyly.digest :as d]
         '[loyly.hjson :as hjson]
         '[loyly.oci.scanner :as oci-scan]
         '[loyly.oci.scanner-rules :as scan-rules])
(import '[java.io ByteArrayOutputStream]
        '[java.util.zip ZipEntry ZipOutputStream])

(defn hex [n c] (apply str (repeat n c)))
(defn wf! [p s] (fs/create-dirs (fs/parent p)) (spit (str p) s :encoding \"UTF-8\") (str p))

;; @cycle-020 & @cycle-021
(let [h40 (hex 40 \"a\") h64 (hex 64 \"b\")
      base {:base-image (str \"node@sha256:\" h64) :user \"node\" :port 8901
            :source-url \"https://github.com/ragavsathish/loyly\" :source-commit h40
            :cycle \"02\" :slice \"01-booking-core\" :score \"11/11\" :panel-outcome \"not-ready\"
            :candidate-sha256 h64 :checklist-sha256 h64 :scores-sha256 h64}
      df (cycle-oci/render-dockerfile base)]
  (assert (str/includes? df \"USER node\"))
  (assert (str/includes? df \"COPY --chown=node:node\"))
  (assert (map? (cycle-oci/verify-filed-receipt \"$REPO\" \"02\")))
  (doseq [bad [(assoc base :base-image \"node:22\")
               (assoc base :user \"root\")]]
    (let [threw? (try (cycle-oci/render-dockerfile bad) false (catch Exception _ true))]
      (assert threw? \"invalid OCI spec must throw\")))
  (println \"  ok    @cycle-020\")
  (println \"  ok    @cycle-021\"))

;; @cycle-031-oci (study referrer)
(let [tmp (str (fs/create-temp-dir {:prefix \"loyly-oci-study-\"}))]
  (try
    (let [qdpx (wf! (fs/path tmp \"study.qdpx\") \"PK\\u0003\\u0004synthetic-qdpx\")
          qdc (wf! (fs/path tmp \"study.qdc\") \"<CodeBook><Codes/></CodeBook>\\n\")
          layout (str (fs/path tmp \"oci-layout\"))
          subj (str \"sha256:\" (hex 64 \"c\"))
          attached (cycle-oci/write-study-layout!
                    {:layout-dir layout :study-id \"2026-12-loyly\" :cycle \"11\"
                     :subject-digest subj :subject-size 2048 :qdpx-file qdpx :qdc-file qdc})
          verified (cycle-oci/verify-study-layout layout)]
      (assert (true? (get verified \"verified\")))
      (assert (= 3 (get verified \"layer_count\")))
      (wf! (fs/path layout \"blobs\" \"sha256\" (get attached \"qdpx_sha256\")) \"tampered\")
      (let [threw? (try (cycle-oci/verify-study-layout layout) false (catch Exception _ true))]
        (assert threw? \"tampered blob must throw\")))
    (println \"  ok    @cycle-031-oci\")
    (finally (fs/delete-tree tmp))))

;; @cycle-033 (deep OCI secret scanner)
(let [tmp (str (fs/create-temp-dir {:prefix \"loyly-oci-scan-\"}))]
  (try
    (let [write-blob! (fn [ld bs mt title]
                        (let [bd (fs/path ld \"blobs\" \"sha256\")
                              tf (fs/path bd (str \".tmp-\" (System/nanoTime)))]
                          (fs/create-dirs bd)
                          (fs/write-bytes tf bs)
                          (let [hx (d/file-sha256 (str tf))]
                            (fs/move tf (fs/path bd hx) {:replace-existing true})
                            (cond-> {\"mediaType\" mt \"digest\" (str \"sha256:\" hx) \"size\" (alength bs)}
                              title (assoc \"annotations\" {\"org.opencontainers.image.title\" title})))))
          write-layout! (fn [ld cfg layers]
                          (fs/create-dirs ld)
                          (spit (str (fs/path ld \"oci-layout\")) \"{\\\"imageLayoutVersion\\\":\\\"1.0.0\\\"}\\n\")
                          (let [cd (write-blob! ld (.getBytes (hjson/compact-json cfg) \"UTF-8\") \"application/vnd.oci.image.config.v1+json\" nil)
                                mf {\"schemaVersion\" 2 \"mediaType\" \"application/vnd.oci.image.manifest.v1+json\" \"config\" cd \"layers\" layers}
                                md (write-blob! ld (.getBytes (hjson/compact-json mf) \"UTF-8\") \"application/vnd.oci.image.manifest.v1+json\" nil)]
                            (spit (str (fs/path ld \"index.json\")) (hjson/compact-json {\"schemaVersion\" 2 \"manifests\" [md]}))))
          clean-dir (str (fs/path tmp \"clean\"))
          tainted-dir (str (fs/path tmp \"tainted\"))
          gh-tok (str \"ghp_\" (apply str (repeat 28 \"a\")))
          aws-tok (str \"AKIA\" \"IOSFODNN7EXAMPLE\")
          clean-l (write-blob! clean-dir (.getBytes \"{\\\"status\\\":\\\"ok\\\"}\\n\" \"UTF-8\") \"application/json\" \"provenance.json\")
          _ (write-layout! clean-dir {\"config\" {\"Env\" [\"NODE_ENV=production\"]}} [clean-l])
          clean-rep (oci-scan/scan-oci-target (str \"oci-dir:\" clean-dir))
          taint-l (write-blob! tainted-dir (.getBytes (hjson/compact-json {\"api_token\" aws-tok}) \"UTF-8\") \"application/json\" \"pulumi-state.json\")
          _ (write-layout! tainted-dir {\"config\" {\"Env\" [(str \"GITHUB_TOKEN=\" gh-tok)]}} [taint-l])
          taint-rep (oci-scan/scan-oci-target (str \"oci-dir:\" tainted-dir))
          all-out (str (hjson/compact-json taint-rep) \"\\n\" (scan-rules/render-table taint-rep) \"\\n\" (scan-rules/render-sarif taint-rep))]
      (assert (true? (get clean-rep \"clean\")))
      (assert (false? (get taint-rep \"clean\")))
      (assert (pos? (get taint-rep \"blocking_count\")))
      (assert (not (str/includes? all-out gh-tok)))
      (assert (not (str/includes? all-out aws-tok))))
    (println \"  ok    @cycle-033\")
    (finally (fs/delete-tree tmp))))

(println \"oci-supply-chain plugin OK (4/4)\")
"
