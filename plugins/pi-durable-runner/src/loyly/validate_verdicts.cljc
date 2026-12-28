(ns loyly.validate-verdicts
  "PoC port of harness/pi-durable/validate-verdicts.ts"
  (:require [loyly.evidence.validate-verdicts :as core]
            [loyly.hjson :as hjson]
            [loyly.platform :as plat]))

(defn validate-verdicts
  "Validate grader room verdicts + surprises (optionally applying a project blind-handoff fn)."
  ([room] (validate-verdicts room nil))
  ([room {:keys [blind-handoff-fn]}]
   (let [checklist (hjson/read-json (plat/read-text (plat/path room "checklist.json")))
         verdicts (hjson/read-json (plat/read-text (plat/path room "work" "verdicts.json")))
         surprises (hjson/read-json (plat/read-text (plat/path room "work" "surprises.json")))
         judged (core/validate-verdict-data checklist verdicts surprises)]
     (when blind-handoff-fn
       (blind-handoff-fn room judged))
     (doseq [surprise (:surprises judged)]
       (when-not (plat/regular-file? (plat/path room (get surprise "evidence_file")))
         (throw (ex-info "invalid surprise evidence" {:file (get surprise "evidence_file")}))))
     judged)))
