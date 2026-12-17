#!/usr/bin/env bb
;; Executable 10-scenario publication gate for plugins/docs-site/docs/spec.feature
;; Enforces @docs-site-001 through @docs-site-010 (greenfield multi-page bundle).
(ns docs-site.gate
  (:require [babashka.fs :as fs]
            [babashka.process :as proc]
            [cheshire.core :as json]
            [clojure.string :as str])
  (:import [java.net URLDecoder]
           [java.security MessageDigest]))

(defn- parse-args [argv]
  (loop [xs (vec argv) opts {}]
    (if (empty? xs)
      opts
      (case (first xs)
        "--repo" (recur (nnext xs) (assoc opts :repo (second xs)))
        (throw (ex-info (str "Unknown option: " (first xs)) {:arg (first xs)}))))))

(defn- sha256-file [path]
  (let [md (MessageDigest/getInstance "SHA-256")]
    (.update md (fs/read-all-bytes path))
    (apply str (map #(format "%02x" (bit-and % 0xff)) (.digest md)))))

(defn- run-cmd [cmd opts]
  (proc/shell (merge {:out :string :err :string :continue true} opts)
              (str/join " " (map #(str "'" (str/replace (str %) "'" "'\\''") "'") cmd))))

(defn- run-generator [repo out-dir]
  (let [gen (str (fs/path repo "plugins/docs-site/impl/generate.clj"))]
    (if-not (fs/regular-file? gen)
      {:exit 127 :out "" :err (str "missing generator: " gen)}
      (run-cmd ["bb" gen "--repo" (str repo) "--out" (str out-dir)] {:dir (str repo)}))))

(defn- count-feature-scenarios [feature-path]
  (count (re-seq #"(?m)^\s*Scenario(?: Outline)?:" (slurp (str feature-path)))))

(defn- count-cycle-scenarios [repo]
  (+ (count-feature-scenarios (fs/path repo "harness/specs/cycle.spec.feature"))
     (count-feature-scenarios (fs/path repo "harness/project/loyly/cycle.spec.feature"))))

(defn- load-plugins [repo]
  (->> (fs/glob (fs/path repo "plugins") "*/plugin.json")
       (sort-by str)
       (mapv #(json/parse-string (slurp (str %)) true))))

(defn- token-hex-set [tokens-path]
  (let [doc (json/parse-string (slurp (str tokens-path)) true)]
    (->> (vals (:color doc))
         (keep #(some-> (get-in % [:$value :hex]) str/lower-case))
         set)))

(defn- all-site-html [out-dir]
  (str/join "\n"
            (for [p ["index.html" "adopt.html" "architecture.html" "plugins.html" "method.html"]]
              (slurp (str (fs/path out-dir p))))))

(defn- check-local-links [bundle-dir]
  (let [htmls (->> (fs/glob bundle-dir "**.html") (sort-by str))]
    (vec
     (for [hf htmls
           :let [txt (slurp (str hf))
                 parent (fs/parent hf)]
           [_ _ raw-val] (re-seq #"(href|src)=\"([^\"]+)\"" txt)
           :when (not (some #(str/starts-with? raw-val %)
                            ["http://" "https://" "#" "mailto:" "data:" "${"]))
           :let [clean (-> raw-val (str/split #"[#?]" 2) first)
                 decoded (URLDecoder/decode clean "UTF-8")
                 target (fs/normalize (fs/path parent decoded))]
           :when (and (not (str/blank? clean)) (not (fs/exists? target)))]
       {:page (str (fs/relativize bundle-dir hf)) :ref raw-val}))))

(defn- check-001 [repo]
  (let [cli (str (fs/path repo "bin/loyly-clj"))
        aff (str (fs/path repo "plugins/docs-site/docs/affordances.yaml"))
        res (run-cmd [cli "affordances" "check" aff] {:dir (str repo)})]
    (when-not (zero? (:exit res))
      (throw (ex-info "affordances check failed" {:exit (:exit res) :out (:out res) :err (:err res)})))
    (let [parsed (json/parse-string (:out res) true)]
      (when-not (and (:ok parsed) (empty? (:errors parsed)))
        (throw (ex-info "affordances check reported errors" {:result parsed})))
      (str "ok (" (get-in parsed [:counts :actions]) " actions, "
           (get-in parsed [:counts :screens]) " screens, 0 errors)"))))

(defn- check-002 [out1]
  (doseq [req ["index.html" "adopt.html" "architecture.html" "plugins.html" "method.html"
               ".nojekyll" "assets/site.css" "assets/site.js" "build-manifest.json"]]
    (when-not (fs/regular-file? (fs/path out1 req))
      (throw (ex-info (str "missing required greenfield file: " req) {:file req}))))
  (doseq [legacy ["spec-v2.html" "eval" "replay"]]
    (when (fs/exists? (fs/path out1 legacy))
      (throw (ex-info (str "unexpected legacy artifact present: " legacy) {:legacy legacy}))))
  "5 greenfield pages + assets + .nojekyll present, 0 legacy files")

(defn- check-003 [repo out1]
  (let [html (slurp (str (fs/path out1 "plugins.html")))
        plugins (load-plugins repo)]
    (doseq [{:keys [id summary]} plugins]
      (when-not (str/includes? html (str "data-plugin-id=\"" id "\""))
        (throw (ex-info (str "plugins.html missing card for " id) {:id id})))
      (when-not (str/includes? html summary)
        (throw (ex-info (str "plugins.html missing manifest summary for " id) {:id id}))))
    (let [rendered (set (map second (re-seq #"data-plugin-id=\"([^\"]+)\"" html)))
          expected (set (map :id plugins))]
      (when-not (= rendered expected)
        (throw (ex-info "rendered plugin IDs diverge from manifests" {:rendered rendered :expected expected}))))
    (str (count plugins) "/" (count plugins) " plugin manifests rendered with 0 invented entries")))

(defn- check-004 [repo out1]
  (let [expected-core (count-cycle-scenarios repo)
        expected-legacy (count-feature-scenarios (fs/path repo "harness/spec.feature"))
        expected-sha (str/trim (:out (run-cmd ["git" "rev-parse" "--short" "HEAD"] {:dir (str repo)})))
        plugins-html (slurp (str (fs/path out1 "plugins.html")))
        manifest (json/parse-string (slurp (str (fs/path out1 "build-manifest.json"))) true)]
    (when-not (str/includes? plugins-html (str expected-core))
      (throw (ex-info "plugins.html missing core scenario count" {:expected expected-core})))
    (when-not (= expected-core (get-in manifest [:provenance :core_scenario_count]))
      (throw (ex-info "manifest core_scenario_count mismatch" {:expected expected-core})))
    (when-not (= expected-legacy (get-in manifest [:provenance :legacy_oracle_scenario_count]))
      (throw (ex-info "manifest legacy_oracle_scenario_count mismatch" {:expected expected-legacy})))
    (when-not (= expected-sha (get-in manifest [:provenance :git_sha]))
      (throw (ex-info "manifest git_sha mismatch" {:expected expected-sha})))
    (str "core=" expected-core ", oracle=" expected-legacy ", sha=" expected-sha)))

(defn- check-005 [repo out1]
  (let [all-html (all-site-html out1)
        method-html (slurp (str (fs/path out1 "method.html")))
        diagrams (->> (fs/list-dir (fs/path repo "docs/wow/diagrams"))
                      (filter #(re-find #"\.(jpg|png|svg)$" (fs/file-name %)))
                      (map fs/file-name)
                      sort)
        guides (->> (fs/list-dir (fs/path repo "docs"))
                    (filter #(str/ends-with? (fs/file-name %) ".html"))
                    (map fs/file-name)
                    sort)]
    (doseq [d diagrams]
      (when-not (fs/regular-file? (fs/path out1 "diagrams" d))
        (throw (ex-info (str "missing copied diagram: " d) {:diagram d})))
      (when-not (str/includes? all-html (str "diagrams/" d))
        (throw (ex-info (str "no site page references diagram: " d) {:diagram d}))))
    (doseq [g guides]
      (when-not (fs/regular-file? (fs/path out1 "guides" g))
        (throw (ex-info (str "missing copied guide: " g) {:guide g})))
      (when-not (str/includes? method-html (str "guides/" g))
        (throw (ex-info (str "method.html does not link guide: " g) {:guide g}))))
    (str (count diagrams) " diagrams & " (count guides) " guides copied and linked")))

(defn- check-006 [out1]
  (let [broken (check-local-links out1)]
    (when (seq broken)
      (throw (ex-info "broken local links detected" {:broken broken})))
    "0 broken local links across all emitted HTML pages"))

(defn- check-007 [repo out1]
  (let [tokens (token-hex-set (fs/path repo "plugins/docs-site/docs/tokens.json"))
        css (slurp (str (fs/path out1 "assets/site.css")))
        found (set (map str/lower-case (re-seq #"#[0-9a-fA-F]{3,8}\b" css)))
        illegal (remove tokens found)]
    (when (seq illegal)
      (throw (ex-info "un-tokenized hex colour literals in site.css" {:illegal (vec illegal)})))
    (when (str/includes? css "prefers-color-scheme: dark")
      (throw (ex-info "site.css must be light-first (opt-in dark toggle only, not forced prefers-color-scheme)" {})))
    (str (count found) " CSS hex colours strictly from tokens.json, light-first default")))

(defn- check-008 [out1]
  (let [idx (slurp (str (fs/path out1 "index.html")))
        arch (slurp (str (fs/path out1 "architecture.html")))
        plug (slurp (str (fs/path out1 "plugins.html")))]
    (doseq [[label content needle]
            [["index.html" idx "data-tool=\"toggleTheme\""]
             ["index.html" idx "data-tool=\"inspectDiagram\""]
             ["index.html" idx "role=\"dialog\""]
             ["architecture.html" arch "data-tool=\"switchArchitecturePlate\""]
             ["architecture.html" arch "role=\"tablist\""]
             ["architecture.html" arch "role=\"tab\""]
             ["architecture.html" arch "aria-selected="]
             ["plugins.html" plug "data-tool=\"filterPlugins\""]
             ["plugins.html" plug "aria-pressed="]]]
      (when-not (str/includes? content needle)
        (throw (ex-info (str label " missing affordance/ARIA marker: " needle) {:file label :needle needle}))))
    "all 4 data-tool bindings and ARIA roles verified across screens"))

(defn- check-009 [out1 out2]
  (let [m1 (slurp (str (fs/path out1 "build-manifest.json")))
        m2 (slurp (str (fs/path out2 "build-manifest.json")))]
    (when-not (= m1 m2)
      (throw (ex-info "build-manifest.json differs across identical runs" {})))
    (let [files (:files (json/parse-string m1 true))]
      (doseq [{:keys [path sha256]} files]
        (let [h1 (sha256-file (fs/path out1 path))
              h2 (sha256-file (fs/path out2 path))]
          (when-not (= sha256 h1 h2)
            (throw (ex-info (str "SHA-256 mismatch for " path) {:path path})))))
      (str (count files) " emitted files byte-for-byte identical across 2 runs"))))

(defn- check-010 [repo tmp]
  (let [broken-repo (fs/path tmp "broken-repo")
        broken-out (fs/path tmp "broken-out")]
    (fs/create-dirs (fs/path broken-repo "plugins/docs-site"))
    (fs/copy-tree (fs/path repo "plugins/docs-site") (fs/path broken-repo "plugins/docs-site") {:replace-existing true})
    (let [res (run-generator broken-repo broken-out)]
      (when (= 127 (:exit res))
        (throw (ex-info "generator missing (exit 127)" {})))
      (when (zero? (:exit res))
        (throw (ex-info "generator succeeded despite missing sources" {})))
      (when-not (str/includes? (str (:err res) (:out res)) "harness/spec.feature")
        (throw (ex-info "diagnostic did not name missing harness/spec.feature" {:err (:err res)})))
      (when (fs/exists? (fs/path broken-out "index.html"))
        (throw (ex-info "partial index.html written despite failure" {})))
      (str "exited " (:exit res) " naming missing source with no partial index.html"))))

(defn -main [& argv]
  (let [{:keys [repo]} (parse-args argv)
        repo (fs/canonicalize (or repo "."))
        tmp (fs/create-temp-dir {:prefix "loyly-docs-site-gate-"})
        out1 (fs/path tmp "out-1")
        out2 (fs/path tmp "out-2")]
    (try
      (let [results (atom [])
            run-step (fn [tag title f]
                       (try
                         (let [detail (f)]
                           (println (format "  ok   %s  %s — %s" tag title detail))
                           (swap! results conj {:tag tag :ok true}))
                         (catch Throwable t
                           (println (format "  FAIL %s  %s — %s" tag title (.getMessage t)))
                           (swap! results conj {:tag tag :ok false}))))]
        (run-step "@docs-site-001" "Affordance contract & DTCG tokens valid" #(check-001 repo))
        (let [g1 (run-generator repo out1)
              g2 (run-generator repo out2)
              req! (fn []
                     (when-not (zero? (:exit g1))
                       (throw (ex-info (str "generator failed: " (str/trim (:err g1))) {})))
                     (when-not (zero? (:exit g2))
                       (throw (ex-info (str "generator run 2 failed: " (str/trim (:err g2))) {}))))]
          (run-step "@docs-site-002" "5 greenfield pages emitted with 0 legacy files" #(do (req!) (check-002 out1)))
          (run-step "@docs-site-003" "Plugin catalog derived from plugin.json manifests" #(do (req!) (check-003 repo out1)))
          (run-step "@docs-site-004" "Core & oracle scenario counts + git SHA derived" #(do (req!) (check-004 repo out1)))
          (run-step "@docs-site-005" "Diagrams & standalone guides copied and linked" #(do (req!) (check-005 repo out1)))
          (run-step "@docs-site-006" "Zero broken local links across all pages" #(do (req!) (check-006 out1)))
          (run-step "@docs-site-007" "Light-first CSS uses only tokens.json colours" #(do (req!) (check-007 repo out1)))
          (run-step "@docs-site-008" "WebMCP data-tool & ARIA roles conform" #(do (req!) (check-008 out1)))
          (run-step "@docs-site-009" "Deterministic & idempotent SHA-256 digests" #(do (req!) (check-009 out1 out2)))
          (run-step "@docs-site-010" "Missing required source fails loudly, no partial output" #(check-010 repo tmp)))
        (let [passed (count (filter :ok @results))
              total (count @results)]
          (println (format "\ndocs-site gate: %d/%d passed" passed total))
          (System/exit (if (= passed total) 0 1))))
      (finally
        (fs/delete-tree tmp)))))

(apply -main *command-line-args*)
