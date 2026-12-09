(ns loyly.node.cli
  "Unified Node ClojureScript CLI (nbb -m loyly.node.cli ...).

  Executes shared .cljc core modules directly inside Node and bridges into the
  minimal @earendil-works/pi-durable TypeScript extension when running live Pi
  durable cycles or reading Pi SQLite audit stores."
  (:require [clojure.string :as str]
            [loyly.adapters :as adapters]
            [loyly.blind-agent :as blind-agent]
            [loyly.blind-review :as blind]
            [loyly.builder-host :as bh]
            [loyly.cycle-core :as life]
            [loyly.digest :as d]
            [loyly.evidence.validate-verdicts :as contracts]
            [loyly.gen-checklist :as checklist]
            [loyly.grader-shards :as shards]
            [loyly.grading-room :as room]
            [loyly.hjson :as hjson]
            [loyly.launch-config :as launch]
            [loyly.live-contract :as live]
            [loyly.node.adapters :as node-ad]
            [loyly.node.builder-host :as node-bh]
            [loyly.node.pi-backend :as pi]
            [loyly.node.pi-worker :as pi-worker]
            [loyly.node.runtime :as rt]
            [loyly.panel-selection :as panel]
            [loyly.panel-vm :as panel-vm]
            [loyly.platform :as plat]
            [loyly.project.loyly :as loyly]
            [loyly.reassess-panel :as reassess-panel]
            [loyly.render-allure :as render-allure]
            [loyly.replay-export :as replay-export]
            [loyly.sandbox :as sandbox]
            [loyly.score :as score]
            [loyly.score-receipt :as receipt]
            [loyly.scoreboard :as board]
            [loyly.validate-verdicts :as vv]
            [loyly.worker-config :as worker]
            [promesa.core :as p]))

(defn- check! [ok? msg]
  (when-not ok? (rt/die! msg)))

(defn- parse-opts [args]
  (let [{:keys [opts] pos :args}
        (plat/parse-cli-args args {:root {:type :string}
                                   :out  {:type :string}
                                   :help {:type :boolean :short "h"}})]
    {:args (vec (remove #{"help"} pos))
     :root (:root opts)
     :out (:out opts)
     :help (boolean (or (:help opts) (some #{"help"} pos)))}))

(defn- print-help []
  (plat/err
   (str "usage:\n"
        "  loyly-clj node cycle list\n"
        "  loyly-clj node cycle pi --check|--run <live-run.json>\n"
        "  loyly-clj node adapter candidate|decide|evidence|panel <input.json>\n"
        "  loyly-clj node panel-reassess --check|--run <reassess.json>\n"
        "  loyly-clj node worker <scratch> [mode]\n"
        "  loyly-clj node builder-host <room> <instruction> <store> <request-id> <pi-settings>\n"
        "  loyly-clj node export-replay [scratch...] [--out <html-path>]\n"
        "  loyly-clj node render-allure <scored-cycle-scratch>\n"
        "  loyly-clj node blind-review prepare|probe|file <paths...>\n"
        "  loyly-clj node smoke [--root <repo>]\n")))

(defn- prepare-smoke-instrument! [instrument checklist-file]
  (doseq [d (plat/list-dir (plat/path instrument "docs" "plan"))
          :when (and (plat/directory? d) (not= (plat/file-name d) loyly/BOOKING_SLICE))]
    (plat/delete-tree d))
  (plat/delete-tree (plat/path instrument "harness" "cycles" "02"))
  (plat/create-dirs (plat/path instrument "harness" "cycles" "02"))
  (checklist/generate {:root instrument :out checklist-file})
  (plat/copy checklist-file (plat/path instrument "harness" "cycles" "02" "checklist.json"))
  (hjson/read-json (plat/read-text checklist-file)))

(defn- verify-smoke-blind-and-panel! [instrument cl]
  (let [items (get cl "items")
        sha64 (apply str (repeat 64 "c"))
        parsed (loyly/parse-blind-agent-answer
                "REQUEST: pukuhuone 9 | Thursday | 17:00"
                "pukuhuone 9 is closed Monday; try Thursday 17:00 instead.")
        pi-durable (plat/path instrument "harness" "pi-durable")
        panel-plan (hjson/read-json (plat/read-text (plat/path pi-durable loyly/DEFAULT_PANEL_PLAN)))
        panel-sel (panel/validate-panel-selection panel-plan cl)
        workers (panel-vm/specialist-workers panel-plan pi-durable)
        shards-out (shards/partition-by-rule items 2)]
    (check! (and (contracts/selected-checklist? cl)
                 (loyly/requires-blind-handoff loyly/PROJECT_ID items))
            "checklist / blind-handoff check failed in Node")
    (check! (= "pass" (:verdict parsed)) "blind answer parse failed in Node")
    (blind/validate-blind-response-shape
     (array-map "schema" loyly/BLIND_RESPONSE "packet_sha256" sha64
                "reviewer_kind" "agent" "reviewer" "node-agent"
                "had_not_read_configuration" true "saw_only_refusal" true
                "answer" "REQUEST: pukuhuone 9 | Thursday | 17:00"
                "verdict" "pass" "reason" "named from refusal" "reviewed_at" 1)
     sha64)
    (check! (and (= 3 (count workers)) (seq (:specialists panel-sel)))
            "panel selection / workers check failed in Node")
    (check! (= 2 (count shards-out)) "grader shard partition failed in Node")
    {:items items :workers workers :shards-out shards-out}))

(defn- smoke-verdicts [items]
  (mapv (fn [item]
          (if (= (get item "id") loyly/BLIND_ITEM_ID)
            (array-map "id" loyly/BLIND_ITEM_ID "verdict" "fail"
                       "evidence" (str loyly/PENDING_SUBAGENT " (node)"))
            (array-map "id" (get item "id") "verdict" "pass"
                       "evidence" (str "observed " (get item "id")))))
        items))

(defn- verify-smoke-rooms-and-score! [{:keys [repo scratch instrument checklist-file items]}]
  (let [verdicts (smoke-verdicts items)
        verdicts-file (plat/path scratch "verdicts.json")
        room-dir (plat/path scratch "grading-room")
        cand (plat/path scratch "candidate")
        schema-file (plat/path repo "harness" "pi-durable" "allure-lifecycle-result.schema.json")
        grade-out (plat/path scratch "grade-out")
        blind-pkt (plat/path scratch "blind-pkt")]
    (hjson/spit-utf8 verdicts-file (hjson/compact-json verdicts))
    (plat/create-dirs (plat/path room-dir "work"))
    (plat/copy checklist-file (plat/path room-dir "checklist.json"))
    (hjson/spit-utf8 (plat/path room-dir "work" "verdicts.json") (hjson/compact-json verdicts))
    (hjson/spit-utf8 (plat/path room-dir "work" "surprises.json") "[]")
    (hjson/spit-utf8 (plat/path room-dir loyly/BLIND_REFUSAL_FILE) "pukuhuone 9 closed Monday; try Thursday 17:00\n")
    (let [judged (vv/validate-verdicts room-dir)]
      (plat/create-dirs (plat/path cand "impl"))
      (hjson/spit-utf8 (plat/path cand "impl" "start.sh") "#!/bin/sh\necho ok\n")
      (plat/set-executable! (plat/path cand "impl" "start.sh"))
      (let [cand-sha (room/candidate-digest cand)
            checklist-sha (d/file-sha256 checklist-file)
            schema-sha (d/file-sha256 schema-file)]
        (room/prepare-grading-room {:source-room instrument :candidate-room cand :checklist-file checklist-file
                                    :schema-file schema-file :out grade-out :candidate-sha256 cand-sha
                                    :checklist-sha256 checklist-sha :schema-sha256 schema-sha})
        (room/verify-grading-room {:out grade-out :candidate-sha256 cand-sha
                                   :checklist-sha256 checklist-sha :schema-sha256 schema-sha})
        (plat/create-dirs blind-pkt)
        (hjson/spit-utf8 (plat/path blind-pkt "question.txt") "q\n")
        (hjson/spit-utf8 (plat/path blind-pkt "refusal.txt") "r\n")
        (let [blind-room-res (blind-agent/prepare-blind-agent-room
                              {:packet-dir blind-pkt :out (plat/path scratch "blind-room")})]
          (check! (= 64 (count (:room-sha256 blind-room-res))) "blind-agent room preparation failed in Node"))
        (score/score-cycle {:root instrument :cycle "02" :verdicts-path verdicts-file})
        (receipt/bind-score-input {:scratch scratch :source-root repo :instrument instrument
                                   :candidate-sha256 cand-sha :verdicts-file verdicts-file :score-cycle "02"})
        {:judged judged
         :verified (receipt/verify-scored-cycle {:scratch scratch :instrument instrument
                                                 :verdicts-file verdicts-file :cycle "02"})
         :board-out (board/report {:root instrument :cycle "02"})}))))

(defn- verify-smoke-hooks! [repo scratch]
  (let [decide-in (plat/path scratch "decide.json")
        _ (hjson/spit-utf8 decide-in (hjson/compact-json
                                      {"attempt" 1 "build" {"status" "completed"}
                                       "gate" {"status" "completed" "result" {"passed" true}}}))
        decided (adapters/dispatch "decide" decide-in)
        wcfg (worker/parse-worker-config repo scratch "repair" {})
        ci (pi-worker/build-cycle-input wcfg "smoke-1" "02" {})
        _ (hjson/spit-utf8 (plat/path scratch "audit-rows.json")
                           (hjson/compact-json [{"seq" 1 "stage" "score" "outcome" "filed"}]))
        exported (replay-export/export-run scratch [{"seq" 1 "stage" "score" "outcome" "filed"}])
        html (replay-export/render-replay-html [exported])
        life (life/create-lifecycle :blind-review? true :panel? true)
        checks [(str/includes? html "Pi durable cycle audit")
                (= 300 (bh/clamp-bash-timeout nil 300 300))
                (= 300 (bh/clamp-bash-timeout 30 300 300))
                (= 300 (bh/clamp-bash-timeout 1800 300 300))
                (= 1800 (bh/clamp-bash-timeout 30 1800 nil))
                (nil? (bh/clamp-bash-timeout nil 1800 nil))
                (str/includes? (bh/environment-text {:tools ["read" "bash"] :timeout-floor 300 :timeout-ceiling 300})
                               "5 minutes timeout")
                (every? fn? [(node-ad/make-http-fetch-fn) (node-ad/make-allure-cli-fn repo)
                             (node-ad/make-spawn-hook) pi/read-audit-rows-async
                             live/check-live-run launch/worker-environment
                             reassess-panel/check-reassessment render-allure/render-scored-allure])
                (= 2 (count (:drivers (node-ad/catalog))))
                (= "blind-review" (get ((:after-grade life) {"status" "completed"}) "phase"))
                (= "score" (get ((:after-blind-review life) true) "phase"))
                (= "panel" (get ((:after-score life) true) "phase"))
                (= "done" (get ((:after-panel life) true) "phase"))
                (= "vm" (:backend (sandbox/build-command {:backend "vm" :room scratch :cmd ["serve" "--token" "t"]})))
                (boolean (some #{"--cap-drop"}
                               (:cmd (sandbox/build-command
                                      {:backend "docker" :image "alpine"
                                       :mounts [{:host scratch :guest "/workspace" :readonly? true}]
                                       :cmd ["true"]}))))]]
    (check! (= "grade" (get-in decided ["afterGate" "phase"]))
            (str "cljc adapters/dispatch decide failed in Node: " (pr-str decided)))
    (check! (= "smoke-1" (:runId ci)) "pi-worker build-cycle-input failed in Node")
    (check! (every? true? checks) "Node hook / API verification failed")
    decided))

(defn- run-smoke!
  "End-to-end Node (.cljc + .cljs) smoke verification."
  [root]
  (let [repo (rt/resolve-repo root)
        scratch (plat/path (plat/temp-dir) (str "loyly-clj-node-" (plat/now-ms)))
        instrument (plat/path scratch "instrument")
        checklist-file (plat/path scratch "checklist.json")]
    (plat/create-dirs (plat/path scratch "harness" "cycles" "02"))
    (p/let [clone (rt/spawn-async ["git" "clone" "-q" "--depth" "1" (str "file://" repo) instrument])]
      (check! (zero? (:exit clone)) (str "git clone failed: " (:err clone)))
      (let [cl (prepare-smoke-instrument! instrument checklist-file)
            {:keys [items workers shards-out]} (verify-smoke-blind-and-panel! instrument cl)
            {:keys [judged verified board-out]}
            (verify-smoke-rooms-and-score! {:repo repo :scratch scratch :instrument instrument
                                            :checklist-file checklist-file :items items})
            decided (verify-smoke-hooks! repo scratch)]
        (p/let [audit-rows (pi/read-audit-rows-async repo scratch)]
          (check! (= 1 (count audit-rows)) "read-audit-rows-async failed")
          (plat/delete-tree scratch)
          (println (str "loyly-clj Node (.cljc + .cljs) smoke OK: "
                        (:score verified) " pass=" (:pass judged)
                        " specialists=" (count workers) " shards=" (count shards-out)
                        " decide=" (get-in decided ["afterGate" "phase"])
                        " lines=" (count (str/split-lines (:text board-out)))))
          0)))))

(defn- dispatch-cycle-cmd [more root]
  (let [[driver & rest-args] more]
    (cond
      (= driver "list") (p/do (println (hjson/compact-json (node-ad/catalog))) 0)
      (and (#{"pi" "adapter"} driver) (seq rest-args))
      (node-ad/invoke-driver! {:driver driver :action (first rest-args) :args (vec (rest rest-args)) :root root})
      :else (do (print-help) (p/resolved 2)))))

(defn- require-args! [ok? usage]
  (when-not ok? (rt/die! usage)))

(defn- dispatch-command [{:keys [cmd more repo root out]}]
  (case cmd
    "smoke" (run-smoke! root)
    "adapter" (let [[action input] more]
                (require-args! (and action input) "usage: adapter candidate|decide|evidence|panel <input.json>")
                (node-ad/invoke-adapter-cljc! {:action action :input input}))
    "worker" (let [[scratch mode] more] (pi-worker/run-worker! {:repo repo :scratch scratch :mode mode}))
    "builder-host" (node-bh/run-builder-host! {:repo repo :argv more})
    "panel-reassess" (let [[action contract] more]
                       (require-args! (and action contract) "usage: panel-reassess --check|--run <reassess.json>")
                       (pi/panel-reassess! {:repo repo :action action :contract contract}))
    "export-replay" (pi/export-replay! {:repo repo :dirs more :out out})
    "render-allure" (let [[scratch] more]
                      (require-args! scratch "usage: render-allure <scored-cycle-scratch>")
                      (pi/render-allure! {:repo repo :scratch scratch}))
    "blind-review" (let [[action & paths] more]
                     (require-args! action "usage: blind-review prepare|probe|file <paths...>")
                     (pi/blind-review-cli! {:action action :paths paths}))
    "cycle" (dispatch-cycle-cmd more root)
    (do (print-help) (p/resolved 2))))

(defn -main [& argv]
  (let [{:keys [args root out help]} (parse-opts argv)]
    (when (or help (empty? args))
      (print-help)
      (plat/exit! (if help 0 2)))
    (let [[cmd & more] args
          repo (when-not (#{"blind-review" "adapter"} cmd) (rt/resolve-repo root))]
      (-> (dispatch-command {:cmd cmd :more more :repo repo :root root :out out})
          (p/then (fn [code] (plat/exit! (or code 0))))
          (p/catch (fn [e]
                     (plat/err (str (or (ex-message e) (str e)) "\n"))
                     (plat/exit! 1)))))))
