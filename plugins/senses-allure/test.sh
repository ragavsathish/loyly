#!/usr/bin/env bash
set -euo pipefail
DIR="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$DIR/../.." && pwd)"
cd "$DIR"
bb -e "
(require '[babashka.fs :as fs]
         '[clojure.string :as str]
         '[loyly.measure-allure :as measure]
         '[loyly.measure.exec :as mexec]
         '[senses-allure.spec-test :as st])
;; @cycle-022
(let [tmp (str (fs/create-temp-dir {:prefix \"loyly-m22-\"}))]
  (try
    (let [res (measure/write-result! tmp
                {:name \"probe\" :lifecycle \"pre-production\" :technique \"acceptance\"
                 :tool \"Playwright\" :status \"passed\" :message \"ok\"
                 :start 1000 :stop 1100
                 :labels [{\"name\" \"feature\" \"value\" \"Test\"}]
                 :parameters [{\"name\" \"url\" \"value\" \"http://localhost\"}]
                 :attachment-payloads [{:name \"summary\" :body {:ok true}}]})]
      (assert (string? (get res \"uuid\")))
      (assert (every? #(true? (get % \"excluded\")) (get res \"parameters\"))))
    (println \"  ok    @cycle-022\")
    (finally (fs/delete-tree tmp))))
;; @cycle-031-tmpfs
(let [args (mexec/readonly-docker-args {:image \"kipina:cycle-20\" :tmpfs-dirs [\"/data\"]})]
  (assert (some #{\"--read-only\"} args))
  (assert (some #{\"/tmp:rw,exec,mode=1777,size=256m\"} args))
  (assert (some #{\"/data:rw,mode=1777,size=64m\"} args))
  (assert (try (mexec/readonly-docker-args {:image \"x\" :tmpfs-dirs [\"../escape\"]}) false (catch Exception _ true)))
  (println \"  ok    @cycle-031-tmpfs\"))
;; @cycle-034, 035, 036, 038
(st/check-cycle-034 \"$REPO\")
(println \"  ok    @cycle-034\")
(st/check-cycle-035 \"$REPO\")
(println \"  ok    @cycle-035\")
(st/check-cycle-036 \"$REPO\")
(println \"  ok    @cycle-036\")
(st/check-cycle-038 \"$REPO\")
(println \"  ok    @cycle-038\")
;; @loyly-cycle-005
(let [dockerfile (slurp \"$REPO/harness/project/loyly/Dockerfile.senses\")
      builder-md (slurp \"$REPO/harness/instructions/builder-instruction.md\")
      grader-md (slurp \"$REPO/harness/instructions/grader-instruction-product.md\")
      otel-mjs (slurp \"$DIR/panel-otel-instrumentation.mjs\")]
  (assert (boolean (re-find #\"FROM\\s+node@sha256:[0-9a-f]{64}\" dockerfile)))
  (assert (str/includes? dockerfile \"PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH=/usr/bin/chromium-browser\"))
  (assert (str/includes? dockerfile \"LOYLY_LIBFAKETIME=/usr/local/lib/libfaketime.so.1\"))
  (assert (and (str/includes? builder-md \"affordances.yaml\") (str/includes? builder-md \"tokens.json\")))
  (assert (str/includes? grader-md \"FAKETIME_TIMESTAMP_FILE\"))
  (assert (and (str/includes? otel-mjs \"bookings\") (str/includes? otel-mjs \"standing-slots\")))
  (println \"  ok    @loyly-cycle-005\"))
(println \"senses-allure plugin OK (7/7)\")
"
