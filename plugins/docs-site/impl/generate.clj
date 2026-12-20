#!/usr/bin/env bb
;; Greenfield, spec-driven 7-page static documentation site generator for Löyly.
(ns docs-site.generate
  (:require [babashka.classpath :as cp]
            [babashka.fs :as fs]
            [cheshire.core :as json]
            [clojure.string :as str]))

(def ^:private impl-dir (fs/parent *file*))
(cp/add-classpath (str impl-dir))

(require '[docs-site.loader :as loader]
         '[docs-site.html :as html]
         '[docs-site.assets :as assets]
         '[docs-site.page-home :as page-home]
         '[docs-site.page-cycles :as page-cycles]
         '[docs-site.pages-editorial :as editorial])

(defn- write-manifest! [staging {:keys [git-sha core-count legacy-count plugins diagrams guides cycles]}]
  (let [files (->> (fs/glob staging "**")
                   (filter fs/regular-file?)
                   (map (fn [p] {:path (str (fs/relativize staging p))
                                 :bytes (fs/size p)
                                 :sha256 (loader/sha256-file p)}))
                   (sort-by :path)
                   vec)
        manifest {:schema "loyly.docs-site.manifest.v3"
                  :mode "greenfield-multipage"
                  :provenance {:git_sha git-sha
                               :core_scenario_count core-count
                               :legacy_oracle_scenario_count legacy-count
                               :cycle_count (count cycles)
                               :plugin_ids (mapv :id plugins)
                               :diagram_count (count diagrams)
                               :guide_count (count guides)}
                  :files files}]
    (spit (str (fs/path staging "build-manifest.json"))
          (str (json/generate-string manifest {:pretty true}) "\n"))))

(defn- write-assets! [staging {:keys [tokens cycles-json diagrams guides]}]
  (let [assets-dir (fs/path impl-dir "assets")]
    (doseq [d ["assets" "data" "diagrams" "guides"]]
      (fs/create-dirs (fs/path staging d)))
    (spit (str (fs/path staging ".nojekyll")) "")
    (spit (str (fs/path staging "assets/site.css")) (assets/build-css assets-dir tokens))
    (spit (str (fs/path staging "assets/site.js")) (assets/build-js assets-dir))
    (fs/copy (:path tokens) (fs/path staging "tokens.json") {:replace-existing true})
    (spit (str (fs/path staging "data/cycles.json")) cycles-json)
    (doseq [{:keys [file path]} diagrams]
      (fs/copy path (fs/path staging "diagrams" file) {:replace-existing true}))
    (doseq [{:keys [file path]} guides]
      (fs/copy path (fs/path staging "guides" file) {:replace-existing true}))))

(defn- write-pages! [staging {:keys [tokens] :as ctx}]
  (let [fav (html/favicon-uri (assets/tok tokens "primary") (assets/tok tokens "primary-foreground"))]
    (binding [html/*font-stylesheet* (or (:font-stylesheet tokens) html/*font-stylesheet*)
              html/*favicon-href* fav]
      (doseq [[fname content] [["index.html" (page-home/page-index ctx)]
                               ["cycles.html" (page-cycles/page-cycles ctx)]
                               ["adopt.html" (editorial/page-adopt)]
                               ["architecture.html" (editorial/page-architecture ctx)]
                               ["plugins.html" (editorial/page-plugins ctx)]
                               ["method.html" (editorial/page-method ctx)]
                               ["from-prototype.html" (editorial/page-from-prototype ctx)]]]
        (spit (str (fs/path staging fname)) content)))))

(def ^:private allure-publish-entries
  ["index.html" "artifacts.json" "quality-gate.json" "test-results.json"
   "artifacts" "awesome" "dashboard" "loylyGaps" "loylyReceipt"])

(defn- copy-allure-bundle! [staging allure-dir]
  (when (and allure-dir (fs/directory? allure-dir))
    (let [dst (fs/path staging "allure")]
      (fs/create-dirs dst)
      (doseq [entry allure-publish-entries
              :let [src (fs/path allure-dir entry)]
              :when (fs/exists? src)]
        (if (fs/directory? src)
          (fs/copy-tree src (fs/path dst entry) {:replace-existing true})
          (fs/copy src (fs/path dst entry) {:replace-existing true}))))))

(defn- emit-bundle! [repo out allure-dir]
  (let [has-allure? (boolean (and allure-dir (fs/directory? allure-dir)))
        ctx (assoc (loader/load-repo-truth (fs/canonicalize repo)) :has-allure? has-allure?)
        staging (fs/create-temp-dir {:prefix "loyly-greenfield-site-"})]
    (try
      (write-assets! staging ctx)
      (copy-allure-bundle! staging allure-dir)
      (write-pages! staging ctx)
      (write-manifest! staging ctx)
      (fs/create-dirs out)
      (fs/copy-tree staging out {:replace-existing true})
      (println (format "Generated greenfield docs-site in %s (7 pages%s, %d cycles, %d plugins, %d core scenarios, sha=%s)"
                       out (if has-allure? " + allure/" "") (count (:cycles ctx)) (:plugin-count ctx) (:core-count ctx) (:git-sha ctx)))
      (finally (fs/delete-tree staging)))))

(defn -main [& argv]
  (try
    (let [{:keys [repo out allure-dir]} (loader/parse-args argv)]
      (when (or (str/blank? repo) (str/blank? out))
        (binding [*out* *err*] (println "usage: bb generate.clj --repo <repo> --out <out-dir> [--allure-dir <dir>]"))
        (System/exit 2))
      (emit-bundle! repo out allure-dir))
    (catch Throwable t
      (binding [*out* *err*] (println "ERROR:" (.getMessage t)))
      (System/exit 1))))

(apply -main *command-line-args*)
