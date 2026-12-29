(ns loyly.score-receipt
  "PoC port of harness/pi-durable/score-receipt.ts"
  (:require [loyly.digest :as d]
            [loyly.hjson :as hjson]
            [loyly.platform :as plat]))

(defn- check!
  ([ok? msg] (check! ok? msg {}))
  ([ok? msg data] (when-not ok? (throw (ex-info msg data)))))

(defn score-cycle-for [scratch]
  (let [input (hjson/read-json (plat/read-text (plat/path scratch "score-input.json")))
        cycle (or (get input "score_cycle") "02")]
    (check! (some? (re-matches #"\d\d" cycle)) "bound score cycle is invalid" {:cycle cycle})
    cycle))

(defn- panel-manifest-hash [scratch]
  (let [selection (plat/path scratch "panel-vm" "selected.json")]
    (when (plat/regular-file? selection)
      (let [selected (hjson/read-json (plat/read-text selection))
            attempt (get selected "attempt")]
        (check! (and (integer? attempt) (<= 1 attempt 2))
                "invalid panel VM selection" {:attempt attempt})
        (let [manifest (plat/path scratch "panel-vm"
                                  (str "attempt-" (plat/pad-left-zero attempt 2))
                                  "manifest.json")
              digest (d/file-sha256 manifest)]
          (check! (= (get selected "manifest_sha256") digest)
                  "selected panel manifest changed")
          digest)))))

(defn bind-score-input
  [{:keys [scratch source-root instrument candidate-sha256 verdicts-file score-cycle]
    :or {score-cycle "02"}}]
  (check! (= (d/git instrument "rev-parse" "HEAD") (d/git source-root "rev-parse" "HEAD"))
          "instrument clone is from another source cut")
  (check! (some? (re-matches #"\d\d" score-cycle))
          "score cycle must be two digits" {:score-cycle score-cycle})
  (let [checklist-file (plat/path scratch "checklist.json")
        panel-sha (panel-manifest-hash scratch)
        input (cond-> (array-map
                       "schema" "loyly.score-input.v1"
                       "source_commit" (d/git source-root "rev-parse" "HEAD")
                       "candidate_sha256" candidate-sha256
                       "checklist_sha256" (d/file-sha256 checklist-file)
                       "verdicts_sha256" (d/file-sha256 verdicts-file))
                (not= score-cycle "02") (assoc "score_cycle" score-cycle)
                panel-sha (assoc "panel_manifest_sha256" panel-sha))
        text (str (hjson/compact-json input) "\n")
        receipt (plat/path scratch "score-input.json")]
    (if (plat/regular-file? receipt)
      (check! (= (plat/read-text receipt) text) "score input changed after its first attempt")
      (hjson/spit-utf8 receipt text))
    input))

(defn- score-input-matches? [{:keys [scratch instrument verdicts-file cycle input checklist-file cycle-dir]}]
  (let [instrument-checklist (plat/path cycle-dir "checklist.json")]
    (and (= (get input "schema") "loyly.score-input.v1")
         (= (d/git instrument "rev-parse" "HEAD") (get input "source_commit"))
         (= (or (get input "score_cycle") "02") cycle)
         (= (d/file-sha256 checklist-file) (get input "checklist_sha256"))
         (= (d/file-sha256 instrument-checklist) (get input "checklist_sha256"))
         (= (d/file-sha256 verdicts-file) (get input "verdicts_sha256"))
         (or (not (contains? input "panel_manifest_sha256"))
             (= (panel-manifest-hash scratch) (get input "panel_manifest_sha256"))))))

(defn- verdict-matches-item? [item v]
  (and (= (get v "id") (get item "id"))
       (contains? #{"pass" "fail"} (get v "verdict"))
       (string? (get v "evidence"))))

(defn- verdicts-cover-checklist? [items verdicts]
  (and (vector? items)
       (seq items)
       (vector? verdicts)
       (= (count verdicts) (count items))
       (every? true? (map verdict-matches-item? items verdicts))))

(defn verify-scored-cycle
  [{:keys [scratch instrument verdicts-file cycle]
    :or {cycle "02"}}]
  (let [input (hjson/read-json (plat/read-text (plat/path scratch "score-input.json")))
        checklist-file (plat/path scratch "checklist.json")
        cycle-dir (plat/path instrument "harness" "cycles" cycle)]
    (check! (score-input-matches? {:scratch scratch :instrument instrument :verdicts-file verdicts-file
                                   :cycle cycle :input input :checklist-file checklist-file :cycle-dir cycle-dir})
            "scored cycle inputs differ from the bound cut, checklist or verdicts")
    (let [items (get (hjson/read-json (plat/read-text checklist-file)) "items")
          verdicts (hjson/read-json (plat/read-text (plat/path verdicts-file)))]
      (check! (verdicts-cover-checklist? items verdicts)
              "score input does not cover the exact checklist in order")
      (let [expected (mapv (fn [item v]
                             (apply array-map
                                    (concat (mapcat identity item)
                                            ["verdict" (get v "verdict") "evidence" (get v "evidence")])))
                           items verdicts)
            score-file (plat/path cycle-dir "scores.json")
            recorded-items (get (hjson/read-json (plat/read-text score-file)) "items")]
        (check! (and (vector? recorded-items)
                     (= (hjson/compact-json recorded-items) (hjson/compact-json expected)))
                "existing legacy score differs from bound verdicts")
        (let [passes (count (filter #(= "pass" (get % "verdict")) recorded-items))]
          {:items recorded-items
           :score-sha256 (d/file-sha256 score-file)
           :score (str passes "/" (count items))})))))
