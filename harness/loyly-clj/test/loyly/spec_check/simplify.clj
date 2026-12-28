(ns loyly.spec-check.simplify
  "Executable Gherkin checks for Slice 05 (@simplify-001..005):
   minimal pure-Babashka core, plain-file plugins, orthogonal Pi extensions,
   relocated core contracts, and standalone verification."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [loyly.contracts :as contracts]
            [loyly.spec-check.support :as s]))

(defn- core-src-files [repo]
  (->> (fs/glob (fs/path repo "harness" "loyly-clj" "src") "**")
       (filter fs/regular-file?)
       (map str)
       sort))

(defn check-simplify-001 [repo]
  (let [files (core-src-files repo)
        cli-sh (slurp (str (fs/path repo "harness" "loyly-clj" "bin" "loyly-clj")) :encoding "UTF-8")
        cljs-files (filter #(str/ends-with? % ".cljs") files)
        cljc-files (filter #(str/ends-with? % ".cljc") files)
        bad-requires (for [f files
                           :let [txt (slurp f :encoding "UTF-8")]
                           :when (or (str/includes? txt "loyly.project.")
                                     (str/includes? txt "loyly.node.")
                                     (str/includes? txt "loyly.posterior")
                                     (str/includes? txt "loyly.cycle-oci")
                                     (str/includes? txt "loyly.measure"))]
                       f)]
    (s/assert-all!
     [[(empty? cljs-files) (str "zero .cljs files in core: " (pr-str cljs-files))]
      [(empty? cljc-files) (str "zero .cljc files in core: " (pr-str cljc-files))]
      [(empty? bad-requires) (str "zero plugin/organism/node requires in core: " (pr-str bad-requires))]
      [(not (fs/exists? (fs/path repo "harness" "loyly-clj" "package.json"))) "zero package.json in core"]
      [(not (fs/exists? (fs/path repo "harness" "loyly-clj" "nbb.edn"))) "zero nbb.edn in core"]
      [(not (str/includes? cli-sh "nbb")) "bin/loyly-clj has zero nbb calls"]
      [(not (str/includes? cli-sh "plugin.json")) "bin/loyly-clj has zero in-core plugin dispatcher"]])))

(defn check-simplify-002 [repo]
  (let [core-files (core-src-files repo)
        core-text (str/join "\n" (map #(slurp % :encoding "UTF-8") core-files))]
    (s/assert-all!
     [[(not (str/includes? core-text "plugins/")) "core has zero hardcoded plugins/ paths"]
      [(not (str/includes? core-text "loyly.project.loyly")) "core has zero loyly.project.loyly refs"]])))

(defn check-simplify-003 [repo]
  (let [sandbox-dir (fs/path repo "plugins" "pi-sandbox")
        ch-dir (fs/path repo "plugins" "codescene-health")]
    (s/assert-all!
     [[(not (fs/exists? (fs/path repo "harness" "pi-durable"))) "harness/pi-durable removed from core"]
      [(not (fs/exists? (fs/path repo "harness" "loyly-clj" "src" "loyly" "builder_host.cljc"))) "builder_host deleted"]
      [(or (not (fs/directory? sandbox-dir))
           (and (fs/regular-file? (fs/path sandbox-dir "pi-docker-extension.ts"))
                (fs/regular-file? (fs/path sandbox-dir "docker-ops.ts"))
                (not (str/includes? (slurp (str (fs/path sandbox-dir "pi-docker-extension.ts"))) "squint-cljs"))))
       "pi-docker-extension.ts is plain TS with zero Squint double-layer"]
      [(or (not (fs/directory? ch-dir))
           (and (fs/regular-file? (fs/path ch-dir "codescene-tool.ts"))
                (not (str/includes? (slurp (str (fs/path ch-dir "codescene-tool.ts"))) "@earendil-works/pi-durable"))))
       "codescene-tool.ts is decoupled from pi-durable"]])))

(defn check-simplify-004 [repo]
  (s/assert-all!
   [[(fs/regular-file? (contracts/schema-file "live-run.schema.json" {:repo repo})) "live-run schema in harness/schemas/"]
    [(fs/regular-file? (contracts/schema-file "allure-lifecycle-result.schema.json" {:repo repo})) "allure schema in harness/schemas/"]
    [(fs/regular-file? (contracts/instruction-file "builder-instruction.md" {:repo repo})) "builder-instruction in harness/instructions/"]
    [(fs/regular-file? (contracts/instruction-file "booking-core.panel.json" {:repo repo})) "panel plan in harness/instructions/"]
    [(not (fs/exists? (fs/path repo "harness" "pi-durable"))) "harness/pi-durable absent"]]))

(defn check-simplify-005 [repo]
  (s/assert-all!
   [[(fs/regular-file? (fs/path repo "harness" "specs" "cycle.spec.feature")) "core cycle.spec.feature present"]
    [(fs/regular-file? (fs/path repo "harness" "specs" "05-harness-simplification" "spec.feature")) "slice 05 spec.feature present"]
    [(fs/regular-file? (fs/path repo "harness" "loyly-clj" "scripts" "analyze.clj")) "static analyzer present"]]))
