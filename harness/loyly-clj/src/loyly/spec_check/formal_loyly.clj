(ns loyly.spec-check.formal-loyly
  "Executable Gherkin checks for @formal-001..013, @loyly-cycle-001..005, and @loyly-formal-001..003."
  (:require [babashka.fs :as fs]
            [clojure.set :as set]
            [clojure.string :as str]
            [loyly.affordances :as aff]
            [loyly.digest :as d]
            [loyly.formal.cycle :as formal-cycle]
            [loyly.formal.main :as formal-main]
            [loyly.formal.models :as models]
            [loyly.formal.props :as props]
            [loyly.formal.theory :as theory]
            [loyly.formal.trace :as trace]
            [loyly.hjson :as hjson]
            [loyly.posterior :as post]
            [loyly.project.loyly :as loyly]
            [loyly.spec-check.cycle-core :as core-checks]
            [loyly.spec-check.support :as s]))

(defn check-formal-001 [_repo]
  (let [t (theory/theory)]
    (s/assert-all! [[(= "loyly.formal-theory.v1" (:schema t)) "formal theory schema"]
                    [(seq (:sorts t)) "sorts exported"]
                    [(seq (:predicates t)) "predicates exported"]
                    [(seq (:functions t)) "functions exported"]
                    [(= (mapv #(keyword (str "I" %)) (range 1 14)) (mapv :id (:invariants t))) "invariants I1..I13 listed"]])))

(defn check-formal-002 [_repo]
  (doseq [k (keys models/Registry)]
    (s/assert! (models/valid? k (models/generate k :seed 1)) (str "generated value valid for sort " k))))

(defn check-formal-003 [_repo]
  (let [h1 (d/sha256-string "loyly-spec")]
    (s/assert-all! [[(= 64 (count h1)) "sha256 length 64"]
                    [(boolean (re-matches #"[0-9a-f]{64}" h1)) "sha256 lowercase hex"]
                    [(= h1 (d/sha256-string "loyly-spec")) "sha256 deterministic"]
                    [(not (models/valid? :sha256 "not-a-hex-digest")) "non-hex rejected"]])))

(defn check-formal-004 [_repo]
  (let [res (formal-cycle/prove-cycle!)]
    (s/assert-all! [[(= "prepare" (:q0 res)) "q0 is prepare"]
                    [(= ["done"] (:F res)) "F is {done}"]
                    [(= 8 (count (:path res))) "8 canonical phases"]
                    [(= (count formal-cycle/Q) (count (:path res))) "path length |Q|"]
                    [(= [:C1 :C2 :C3 :C4 :C5] (:invariants res)) "C1..C5 proved"]])))

(defn check-formal-005 [_repo]
  (s/assert! (formal-cycle/I-labels-subset-registry) "C5 holds"))

(defn check-formal-006 [_repo]
  (s/assert-all! [[(contains? (formal-cycle/labels "prepare") :live-run) "L(prepare) has :live-run"]
                  [(set/subset? #{:score-input :verdicts} (formal-cycle/labels "score")) "L(score) has :score-input and :verdicts"]
                  [(contains? (formal-cycle/labels "blind-review") :blind-packet) "L(blind-review) has :blind-packet"]
                  [(set/subset? #{:panel-plan :panel-report} (formal-cycle/labels "panel")) "L(panel) has :panel-plan and :panel-report"]]))

(defn check-formal-007 [repo]
  (let [by-file (into {} (map (juxt :file :sha256) (trace/pin-all-json-schemas! repo)))]
    (doseq [f ["panel-plan.schema.json" "panel-summary.schema.json"
               "live-run.schema.json" "allure-lifecycle-result.schema.json"]]
      (s/assert! (models/valid? :sha256 (get by-file f)) (str "schema pinned with sha256: " f)))))

(defn check-formal-008 [repo]
  (s/assert! (true? (:ok (trace/prove-booking-panel! repo))) "default panel plan proof ok"))

(defn check-formal-009 [repo]
  (let [report (hjson/read-json (first (str/split-lines (str/trim (with-out-str (formal-main/-main "--root" repo))))))]
    (s/assert-all! [[(= "loyly.formal-run.v1" (get report "schema")) "formal-run schema"]
                    [(true? (get report "ok")) "formal-run ok"]
                    [(= "prepare" (first (get-in report ["cycle" "path"]))) "path starts at prepare"]
                    [(= "done" (last (get-in report ["cycle" "path"]))) "path ends at done"]
                    [(= (mapv #(str "I" %) (range 1 14)) (get report "invariants")) "I1..I13 reported"]
                    [(= ["C1" "C2" "C3" "C4" "C5"] (get-in report ["cycle" "invariants"])) "C1..C5 reported"]])))

(defn check-formal-010 [repo]
  (let [cert (trace/certificate repo)]
    (s/assert! (not (str/includes? (str (get-in cert [:panel :file])) "/impl/")) "panel plan not from impl/")
    (doseq [p (:json-schema-pins cert)]
      (s/assert! (fs/regular-file? (str (fs/path repo "harness" "pi-durable" (:file p))))
                 (str "schema pin lives in controller harness/pi-durable: " (:file p))))))

(defn check-formal-011 [repo]
  (let [cert (trace/certificate repo)]
    (s/assert-all! [[(= "loyly.formal-certificate.v1" (:schema cert)) "certificate built without worker"]
                    [(true? (get-in cert [:panel :ok])) "panel ok without worker"]])))

(defn check-formal-012 [repo]
  (let [cert (trace/certificate repo)]
    (s/assert-all! [[(= 4 (count (:json-schema-pins cert))) "certificate names 4 schema pins"]
                    [(models/valid? :sha256 (get-in cert [:panel :file-sha256])) "certificate names panel sha256"]
                    [(= #{:schema :registry-digest :models :json-schema-pins :panel :digest-roundtrips :project}
                        (set (keys cert))) "certificate only reports formal pins/proofs, not a live worker run"]])))

(defn check-formal-013 [_repo]
  (let [by-name (into {} (map (juxt :name :pass?) (:results (props/run-all! :num-tests 15))))]
    (s/assert-all! [[(true? (:panel-selection-attempt by-name)) "I11 holds"]
                    [(true? (:grader-shards-bounded by-name)) "I12 holds"]
                    [(true? (:continuation-max by-name)) "I13 holds"]])))

(defn check-loyly-cycle-001 [repo]
  (s/assert! (true? (loyly/requires-blind-handoff loyly/PROJECT_ID [{"id" loyly/BLIND_ITEM_ID}]))
             "project requires blind handoff for refusal item")
  (core-checks/check-cycle-005 repo))

(defn check-loyly-cycle-002 [_repo]
  (s/assert! (true? (formal-cycle/I-blind-when-loyly)) "C4 holds for loyly path")
  (core-checks/check-cycle-006 nil))

(defn check-loyly-formal-001 [repo]
  (let [proof (trace/prove-booking-panel! repo)]
    (s/assert-all! [[(str/ends-with? (:file proof) loyly/DEFAULT_PANEL_PLAN) "booking panel file checked"]
                    [(true? (:ok proof)) "I6 holds"]])))

(defn check-loyly-formal-002 [repo]
  (let [report (hjson/read-json (first (str/split-lines (str/trim (with-out-str (formal-main/-main "--root" repo))))))]
    (s/assert-all! [[(str/ends-with? (str (get report "panel-file")) loyly/DEFAULT_PANEL_PLAN) "formal prove names booking panel plan"]
                    [(true? (get report "panel-ok")) "formal prove panel-ok"]])))

(defn check-loyly-formal-003 [_repo]
  (let [pkt (models/generate :blind-packet :seed 7)]
    (s/assert-all! [[(= loyly/BLIND_ITEM_ID (get pkt "item")) "blind packet item matches BLIND_ITEM_ID"]
                    [(models/valid? :blind-packet pkt) "blind packet valid"]])))

(defn check-loyly-cycle-003 [repo]
  (let [s1 (str (fs/path repo "docs" "plan" loyly/BOOKING_SLICE "affordances.yaml"))
        s2 (str (fs/path repo "docs" "plan" "02-slot-lifecycle" "affordances.yaml"))
        bc (str (fs/path repo "harness" "project" loyly/PROJECT_ID "bindings" "basecoat.yaml"))
        sh (str (fs/path repo "harness" "project" loyly/PROJECT_ID "bindings" "shadcn.yaml"))
        c1 (aff/load-contract s1)
        c2 (aff/load-contract s2)
        r1-bc (aff/validate-contract c1 :binding-path bc)
        r2-bc (aff/validate-contract c2 :binding-path bc)
        r2-sh (aff/validate-contract c2 :binding-path sh)
        call (aff/resolve-action-call c2 "requestStandingSlot"
                                      {"household" "12" "dressingRoom" "pukuhuone 8"
                                       "weekday" "tuesday" "start" "17:00"})]
    (s/assert-all! [[(true? (:ok r1-bc)) "Slice 01 affordances valid against Basecoat"]
                    [(true? (:ok r2-bc)) "Slice 02 composed affordances valid against Basecoat"]
                    [(true? (:ok r2-sh)) "Slice 02 composed affordances valid against shadcn"]
                    [(> (get-in r2-bc [:counts :actions]) (get-in r1-bc [:counts :actions])) "Slice 02 extends Slice 01 actions"]
                    [(= "/api/standing-slots" (:path call)) "requestStandingSlot resolves expected call"]])))

(defn check-loyly-cycle-004 [repo]
  (let [model (str (fs/path repo "harness" "project" loyly/PROJECT_ID "model.json"))
        cycles (str (fs/path repo "harness" "cycles"))
        ds (post/load-cycle-dataset {:cycles-dir cycles :model-path model})
        res (post/fit-posterior ds :seed 0 :warmup 80 :samples 160)
        comp-ids (set (map :component (:components res)))]
    (s/assert-all! [[(= "loyly.posterior.v1" (:schema res)) "Löyly posterior schema valid"]
                    [(contains? comp-ids loyly/BOOKING_SLICE) "booking-core C4 plate present"]
                    [(contains? comp-ids "02-slot-lifecycle") "slot-lifecycle C4 plate present"]
                    [(> (get-in res [:instrument :omega_mean]) 0.95) "instrument omega > 0.95"]])))

(defn check-loyly-cycle-005 [repo]
  (let [dockerfile (slurp (str (fs/path repo "harness" "project" loyly/PROJECT_ID "Dockerfile.senses")))
        builder-md (slurp (str (fs/path repo "harness" "pi-durable" "builder-instruction.md")))
        grader-md (slurp (str (fs/path repo "harness" "pi-durable" "grader-instruction-product.md")))
        otel-cljs (slurp (str (fs/path repo "harness" "pi-durable" "cljs" "panel-otel-instrumentation.cljs")))]
    (s/assert-all! [[(boolean (re-find #"FROM\s+node@sha256:[0-9a-f]{64}" dockerfile)) "Dockerfile.senses pins node by sha256 digest"]
                    [(str/includes? dockerfile "PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH=/usr/bin/chromium-browser") "Dockerfile.senses sets PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH"]
                    [(str/includes? dockerfile "LOYLY_LIBFAKETIME=/usr/local/lib/libfaketime.so.1") "Dockerfile.senses sets LOYLY_LIBFAKETIME"]
                    [(and (str/includes? builder-md "affordances.yaml") (str/includes? builder-md "tokens.json")) "builder-instruction.md wires affordances.yaml and tokens.json"]
                    [(str/includes? grader-md "FAKETIME_TIMESTAMP_FILE") "grader-instruction-product.md documents userspace FAKETIME_TIMESTAMP_FILE"]
                    [(and (str/includes? otel-cljs "bookings") (str/includes? otel-cljs "standing-slots")) "panel-otel-instrumentation.cljs matches bookings and standing-slots"]])))
