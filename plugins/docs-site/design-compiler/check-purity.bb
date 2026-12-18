#!/usr/bin/env bb
(ns loyly.docs-site.ash-oracle.purity
  (:require [babashka.fs :as fs]
            [cheshire.core :as json]
            [clojure.string :as str]))

(def ^:private forbidden-patterns
  [{:id :ash-postgres  :re #"AshPostgres"}
   {:id :ash-phoenix   :re #"AshPhoenix"}
   {:id :ash-graphql   :re #"AshGraphql"}
   {:id :ash-oban      :re #"AshOban"}
   {:id :ecto-module   :re #"\bEcto\.(Query|Repo)\b"}
   {:id :phoenix       :re #"\bPhoenix\."}
   {:id :http-server   :re #"\b(Plug\.Router|Bandit|Plug\.Cowboy)\b"}
   {:id :inline-change :re #"change\s+fn\b"}
   {:id :inline-val    :re #"validate\s+fn\b"}])

(defn- script-dir []
  (fs/parent (fs/absolutize *file*)))

(defn- allium-files []
  [(str (fs/path (fs/parent (script-dir)) "docs" "allium" "docs-site.allium"))])

(defn- ash-lib-dir [args]
  (let [idx (.indexOf (vec args) "--ash-dir")]
    (if (and (>= idx 0) (< (inc idx) (count args)))
      (str (fs/path (nth args (inc idx)) "lib"))
      (str (fs/path (script-dir) "ash" "lib")))))

(defn- pascal->snake [s]
  (-> s
      (str/replace #"([a-z0-9])([A-Z])" "$1_$2")
      str/lower-case))

(defn- parse-allium-spec [path]
  (when-not (fs/exists? path)
    (throw (ex-info (str "Allium spec file not found: " path) {:path path})))
  (let [text (slurp path)
        entities (->> (re-seq #"(?m)^entity\s+([A-Z][A-Za-z0-9_]*)\s*\{" text)
                      (map second)
                      (remove #(str/starts-with? % "Derived")))
        rules (->> (re-seq #"(?m)^rule\s+([A-Z][A-Za-z0-9_]*)\s*\{" text)
                   (map second))]
    {:entities entities :rules rules}))

(defn- check-file-purity [path]
  (let [text (slurp (str path))
        hits (for [{:keys [id re]} forbidden-patterns
                   :when (re-find re text)]
               {:file (str path) :violation (name id)})
        ets-err (when (and (re-find #"(?m)use\s+Ash\.Resource(?:\s*,|\s*$)" text)
                           (not (re-find #"data_layer:\s*Ash\.DataLayer\.Ets" text)))
                  [{:file (str path) :violation "non-ets-data-layer"}])]
    (concat hits ets-err)))

(defn- collect-elixir-corpus [lib-dir]
  (let [files (->> (fs/glob lib-dir "**/*.ex")
                   (map str)
                   sort
                   vec)]
    {:files files
     :corpus (str/join "\n" (map slurp files))}))

(defn- check-allium-parity [corpus specs]
  (let [entities (mapcat :entities specs)
        rules (mapcat :rules specs)
        missing-entities (remove #(re-find (re-pattern (str "defmodule\\s+[A-Za-z0-9_.]+\\." % "\\b")) corpus)
                                 entities)
        missing-rules (remove #(re-find (re-pattern (str ":" (pascal->snake %) "\\b")) corpus)
                              rules)]
    {:checked-entities (vec entities)
     :checked-rules (vec rules)
     :missing-entities (vec missing-entities)
     :missing-rules (vec missing-rules)}))

(defn -main [& args]
  (let [lib-dir (ash-lib-dir args)
        _ (when-not (fs/exists? lib-dir)
            (binding [*out* *err*]
              (println (str "Ash implementation directory not found: " lib-dir
                            " (Ash impl is packaged inside the Cycle OCI image under /design-compiler/ash; pass --ash-dir <dir>).")))
            (System/exit 1))
        {:keys [files corpus]} (collect-elixir-corpus lib-dir)
        violations (vec (mapcat check-file-purity files))
        specs (map parse-allium-spec (allium-files))
        parity (check-allium-parity corpus specs)
        ok? (and (empty? violations)
                 (seq (:checked-entities parity))
                 (seq (:checked-rules parity))
                 (empty? (:missing-entities parity))
                 (empty? (:missing-rules parity)))]
    (println (json/generate-string
              (assoc parity
                     :ok ok?
                     :elixir-files (count files)
                     :purity-violations violations)
              {:pretty true}))
    (System/exit (if ok? 0 1))))

(when (= *file* (System/getProperty "babashka.file"))
  (apply -main *command-line-args*))
