#!/usr/bin/env bash
set -euo pipefail
DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$DIR"
bb -e '
(require (quote [loyly.project.loyly :as loyly])
         (quote [loyly.blind-agent :as ba]))
(assert (= "loyly" loyly/PROJECT_ID) "PROJECT_ID")
(assert (= "01-011" loyly/BLIND_ITEM_ID) "BLIND_ITEM_ID")
(assert (true? (loyly/requires-blind-handoff "loyly" [{"id" "01-011"}])) "requires blind handoff")
(assert (false? (loyly/requires-blind-handoff "awp-v2" [{"id" "01-011"}])) "non-loyly ignores 01-011")
(let [parsed (loyly/parse-blind-agent-answer
              "REQUEST: pukuhuone 9 | Thursday | 17:00"
              "Refused: pukuhuone 9 is free on Thursday at 17:00.")]
  (assert (map? parsed) "blind answer parser returns map"))
(println "project/loyly OK (organism kit decoupled from core)")
'
