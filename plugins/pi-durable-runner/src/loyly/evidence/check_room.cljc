(ns loyly.evidence.check-room
  "PoC port of harness/evidence-core/check-room-evidence.ts."
  (:require [clojure.string :as str]
            [loyly.evidence.validate-identity :as ident]
            [loyly.evidence.validate-result :as evid]
            [loyly.evidence.validate-schema :as schema]
            [loyly.evidence.validate-verdicts :as vv]
            [loyly.hjson :as hjson]
            [loyly.platform :as plat]))

(defn- check!
  ([ok? msg] (check! ok? msg {}))
  ([ok? msg data] (when-not ok? (throw (ex-info msg data)))))

(defn- label [result name]
  (some (fn [entry]
          (when (= name (get entry "name"))
            (get entry "value")))
        (get result "labels")))

(defn- verify-selected-identity! [{:keys [raw item selected-item files project blind?]}]
  (when (get selected-item "source")
    (check! (and (string? (get selected-item "name"))
                 (string? (get selected-item "rule")))
            (str "checklist item " item " needs name and rule"))
    (let [{:keys [plan-dir slice-key]} (ident/parse-plan-source (get selected-item "source"))
          feature (ident/feature-title-from-spec
                   (plat/read-text (plat/path (get files "room") "plan" plan-dir "spec.feature")))]
      (ident/assert-allure-identity
       raw
       {"itemId" item
        "name" (get selected-item "name")
        "rule" (get selected-item "rule")
        "feature" feature
        "fullName" (ident/allure-full-name
                    {:project project :slice-key slice-key :item-id item :blind blind?})}))))

(defn- verify-attachments! [dir raw]
  (doseq [att (or (get raw "attachments") [])
          :let [src (get att "source")]]
    (check! (and (= (plat/file-name src) src)
                 (plat/regular-file? (plat/path dir src)))
            (str "missing or unsafe attachment " src))))

(defn- read-room-result
  [{:keys [dir name files selected project validate-schema blind?]}]
  (let [raw (hjson/read-json (plat/read-text (plat/path dir name)))]
    (validate-schema raw name)
    (let [item (ident/stamped-item-id raw)
          selected-item (first (filter #(= item (get % "id")) (get selected "items")))]
      (check! (some? selected-item) (str "unselected Allure item " item) {:item item})
      (verify-selected-identity! {:raw raw :item item :selected-item selected-item
                                  :files files :project project :blind? blind?})
      (evid/validate-result-evidence raw item)
      (verify-attachments! dir raw)
      {:row raw :item item})))

(defn- record-raw-result [ctx {:keys [observed raw-count]} [dir name]]
  (let [{:keys [row item]} (read-room-result (assoc ctx :dir dir :name name :blind? false))]
    (check! (not (contains? observed item)) (str "duplicate raw Allure item " item))
    (check! (= (label row "tool") (get (:seals ctx) "graderTool"))
            (str "raw Allure tool differs from sealed grader for " item))
    {:observed (assoc observed item (get row "status"))
     :raw-count (inc raw-count)}))

(defn- collect-raw [{:keys [files selected] :as ctx}]
  (let [entries (for [dir (get files "rawAllureDirs")
                      name (->> (map plat/file-name (plat/list-dir dir))
                                (filter #(str/ends-with? % "-result.json")))]
                  [dir name])
        result (reduce #(record-raw-result ctx %1 %2) {:observed {} :raw-count 0} entries)]
    (check! (= (:raw-count result) (count (get selected "items")))
            "raw Allure coverage differs from checklist")
    result))

(defn- list-blind-results [blind-dir]
  (if (and blind-dir (plat/directory? blind-dir))
    (->> (map plat/file-name (plat/list-dir blind-dir))
         (filterv #(str/ends-with? % "-result.json")))
    []))

(defn- blind-result-valid? [{:keys [handoff item observed row seals]}]
  (and (some? handoff)
       (= item handoff)
       (= (get observed item) "skipped")
       (= (label row "tool") (get seals "blindTool"))
       (contains? #{"passed" "failed"} (get row "status"))))

(defn- resolve-blind
  [{:keys [files seals observed blind-selected?] :as ctx}]
  (let [handoff (get seals "handoffItem")
        blind-dir (get files "blindAllureDir")
        blind-results (list-blind-results blind-dir)]
    (check! (not (and blind-selected? handoff (not= (get observed handoff) "skipped")))
            (str handoff " must remain pending for the blind reviewer"))
    (check! (<= (count blind-results) 1) "multiple blind Allure results")
    (check! (or (not blind-selected?) (= 1 (count blind-results)))
            "blind handoff needs exactly one blind Allure result")
    (if-let [name (first blind-results)]
      (let [{:keys [row item]} (read-room-result (assoc ctx :dir blind-dir :name name :blind? true))]
        (check! (blind-result-valid? {:handoff handoff :item item :observed observed :row row :seals seals})
                "blind Allure result does not resolve the pending handoff")
        {:blind-results blind-results :blind-status (get row "status")})
      {:blind-results [] :blind-status nil})))

(defn- verdict-matches-status? [v status]
  (and (some? status)
       (contains? #{"passed" "failed"} status)
       (= (get v "verdict") (if (= status "passed") "pass" "fail"))))

(defn- assert-verdicts-match [judged observed blind-status]
  (doseq [v (:verdicts judged)
          :let [raw (get observed (get v "id"))
                status (if (= raw "skipped") blind-status raw)]]
    (check! (verdict-matches-status? v status)
            (str "filed verdict differs from independent Allure evidence: " (get v "id")))))

(defn- verify-surprises-exist! [files judged]
  (doseq [s (:surprises judged)
          :let [f (plat/path (get files "room") (get s "evidence_file"))]]
    (check! (plat/regular-file? f)
            (str "missing surprise evidence: " (get s "evidence_file")))))

(defn check-room-evidence
  "Validate grading-room evidence files against sealed grader/blind tools."
  [files seals]
  (let [project (or (get seals "project") "loyly")
        checklist (hjson/read-json (plat/read-text (get files "checklist")))
        verdicts (hjson/read-json (plat/read-text (get files "verdicts")))
        surprises (hjson/read-json (plat/read-text (get files "surprises")))
        judged (vv/validate-verdict-data checklist verdicts surprises)
        handoff (get seals "handoffItem")
        blind-selected? (boolean (and handoff (some #(= handoff (get % "id")) (get checklist "items"))))
        ctx {:files files :seals seals :selected checklist :project project
             :validate-schema (schema/compile-allure-schema nil)}]
    (check! (vv/selected-checklist? checklist) "invalid selected checklist")
    (verify-surprises-exist! files judged)
    (let [{:keys [observed raw-count]} (collect-raw ctx)
          {:keys [blind-results blind-status]}
          (resolve-blind (assoc ctx :observed observed :blind-selected? blind-selected?))]
      (assert-verdicts-match judged observed blind-status)
      {"items" (count (get checklist "items"))
       "passed" (:pass judged)
       "rawAllureResults" raw-count
       "blindAllureResults" (count blind-results)
       "assessments" (if (seq blind-results) ["blind-review"] [])})))
