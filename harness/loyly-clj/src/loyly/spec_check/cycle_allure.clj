(ns loyly.spec-check.cycle-allure
  "Executable Gherkin checks for @cycle-034..037 (Allure-first confidence & gap
   reporting, cross-cycle history replay, static-site live viewer redirects,
   and Design Compiler Allure-native attachment emission)."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]
            [loyly.evidence.validate-schema :as schema]
            [loyly.hjson :as hjson]
            [loyly.inline-viewers :as viewers]
            [loyly.measure-history :as hist]
            [loyly.pidurable-viz :as pidurable]
            [loyly.spec-check.support :as s])
  (:import [java.io ByteArrayOutputStream]
           [java.util Base64]
           [java.util.zip Inflater]))

(def ^:private CDN-RE #"(?:<script[^>]+src|<link[^>]+href)\s*=\s*['\"]https?://")

(defn- assert-zero-cdn! [html label]
  (s/assert-all!
   [[(string? html) (str label " returns HTML string")]
    [(str/includes? html "<!doctype html>") (str label " is complete HTML document")]
    [(nil? (re-find CDN-RE html)) (str label " has zero external CDN script/link fetches")]]))

(defn- eval-allure-config-probe [repo]
  (let [pi-dir (str (fs/path repo "harness" "pi-durable"))
        script (str "import cfg from './allurerc.mjs'; "
                    "import GapPlugin from './loyly-gap-plugin.mjs'; "
                    "const envNames = Object.values(cfg.environments || {}).map(e => e.name); "
                    "const chartTypes = (cfg.plugins?.awesome?.options?.charts || []).map(c => c.type); "
                    "const catIds = (cfg.categories || []).map(c => c.id); "
                    "const files = {}; "
                    "const gp = new GapPlugin({ name: 'Löyly Gaps & Cycle Diff' }); "
                    "const ledger = ["
                    "  { cycle: '15', stack: 'Elixir 1.18 + Ash 3', specPassed: 45, specTotal: 45, panelPassed: 4, panelTotal: 4, "
                    "    codeHealthPassed: false, codeHealthBelow: 1, codeHealthSummary: '30/45 (min 8.54)', "
                    "    codeHealthFiles: [{ path: 'lib/a.ex', score: 8.54 }], blockers: [{ pillar: 'Code Health', title: 'below floor', detail: '1 file' }], "
                    "    coverageGaps: [], closedGaps: [], items: [{ historyId: 'loyly.booking-core.01-001', name: 's1', status: 'passed' }] },"
                    "  { cycle: '16', stack: 'Elixir 1.18 + Ash 3', specPassed: 45, specTotal: 45, panelPassed: 3, panelTotal: 4, "
                    "    codeHealthPassed: true, codeHealthBelow: 0, codeHealthSummary: '56/56 (min 10.00)', ociPushed: false, "
                    "    codeHealthFiles: [{ path: 'lib/a.ex', score: 10.0 }], "
                    "    blockers: [{ pillar: 'Specialist Panel', title: 'Mobile overflow', detail: '4/42 loads' }], "
                    "    coverageGaps: [{ area: 'Supply Chain', title: 'OCI not pushed', detail: 'pushed: false' }], "
                    "    closedGaps: [{ area: 'Code Health', title: 'Recovered 10.00' }], "
                    "    items: [{ historyId: 'loyly.booking-core.01-001', name: 's1', status: 'passed' }] }"
                    "]; "
                    "gp.overrideLedger = ledger; "
                    "const ctx = { reportName: 'Cycle 16', reportFiles: { addFile: async (k, b) => { files[k] = b.toString('utf8'); return k; } } }; "
                    "const store = { testsStatistic: async () => ({ total: 54, passed: 52, failed: 1, skipped: 1 }) }; "
                    "await gp.done(ctx, store); "
                    "const info = await gp.info(ctx, store); "
                    "console.log(JSON.stringify({ layout: cfg.plugins?.awesome?.options?.layout, "
                    "  hasGapsPlugin: Boolean(cfg.plugins?.loylyGaps), envNames, chartTypes, catIds, "
                    "  checks: info.checks, status: info.status, html: files['index.html'] || '' }));")
        res (p/shell {:dir pi-dir :out :string :err :string :continue true}
                     "node" "--input-type=module" "-e" script)]
    (when-not (zero? (:exit res))
      (throw (ex-info (str "allurerc/loyly-gap-plugin node check failed: " (:err res)) res)))
    (hjson/read-json (:out res))))

(defn check-cycle-034 [repo]
  (let [out (eval-allure-config-probe repo)
        env-names (get out "envNames")
        charts (set (get out "chartTypes"))
        cats (set (get out "catIds"))
        checks (get out "checks")
        html (get out "html")]
    (s/assert-all!
     [[(= "split" (get out "layout")) "awesome uses split layout"]
      [(true? (get out "hasGapsPlugin")) "loylyGaps plugin registered in allurerc"]
      [(>= (count env-names) 5) "at least 5 pillar environments configured"]
      [(every? #(not (str/includes? % "/")) env-names) "environment names contain no path-like slashes"]
      [(every? charts ["currentStatus" "statusDynamics" "statusTransitions" "testingPyramid" "problemsDistribution"])
       "native Allure 3 confidence & gap charts enabled"]
      [(some cats ["blocker-panel-ui" "panel-probe-failure"]) "panel blocker category configured"]
      [(= 4 (count checks)) "loylyGaps info emits 4 pillar checks"]
      [(= "failed" (get out "status")) "blocker marks loylyGaps status failed"]
      [(str/includes? html "Mobile overflow") "gap plugin renders release blocker"]
      [(str/includes? html "OCI not pushed") "gap plugin renders evidence blind spot"]
      [(str/includes? html "Recovered 10.00") "gap plugin renders closed gap"]
      [(str/includes? html "lib/a.ex") "gap plugin carries per-file CodeScene data for cycle diff"]])
    (assert-zero-cdn! html "loyly-gap-plugin HTML")))

(defn- write-synthetic-replay-fixture! [tmp]
  (let [c02-dir (fs/path tmp "cycles" "02")
        c16-dir (fs/path tmp "cycles" "16")
        live16 (fs/path tmp "live-16")
        grad16 (fs/path live16 "grading-room" "work" "allure-results")
        pnl16 (fs/path live16 "panel-telemetry")]
    (fs/create-dirs c02-dir)
    (fs/create-dirs c16-dir)
    (fs/create-dirs grad16)
    (fs/create-dirs pnl16)
    (s/write-file! (fs/path c02-dir "scores.json")
                   (hjson/compact-json
                    {"items" [{"id" "01-001" "name" "Weekly schedule" "rule" "Availability"
                               "verdict" "pass" "evidence" "ok"}]}))
    (s/write-file! (fs/path c16-dir "scores.json")
                   (hjson/compact-json
                    {"items" [{"id" "01-001" "name" "Weekly schedule" "rule" "Availability"
                               "verdict" "pass" "evidence" "ok"}]
                     "surprises" []}))
    (s/write-file! (fs/path live16 "oci.json")
                   (hjson/compact-json {"image" "ghcr.io/x/loyly:cycle-16" "pushed" false "panel_outcome" "not-ready"}))
    (s/write-file! (fs/path live16 "code-health.json")
                   (hjson/compact-json {"schema" "loyly.code-health.v1" "cycle" "16" "min_score" 10
                                        "passed" true "files_checked" 1 "passed_count" 1 "min_observed" 10.0
                                        "below_floor" [] "files" [{"path" "lib/a.ex" "score" 10.0 "findings" []}]}))
    (s/write-file! (fs/path grad16 "11111111-1111-4111-8111-111111111111-result.json")
                   (hjson/compact-json
                    {"uuid" "11111111-1111-4111-8111-111111111111"
                     "name" "Weekly schedule" "fullName" "loyly.booking-core.01-001"
                     "historyId" "loyly.booking-core.01-001" "status" "passed" "stage" "finished"
                     "labels" [{"name" "feature" "value" "Booking core"}]
                     "parameters" [{"name" "candidate_sha256" "value" "abc" "excluded" true}]}))
    (s/write-file! (fs/path pnl16 "22222222-2222-4222-8222-222222222222-attachment.jsonl")
                   "{\"name\":\"POST /api/slots\",\"traceId\":\"aaa\",\"spanId\":\"bbb\",\"durationMs\":2.4,\"attributes\":{\"http.status_code\":201}}\n")
    (s/write-file! (fs/path pnl16 "33333333-3333-4333-8333-333333333333-result.json")
                   (hjson/compact-json
                    {"uuid" "33333333-3333-4333-8333-333333333333"
                     "name" "Panel OTel" "fullName" "loyly.booking-core.01-003.panel-telemetry-trace"
                     "historyId" "loyly.booking-core.01-003.panel-telemetry-trace"
                     "status" "failed" "stage" "finished"
                     "statusDetails" {"message" "Mobile overflow 4/42"}
                     "labels" [{"name" "feature" "value" "Booking core"}]
                     "parameters" [{"name" "cycle" "value" "16"}]
                     "attachments" [{"name" "otel-span-jsonl"
                                     "source" "22222222-2222-4222-8222-222222222222-attachment.jsonl"
                                     "type" "application/jsonl"}]}))
    {:cycles-dir (str (fs/path tmp "cycles"))
     :live-dirs {"16" (str live16)}
     :stage-root (str (fs/path tmp "staged"))}))

(defn check-cycle-035 [_repo]
  (s/with-temp-dir
    (fn [tmp]
      (let [{:keys [cycles-dir live-dirs stage-root]} (write-synthetic-replay-fixture! tmp)
            res (hist/stage-cycles! {:cycles ["02" "16"]
                                     :cycles-dir cycles-dir
                                     :live-dirs live-dirs
                                     :stage-root stage-root})
            ledger (get res "ledger")
            c02 (first ledger)
            c16 (second ledger)
            pnl-staged (hjson/read-json (slurp (str (fs/path stage-root "cycle-16" "33333333-3333-4333-8333-333333333333-result.json"))))
            v-opts {:public-base-url "https://ragavsathish.github.io/loyly/allure"}
            mmd-svg (viewers/mermaid->svg "erDiagram\n  \"SiteBundle\" {\n    UUID id\n  }\n  \"SiteBundle\" ||--|| \"SitePage\" : \"\"")
            flow-svg (viewers/mermaid->svg "flowchart TD\n  idle --> |deflect_reverse_patch| deflecting")
            mmd-html (viewers/render-mermaid-html [{"name" "pub.mmd" "source" "flowchart TD\n  a --> b"}] v-opts)
            ch-html (viewers/render-code-health-html {"cycle" "16" "min_score" 10 "passed" true "files_checked" 1 "passed_count" 1 "min_observed" 10.0 "files" [{"path" "lib/a.ex" "score" 10.0}]} v-opts)
            otel-html (viewers/render-otel-waterfall-html [{"name" "POST /api/slots" "traceId" "aaa" "durationMs" 2.4 "attributes" {"http.status_code" 201}}] "OTel")
            oa-html (viewers/render-openapi-html {"openapi" "3.1.0" "info" {"title" "Sauna"} "paths" {"/api/slots" {"post" {"responses" {"201" {}}}}}} v-opts)
            aff-html (viewers/render-affordances-html [{"slice" "01-booking-core" "screen_count" 1 "action_count" 2 "yaml" "screens: []"}] v-opts)
            tok-html (viewers/render-tokens-html {"color" {"primary" {"$value" {"hex" "#C94C18"}}}} v-opts)]
        (s/assert-all!
         [[(= 2 (count ledger)) "both cycles staged into ledger"]
          [(= 1 (get c02 "specPassed")) "pre-Allure cycle 02 synthesized 1 passing spec"]
          [(= 1 (get c16 "specPassed")) "cycle 16 specPassed isolated from panel failure"]
          [(= 0 (get c16 "panelPassed")) "cycle 16 panelPassed tracks failing panel probe separately"]
          [(= 1 (get c16 "panelTotal")) "cycle 16 panelTotal counts panel probe separately"]
          [(true? (get-in pnl-staged ["parameters" 0 "excluded"])) "non-excluded volatile probe param normalized to excluded true"]
          [(some #(= "panel" (get % "value")) (get pnl-staged "labels")) "panel layer label stamped"]
          [(some #(str/includes? (get % "title") "non-excluded") (get c16 "coverageGaps")) "raw parameter drift recorded as explicit telemetry hygiene gap"]
          [(some #(str/includes? (get % "title") "not yet pushed") (get c16 "coverageGaps")) "unpushed OCI recorded as explicit supply-chain blind spot"]
          [(some #(str/includes? (get % "detail") "Mobile overflow") (get c16 "blockers")) "failing panel recorded as release blocker"]
          [(str/includes? mmd-svg "SiteBundle") "Ash quoted erDiagram entity rendered in offline SVG"]
          [(str/includes? flow-svg "deflect_reverse_patch") "spaced Mermaid pipe label rendered in offline SVG"]
          [(str/includes? mmd-html "https://mermaid.live/edit#pako:") "Mermaid HTML links to Mermaid Live #pako: editor"]
          [(str/includes? mmd-html "https://mermaid.live/view#pako:") "Mermaid HTML links to Mermaid Live view mode"]
          [(str/includes? oa-html "https://petstore.swagger.io/?url=") "OpenAPI HTML redirects to Swagger UI with static spec URL"]
          [(str/includes? oa-html "https://editor.swagger.io/?url=") "OpenAPI HTML redirects to Swagger Editor with static spec URL"]
          [(str/includes? aff-html "https://jsoncrack.com/editor?json=") "Affordances YAML links to JSON Crack static-site redirect"]])
        (doseq [[h lbl] [[mmd-html "mermaid"] [ch-html "code-health"] [otel-html "otel"]
                         [oa-html "openapi"] [aff-html "affordances"] [tok-html "tokens"]]]
          (assert-zero-cdn! h lbl))))))

(defn- inflate-pako-url [url]
  (let [b64 (second (str/split url #"#pako:" 2))
        raw (.decode (Base64/getUrlDecoder) ^String b64)
        inf (Inflater.)
        out (ByteArrayOutputStream.)
        buf (byte-array 1024)]
    (.setInput inf raw)
    (while (not (.finished inf))
      (let [n (.inflate inf buf)]
        (when (pos? n) (.write out buf 0 n))))
    (.end inf)
    (hjson/read-json (String. (.toByteArray out) "UTF-8"))))

(defn check-cycle-036 [_repo]
  (let [src "erDiagram\n  \"SiteBundle\" {\n    UUID id\n  }\n  \"SiteBundle\" ||--|| \"SitePage\" : \"\""
        base "https://example.github.io/loyly/allure"
        v-opts {:public-base-url base}
        edit-url (viewers/mermaid-live-url src "edit")
        view-url (viewers/mermaid-live-url src "view")
        inflated (inflate-pako-url edit-url)
        mmd-html (viewers/render-mermaid-html [{"name" "pub.mmd" "source" src}] v-opts)
        oa-html (viewers/render-openapi-html {"openapi" "3.1.0" "info" {"title" "Sauna"} "paths" {"/api/slots" {"get" {"responses" {"200" {}}}}}} v-opts)
        aff-html (viewers/render-affordances-html [{"slice" "01-booking-core" "screen_count" 1 "action_count" 2 "yaml" "screens: []"}] v-opts)
        tok-html (viewers/render-tokens-html {"color" {"primary" {"$value" {"hex" "#C94C18"}}}} v-opts)
        ch-html (viewers/render-code-health-html {"cycle" "16" "min_score" 10 "passed" true "files_checked" 1 "passed_count" 1 "min_observed" 10.0 "files" [{"path" "lib/a.ex" "score" 10.0}]} v-opts)]
    (s/assert-all!
     [[(str/starts-with? edit-url "https://mermaid.live/edit#pako:") "mermaid edit URL uses #pako:"]
      [(str/starts-with? view-url "https://mermaid.live/view#pako:") "mermaid view URL uses #pako:"]
      [(= src (get inflated "code")) "inflated pako payload matches exact Mermaid source"]
      [(str/includes? oa-html "https://petstore.swagger.io/?url=https%3A%2F%2Fexample.github.io%2Floyly%2Fallure%2Fartifacts%2Fopenapi.json") "Swagger UI URL points to static artifacts/openapi.json"]
      [(str/includes? oa-html "https://editor.swagger.io/?url=https%3A%2F%2Fexample.github.io%2Floyly%2Fallure%2Fartifacts%2Fopenapi.json") "Swagger Editor URL points to static artifacts/openapi.json"]
      [(str/includes? aff-html "https://jsoncrack.com/editor?json=https%3A%2F%2Fexample.github.io%2Floyly%2Fallure%2Fartifacts%2Faffordances%2F01-booking-core-affordances.yaml") "JSON Crack URL points to static affordances YAML"]
      [(str/includes? tok-html "artifacts/tokens.json") "tokens viewer links static tokens.json"]
      [(str/includes? ch-html "artifacts/code-health.json") "code-health viewer links static code-health.json"]])
    (doseq [[h lbl] [[mmd-html "mmd"] [oa-html "oa"] [aff-html "aff"] [tok-html "tok"] [ch-html "ch"]]]
      (assert-zero-cdn! h lbl))))

(defn- write-synthetic-design-evidence! [ev-dir]
  (fs/create-dirs (fs/path ev-dir "diagrams"))
  (s/write-file! (fs/path ev-dir "openapi.json") "{\"openapi\":\"3.0.3\",\"info\":{\"title\":\"Sauna\"},\"paths\":{\"/slots\":{\"get\":{\"responses\":{\"200\":{}}}}}}\n")
  (s/write-file! (fs/path ev-dir "diagrams" "booking_er.mmd") "erDiagram\n  \"Slot\" {\n    UUID id\n  }\n")
  (s/write-file! (fs/path ev-dir "otel-traces.json") "[{\"traceId\":\"abc\",\"spanId\":\"111\",\"name\":\"GET /slots\"}]\n")
  (s/write-file! (fs/path ev-dir "oracle-traces.jsonl") "{\"case\":\"01-001\",\"verdict\":\"pass\"}\n")
  (s/write-file! (fs/path ev-dir "manifest.json") "{\"schema\":\"loyly.design-compiler.v1\",\"scenarios\":1}\n"))

(defn- verify-allure-design-dir! [dir label]
  (let [rfiles (->> (fs/list-dir dir) (filter #(str/ends-with? (fs/file-name %) "-result.json")) sort vec)
        results (mapv #(hjson/read-json (slurp (str %) :encoding "UTF-8")) rfiles)
        techs (set (mapcat #(keep (fn [l] (when (= "technique" (get l "name")) (get l "value"))) (get % "labels")) results))]
    (s/assert-all!
     [[(= 3 (count results)) (str label " contains 3 Allure 3 results")]
      [(= #{"api-spec" "formal-verification" "tracing"} techs) (str label " covers api-spec, formal-verification & tracing")]])
    (doseq [r results]
      (schema/validate-allure-lifecycle r)
      (s/assert-all! [[(nil? (re-find #"/(?:Users|home)/" (hjson/compact-json r))) (str label " has zero host path leaks")]])
      (doseq [a (get r "attachments")]
        (s/assert-all! [[(fs/regular-file? (fs/path dir (get a "source")))
                         (str label " attachment present: " (get a "source"))]])))))

(defn check-cycle-037 [repo]
  (s/with-temp-dir
    (fn [tmp]
      (let [ev-dir (fs/path tmp "evidence")
            out-dir (fs/path tmp "cut")
            allure-out (fs/path tmp "cycle-allure")
            script (str (fs/path repo "plugins" "design-compiler" "export-design-cut.bb"))]
        (write-synthetic-design-evidence! ev-dir)
        (let [res (p/shell {:dir repo :out :string :err :string :continue true}
                           "bb" script "--from-dir" (str ev-dir) "--out" (str out-dir) "--allure-out" (str allure-out))]
          (when-not (zero? (:exit res))
            (throw (ex-info (str "export-design-cut.bb failed: " (:err res)) res)))
          (verify-allure-design-dir! (fs/path out-dir "grader-oracle" "allure-results") "grader-oracle/allure-results")
          (verify-allure-design-dir! allure-out "--allure-out"))))))

(defn- seed-pidurable-fixture! [dir]
  (fs/create-dirs dir)
  (let [audit (str (fs/path dir "cycle-audit.sqlite"))
        tx (str (fs/path dir "cycle-transcripts.sqlite"))
        jsonl (hjson/compact-json {"model" "gemini-4-neon-high" "input_tokens" 4000 "cache_read_tokens" 1500
                                   "output_tokens" 250 "tool_calls" [{"name" "edit_file"}]})]
    (p/shell {:out :string :err :string} "sqlite3" audit
             "CREATE TABLE cycle_events(id INTEGER PRIMARY KEY,cycle TEXT,phase TEXT,actor TEXT,status TEXT,summary TEXT);INSERT INTO cycle_events(cycle,phase,actor,status,summary) VALUES('16','prepare','coordinator','passed','Pinned'),('16','build-gate','builder','passed','Built');")
    (p/shell {:out :string :err :string} "sqlite3" tx
             (str "CREATE TABLE transcripts(session_id TEXT,role TEXT,harness TEXT,last_event TEXT,sha256 TEXT,line_count INTEGER,byte_size INTEGER,captured_at TEXT,transcript_jsonl TEXT);"
                  "INSERT INTO transcripts VALUES('abc12345','builder','pi-durable','done','00',1,90,'2026-12-20T00:00:00Z','" (str/replace jsonl "'" "''") "');"))))

(defn check-cycle-038 [repo]
  (s/with-temp-dir
    (fn [tmp]
      (let [cdir (fs/path tmp "cycle-16")
            _ (seed-pidurable-fixture! cdir)
            trace (pidurable/extract-cycle-trace cdir "16")
            spine (pidurable/cycle-spine-mermaid trace)
            html (pidurable/render-pidurable-html trace {:public-base-url "https://example.github.io/loyly/allure"})
            roam-dir (fs/path repo "plugins" "senses-allure" "pi-roam-cycle-viewer")
            roam-test (p/shell {:dir roam-dir :out :string :err :string :continue true} "node" "--test" "test/reader.test.mjs")]
        (assert-zero-cdn! html "pidurable")
        (s/assert-all!
         [[(= 2 (count (get trace "phases"))) "extracted 2 durable phases"]
          [(= 1 (count (get trace "roles"))) "extracted 1 agent role"]
          [(= 250 (get-in trace ["totals" "output_tokens"])) "summed role output tokens"]
          [(str/includes? spine "flowchart TB") "portrait Mermaid spine generated"]
          [(str/includes? html "https://mermaid.live/edit#pako:") "HTML links Mermaid Live pako spine"]
          [(str/includes? html "https://jsoncrack.com/editor?json=") "HTML links JSON Crack static JSON"]
          [(str/includes? html "classList.add('dark')") "HTML includes dark-mode body luminance sync"]
          [(fs/regular-file? (fs/path roam-dir "plugin.json")) "Pi Roam plugin.json present"]
          [(zero? (:exit roam-test)) (str "Pi Roam plugin unit tests pass: " (:err roam-test))]])))))
