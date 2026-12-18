#!/usr/bin/env bb
;; Read-only prototype oracle driver & lane-agnostic verifier for plugins/docs-site/
;; Implements docs/wow/from-prototype.md §§1-2.
(ns docs-site.oracle
  (:require [babashka.classpath :as cp]
            [babashka.fs :as fs]
            [cheshire.core :as json]
            [clojure.string :as str]))

(cp/add-classpath (str (fs/parent *file*)))

(require '[oracle-lib.cli :as cli]
         '[oracle-lib.evaluator :as ev])

(defn- assert-run-ok! [label res]
  (when (and res (not (zero? (:exit res))))
    (throw (ex-info (str label " failed: " (:err res)) {}))))

(defn- generate-pair! [repo out-dir o1 o2]
  (when-not out-dir
    (assert-run-ok! "generator" (cli/run-lane-generate repo o1)))
  (assert-run-ok! "generator run 2" (cli/run-lane-generate repo o2)))

(defn- write-json! [path data]
  (spit (str path) (str (json/generate-string data {:pretty true}) "\n")))

(defn- record-oracle! [repo oracle-dir observed]
  (let [sha (str/trim (:out (cli/run-cmd ["git" "rev-parse" "--short" "HEAD"] {:dir (str repo)})))
        sorted (into (sorted-map) observed)]
    (write-json! (fs/path oracle-dir "reference.json")
                 {:schema "loyly.prototype-oracle.reference.v1"
                  :prototype_commit sha
                  :normalised_keys ["git_sha" "absolute_temp_paths" "elapsed_ms"]
                  :results sorted})
    (write-json! (fs/path oracle-dir "golden.json")
                 {:schema "loyly.prototype-oracle.golden.v1" :results sorted})
    (println (format "Recorded oracle reference & golden (%d neutral cases) -> %s"
                     (count observed) (str oracle-dir)))))

(defn- print-verdict [{:keys [id verdict diffs]}]
  (println (if (= "identical" verdict)
             (format "  identical  %s" id)
             (format "  %-18s %s  %s" verdict id (pr-str diffs)))))

(defn- verify-oracle! [mode oracle-dir observed]
  (let [expected (:results (cli/read-json-if-exists (fs/path oracle-dir "golden.json")))
        verdicts (mapv #(ev/diff-case % (get expected (keyword %)) (get observed %))
                       (sort (keys observed)))
        ident (count (filter #(= "identical" (:verdict %)) verdicts))]
    (run! print-verdict verdicts)
    (println (format "\noracle %s: %d/%d identical" (name mode) ident (count verdicts)))
    (System/exit (if (= ident (count verdicts)) 0 1))))

(defn -main [& argv]
  (let [{:keys [repo mode out-dir]} (cli/parse-args argv)
        repo (fs/canonicalize (or repo "."))
        oracle-dir (fs/path repo "plugins/docs-site/oracle")
        cases-doc (cli/read-json-if-exists (fs/path oracle-dir "cases.json"))
        tmp (fs/create-temp-dir {:prefix "loyly-docs-site-oracle-"})
        o1 (if out-dir (fs/canonicalize out-dir) (fs/path tmp "run-1"))
        o2 (fs/path tmp "run-2")]
    (try
      (generate-pair! repo out-dir o1 o2)
      (let [observed (ev/evaluate-cases repo cases-doc o1 o2)]
        (if (= :record mode)
          (record-oracle! repo oracle-dir observed)
          (verify-oracle! mode oracle-dir observed)))
      (finally (fs/delete-tree tmp)))))

(apply -main *command-line-args*)
