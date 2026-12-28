(ns loyly.spec-check.cycle-ops
  "Executable Gherkin checks for @cycle-016 .. @cycle-019 (replay, bound Allure, sandboxes)."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [loyly.hjson :as hjson]
            [loyly.render-allure :as render-allure]
            [loyly.replay-export :as replay-export]
            [loyly.sandbox :as sandbox]
            [loyly.spec-check.support :as s]))

(defn check-cycle-016 [_repo]
  (s/with-temp-dir
    (fn [tmp]
      (let [[d1 d2 d3] (mapv #(str (fs/path tmp %)) ["run-fixture" "run-live" "run-refusal"])
            _ (doseq [d [d1 d2 d3]] (fs/create-dirs d))
            r1 (replay-export/export-run d1 [{"seq" 1 "stage" "build" "outcome" "completed" "fixture" true "path" (str d1 "/work")}])
            r2 (replay-export/export-run d2 [{"seq" 1 "stage" "build" "outcome" "completed" "model" "m/1" "path" (str d2 "/work")}])
            r3 (replay-export/export-run d3 [{"seq" 1 "stage" "cut" "outcome" "refused"}])]
        (s/assert-all!
         [[(= "fixture evidence" (get r1 "provenance")) "fixture provenance"]
          [(= "live path" (get r2 "provenance")) "live provenance"]
          [(= "pre-agent refusal" (get r3 "provenance")) "pre-agent refusal provenance"]
          [(= "<scratch>/work" (get (first (get r1 "rows")) "path")) "scratch sanitized"]
          [(not (str/includes? (slurp (str (fs/path d1 "audit.v1.jsonl"))) d1)) "audit.v1.jsonl contains no host scratch path"]
          [(fs/regular-file? (fs/path d1 "evidence.v1.json")) "evidence.v1.json written"]])))))

(defn check-cycle-017 [repo]
  (s/with-temp-dir
    (fn [tmp]
      (let [scratch (str (fs/path tmp "scored"))]
        (s/write-file! (fs/path scratch "fenced-room" "impl" "app.txt") "mutated-candidate\n")
        (s/write-file! (fs/path scratch "grading-room" ".grading-room.json") (hjson/compact-json {"blindReview" false}))
        (s/write-file! (fs/path scratch "score-input.json")
                       (hjson/compact-json {"schema" "loyly.score-input.v1" "candidate_sha256" (s/hex 64 "0")}))
        (s/assert-throws!
         #(render-allure/render-scored-allure scratch {:pi-durable (str (fs/path repo "harness" "schemas")) :audit-rows []})
         #"candidate differs" "drifted candidate refuses Allure render")
        (s/assert! (not (fs/exists? (fs/path scratch "allure-report" "loyly-report-manifest.json")))
                   "no report manifest written on refusal")))))

(defn check-cycle-018 [repo]
  (s/with-temp-dir
    (fn [tmp]
      (let [room (str (fs/path tmp "room"))
            work-dir (str (fs/path room "work"))
            _ (doseq [d [(fs/path room "plan") (fs/path room "impl") work-dir]] (fs/create-dirs d))
            docker-cmd (sandbox/build-command (sandbox/room-spec :grader {:backend "docker" :room room :work work-dir
                                                                          :image "node:22-alpine" :cmd ["node" "grade.mjs"]}))
            blind-cmd (sandbox/build-command (sandbox/room-spec :blind {:backend "docker" :packet room
                                                                        :image "node:22-alpine" :cmd ["node" "blind.mjs"]}))
            limited-cmd (sandbox/build-command (sandbox/room-spec :builder {:backend "docker" :room room :image "node:22-alpine"
                                                                            :memory "512M" :cpus 1 :user "1000:1000" :cmd ["node" "-v"]}))
            vm-cmd (sandbox/build-command {:backend "vm" :room room :repo repo :readonly-inputs? true :cmd ["serve" "--token" "abc"]})
            host-res (sandbox/exec! {:backend "host" :room room :mounts [{:host room :guest "/workspace" :readonly? false}] :cmd ["echo" "ok"]}
                                    {:exec-fn (fn [plan] {:exit 0 :out (str/join " " (:cmd plan)) :err ""})})]
        (s/assert-all!
         [[(some #{"--cap-drop"} (:cmd docker-cmd)) "docker drops capabilities"]
          [(some #{"none"} (:cmd docker-cmd)) "docker defaults to --network none"]
          [(some #{"--user"} (:cmd docker-cmd)) "docker maps host uid:gid for non-root bind mounts"]
          [(not (some #{"--cpus" "--memory"} (:cmd docker-cmd))) "docker omits --cpus/--memory unless explicitly set"]
          [(some #(str/ends-with? % ":/workspace/impl:ro") (:cmd docker-cmd)) "docker grader impl mounted :ro"]
          [(some #(str/ends-with? % ":/workspace:ro") (:cmd blind-cmd)) "docker blind packet mounted :ro"]
          [(some #{"--memory"} (:cmd limited-cmd)) "docker includes --memory when specified"]
          [(some #{"--cpus"} (:cmd limited-cmd)) "docker includes --cpus when specified"]
          [(some #{"1000:1000"} (:cmd limited-cmd)) "docker honors explicit --user"]
          [(= "1" (get-in vm-cmd [:env "LOYLY_ROOM_READONLY_INPUTS"])) "vm propagates readonly inputs"]
          [(= "16G" (get-in vm-cmd [:env "LOYLY_VM_MEMORY"])) "vm defaults memory to 16G"]
          [(= "10" (get-in vm-cmd [:env "LOYLY_VM_CPUS"])) "vm defaults cpus to 10"]
          [(= 0 (:exit host-res)) "host sandbox runs cleanly"]])
        (s/assert-throws! #(sandbox/validate-spec {:backend "docker" :image "alpine"
                                                   :mounts [{:host room :guest "/workspace/../etc"}] :cmd ["true"]})
                          #"without '\.\.'" "guest mount traversal refused")))))

(defn check-cycle-019 [_repo]
  (s/with-temp-dir
    (fn [tmp]
      (let [proj-repo (str (fs/path tmp "repo"))
            compose-file (s/write-file! (fs/path proj-repo "harness" "project" "demo" "compose.yml")
                                        "services:\n  app:\n    image: node:22-alpine\n")
            [room work worker out] (mapv #(str (fs/path tmp %)) ["room" "work" "worker" "out"])
            _ (doseq [d [(fs/path room "plan") (fs/path room "impl") work worker out]] (fs/create-dirs d))
            build-plan (sandbox/build-command {"phase" "build" "project" "demo" "repo" proj-repo "room" room "cmd" ["node" "-v"]})
            grade-plan (sandbox/build-command {"phase" "grade" "compose" compose-file "service" "grader" "room" room "work" work "cmd" ["node" "grade.mjs"]})
            panel-plan (sandbox/build-command {"phase" "panel" "compose" compose-file "candidate" room "worker" worker "out" out "cmd" ["node" "probe.mjs"]})]
        (s/assert-all!
         [[(= compose-file (sandbox/project-compose-path proj-repo "demo")) "project compose follows harness/project/<project>/compose.yml convention"]
          [(= "compose" (:mode build-plan)) "build uses compose mode"]
          [(= "app" (:service build-plan)) "default compose service is app"]
          [(= "grader" (:service grade-plan)) "explicit service override honored"]
          [(= "app" (:service panel-plan)) "panel defaults to app service"]
          [(true? (get-in grade-plan [:override "networks" "default" "internal"])) "default network forced internal: true"]
          [(= ["ALL"] (get-in grade-plan [:override "services" "grader" "cap_drop"])) "target service drops all capabilities"]
          [(true? (get-in grade-plan [:override "services" "grader" "init"])) "target service enables init"]
          [(some #(str/ends-with? % ":/workspace/impl:ro") (get-in grade-plan [:override "services" "grader" "volumes"])) "grade mounts impl :ro"]
          [(some #(str/ends-with? % ":/candidate:ro") (get-in panel-plan [:override "services" "app" "volumes"])) "panel mounts candidate :ro"]
          [(= "app" (:service (sandbox/validate-compose-config {"services" {"app" {"image" "node:22-alpine"} "kv" {"image" "node:22-alpine"}}})))
           "safe app + sidecar config accepted"]])
        (s/assert-throws-all!
         (mapv (fn [[cfg pat msg]] [#(sandbox/validate-compose-config cfg) pat msg])
               [[{"services" {"web" {"image" "alpine"}}} #"service 'app' not found" "missing conventional app service refused"]
                [{"services" {"app" {"image" "alpine" "privileged" true}}} #"privileged" "privileged refused"]
                [{"services" {"app" {"image" "alpine" "network_mode" "host"}}} #"network_mode" "host networking refused"]
                [{"services" {"app" {"image" "alpine" "cap_add" ["SYS_ADMIN"]}}} #"cap_add" "cap_add refused"]
                [{"services" {"app" {"image" "alpine" "ports" [{"published" "8080"}]}}} #"ports" "host ports refused"]
                [{"services" {"app" {"build" {"context" "."}}}} #"not 'build'" "compose build refused"]
                [{"services" {"app" {"image" "alpine" "volumes" [{"type" "bind" "source" "/etc" "target" "/x"}]}}} #"host bind mounts" "host bind mounts refused"]
                [{"services" {"app" {"image" "alpine"}} "networks" {"custom" {}}} #"only the default network" "non-default network refused"]]))))))
