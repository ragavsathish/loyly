#!/usr/bin/env bash
set -euo pipefail
DIR="$(cd "$(dirname "$0")" && pwd)"
bb -e "
(require '[babashka.fs :as fs]
         '[babashka.process :as p]
         '[cheshire.core :as json]
         '[clojure.string :as str])
(let [tmp (str (fs/create-temp-dir {:prefix \"loyly-dc-\"}))]
  (try
    (let [src (fs/path tmp \"compiled\")
          out (str (fs/path tmp \"cut-out\"))
          aout (str (fs/path tmp \"allure-out\"))]
      (fs/create-dirs (fs/path src \"diagrams\"))
      (spit (str (fs/path src \"openapi.json\")) (json/generate-string {\"openapi\" \"3.0.0\" \"info\" {\"title\" \"Test\"} \"paths\" {\"/health\" {\"get\" {}}}}))
      (spit (str (fs/path src \"diagrams\" \"er.mmd\")) \"erDiagram\n  A ||--o{ B : has\n\")
      (spit (str (fs/path src \"otel-traces.json\")) (json/generate-string [{\"name\" \"GET /health\"}]))
      (spit (str (fs/path src \"oracle-traces.jsonl\")) (str (json/generate-string {\"event\" \"ok\"}) \"\\n\"))
      (spit (str (fs/path src \"manifest.json\")) (json/generate-string {\"schema\" \"loyly.design-cut.v1\" \"cycle\" \"16\"}))
      (let [res (p/shell {:out :string :err :string :continue true}
                         \"bb\" \"$DIR/export-design-cut.bb\" \"--from-dir\" (str src) \"--out\" out \"--allure-out\" aout)]
        (when-not (zero? (:exit res))
          (throw (ex-info (str \"export-design-cut failed: \" (:err res)) res)))
        (doseq [d [(fs/path out \"grader-oracle\" \"allure-results\") (fs/path aout)]]
          (let [rfiles (filter #(str/ends-with? (fs/file-name %) \"-result.json\") (fs/list-dir d))]
            (assert (= 3 (count rfiles)) (str \"expected 3 results in \" d))
            (doseq [rf rfiles]
              (let [txt (slurp (str rf))]
                (assert (not (str/includes? txt (str (fs/home)))) \"zero host home path leaks\")))))))
    (println \"  ok    @cycle-037\")
    (println \"design-compiler plugin OK (1/1)\")
    (finally (fs/delete-tree tmp))))
"
