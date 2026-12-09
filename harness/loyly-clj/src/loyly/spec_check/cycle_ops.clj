(ns loyly.spec-check.cycle-ops
  "Executable Gherkin checks for @cycle-016 .. @cycle-026."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [loyly.allure :as allure]
            [loyly.cycle-oci :as cycle-oci]
            [loyly.digest :as d]
            [loyly.formal.models :as models]
            [loyly.hjson :as hjson]
            [loyly.measure-allure :as measure]
            [loyly.project.loyly :as loyly]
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
         #(render-allure/render-scored-allure scratch {:pi-durable (str (fs/path repo "harness" "pi-durable")) :audit-rows []})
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

(defn check-cycle-020 [repo]
  (let [hex64 (s/hex 64 "b")
        df (cycle-oci/render-dockerfile (s/oci-base-spec (s/hex 40 "a") hex64))]
    (s/assert-all!
     [[(str/includes? df (str "FROM node@sha256:" hex64)) "digest-pinned base image"]
      [(str/includes? df "COPY --chown=node:node app/ /app/") "/app copied non-root"]
      [(str/includes? df "COPY --chown=node:node cycle/ /cycle/") "/cycle copied non-root"]
      [(str/includes? df "USER node") "non-root USER enforced"]
      [(str/includes? df (str "io.loyly.candidate-sha256=\"" hex64 "\"")) "candidate digest labeled"]
      [(str/includes? df (str "io.loyly.scores-sha256=\"" hex64 "\"")) "scores digest labeled"]])
    (when (fs/regular-file? (fs/path repo "harness" "cycles" "02" "oci.json"))
      (let [verified (cycle-oci/verify-filed-receipt repo "02")]
        (s/assert-all! [[(= "02" (get verified "cycle")) "filed cycle 02 oci.json verified"]
                        [(= "11/11" (get verified "score")) "filed cycle 02 score matches"]])))))

(defn- check-oci-provenance-layers! [tmp base-spec hex64 valid-receipt]
  (let [fake-repo (str (fs/path tmp "repo"))
        cl (s/write-file! (fs/path fake-repo "harness" "cycles" "02" "checklist.json") "{\"items\":[]}\n")
        _ (s/write-file! (fs/path fake-repo "harness" "cycles" "02" "scores.json") "{\"items\":[]}\n")
        _ (s/write-file! (fs/path fake-repo "harness" "cycles" "02" "oci.json")
                         (hjson/compact-json (assoc valid-receipt "checklist_sha256" (d/file-sha256 cl)
                                                    "scores_sha256" (s/hex 64 "0"))))
        staged (str (fs/path tmp "staged-cycle"))
        layout (str (fs/path tmp "oci-prov-layout"))
        good-db (s/write-file! (fs/path tmp "cycle-audit.sqlite") "SQLite format 3\u0000loyly-audit-fixture-bytes")
        good-sess-db (s/write-file! (fs/path tmp "session-lineage.sqlite") "SQLite format 3\u0000loyly-session-fixture-bytes")
        bad-hdr (s/write-file! (fs/path tmp "not-sqlite.bin") "plain text not a sqlite header at all")
        leaked-db (s/write-file! (fs/path tmp "leaked.sqlite") "SQLite format 3\u0000token=ghp_0123456789abcdefghijklmno")
        prov-base (assoc (dissoc base-spec :base-image :user :port :source-url)
                         :layout-dir layout :panel-outcome "ready-for-review"
                         :subject-digest (str "sha256:" hex64) :subject-size 251807810
                         :cycle-sqlite good-db :session-sqlite good-sess-db)]
    (s/assert-throws! #(cycle-oci/verify-filed-receipt fake-repo "02") #"scores_sha256 differs" "drifted scores_sha256 refused")
    (s/write-file! (fs/path staged "checklist.json") "{\"items\":[]}\n")
    (s/write-file! (fs/path staged "scores.json") "{\"items\":[]}\n")
    (fs/create-dirs (fs/path staged "allure-results"))
    (s/assert! (some? (:scores-sha256 (cycle-oci/validate-cycle-dir staged))) "raw allure-results/ staged /cycle accepted")
    (fs/create-dirs (fs/path staged "allure-report"))
    (s/assert-throws-all!
     [[#(cycle-oci/validate-cycle-dir staged) #"derived 'allure-report/' must not be packaged" "derived allure-report/ refused"]
      [#(cycle-oci/write-provenance-layout! (assoc prov-base :cycle-sqlite bad-hdr)) #"SQLite format 3 header" "non-SQLite file refused in provenance layout"]
      [#(cycle-oci/write-provenance-layout! (assoc prov-base :session-sqlite leaked-db)) #"secret pattern" "SQLite blob containing credential pattern refused"]])
    (let [attached (cycle-oci/write-provenance-layout! prov-base)
          verified (cycle-oci/verify-provenance-layout layout {:require-sessions? true})]
      (s/assert-all! [[(= true (get verified "ok")) "OCI 1.1 provenance layout verifies cleanly"]
                      [(= true (get verified "has_session_lineage")) "3-layer provenance reports has_session_lineage true"]
                      [(= (get attached "provenance_manifest_digest") (get verified "provenance_manifest_digest")) "manifest digest matches between write and verify"]
                      [(= (get attached "pi_audit_sqlite_sha256") (get verified "pi_audit_sqlite_sha256")) "SQLite audit blob digest matches"]])
      (spit (str (fs/path layout "blobs" "sha256" (get attached "pi_audit_sqlite_sha256"))) "SQLite format 3\u0000TAMPERED" :encoding "UTF-8")
      (s/assert-throws! #(cycle-oci/verify-provenance-layout layout) #"blob digest mismatch" "tampered SQLite blob in OCI layout refused"))
    (let [layout-2layer (str (fs/path tmp "oci-layout-2layer"))
          _ (cycle-oci/write-provenance-layout! (assoc (dissoc prov-base :session-sqlite) :layout-dir layout-2layer))
          v2 (cycle-oci/verify-provenance-layout layout-2layer)]
      (s/assert! (= false (get v2 "has_session_lineage")) "2-layer provenance reports has_session_lineage false")
      (s/assert-throws! #(cycle-oci/verify-provenance-layout layout-2layer {:require-sessions? true})
                        #"missing required session-lineage\.sqlite" "--require-sessions refuses 2-layer provenance without session-lineage.sqlite"))))

(defn- check-oci-hooks-and-redaction! [tmp]
  (let [c (cycle-oci/normalize-hook-payload {"session_id" "sess-1" "agent_id" "sub-7" "agent_type" "loyly-builder"
                                             "agent_transcript_path" "/home/u/.claude/projects/p/sub-7.jsonl"
                                             "hook_event_name" "SubagentStop" "cwd" "/repo"})
        x (cycle-oci/normalize-hook-payload {"thread_id" "thr-9" "transcript_path" "/home/u/.codex/sessions/thr-9.jsonl"
                                             "hook_event_name" "Stop" "cwd" "/repo"})
        a (cycle-oci/normalize-hook-payload {"conversationId" "conv-42" "transcriptPath" "/home/u/.gemini/brain/conv-42/transcript.jsonl"
                                             "workspacePaths" ["/repo"] "event" "SubagentStop"})
        redacted (cycle-oci/redact-transcript-text "key=sk-ant-api03-abcdefghijklmno12345 path=/home/u/repo/tmp"
                                                   {:home-dir "/home/u" :repo-dir "/home/u/repo"})
        cwd-dir (str (fs/path tmp "hook-cwd"))]
    (s/assert-all!
     [[(= "claude-code" (:harness c)) "Claude Code hook harness detected"]
      [(= "loyly-builder" (:role c)) "Claude Code subagent role preserved"]
      [(= "sub-7" (:session-id c)) "Claude Code agent_id preferred for subagent"]
      [(= "codex" (:harness x)) "Codex hook harness detected"]
      [(= "thr-9" (:session-id x)) "Codex thread_id extracted"]
      [(= "antigravity" (:harness a)) "Antigravity hook harness detected"]
      [(= "conv-42" (:session-id a)) "Antigravity conversationId extracted"]
      [(= "/repo" (:cwd a)) "Antigravity workspacePaths[0] extracted"]
      [(empty? (cycle-oci/scan-secret-patterns redacted)) "redacted transcript has zero raw secrets"]
      [(str/includes? redacted "[REDACTED_SECRET]") "secret replaced with placeholder"]
      [(str/includes? redacted "<repo>/tmp") "repo host path scrubbed"]
      [(nil? (cycle-oci/resolve-active-cycle-scratch {:cwd cwd-dir :env-map {}})) "no active cycle returns nil"]])
    (s/write-file! (fs/path cwd-dir cycle-oci/ACTIVE-CYCLE-FILE) "{\"cycle\":\"04\",\"scratch\":\"/tmp/c04\"}\n")
    (s/assert! (= "/tmp/c04" (cycle-oci/resolve-active-cycle-scratch {:cwd cwd-dir :env-map {}}))
               "active cycle marker file resolves scratch")))

(defn- check-oci-infra-state-layers! [tmp hex64]
  (let [subj (str "sha256:" hex64)
        redacted-tf (cycle-oci/redact-infra-state-json
                     {"version" 4 "resources" [{"name" "db" "password" "hunter2" "api_token" "ghp_0123456789abcdefghijklmno"}]})
        allure-infra-dir (str (fs/path tmp "allure-infra"))]
    (s/assert-all!
     [[(= "[REDACTED_SECRET]" (get-in redacted-tf ["resources" 0 "password"])) "redact-infra-state-json scrubs password key"]
      [(= "[REDACTED_SECRET]" (get-in redacted-tf ["resources" 0 "api_token"])) "redact-infra-state-json scrubs api_token key"]
      [(empty? (cycle-oci/scan-secret-patterns (hjson/compact-json redacted-tf))) "redacted tfstate has zero secret patterns"]])
    (doseq [[eng fname body]
            [["pulumi" "pulumi.json" "{\"version\":3,\"deployment\":{\"resources\":[]}}\n"]
             ["terraform" "terraform.tfstate" (str (hjson/compact-json redacted-tf) "\n")]
             ["kubernetes-sqlite" "kine.sqlite" "SQLite format 3\u0000k8s-kine-state-fixture"]
             ["kubernetes-etcd" "etcd.db" "ETCD-SNAPSHOT-BYTES-v3.5"]
             ["aws-cdk" "cdk-state.json" "{\"version\":\"36.0.0\",\"Stacks\":[{\"StackName\":\"LoylyStack\"}]}\n"]]]
      (let [st-file (s/write-file! (fs/path tmp "infra-inputs" fname) body)
            ldir (str (fs/path tmp "infra-layout" eng))
            attached (cycle-oci/write-infra-state-layout!
                      {:layout-dir ldir :engine eng :stack (str "stk-" eng) :cycle "02"
                       :slice loyly/BOOKING_SLICE :subject-digest subj :subject-size 4096
                       :state-file st-file :redacted (= eng "terraform")})
            verified (cycle-oci/verify-infra-state-layout ldir)
            al-res (measure/emit-infra-state-allure! allure-infra-dir {:cycle "02" :slice loyly/BOOKING_SLICE :attached attached})]
        (s/assert-all!
         [[(= true (get verified "ok")) (str eng " OCI 1.1 infra-state layout verifies")]
          [(= (get attached "infra_state_digest") (get verified "infra_state_digest")) (str eng " state blob digest matches")]
          [(models/valid? :allure-lifecycle al-res) (str eng " Allure infra-state evidence satisfies AllureLifecycle")]
          [(fs/regular-file? (fs/path allure-infra-dir (get-in al-res ["attachments" 0 "source"])))
           (str eng " Allure canonical attachment written")]])))
    (let [leaked-tf (s/write-file! (fs/path tmp "infra-inputs" "leaked.tfstate")
                                   "{\"version\":4,\"secret\":\"ghp_0123456789abcdefghijklmno\"}\n")
          bad-k8s (s/write-file! (fs/path tmp "infra-inputs" "bad-k8s.db") "not-a-sqlite-header-bytes")
          tamper-dir (str (fs/path tmp "infra-layout" "pulumi"))
          tamper-v (cycle-oci/verify-infra-state-layout tamper-dir)]
      (s/assert-throws-all!
       [[#(cycle-oci/write-infra-state-layout! {:layout-dir (str (fs/path tmp "bad-eng")) :engine "ansible" :subject-digest subj :subject-size 1 :state-file leaked-tf})
         #"unsupported infra_engine" "unknown infra engine refused"]
        [#(cycle-oci/write-infra-state-layout! {:layout-dir (str (fs/path tmp "bad-sec")) :engine "terraform" :subject-digest subj :subject-size 1 :state-file leaked-tf})
         #"secret pattern" "unredacted secret in terraform state refused"]
        [#(cycle-oci/write-infra-state-layout! {:layout-dir (str (fs/path tmp "bad-sql")) :engine "kubernetes-sqlite" :subject-digest subj :subject-size 1 :state-file bad-k8s})
         #"SQLite format 3 header" "non-SQLite file refused for kubernetes-sqlite"]])
      (spit (str (fs/path tamper-dir "blobs" "sha256" (get tamper-v "infra_state_sha256"))) "{\"tampered\":true}\n" :encoding "UTF-8")
      (s/assert-throws! #(cycle-oci/verify-infra-state-layout tamper-dir) #"blob digest mismatch" "tampered infra-state OCI blob refused"))))

(defn check-cycle-021 [_repo]
  (let [hex40 (s/hex 40 "a") hex64 (s/hex 64 "b")
        base-spec (s/oci-base-spec hex40 hex64)
        valid-receipt {"schema" cycle-oci/SCHEMA "cycle" "02" "slice" loyly/BOOKING_SLICE
                       "image" "ghcr.io/ragavsathish/loyly:cycle-02" "image_id" (str "sha256:" hex64)
                       "source_commit" hex40 "candidate_sha256" hex64 "checklist_sha256" hex64
                       "scores_sha256" hex64 "score" "11/11" "panel_outcome" "not-ready" "pushed" false}]
    (s/assert-throws-all!
     [[#(cycle-oci/render-dockerfile (assoc base-spec :base-image "node:22-alpine")) #"digest-pinned" "unpinned base tag refused"]
      [#(cycle-oci/render-dockerfile (assoc base-spec :user "root")) #"non-root" "root user refused"]
      [#(cycle-oci/validate-receipt (assoc valid-receipt "pushed" true)) #"requires a registry image_digest" "pushed: true without image_digest refused"]])
    (s/assert! (= true (get (cycle-oci/validate-receipt (assoc valid-receipt "pushed" true "image_digest" (str "sha256:" hex64))) "pushed"))
               "pushed: true with valid image_digest accepted")
    (s/with-temp-dir
      (fn [tmp]
        (check-oci-provenance-layers! tmp base-spec hex64 valid-receipt)
        (check-oci-hooks-and-redaction! tmp)
        (check-oci-infra-state-layers! tmp hex64)))))

(defn- emit-allure-lifecycle-fixtures! [out-dir next-dir fail-dir receipt-dir]
  (doseq [[lc tech tool] [["pre-production" "service-latency" "Node.js"] ["deploy" "smoke" "docker"]
                          ["release" "promotion-analysis" "loyly-clj"] ["post-release" "audit-trail" "loyly-clj"]]]
    (let [res (measure/write-result! out-dir
                                     {:name (str "Check " lc "/" tech) :lifecycle lc :technique tech
                                      :tool tool :status "passed" :message "measured ok"
                                      :parameters [{"name" "observedMs" "value" "4.2"}]
                                      :attachment-payloads [{:name "Evidence JSON" :body {:ok true :tech tech}}]})]
      (s/assert-all!
       [[(fs/regular-file? (fs/path out-dir (str (get res "uuid") "-result.json"))) "result json written"]
        [(fs/regular-file? (fs/path out-dir (get-in res ["attachments" 0 "source"]))) "canonical uuid attachment written"]
        [(true? (get-in res ["parameters" 0 "excluded"])) "measured parameter defaults to excluded true"]
        [(models/valid? :allure-lifecycle res) "emitted result satisfies formal AllureLifecycle model"]])))
  (measure/write-result! next-dir {:name "Next latency" :lifecycle "pre-production" :technique "service-latency"
                                   :tool "Node.js" :status "passed" :message "faster"
                                   :parameters [{"name" "observedMs" "value" "2.7"}]
                                   :attachment-payloads [{:name "Evidence JSON" :body {:ok true}}]})
  (measure/write-result! fail-dir {:name "Broken smoke" :lifecycle "deploy" :technique "smoke"
                                   :tool "docker" :status "failed" :message "simulated failure"
                                   :attachment-payloads [{:name "Failure JSON" :body {:ok false}}]})
  (s/write-file! (fs/path receipt-dir "oci.json")
                 (hjson/compact-json {"cycle" "99" "candidate_sha256" (s/hex 64 "a")
                                      "provenance_manifest_digest" (str "sha256:" (s/hex 64 "b"))
                                      "infra_state_manifest_digest" (str "sha256:" (s/hex 64 "c"))})))

(defn- check-allure-lifecycle-io! [tmp repo]
  (let [out-dir (str (fs/path tmp "allure-results"))
        next-dir (str (fs/path tmp "allure-next"))
        fail-dir (str (fs/path tmp "allure-fail"))
        receipt-dir (str (fs/path tmp "receipts"))
        packed-zip (str (fs/path tmp "bundle.zip"))
        unpacked-dir (str (fs/path tmp "unpacked"))
        report-dir (str (fs/path tmp "report"))
        pi-durable (str (fs/path repo "harness" "pi-durable"))]
    (emit-allure-lifecycle-fixtures! out-dir next-dir fail-dir receipt-dir)
    (let [s1 (measure/summarize-dirs [out-dir])
          diff (measure/diff-summaries s1 (measure/summarize-dirs [next-dir]))
          packed (allure/pack-results! {:pi-durable pi-durable :results-dir out-dir :out-zip packed-zip})
          unpacked (allure/unpack-results! {:pi-durable pi-durable :archives [packed-zip] :out-dir unpacked-dir})
          rendered (allure/generate-report! {:pi-durable pi-durable :result-dirs [unpacked-dir]
                                             :out report-dir :receipt-dir receipt-dir})
          receipt-doc (hjson/read-json (slurp (:receipt-file rendered) :encoding "UTF-8"))
          gate-ok (allure/run-quality-gate! {:pi-durable pi-durable :result-dirs [out-dir]
                                             :max-failures 0 :min-tests-count 4 :success-rate 1.0})
          gate-fail (allure/run-quality-gate! {:pi-durable pi-durable :result-dirs [fail-dir]
                                               :max-failures 0 :min-tests-count 1 :success-rate 1.0})]
      (s/assert-all! [[(= 4 (get s1 "total")) "summarize-dirs counted 4 results"]
                      [(= 4 (get s1 "schema_valid")) "all 4 results schema-valid"]
                      [(= 4 (get s1 "lifecycles_covered")) "all 4 lifecycles covered"]
                      [(= 0 (get s1 "missing_attachments")) "0 missing attachments"]
                      [(= -1.5 (get-in diff ["kpi_changes" "service-latency.observedMs" "delta"])) "diff-summaries computed numeric KPI delta"]
                      [(pos? (get packed "size_bytes")) "allure results pack produced non-empty zip"]
                      [(= 4 (get unpacked "result_count")) "allure results unpack restored all 4 results"]
                      [(= 4 (get-in rendered [:stats "total"])) "allure generate summary reports 4 results"]
                      [(fs/regular-file? (fs/path report-dir "dashboard" "index.html")) "allure dashboard plugin rendered"]
                      [(fs/regular-file? (fs/path (:agent-dir rendered) "index.md")) "allure plugin-agent index.md rendered"]
                      [(fs/regular-file? (fs/path (:agent-dir rendered) "manifest" "run.json")) "allure plugin-agent manifest written"]
                      [(true? (get receipt-doc "receipt_bound")) "LoylyReceiptPlugin bound receipt into report"]
                      [(= (s/hex 64 "a") (get receipt-doc "candidate_sha256")) "LoylyReceiptPlugin preserved candidate digest"]
                      [(true? (get gate-ok "passed")) "allure quality-gate passes clean suite"]
                      [(false? (get gate-fail "passed")) "allure quality-gate rejects failing suite"]]))))

(defn check-cycle-022 [repo]
  (s/assert-all!
   [[(= ["unit" "smoke" "audit-trail"] (measure/resolve-checks {})) "default profile is minimal V&V (vv-minimal)"]
    [(= 3 (count (measure/resolve-checks {:profile "vv-minimal"}))) "vv-minimal profile has 3 core automated checks"]
    [(= 10 (count (measure/resolve-checks {:profile "hardening"}))) "hardening profile has 10 checks"]
    [(= 14 (count (measure/resolve-checks {:profile "ops"}))) "ops profile has 14 checks"]
    [(= 4 (count (measure/resolve-checks {:profile "instrument"}))) "instrument profile has 4 checks"]
    [(= 31 (reduce + (map count (vals measure/PROFILES)))) "4 profiles partition all 31 checks cleanly"]
    [(= 6 (count (measure/resolve-checks {:lifecycle "deploy"}))) "deploy lifecycle selector returns 6 checks"]
    [(= 2 (count (measure/resolve-checks {:lifecycle "release"}))) "release lifecycle selector returns 2 checks"]
    [(= ["unit" "mutation"] (measure/resolve-checks {:techniques ["unit" "mutation"]})) "exact Allure techniques selector works"]
    [(= 22 (count (measure/resolve-checks {:suite "pre-build"}))) "pre-build suite has 22 checks"]
    [(= 9 (count (measure/resolve-checks {:suite "post-build"}))) "post-build suite has 9 checks"]
    [(= 31 (count (measure/resolve-checks {:suite "all"}))) "all suite has 31 checks"]])
  (s/assert-throws-all!
   [[#(measure/resolve-checks {:profile "bogus-profile"}) #"unknown measurement profile" "unknown profile refused"]
    [#(measure/resolve-checks {:checks ["nonexistent-check"]}) #"unknown measurement check" "unknown check ID refused"]
    [#(measure/build-result {:name "Bad lifecycle" :lifecycle "invalid-phase" :technique "lint" :tool "clj-kondo" :status "passed"})
     #"invalid Allure lifecycle" "unknown lifecycle refused"]
    [#(measure/build-result {:name "Bad technique" :lifecycle "pre-production" :technique "made-up-technique" :tool "Node.js" :status "passed"})
     #"failed formal model check" "invalid technique enum refused by formal AllureLifecycle"]
    [#(measure/build-result {:name "Bad attachment" :lifecycle "deploy" :technique "smoke" :tool "docker" :status "passed"
                             :attachments [{"name" "bad" "source" "not-a-uuid.json" "type" "application/json"}]})
     #"invalid canonical Allure attachment" "non-canonical attachment source refused"]])
  (s/with-temp-dir #(check-allure-lifecycle-io! % repo)))
