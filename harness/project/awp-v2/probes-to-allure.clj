#!/usr/bin/env bb
(ns awp-v2.probes-to-allure
  "Side-repo Allure 3 evidence emitter for ragavsathish/agent-workload-platform-v2.

   Runs fast, read-only local gates (docs integrity, immutable raw/ SHA-256
   manifests, Python AST syntax across edge/broker/telemetry, and qualification
   report status checks) and emits schema-valid Allure 3 *-result.json files
   grouped by AWP v2 bounded context."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [cheshire.core :as json]
            [clojure.string :as str]))

(defn- parse-args [argv]
  (loop [xs (vec argv) opts {:root "/tmp/awp-v2" :out "/tmp/awp-v2-allure"}]
    (if-let [a (first xs)]
      (case a
        "--root" (recur (nnext xs) (assoc opts :root (second xs)))
        "--out" (recur (nnext xs) (assoc opts :out (second xs)))
        (recur (next xs) opts))
      opts)))

(defn- run-cmd [dir cmd]
  (let [t0 (System/currentTimeMillis)
        res (p/shell {:dir dir :out :string :err :string :continue true} cmd)
        t1 (System/currentTimeMillis)]
    {:exit (:exit res)
     :out (str/trim (str (:out res)))
     :err (str/trim (str (:err res)))
     :start t0
     :stop t1}))

(defn- write-allure! [out-dir {:keys [id name feature story container lifecycle technique tool status message start stop detail]}]
  (let [uid (str (java.util.UUID/randomUUID))
        att-name (when (seq detail) (str (java.util.UUID/randomUUID) "-attachment.txt"))
        _ (when att-name
            (spit (str (fs/path out-dir att-name)) detail))
        doc (cond-> {:uuid uid
                     :historyId id
                     :testCaseId id
                     :fullName id
                     :name name
                     :status status
                     :stage (if (= status "skipped") "pending" "finished")
                     :statusDetails {:message message}
                     :start start
                     :stop stop
                     :labels [{:name "lifecycle" :value lifecycle}
                              {:name "technique" :value technique}
                              {:name "tool" :value tool}
                              {:name "feature" :value feature}
                              {:name "story" :value story}
                              {:name "suite" :value (str "awp-v2/" container)}
                              {:name "tag" :value (str "@context-" container)}]
                     :steps [{:name name
                              :status status
                              :stage (if (= status "skipped") "pending" "finished")}]}
              att-name (assoc :attachments [{:name "Probe output" :source att-name :type "text/plain"}]))]
    (spit (str (fs/path out-dir (str uid "-result.json")))
          (str (json/generate-string doc {:pretty true}) "\n"))
    {:id id :container container :status status :message message}))

(defn- check-qual-report [root rel-path pending-re]
  (let [t0 (System/currentTimeMillis)
        p (fs/path root rel-path)]
    (if-not (fs/regular-file? p)
      {:status "failed" :message (str "Missing report: " rel-path) :detail "" :start t0 :stop (System/currentTimeMillis)}
      (let [txt (slurp (str p))
            pending? (boolean (re-find pending-re txt))
            first-lines (->> (str/split-lines txt) (remove str/blank?) (take 12) (str/join "\n"))]
        {:status (if pending? "skipped" "passed")
         :message (if pending?
                    (str "Qualification gate pending review (" rel-path ")")
                    (str "Qualification report clean (" rel-path ")"))
         :detail first-lines
         :start t0
         :stop (System/currentTimeMillis)}))))

(defn- check-wiki-coverage [root]
  (let [t0 (System/currentTimeMillis)
        idx-path (fs/path root "docs" "wiki" "index.md")
        plan-dir (fs/path root "docs" "plan")
        slices (->> (fs/list-dir plan-dir) (filter fs/directory?) (map fs/file-name) sort vec)]
    (if-not (fs/regular-file? idx-path)
      {:status "failed" :message "Missing docs/wiki/index.md" :detail "" :start t0 :stop (System/currentTimeMillis)}
      (let [idx-txt (slurp (str idx-path))
            missing (vec (remove #(str/includes? idx-txt %) slices))
            covered (- (count slices) (count missing))]
        {:status (if (empty? missing) "passed" "failed")
         :message (if (empty? missing)
                    (format "All %d/%d slices linked in docs/wiki/index.md" covered (count slices))
                    (format "Discovery gap: %d/%d slices missing from docs/wiki/index.md (%s)"
                            (count missing) (count slices) (str/join ", " (take 6 missing))))
         :detail (str "Covered: " covered "/" (count slices) "\nMissing from docs/wiki/index.md:\n"
                      (str/join "\n" (map #(str "  - " %) missing)))
         :start t0
         :stop (System/currentTimeMillis)}))))

(defn -main [& argv]
  (let [{:keys [root out]} (parse-args argv)]
    (when-not (fs/directory? root)
      (binding [*out* *err*] (println "AWP v2 root not found:" root))
      (System/exit 1))
    (fs/create-dirs out)
    (let [shell-checks
          [{:id "awp-v2.discovery.spec-firewall"
            :name "Discovery spec firewall passes harness/check-docs.sh (no impl vocabulary in docs/wiki)"
            :feature "Module A: Discovery" :story "Stack-free domain wiki"
            :container "grain-core" :lifecycle "pre-production" :technique "static-analysis" :tool "check-docs.sh"
            :cmd "./harness/check-docs.sh"}
           {:id "awp-v2.discovery.raw-v1-sha256"
            :name "Immutable raw/v1 discovery evidence matches SHA256SUMS"
            :feature "Module A: Discovery" :story "Immutable raw/v1 evidence"
            :container "grain-core" :lifecycle "post-release" :technique "audit-trail" :tool "shasum"
            :cmd "shasum -a 256 -c raw/v1/SHA256SUMS"}
           {:id "awp-v2.discovery.raw-orc-sha256"
            :name "Immutable raw/orc discovery evidence matches SHA256SUMS"
            :feature "Module A: Discovery" :story "Immutable raw/orc evidence"
            :container "knowledge-orc" :lifecycle "post-release" :technique "audit-trail" :tool "shasum"
            :cmd "shasum -a 256 -c raw/orc/SHA256SUMS"}
           {:id "awp-v2.python.ast-syntax"
            :name "Python AST parses cleanly across edge, broker, telemetry, and qualification"
            :feature "AWP v2 Runtime" :story "Python service syntax check"
            :container "voice-sidecar" :lifecycle "pre-production" :technique "static-analysis" :tool "python3-ast"
            :cmd "python3 -c 'import ast,pathlib; r=pathlib.Path(\"impl\"); fs=[*r.glob(\"runtime/products/voice-agent/apps/edge/*.py\"),*r.glob(\"runtime/products/voice-agent/apps/broker/src/**/*.py\"),*r.glob(\"runtime/products/voice-agent/packages/telemetry/src/**/*.py\"),*r.glob(\"qualification/*.py\")]; [ast.parse(f.read_text(\"utf-8\"),str(f)) for f in fs]; print(f\"parsed {len(fs)} python files\")'"}]
          qual-checks
          [{:id "awp-v2.qual.knowledge-quality"
            :name "Knowledge quality gate (120 private classifier & journal candidates)"
            :feature "Knowledge & ORC" :story "Slice 17 knowledge quality"
            :container "knowledge-orc" :lifecycle "release" :technique "promotion-analysis" :tool "qualification-report"
            :path "impl/qualification/knowledge-quality-report.md"
            :pending-re #"(?i)pending|zero|not yet|unqualified"}
           {:id "awp-v2.qual.knowledge-continuity"
            :name "Private knowledge continuity gate (413 resources, 12 quarantined)"
            :feature "Knowledge & ORC" :story "Slice 18 private knowledge continuity"
            :container "knowledge-orc" :lifecycle "release" :technique "promotion-analysis" :tool "qualification-report"
            :path "impl/qualification/private-knowledge-continuity-report.md"
            :pending-re #"(?i)quarantined|no live|pending|not yet"}
           {:id "awp-v2.qual.relation-reliability"
            :name "ORC relation model reliability gate"
            :feature "Knowledge & ORC" :story "Slice 20 relation model reliability"
            :container "knowledge-orc" :lifecycle "release" :technique "promotion-analysis" :tool "qualification-report"
            :path "impl/qualification/relation-model-reliability-report.md"
            :pending-re #"(?i)pending|synthetic|does not qualify"}
           {:id "awp-v2.qual.public-candidate"
            :name "Public v2 candidate route & separate-device owner journey gate"
            :feature "k3d Ops & Deployment" :story "Slice 22 public v2 candidate"
            :container "k3d-ops-plane" :lifecycle "release" :technique "promotion-analysis" :tool "qualification-report"
            :path "impl/qualification/public-candidate-report.md"
            :pending-re #"(?i)prepared-only|not.*qualified|pending"}
           {:id "awp-v2.qual.native-client"
            :name "Native owner client gate (Android + iOS Simulator + mic timing)"
            :feature "Owner Client" :story "Slice 28 iOS/Android owner client"
            :container "owner-client" :lifecycle "release" :technique "promotion-analysis" :tool "qualification-report"
            :path "impl/qualification/native-client-report.md"
            :pending-re #"(?i)unqualified|pending|remain"}]
          r0 [(write-allure! out
                             (merge {:id "awp-v2.discovery.wiki-coverage"
                                     :name "Every docs/plan slice is grounded in docs/wiki/index.md"
                                     :feature "Module A: Discovery" :story "Domain wiki coverage of slices"
                                     :container "grain-core" :lifecycle "pre-production" :technique "static-analysis" :tool "discovery-audit"}
                                    (check-wiki-coverage root)))]
          r1 (mapv (fn [c]
                     (let [r (run-cmd root (:cmd c))
                           ok? (zero? (:exit r))]
                       (write-allure! out
                                      (assoc c
                                             :status (if ok? "passed" "failed")
                                             :message (if ok?
                                                        (or (first (str/split-lines (:out r))) "OK")
                                                        (or (first (str/split-lines (str (:err r) "\n" (:out r))))
                                                            (str "exit " (:exit r))))
                                             :detail (str (:out r) (when (seq (:err r)) (str "\n--- stderr ---\n" (:err r))))
                                             :start (:start r)
                                             :stop (:stop r)))))
                   shell-checks)
          r2 (mapv (fn [c]
                     (let [r (check-qual-report root (:path c) (:pending-re c))]
                       (write-allure! out (merge c r))))
                   qual-checks)
          all (concat r0 r1 r2)]
      (println (json/generate-string
                {:schema "loyly.awp-v2-probes.v1"
                 :root root
                 :out_dir out
                 :total (count all)
                 :passed (count (filter #(= "passed" (:status %)) all))
                 :failed (count (filter #(= "failed" (:status %)) all))
                 :skipped (count (filter #(= "skipped" (:status %)) all))
                 :results all}
                {:pretty true})))))

(when (= *file* (System/getProperty "babashka.file"))
  (apply -main *command-line-args*))
