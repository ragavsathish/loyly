(ns loyly.spec-check.cycle-quality
  "Executable Gherkin checks for @cycle-027 .. @cycle-033:
   bash timeout bridge, evidence audit, code-health gate, generation mode,
   tmpfs/study referrers, ICR gate, and deep OCI secret scanning."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]
            [loyly.audit-evidence :as audit-cli]
            [loyly.builder-host :as builder-host]
            [loyly.code-health :as ch]
            [loyly.cycle-oci :as cycle-oci]
            [loyly.digest :as d]
            [loyly.evidence.audit :as audit]
            [loyly.evidence.qualitative :as qual]
            [loyly.hjson :as hjson]
            [loyly.live-contract :as live]
            [loyly.measure.exec :as mexec]
            [loyly.oci.scanner :as oci-scan]
            [loyly.oci.scanner-rules :as scan-rules]
            [loyly.spec-check.support :as s])
  (:import [java.io ByteArrayOutputStream]
           [java.util.zip ZipEntry ZipOutputStream]))

(defn- run-node-ts-eval! [repo script]
  (let [res (p/shell {:dir (str (fs/path repo "harness" "pi-durable"))
                      :out :string :err :string :continue true}
                     "node" "--input-type=module" "-e" script)]
    (when-not (zero? (:exit res))
      (throw (ex-info (str "node TS check failed: " (:err res)) {:exit (:exit res)})))
    (hjson/read-json (str/trim (:out res)))))

(defn check-cycle-027 [repo]
  (s/assert-all!
   [[(nil? (builder-host/clamp-bash-timeout nil 1800 nil)) "nil timeout with no ceiling stays nil"]
    [(= 1800 (builder-host/clamp-bash-timeout ##NaN 1800 nil)) "NaN timeout clamps to floor"]
    [(= 1800 (builder-host/clamp-bash-timeout ##Inf 1800 nil)) "Infinity timeout clamps to floor"]
    [(= 1800 (builder-host/clamp-bash-timeout -5 1800 nil)) "negative timeout clamps to floor"]
    [(= 1800 (builder-host/clamp-bash-timeout ##NaN 1800 3600)) "NaN with ceiling clamps to floor"]])
  (let [js-res (run-node-ts-eval!
                repo
                (str "import { applyClampedTimeout } from './pi-builder-extension.ts';"
                     "const r1 = applyClampedTimeout({ command: 'ls' }, () => null);"
                     "const r2 = applyClampedTimeout({ command: 'ls', timeout: null }, () => null);"
                     "const r3 = applyClampedTimeout({ command: 'ls', timeout: Number.NaN }, () => null);"
                     "const r4 = applyClampedTimeout({ command: 'ls', timeout: 30 }, () => 1800);"
                     "const r5 = applyClampedTimeout({ command: 'ls', timeout: 2400 }, () => null);"
                     "console.log(JSON.stringify({ r1, r2, r3, r4, r5 }));"))]
    (s/assert-all!
     [[(not (contains? (get js-res "r1") "timeout")) "null rewrite omits timeout key"]
      [(not (contains? (get js-res "r2") "timeout")) "null input timeout stripped on null rewrite"]
      [(not (contains? (get js-res "r3") "timeout")) "NaN input timeout stripped on null rewrite"]
      [(= 1800 (get-in js-res ["r4" "timeout"])) "finite positive clamp applied"]
      [(= 2400 (get-in js-res ["r5" "timeout"])) "valid in-range timeout preserved on null rewrite"]])))

(defn- sample-audit-inputs []
  {:checklist {"items" [{"id" "01-001"} {"id" "01-002"}]}
   :good-verdicts [{"id" "01-001" "verdict" "pass" "evidence" "POST /book returned 201 and rendered booking confirmation"}
                   {"id" "01-002" "verdict" "pass" "evidence" "GET /slots reflected reserved Monday 18:00 slot after reload"}]
   :good-ch (ch/evaluate-code-health
             {:cycle "02" :min-score 9.0
              :files [{"path" "impl/server.clj" "score" 10.0} {"path" "impl/store.clj" "score" 9.6}]})})

(defn- assert-defective-audits! [checklist good-verdicts]
  (let [stub-v (assoc-in good-verdicts [0 "evidence"] "ok")
        bad-ch (ch/evaluate-code-health
                {:cycle "02" :min-score 9.5 :files [{"path" "impl/server.clj" "score" 8.2}]})
        r-stub (audit/audit-cycle-evidence {:cycle "02" :checklist checklist :verdicts stub-v})
        r-surp (audit/audit-cycle-evidence
                {:cycle "02" :checklist checklist :verdicts good-verdicts
                 :surprises [{"item" "01-001" "observation" "orphan process leaked" "evidence_file" "work/log.txt"}]})
        r-blind (audit/audit-cycle-evidence
                 {:cycle "02" :checklist checklist :verdicts good-verdicts
                  :blind-results [{"item" "01-002" "usable" false "reason" "missing slot time"}]})
        r-ch (audit/audit-cycle-evidence
              {:cycle "02" :checklist checklist :verdicts good-verdicts :code-health bad-ch})]
    (s/assert-all!
     [[(= "NEEDS_WORK" (get r-stub "outcome")) "stub evidence flagged NEEDS_WORK"]
      [(= "stub-evidence" (get-in r-stub ["blocking_findings" 0 "code"])) "stub-evidence finding emitted"]
      [(= "NEEDS_WORK" (get r-surp "outcome")) "unresolved surprise flagged NEEDS_WORK"]
      [(= "unresolved-surprise" (get-in r-surp ["blocking_findings" 0 "code"])) "unresolved-surprise finding emitted"]
      [(= "NEEDS_WORK" (get r-blind "outcome")) "unusable blind review flagged NEEDS_WORK"]
      [(= "NEEDS_WORK" (get r-ch "outcome")) "sub-floor code health flagged NEEDS_WORK"]
      [(true? (get r-surp "original_score_unchanged")) "defective audit leaves original score unchanged"]])))

(defn check-cycle-028 [_repo]
  (let [{:keys [checklist good-verdicts good-ch]} (sample-audit-inputs)
        ok-res (audit/audit-cycle-evidence
                {:cycle "02" :checklist checklist :verdicts good-verdicts
                 :surprises [{"item" "01-001" "observation" "minor warning" "evidence_file" "work/warn.txt"
                              "waived" true "rationale" "harmless startup banner"}]
                 :blind-results [{"item" "01-002" "usable" true}]
                 :code-health good-ch})
        md (audit/render-audit-markdown ok-res)]
    (audit/validate-audit-receipt ok-res)
    (s/assert-all!
     [[(= "ACCEPTABLE" (get ok-res "outcome")) "clean evidence bundle produces ACCEPTABLE"]
      [(true? (get ok-res "original_score_unchanged")) "original_score_unchanged is true"]
      [(= "2/2" (get ok-res "filed_score")) "filed_score preserved"]
      [(str/includes? md "ACCEPTABLE") "markdown report renders outcome"]])
    (assert-defective-audits! checklist good-verdicts)
    (s/with-temp-dir
      (fn [tmp]
        (let [cl (s/write-file! (fs/path tmp "cl.json") (hjson/compact-json checklist))
              vf (s/write-file! (fs/path tmp "v.json") (hjson/compact-json good-verdicts))
              out-json (str (fs/path tmp "out" "audit.json"))
              out-md (str (fs/path tmp "out" "audit.md"))
              cli-res (audit-cli/run-audit!
                       {:cycle "02" :checklist cl :verdicts vf :out-json out-json :out-md out-md})]
          (s/assert-all! [[(= "ACCEPTABLE" (get cli-res "outcome")) "CLI runner produces ACCEPTABLE"]
                          [(fs/regular-file? out-json) "CLI runner writes JSON receipt"]
                          [(fs/regular-file? out-md) "CLI runner writes Markdown report"]]))))))

(defn check-cycle-029 [repo]
  (let [ok (ch/evaluate-code-health
            {:cycle "02" :min-score 9.5
             :files [{"path" "impl/a.clj" "score" 10.0} {"path" "impl/b.clj" "score" 9.5}]})
        fail (ch/evaluate-code-health
              {:cycle "02" :min-score 9.5
               :files [{"path" "impl/a.clj" "score" 10.0} {"path" "impl/bad.clj" "score" 7.8}]})]
    (ch/validate-code-health-receipt ok)
    (ch/validate-code-health-receipt fail)
    (s/assert-all!
     [[(true? (get ok "passed")) "files at or above floor pass"]
      [(false? (get fail "passed")) "file below floor fails receipt"]
      [(= ["impl/bad.clj"] (mapv #(get % "path") (get fail "below_floor"))) "offending file listed"]])
    (s/assert-throws! #(ch/validate-code-health-receipt (assoc fail "passed" true))
                      #"disagrees" "tampered passed flag refused")
    (s/with-temp-dir
      (fn [tmp]
        (s/write-file! (fs/path tmp "impl" "app.clj") "(ns app)\n")
        (let [js-res (run-node-ts-eval!
                      repo
                      (str "import { resolveRoomFile } from './codescene-tool.ts';"
                           "const root = " (hjson/compact-json (str tmp)) ";"
                           "const okPath = resolveRoomFile({ workspace: '/workspace', roomRoot: root, filePath: '/workspace/impl/app.clj' });"
                           "let escaped = false; try { resolveRoomFile({ workspace: '/workspace', roomRoot: root, filePath: '../etc/passwd' }); } catch { escaped = true; }"
                           "let missing = false; try { resolveRoomFile({ workspace: '/workspace', roomRoot: root, filePath: '/workspace/impl/nope.clj' }); } catch { missing = true; }"
                           "console.log(JSON.stringify({ ok: okPath.endsWith('/impl/app.clj'), escaped, missing }));"))]
          (s/assert-all! [[(true? (get js-res "ok")) "in-workspace file resolved cleanly"]
                          [(true? (get js-res "escaped")) "parent traversal escape refused"]
                          [(true? (get js-res "missing")) "missing file refused"]]))))))

(defn check-cycle-030 [_repo]
  (let [hex40 (s/hex 40 "a")
        hex64 (s/hex 64 "b")
        seed {"cycle" "16" "source_commit" hex40 "candidate_sha256" hex64
              "image_digest" (str "sha256:" hex64)}]
    (s/assert-all!
     [[(= "clean-room" (:generation_mode (live/validate-generation-mode! {}))) "omitted generation_mode defaults to clean-room"]
      [(= "clean-room" (:generation_mode (live/validate-generation-mode! {"generation_mode" "clean-room"}))) "explicit clean-room passes"]
      [(= "incremental-slice" (:generation_mode (live/validate-generation-mode!
                                                 {"score_cycle" "19" "generation_mode" "incremental-slice" "baseline_seed" seed})))
       "incremental-slice with pinned prior seed passes"]])
    (s/assert-throws-all!
     [[#(live/validate-generation-mode! {"generation_mode" "clean-room" "baseline_seed" seed})
       #"forbids baseline_seed" "clean-room with baseline_seed refused"]
      [#(live/validate-generation-mode! {"generation_mode" "incremental-slice"})
       #"requires a baseline_seed" "incremental-slice without baseline_seed refused"]
      [#(live/validate-generation-mode! {"score_cycle" "16" "generation_mode" "incremental-slice" "baseline_seed" seed})
       #"must differ from score_cycle" "self-referencing baseline_seed cycle refused"]
      [#(live/validate-generation-mode! {"generation_mode" "hybrid"})
       #"invalid generation_mode" "unknown generation_mode refused"]])))

(defn check-cycle-031 [_repo]
  (let [args (mexec/readonly-docker-args {:image "kipina:cycle-20" :tmpfs-dirs ["/data"]})]
    (s/assert-all!
     [[(boolean (some #{"--read-only"} args)) "read-only flag present"]
      [(boolean (some #{"/tmp:rw,exec,mode=1777,size=256m"} args)) "/tmp uses mode=1777"]
      [(boolean (some #{"/data:rw,mode=1777,size=64m"} args)) "extra /data tmpfs uses mode=1777"]])
    (s/assert-throws! #(mexec/readonly-docker-args {:image "x" :tmpfs-dirs ["../escape"]})
                      #"invalid tmpfs" "escaping tmpfs dir refused"))
  (s/with-temp-dir
    (fn [tmp]
      (let [qdpx (s/write-file! (fs/path tmp "study.qdpx") "PK\u0003\u0004synthetic-qdpx")
            qdc (s/write-file! (fs/path tmp "study.qdc") "<CodeBook><Codes/></CodeBook>\n")
            layout (str (fs/path tmp "oci-layout"))
            subj (str "sha256:" (s/hex 64 "c"))
            attached (cycle-oci/write-study-layout!
                      {:layout-dir layout :study-id "2026-12-loyly" :cycle "11"
                       :subject-digest subj :subject-size 2048
                       :qdpx-file qdpx :qdc-file qdc})
            verified (cycle-oci/verify-study-layout layout)
            qdpx-blob (fs/path layout "blobs" "sha256" (get attached "qdpx_sha256"))]
        (s/assert-all!
         [[(true? (get verified "verified")) "OCI 1.1 qualitative study layout verified"]
          [(= 3 (get verified "layer_count")) "meta + qdpx + qdc layers recorded"]
          [(= subj (get verified "subject_digest")) "subject digest preserved"]])
        (s/write-file! qdpx-blob "tampered-bytes")
        (s/assert-throws! #(cycle-oci/verify-study-layout layout)
                          #"digest mismatch" "tampered qdpx blob refused")))))

(defn check-cycle-032 [_repo]
  (let [ok (qual/evaluate-icr-gate
            {:study-id "2026-12-kipina" :coder-a "gemini-flash" :coder-b "gpt-6-luna"
             :people-count 1 :excerpt-count 59
             :codes [{"code" "H1" "kappa" 0.71} {"code" "H4" "kappa" 0.95}]
             :claims [{"claim" "K1" "verdict" "record only" "author_authored" true}]})
        low-k (qual/evaluate-icr-gate
               {:study-id "2026-12-loyly" :coder-a "gemini-flash" :coder-b "gpt-6-luna"
                :people-count 1 :excerpt-count 46
                :codes [{"code" "H3" "kappa" 1.0} {"code" "E~" "kappa" 0.31}]
                :claims [{"claim" "K3" "verdict" "record only" "author_authored" true}]})
        bad-r3 (qual/evaluate-icr-gate
                {:study-id "2026-12-bad" :coder-a "gemini-flash" :coder-b "gpt-6-luna"
                 :people-count 1 :excerpt-count 20
                 :codes [{"code" "H1" "kappa" 0.85}]
                 :claims [{"claim" "K1" "verdict" "supported" "author_authored" true}]})]
    (s/assert-all!
     [[(true? (get ok "passed")) "distinct coders >= 0.61 kappa and honest Rule 3 verdicts pass"]
      [(false? (get low-k "passed")) "sub-threshold kappa code fails gate"]
      [(= ["E~"] (mapv #(get % "code") (get low-k "codes_below_kappa"))) "low-kappa code identified"]
      [(false? (get bad-r3 "passed")) "single-operator author claim marked supported fails Rule 3"]
      [(= ["K1"] (mapv #(get % "claim") (get bad-r3 "rule3_violations"))) "Rule 3 claim violation listed"]])
    (s/assert-throws!
     #(qual/evaluate-icr-gate
       {:study-id "same-coder" :coder-a "gemini-flash" :coder-b "Gemini-Flash"
        :people-count 1 :excerpt-count 10 :codes [{"code" "H1" "kappa" 1.0}]})
     #"independence violated" "identical coder models refused")))

(defn- write-oci-blob! [layout-dir bs media-type title]
  (let [blob-dir (fs/path layout-dir "blobs" "sha256")
        tmp-f (fs/path blob-dir (str ".tmp-" (System/nanoTime)))]
    (fs/create-dirs blob-dir)
    (fs/write-bytes tmp-f bs)
    (let [hex (d/file-sha256 (str tmp-f))]
      (fs/move tmp-f (fs/path blob-dir hex) {:replace-existing true})
      (cond-> {"mediaType" media-type "digest" (str "sha256:" hex) "size" (alength bs)}
        title (assoc "annotations" {"org.opencontainers.image.title" title})))))

(defn- write-zip-bytes [entries]
  (let [baos (ByteArrayOutputStream.)]
    (with-open [zos (ZipOutputStream. baos)]
      (doseq [[name content] entries]
        (.putNextEntry zos (ZipEntry. name))
        (.write zos (.getBytes (str content) "UTF-8"))
        (.closeEntry zos)))
    (.toByteArray baos)))

(defn- write-synthetic-oci-layout! [layout-dir cfg-map layers]
  (fs/create-dirs layout-dir)
  (hjson/spit-utf8 (str (fs/path layout-dir "oci-layout")) "{\"imageLayoutVersion\":\"1.0.0\"}\n")
  (let [cfg-desc (write-oci-blob! layout-dir (.getBytes (hjson/compact-json cfg-map) "UTF-8")
                                  "application/vnd.oci.image.config.v1+json" nil)
        manifest {"schemaVersion" 2
                  "mediaType" "application/vnd.oci.image.manifest.v1+json"
                  "config" cfg-desc
                  "layers" layers}
        m-desc (write-oci-blob! layout-dir (.getBytes (hjson/compact-json manifest) "UTF-8")
                                "application/vnd.oci.image.manifest.v1+json" nil)]
    (hjson/spit-utf8 (str (fs/path layout-dir "index.json"))
                     (hjson/compact-json {"schemaVersion" 2 "manifests" [m-desc]}))
    layout-dir))

(defn- build-tainted-tar-bytes! [tmp secrets]
  (let [stage (fs/path tmp "tar-stage")
        tar-out (str (fs/path tmp "rootfs.tar.gz"))]
    (s/write-file! (fs/path stage "app" ".env") (str "API_SECRET=" (:ant secrets) "\n"))
    (s/write-file! (fs/path stage "app" "config.js") "export const p = '/home/alice/private/key.txt';\n")
    (p/shell {:out :string :err :string} "tar" "-czf" tar-out "-C" (str stage) "app")
    (fs/read-all-bytes tar-out)))

(defn- build-tainted-sqlite-bytes! [tmp secrets]
  (let [db (str (fs/path tmp "audit.sqlite"))
        sql (str "CREATE TABLE events(id INT, body TEXT);"
                 "INSERT INTO events VALUES(1, 'token=" (:slack secrets) "');")]
    (p/shell {:out :string :err :string} "sqlite3" db sql)
    (fs/read-all-bytes db)))

(defn- planted-test-secrets []
  {:gh (str "ghp_" (apply str (repeat 28 "a")))
   :ant (str "sk-ant-" "api03-" (apply str (repeat 24 "x")))
   :aws (str "AKIA" "IOSFODNN7EXAMPLE")
   :slack (str "xoxb-" "1234567890-" (apply str (repeat 18 "z")))
   :db (str "postgres://admin:" "Sup3rS3cr3tPass" "@db.internal:5432/prod")
   :env-pass (str "prodPassword" "987654321")})

(defn- assert-tainted-scan! [tainted secrets]
  (let [json-out (hjson/compact-json tainted)
        table-out (scan-rules/render-table tainted)
        sarif-out (scan-rules/render-sarif tainted)
        sarif-doc (hjson/read-json sarif-out)
        locs (mapv #(get % "location") (get tainted "findings"))
        rules-hit (set (mapv #(get % "rule") (get tainted "findings")))
        all-out (str json-out "\n" table-out "\n" sarif-out)]
    (s/assert-all!
     [[(false? (get tainted "clean")) "tainted OCI layout fails scan"]
      [(pos? (get tainted "blocking_count")) "tainted OCI layout reports blocking findings"]
      [(some #(str/includes? % "[ENV ") locs) "config ENV finding detected"]
      [(contains? rules-hit "suspicious-secret-filename") "suspicious .env filename in tar detected"]
      [(contains? rules-hit "host-home-path-leak") "host user home path leak detected"]
      [(contains? rules-hit "unredacted-sensitive-json-key") "unredacted JSON infra-state key detected"]
      [(some #(str/includes? % "cycle-audit.sqlite") locs) "SQLite provenance secret detected"]
      [(some #(str/includes? % "study.qdpx") locs) "ZIP study archive secret detected"]
      [(= "2.1.0" (get sarif-doc "version")) "SARIF 2.1.0 report valid"]
      [(pos? (count (get-in sarif-doc ["runs" 0 "results"]))) "SARIF results populated"]
      [(every? #(not (str/includes? all-out %)) (vals secrets)) "no raw secret string emitted in JSON, table, or SARIF"]])))

(defn check-cycle-033 [_repo]
  (s/with-temp-dir
    (fn [tmp]
      (let [clean-dir (str (fs/path tmp "clean-layout"))
            tainted-dir (str (fs/path tmp "tainted-layout"))
            secrets (planted-test-secrets)
            clean-layer (write-oci-blob! clean-dir (.getBytes "{\"status\":\"ok\"}\n" "UTF-8")
                                         "application/json" "provenance.json")
            _ (write-synthetic-oci-layout! clean-dir {"config" {"Env" ["NODE_ENV=production"]}} [clean-layer])
            clean-rep (oci-scan/scan-oci-target (str "oci-dir:" clean-dir))
            tainted-layers
            [(write-oci-blob! tainted-dir (build-tainted-tar-bytes! tmp secrets)
                              "application/vnd.oci.image.layer.v1.tar+gzip" nil)
             (write-oci-blob! tainted-dir
                              (.getBytes (hjson/compact-json {"api_token" (:aws secrets)}) "UTF-8")
                              "application/json" "pulumi-state.json")
             (write-oci-blob! tainted-dir (build-tainted-sqlite-bytes! tmp secrets)
                              "application/vnd.sqlite3" "cycle-audit.sqlite")
             (write-oci-blob! tainted-dir
                              (write-zip-bytes [["notes.xml" (str "<note>" (:db secrets) "</note>")]])
                              "application/zip" "study.qdpx")]
            _ (write-synthetic-oci-layout!
               tainted-dir
               {"config" {"Env" [(str "GITHUB_TOKEN=" (:gh secrets))
                                 (str "DB_PASSWORD=" (:env-pass secrets))]}}
               tainted-layers)
            tainted-rep (oci-scan/scan-oci-target (str "oci-dir:" tainted-dir))]
        (s/assert-all!
         [[(true? (get clean-rep "clean")) "clean OCI layout passes with zero findings"]
          [(zero? (get clean-rep "finding_count")) "clean OCI layout has finding_count 0"]])
        (assert-tainted-scan! tainted-rep secrets)))))

