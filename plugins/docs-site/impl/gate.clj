#!/usr/bin/env bb
;; Executable specification gate for plugins/docs-site/docs/spec.feature
;; Enforces @docs-site-001 through @docs-site-010 against impl/generate.clj.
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
        "--archive-dir" (recur (nnext xs) (assoc opts :archive-dir (second xs)))
        (throw (ex-info (str "Unknown option: " (first xs)) {:arg (first xs)}))))))

(defn- sha256-file [path]
  (let [md (MessageDigest/getInstance "SHA-256")
        bytes (fs/read-all-bytes path)]
    (.update md bytes)
    (apply str (map #(format "%02x" (bit-and % 0xff)) (.digest md)))))

(defn- run-cmd [cmd opts]
  (proc/shell (merge {:out :string :err :string :continue true} opts)
              (str/join " " (map #(str "'" (str/replace (str %) "'" "'\\''") "'") cmd))))

(defn- run-generator [repo out-dir archive-dir]
  (let [gen (str (fs/path repo "plugins/docs-site/impl/generate.clj"))
        cmd (cond-> ["bb" gen "--repo" (str repo) "--out" (str out-dir)]
              archive-dir (conj "--archive-dir" (str archive-dir)))]
    (if-not (fs/regular-file? gen)
      {:exit 127 :out "" :err (str "missing generator: " gen)}
      (run-cmd cmd {:dir (str repo)}))))

(defn- count-feature-scenarios [feature-path]
  (count (re-seq #"(?m)^\s*Scenario(?: Outline)?:" (slurp (str feature-path)))))

(defn- load-plugins [repo]
  (->> (fs/glob (fs/path repo "plugins") "*/plugin.json")
       (sort-by str)
       (mapv #(json/parse-string (slurp (str %)) true))))

(defn- extract-style-blocks [html]
  (str/join "\n" (map second (re-seq #"(?s)<style[^>]*>(.*?)</style>" html))))

(defn- token-hex-set [tokens-path]
  (let [doc (json/parse-string (slurp (str tokens-path)) true)]
    (->> (vals (:color doc))
         (keep #(some-> (get-in % [:$value :hex]) str/lower-case))
         set)))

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

(defn- make-synthetic-archive [dir]
  (fs/create-dirs (fs/path dir "eval"))
  (fs/create-dirs (fs/path dir "replay"))
  (spit (str (fs/path dir ".nojekyll")) "")
  (spit (str (fs/path dir "index.html"))
        (str "<!doctype html><html lang=\"en\"><head><title>Löyly spec v2 — event model</title></head>"
             "<body><div class=\"wrap\"><nav aria-label=\"Pages\" class=\"site\">"
             "<span class=\"grp\"><span class=\"lbl\">Views</span><a href=\"#home\">Event storm</a></span>"
             "<span class=\"grp\"><span class=\"lbl\">Runs</span><a href=\"replay/cycle-25-grading.html\">Cycle 25</a></span>"
             "<span class=\"grp\"><span class=\"lbl\">Eval</span><a href=\"eval/cycle-runner.html\">Cycle runner</a></span>"
             "</nav><main><h1>Löyly spec v2 — event model</h1></main></div></body></html>"))
  (spit (str (fs/path dir "eval/cycle-runner.html"))
        "<!doctype html><html><body><a href=\"../index.html\">Home</a><h1>Cycle runner</h1></body></html>")
  (spit (str (fs/path dir "eval/loyly.html"))
        "<!doctype html><html><body><a href=\"../index.html\">Home</a><h1>Löyly eval</h1></body></html>")
  (spit (str (fs/path dir "replay/cycle-25-grading.html"))
        "<!doctype html><html><body><a href=\"../index.html\">Home</a><h1>Cycle 25 grading playback</h1></body></html>")
  (spit (str (fs/path dir "replay/loyly-run-03.html"))
        "<!doctype html><html><body><a href=\"../index.html\">Home</a><h1>Löyly run-03</h1></body></html>")
  dir)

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

(defn- check-002 [repo out1]
  (let [html (slurp (str (fs/path out1 "index.html")))
        plugins (load-plugins repo)]
    (when (empty? plugins)
      (throw (ex-info "no plugin manifests found" {})))
    (doseq [{:keys [id summary owned_paths]} plugins]
      (when-not (str/includes? html (str "data-plugin-id=\"" id "\""))
        (throw (ex-info (str "missing rendered plugin card for " id) {:id id})))
      (when-not (str/includes? html summary)
        (throw (ex-info (str "missing manifest summary for " id) {:id id})))
      (when-let [p (first owned_paths)]
        (let [dir-prefix (str "plugins/" id "/")]
          (when-not (or (str/includes? html p) (str/includes? html dir-prefix))
            (throw (ex-info (str "missing owned path for " id) {:id id :path p}))))))
    (let [rendered-ids (set (map second (re-seq #"data-plugin-id=\"([^\"]+)\"" html)))
          expected-ids (set (map :id plugins))]
      (when-not (= rendered-ids expected-ids)
        (throw (ex-info "rendered plugin IDs diverge from repo manifests"
                        {:rendered rendered-ids :expected expected-ids}))))
    (str (count plugins) "/" (count plugins) " plugin manifests rendered with 0 invented entries")))

(defn- count-cycle-scenarios [repo]
  (+ (count-feature-scenarios (fs/path repo "harness/specs/cycle.spec.feature"))
     (count-feature-scenarios (fs/path repo "harness/project/loyly/cycle.spec.feature"))))

(defn- check-003 [repo out1]
  (let [expected-count (count-cycle-scenarios repo)
        expected-legacy (count-feature-scenarios (fs/path repo "harness/spec.feature"))
        expected-sha (str/trim (:out (run-cmd ["git" "rev-parse" "--short" "HEAD"] {:dir (str repo)})))
        html (slurp (str (fs/path out1 "index.html")))
        manifest (json/parse-string (slurp (str (fs/path out1 "build-manifest.json"))) true)]
    (when-not (str/includes? html (str expected-count))
      (throw (ex-info "overview missing derived core scenario count" {:expected expected-count})))
    (when-not (= expected-count (get-in manifest [:provenance :core_scenario_count]))
      (throw (ex-info "manifest scenario count mismatch"
                      {:expected expected-count :got (get-in manifest [:provenance :core_scenario_count])})))
    (when-not (= expected-legacy (get-in manifest [:provenance :legacy_oracle_scenario_count]))
      (throw (ex-info "manifest legacy oracle scenario count mismatch"
                      {:expected expected-legacy :got (get-in manifest [:provenance :legacy_oracle_scenario_count])})))
    (when-not (= expected-sha (get-in manifest [:provenance :git_sha]))
      (throw (ex-info "manifest git_sha mismatch"
                      {:expected expected-sha :got (get-in manifest [:provenance :git_sha])})))
    (str "core_scenario_count=" expected-count ", legacy_oracle=" expected-legacy ", git_sha=" expected-sha)))

(defn- check-004 [repo out1]
  (let [html (slurp (str (fs/path out1 "index.html")))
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
      (when-not (str/includes? html (str "diagrams/" d))
        (throw (ex-info (str "overview does not reference diagram: " d) {:diagram d}))))
    (doseq [g guides]
      (when-not (fs/regular-file? (fs/path out1 "guides" g))
        (throw (ex-info (str "missing copied guide: " g) {:guide g})))
      (when-not (str/includes? html (str "guides/" g))
        (throw (ex-info (str "overview does not link guide: " g) {:guide g}))))
    (str (count diagrams) " diagrams and " (count guides) " guides copied & linked")))

(defn- check-005 [out1]
  (let [spec-v2 (fs/path out1 "spec-v2.html")]
    (when-not (fs/regular-file? spec-v2)
      (throw (ex-info "missing archived spec-v2.html" {})))
    (let [s2 (slurp (str spec-v2))]
      (when-not (str/includes? s2 "href=\"index.html\"")
        (throw (ex-info "spec-v2.html missing return link to index.html" {}))))
    (doseq [rel [".nojekyll"
                 "eval/cycle-runner.html"
                 "eval/loyly.html"
                 "replay/cycle-25-grading.html"
                 "replay/loyly-run-03.html"]]
      (when-not (fs/regular-file? (fs/path out1 rel))
        (throw (ex-info (str "missing preserved archive file: " rel) {:file rel}))))
    "spec-v2.html (+ return link), eval/, replay/, and .nojekyll preserved"))

(defn- check-006 [out1]
  (let [broken (check-local-links out1)]
    (when (seq broken)
      (throw (ex-info "broken local links detected" {:broken broken})))
    "0 broken local links or missing assets"))

(defn- check-007 [repo out1]
  (let [tokens (token-hex-set (fs/path repo "plugins/docs-site/docs/tokens.json"))
        css (extract-style-blocks (slurp (str (fs/path out1 "index.html"))))
        found (set (map str/lower-case (re-seq #"#[0-9a-fA-F]{3,8}\b" css)))
        illegal (remove tokens found)]
    (when (seq illegal)
      (throw (ex-info "un-tokenized hex colour literals in CSS" {:illegal (vec illegal)})))
    (when (empty? found)
      (throw (ex-info "no token hex colours emitted in CSS" {})))
    (str (count found) " CSS hex colours verified strictly inside tokens.json")))

(defn- check-008 [out1]
  (let [html (slurp (str (fs/path out1 "index.html")))
        required ["data-tool=\"filterCatalog\""
                  "data-tool=\"switchArchitectureView\""
                  "data-tool=\"inspectDiagram\""
                  "data-tool=\"toggleTheme\""
                  "<nav "
                  "role=\"tablist\""
                  "role=\"tab\""
                  "aria-pressed="
                  "aria-selected="
                  "role=\"dialog\""]]
    (doseq [needle required]
      (when-not (str/includes? html needle)
        (throw (ex-info (str "missing required affordance/ARIA marker: " needle) {:needle needle}))))
    "all 4 WebMCP data-tool bindings and required ARIA roles present"))

(defn- check-009 [out1 out2]
  (let [m1 (slurp (str (fs/path out1 "build-manifest.json")))
        m2 (slurp (str (fs/path out2 "build-manifest.json")))]
    (when-not (= m1 m2)
      (throw (ex-info "build-manifest.json differs across identical runs" {})))
    (let [files (:files (json/parse-string m1 true))]
      (when (empty? files)
        (throw (ex-info "build-manifest.json contains no file digests" {})))
      (doseq [{:keys [path sha256]} files]
        (let [h1 (sha256-file (fs/path out1 path))
              h2 (sha256-file (fs/path out2 path))]
          (when-not (= sha256 h1 h2)
            (throw (ex-info (str "SHA-256 mismatch for " path) {:path path :manifest sha256 :run1 h1 :run2 h2})))))
      (str (count files) " emitted files byte-for-byte identical across 2 runs"))))

(defn- check-010 [repo tmp]
  (let [broken-repo (fs/path tmp "broken-repo")
        broken-out (fs/path tmp "broken-out")]
    (fs/create-dirs (fs/path broken-repo "plugins/docs-site/docs"))
    (fs/create-dirs (fs/path broken-repo "plugins/docs-site/impl"))
    (fs/copy-tree (fs/path repo "plugins/docs-site") (fs/path broken-repo "plugins/docs-site") {:replace-existing true})
    ;; Deliberately omit harness/spec.feature and docs/wow/diagrams
    (let [res (run-generator broken-repo broken-out nil)]
      (when (= 127 (:exit res))
        (throw (ex-info "generator missing (exit 127)" {})))
      (when (zero? (:exit res))
        (throw (ex-info "generator succeeded despite missing required sources" {:out (:out res)})))
      (when-not (str/includes? (str (:err res) (:out res)) "harness/spec.feature")
        (throw (ex-info "diagnostic did not name missing harness/spec.feature" {:err (:err res)})))
      (when (fs/exists? (fs/path broken-out "index.html"))
        (throw (ex-info "partial index.html written despite failure" {})))
      (str "exited " (:exit res) " naming missing source with no partial index.html"))))

(defn -main [& argv]
  (let [{:keys [repo archive-dir]} (parse-args argv)
        repo (fs/canonicalize (or repo "."))
        tmp (fs/create-temp-dir {:prefix "loyly-docs-site-gate-"})
        out1 (fs/path tmp "out-1")
        out2 (fs/path tmp "out-2")
        arch (if archive-dir
               (fs/canonicalize archive-dir)
               (make-synthetic-archive (fs/path tmp "synthetic-archive")))]
    (try
      (let [results (atom [])
            run-step (fn [tag title f]
                       (try
                         (let [detail (f)]
                           (println (format "  ok   %s  %s — %s" tag title detail))
                           (swap! results conj {:tag tag :ok true :detail detail}))
                         (catch Throwable t
                           (println (format "  FAIL %s  %s — %s" tag title (.getMessage t)))
                           (swap! results conj {:tag tag :ok false :error (.getMessage t)}))))]
        (run-step "@docs-site-001" "Affordance contract & DTCG tokens valid" #(check-001 repo))
        ;; Generate twice for checks 002..009
        (let [g1 (run-generator repo out1 arch)
              g2 (run-generator repo out2 arch)
              require-gen (fn []
                            (when-not (zero? (:exit g1))
                              (throw (ex-info (str "generator run 1 failed (exit " (:exit g1) "): " (str/trim (:err g1))) {})))
                            (when-not (zero? (:exit g2))
                              (throw (ex-info (str "generator run 2 failed (exit " (:exit g2) "): " (str/trim (:err g2))) {}))))]
          (run-step "@docs-site-002" "Plugin catalog derived from plugin.json manifests" #(do (require-gen) (check-002 repo out1)))
          (run-step "@docs-site-003" "Core scenario count & git SHA derived from repo" #(do (require-gen) (check-003 repo out1)))
          (run-step "@docs-site-004" "Diagrams & standalone guides copied and linked" #(do (require-gen) (check-004 repo out1)))
          (run-step "@docs-site-005" "Historical archives preserved with two-way nav" #(do (require-gen) (check-005 out1)))
          (run-step "@docs-site-006" "Zero broken local links or missing assets" #(do (require-gen) (check-006 out1)))
          (run-step "@docs-site-007" "Theme CSS uses only tokens.json colours" #(do (require-gen) (check-007 repo out1)))
          (run-step "@docs-site-008" "UX affordance data-tool & ARIA roles conform" #(do (require-gen) (check-008 out1)))
          (run-step "@docs-site-009" "Deterministic & idempotent SHA-256 digests" #(do (require-gen) (check-009 out1 out2)))
          (run-step "@docs-site-010" "Missing required source fails loudly, no partial output" #(check-010 repo tmp)))
        (let [passed (count (filter :ok @results))
              total (count @results)]
          (println (format "\ndocs-site gate: %d/%d passed" passed total))
          (System/exit (if (= passed total) 0 1))))
      (finally
        (fs/delete-tree tmp)))))

(apply -main *command-line-args*)
