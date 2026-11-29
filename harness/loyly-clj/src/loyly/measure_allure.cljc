(ns loyly.measure-allure
  "Live Allure lifecycle measurement emitters covering pre-production, deploy,
   and post-release techniques from allure-lifecycle-result.schema.json (.cljc).

   Every check runs a real probe (formal examiner, static analyzer, type-checker,
   executable Gherkin suite, Compose-isolated unit/coverage/isolation/latency/
   restore/fuzz probes, OCI deploy smoke & label verification, and post-release
   digest-chain audit), attaches structured JSON evidence, and validates each
   emitted result against the formal Allure lifecycle schema."
  (:require [clojure.string :as str]
            [loyly.cycle-oci :as cycle-oci]
            [loyly.digest :as d]
            [loyly.evidence.validate-schema :as schema]
            [loyly.hjson :as hjson]
            [loyly.measure-extended :as ext]
            [loyly.platform :as plat]
            [loyly.sandbox :as sandbox]))

(def SCHEMA "loyly.measure-allure.v1")
(def LIFECYCLES #{"pre-production" "deploy" "release" "post-release"})
(def DEFAULT-PROFILE "vv-minimal")

(def PROFILES
  "Tiered measurement profiles using exact Allure schema technique names."
  (array-map
   "vv-minimal" ["unit" "smoke" "audit-trail"]
   "hardening"  ["coverage" "mutation" "property-based" "fuzz" "api-spec"
                 "http-record-replay" "restore-verification" "recovery-verification"
                 "chaos" "logs"]
   "ops"        ["service-latency" "benchmark" "load" "performance" "profiling"
                 "metrics" "workload-health" "network-connectivity"
                 "network-isolation" "runtime-file-activity"
                 "runtime-process-activity" "configuration"
                 "tap-compare" "promotion-analysis"]
   "instrument" ["formal-verification" "lint" "type-check" "regression"]))

(def PRE-BUILD-CHECKS
  (into ["formal-verification" "lint" "type-check" "regression" "unit" "coverage"
         "network-isolation" "runtime-file-activity" "runtime-process-activity"
         "service-latency" "restore-verification" "fuzz"]
        ext/PRE-BUILD-EXTENDED))

(def POST-BUILD-CHECKS
  (into ["smoke" "configuration" "audit-trail"] ext/POST-BUILD-EXTENDED))

(def BY-LIFECYCLE
  "Measurements grouped by exact Allure schema lifecycle name."
  (array-map
   "pre-production" PRE-BUILD-CHECKS
   "deploy"         ["smoke" "configuration" "workload-health"
                     "recovery-verification" "metrics" "network-connectivity"]
   "release"        ["tap-compare" "promotion-analysis"]
   "post-release"   ["audit-trail"]))

(def ALL-CHECKS (into PRE-BUILD-CHECKS POST-BUILD-CHECKS))

(def ^:private attachment-source-re
  #"^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}-attachment\.[A-Za-z0-9]+(?:[._-][A-Za-z0-9]+)*$")

(defn- normalize-params [params]
  (mapv (fn [p]
          (array-map
           "name" (str (or (get p "name") (:name p)))
           "value" (str (if (contains? p "value") (get p "value") (:value p)))
           "excluded" (boolean (cond
                                 (contains? p "excluded") (get p "excluded")
                                 (contains? p :excluded) (:excluded p)
                                 :else true))))
        (or params [])))

(defn- normalize-steps [steps fallback-name status start stop]
  (if (seq steps)
    (mapv (fn [s]
            (cond-> (array-map
                     "name" (str (or (get s "name") (:name s)))
                     "status" (str (or (get s "status") (:status s) status))
                     "stage" (str (or (get s "stage") (:stage s) "finished")))
              (or (get s "start") (:start s)) (assoc "start" (or (get s "start") (:start s)))
              (or (get s "stop") (:stop s)) (assoc "stop" (or (get s "stop") (:stop s)))))
          steps)
    [(array-map "name" fallback-name "status" status "stage" "finished" "start" start "stop" stop)]))

(defn build-result
  "Construct and formally validate a canonical Allure lifecycle result map."
  [{:keys [uuid name full-name history-id test-case-id lifecycle technique tool
           status stage message start stop labels parameters steps attachments]
    :or {stage "finished"}}]
  (when-not (contains? LIFECYCLES lifecycle)
    (throw (ex-info (str "invalid Allure lifecycle: " lifecycle) {:lifecycle lifecycle})))
  (doseq [[v msg] [[technique "Allure technique label must be a non-empty string"]
                   [tool "Allure tool label must be a non-empty string"]
                   [name "Allure result requires a non-empty name"]]]
    (when (or (not (string? v)) (str/blank? v))
      (throw (ex-info msg {:value v}))))
  (let [now (plat/now-ms)
        t0 (or start now)
        t1 (max t0 (or stop now))
        rid (or uuid (plat/random-uuid-str))
        id-base (or full-name (str "loyly.measure." lifecycle "." technique))
        atts (vec (or attachments []))]
    (doseq [a atts :let [src (get a "source")]]
      (when-not (and (string? src) (re-matches attachment-source-re src))
        (throw (ex-info (str "invalid canonical Allure attachment source: " src) {:attachment a}))))
    (schema/validate-allure-lifecycle
     (array-map
      "uuid" rid
      "historyId" (or history-id id-base)
      "testCaseId" (or test-case-id id-base)
      "fullName" id-base
      "name" name
      "status" status
      "stage" stage
      "statusDetails" (array-map "message" (str (or message "")))
      "start" t0
      "stop" t1
      "labels" (into [(array-map "name" "lifecycle" "value" lifecycle)
                      (array-map "name" "technique" "value" technique)
                      (array-map "name" "tool" "value" tool)]
                     (map (fn [l]
                            (array-map "name" (str (or (get l "name") (:name l)))
                                       "value" (str (or (get l "value") (:value l)))))
                          (or labels [])))
      "parameters" (normalize-params parameters)
      "steps" (normalize-steps steps name status t0 t1)
      "attachments" atts))))

(defn write-result!
  "Write attachment payloads and a validated {uuid}-result.json into out-dir."
  [out-dir {:keys [attachment-payloads] :as spec}]
  (plat/create-dirs out-dir)
  (let [written-atts
        (mapv (fn [{:keys [name ext type body]}]
                (let [fname (str (plat/random-uuid-str) "-attachment." (or ext "json"))
                      content (if (string? body) body (str (hjson/compact-json body) "\n"))]
                  (plat/write-text (plat/path out-dir fname) content)
                  (array-map "name" name "source" fname "type" (or type "application/json"))))
              (or attachment-payloads []))
        result (build-result (assoc spec :attachments (into (vec (:attachments spec)) written-atts)))]
    (plat/write-text (plat/path out-dir (str (get result "uuid") "-result.json"))
                     (str (hjson/compact-json result) "\n"))
    result))

;; ---------------------------------------------------------------- env / exec / DSL

(defn- tool-env []
  (let [env (plat/getenv)
        home (or (get env "HOME") "")
        local-bin (when-not (str/blank? home) (plat/path home ".local" "bin"))
        cur-path (or (get env "PATH") "/usr/bin:/bin")]
    (assoc env "PATH" (if (and local-bin (not (str/includes? cur-path local-bin)))
                        (str local-bin ":" cur-path)
                        cur-path))))

(defn- run-cmd [cmd-vec & [dir]]
  (let [t0 (plat/now-ms)
        res (plat/exec-sync cmd-vec (cond-> {:env (tool-env)} dir (assoc :dir dir)))
        t1 (plat/now-ms)]
    (assoc res :start t0 :stop t1 :duration-ms (- t1 t0))))

(defn- run-compose-sh [{:keys [compose service app-dir image target-image]} sh-script]
  (let [use-image? (and (string? image) (not (str/blank? image))
                        (or target-image (not (and (string? app-dir) (plat/directory? app-dir)))))]
    (if use-image?
      (run-cmd ["docker" "run" "--rm" "--network" "none" "--cap-drop" "ALL"
                "--init" "--read-only" "--tmpfs" "/tmp:rw,exec,size=256m"
                "--entrypoint" "sh" image "-c" (str/replace sh-script "/candidate" "/app")])
      (do
        (when-not (and (string? compose) (plat/regular-file? compose))
          (throw (ex-info (str "missing compose file (or provide sealed OCI image): " compose) {:compose compose})))
        (when-not (and (string? app-dir) (plat/directory? app-dir))
          (throw (ex-info (str "missing app_dir (or provide sealed OCI image): " app-dir) {:app-dir app-dir})))
        (let [t0 (plat/now-ms)
              res (sandbox/exec!
                   {:backend "docker" :compose compose
                    :service (or service sandbox/DEFAULT-COMPOSE-SERVICE)
                    :network "none" :workdir "/tmp"
                    :mounts [{:host app-dir :guest "/candidate" :readonly? true}]
                    :cmd ["sh" "-c" sh-script]})
              t1 (plat/now-ms)]
          (assoc res :start t0 :stop t1 :duration-ms (- t1 t0)))))))

(defn- last-json-line [s]
  (when-let [line (->> (str/split-lines (or s "")) (map str/trim) (filter #(str/starts-with? % "{")) last)]
    (try (hjson/read-json line) (catch #?(:clj Exception :cljs :default) _ nil))))

(defn- common-labels [{:keys [cycle slice]}]
  (cond-> [{"name" "suite" "value" "loyly-measurements"}]
    cycle (conj {"name" "tag" "value" (str "@cycle-" cycle)})
    slice (conj {"name" "feature" "value" slice})))

(defn- params-from
  "Declarative KPI parameter projection: each entry is [param-name key-or-fn default]."
  [data specs]
  (mapv (fn [[pname k default]]
          {"name" pname
           "value" (str (cond
                          (fn? k) (k data)
                          (= :bool default) (boolean (get data k))
                          :else (let [v (get data k)] (if (nil? v) default v))))})
        specs))

(defn- make-probe
  "Build a standardized Allure measurement runner from a declarative probe spec."
  [{:keys [name lifecycle technique tool run ok? ok-msg fail-msg params attachment body-fn]}]
  (fn [{:keys [out-dir] :as ctx}]
    (let [res (run ctx)
          data (last-json-line (:out res))
          passed? (boolean (and (zero? (:exit res)) (ok? res data ctx)))]
      (write-result!
       out-dir
       {:name name :lifecycle lifecycle :technique technique :tool tool
        :status (if passed? "passed" "failed")
        :message (if passed? (ok-msg res data ctx) (fail-msg res data ctx))
        :start (:start res) :stop (:stop res)
        :labels (common-labels ctx)
        :parameters (if (fn? params) (params res data ctx) (params-from data params))
        :attachment-payloads [{:name attachment
                               :body (if body-fn
                                       (body-fn res data ctx)
                                       (or data {:exit (:exit res) :out (:out res) :err (:err res)}))}]}))))

;; ---------------------------------------------------------------- node probes

(def ^:private js-net-probe
  "const net=require('node:net'),s=net.createConnection({host:'1.1.1.1',port:443,timeout:2000});let done=false;const fin=o=>{if(done)return;done=true;console.log(JSON.stringify(o));process.exit(0);};s.on('connect',()=>{s.destroy();fin({blocked:false,code:'CONNECTED'});});s.on('error',e=>fin({blocked:true,code:e.code||'ERROR',message:e.message}));s.on('timeout',()=>{s.destroy();fin({blocked:true,code:'ETIMEDOUT',message:'timeout'});});")

(def ^:private js-ro-probe
  "const fs=require('node:fs');try{fs.writeFileSync('/candidate/.loyly-ro-probe','x');console.log(JSON.stringify({blocked:false,code:'WRITTEN'}));}catch(e){console.log(JSON.stringify({blocked:true,code:e.code||'ERROR',message:e.message}));}")

(def ^:private js-proc-probe
  "const fs=require('node:fs'),txt=fs.readFileSync('/proc/self/status','utf8'),pick=k=>((txt.match(new RegExp('^'+k+':\\\\s*(.+)$','m'))||[])[1]||'').trim(),uid=typeof process.getuid==='function'?process.getuid():-1;console.log(JSON.stringify({uid,gid:typeof process.getgid==='function'?process.getgid():-1,capEff:pick('CapEff'),capPrm:pick('CapPrm'),noNewPrivs:pick('NoNewPrivs'),nodeVersion:process.version}));")

(def ^:private js-boot-helpers
  (str "const {spawn}=require('node:child_process'),fs=require('node:fs'),crypto=require('node:crypto');"
       "async function waitReady(url,ms){const end=Date.now()+ms;while(Date.now()<end){try{const r=await fetch(url);if(r.status===200)return await r.text();}catch{}await new Promise(r=>setTimeout(r,100));}throw new Error('server not ready at '+url);}"
       "function startApp(port,dataFile){return spawn('/tmp/run/start.sh',[String(port)],{env:{...process.env,LOYLY_DATA:dataFile,LOYLY_DATA_FILE:dataFile},stdio:'ignore'});}"
       "async function stopApp(cp){if(!cp||cp.exitCode!==null)return;await new Promise(res=>{cp.once('exit',res);cp.kill('SIGTERM');setTimeout(()=>{try{cp.kill('SIGKILL');}catch{}res();},3000);});}"))

(def ^:private js-latency-probe
  (str js-boot-helpers
       "(async()=>{const url='http://127.0.0.1:8911/',cp=startApp(8911,'/tmp/lat.json');try{await waitReady(url,8000);const samples=[];let ok=0,errors=0;for(let i=0;i<50;i++){const t0=performance.now();try{const r=await fetch(url);await r.text();samples.push(performance.now()-t0);if(r.status>=200&&r.status<500)ok++;else errors++;}catch{errors++;}}samples.sort((a,b)=>a-b);const pct=p=>samples.length?Number(samples[Math.min(samples.length-1,Math.floor((samples.length-1)*p))].toFixed(2)):0;console.log(JSON.stringify({requests:50,ok,errors,min_ms:pct(0),p50_ms:pct(0.5),p95_ms:pct(0.95),p99_ms:pct(0.99),max_ms:pct(1)}));}finally{await stopApp(cp);}})().catch(e=>{console.error(e);process.exit(1);});"))

(def ^:private js-restore-probe
  (str js-boot-helpers ext/js-form-discovery
       "function combos(sels){if(!sels.length)return [{}];const [h,...t]=sels,rest=combos(t),out=[];for(const v of h.opts.slice(0,4))for(const r of rest)out.push({[h.name]:v,...r});return out.slice(0,32);}"
       "(async()=>{const base='http://127.0.0.1:8912',df='/tmp/restore-probe.json',marker='restore-42';let cp=startApp(8912,df);try{const f=parseForm(await waitReady(base+'/',8000));if(!f)throw new Error('no HTML form discovered on /');let saved=false,chosen=null,postStatus=0;for(const c of combos(f.selects)){const params=new URLSearchParams();for(const inp of f.inputs)params.set(inp.name,inp.type==='hidden'&&inp.value?inp.value:marker);for(const [k,v] of Object.entries(c))params.set(k,v);const r=await fetch(base+f.action,{method:'POST',headers:{'content-type':'application/x-www-form-urlencoded'},body:params.toString()});postStatus=r.status;await r.text();if((await (await fetch(base+'/')).text()).includes(marker)&&fs.existsSync(df)){saved=true;chosen=c;break;}}if(!saved)throw new Error('no form submission persisted marker '+marker);const shaBefore=crypto.createHash('sha256').update(fs.readFileSync(df)).digest('hex');await stopApp(cp);cp=startApp(8912,df);const hAfter=await waitReady(base+'/',8000),shaAfter=crypto.createHash('sha256').update(fs.readFileSync(df)).digest('hex');console.log(JSON.stringify({action:f.action,chosen,post_status:postStatus,marker,persisted_before:saved,restored_after_restart:hAfter.includes(marker)&&shaBefore===shaAfter,data_sha256_match:shaBefore===shaAfter,data_sha256:shaAfter}));}finally{await stopApp(cp);}})().catch(e=>{console.error(e);process.exit(1);});"))

(def ^:private js-fuzz-probe
  (str js-boot-helpers
       "(async()=>{const base='http://127.0.0.1:8913',cp=startApp(8913,'/tmp/fuzz.json');try{const h0=await waitReady(base+'/',8000),act=(h0.match(/<form[^>]*action=[\"']([^\"']+)[\"']/i)||[])[1]||'/bookings',xss='<script>alert(1)</script>',cases=[['POST',act,{'content-type':'application/json'},'{not-json'],['POST',act,{'content-type':'application/json'},'{\"a\":'],['POST',act,{'content-type':'application/json'},'null'],['POST',act,{'content-type':'application/json'},'[]'],['POST',act,{'content-type':'application/json'},'\"\"'],['POST',act,{'content-type':'application/x-www-form-urlencoded'},''],['POST',act,{'content-type':'application/x-www-form-urlencoded'},'household='+'A'.repeat(32768)],['POST',act,{'content-type':'application/x-www-form-urlencoded'},'household='+encodeURIComponent(xss)],['POST',act,{'content-type':'application/x-www-form-urlencoded'},'household='+encodeURIComponent(\"' OR 1=1 --\")],['POST',act,{'content-type':'application/x-www-form-urlencoded'},'household=%00%01%02&weekday=Noday&start=99:99'],['POST',act,{'content-type':'application/x-www-form-urlencoded'},'household=%E2%80%AEtest&resource=..%2F..%2Fetc'],['POST',act,{'content-type':'text/plain'},'raw-plain-body'],['GET','/../../../etc/passwd',{},null],['GET','/%FF%FE%00',{},null],['GET',act+'/nonexistent-id-9999',{},null],['DELETE',act+'/../../etc/passwd',{},null],['PUT',act,{'content-type':'application/json'},'{}'],['PATCH',act,{'content-type':'application/json'},'{}'],['POST','/nonexistent-endpoint',{'content-type':'application/json'},'{}'],['GET','/?q='+encodeURIComponent(xss),{},null]];const statuses=[];let fiveXx=0;for(const [m,p,h,b] of cases){const opts={method:m,headers:h};if(b!==null)opts.body=b;const r=await fetch(base+p,opts);await r.text();statuses.push({method:m,path:p.slice(0,40),status:r.status});if(r.status>=500)fiveXx++;}const fin=await fetch(base+'/'),finBody=await fin.text();console.log(JSON.stringify({cases_sent:cases.length,five_xx_count:fiveXx,server_alive:cp.exitCode===null,final_get_status:fin.status,xss_reflected:finBody.includes(xss),statuses}));}finally{await stopApp(cp);}})().catch(e=>{console.error(e);process.exit(1);});"))

;; ---------------------------------------------------------------- core checks

(defn- check-lint [{:keys [repo out-dir] :as ctx}]
  (let [res (run-cmd [(plat/path repo "bin" "loyly-clj") "analyze"] repo)
        out (str (:out res) "\n" (:err res))
        [_ errs warns] (re-find #"errors:\s*(\d+),\s*warnings:\s*(\d+)" out)
        [_ ns-cnt] (re-find #"analyze:deps OK \((\d+) namespaces" out)
        [_ reach tot] (re-find #"reachable (\d+)/(\d+) namespaces" out)
        [_ dupes] (re-find #"(\d+) advisory groups" out)
        ok? (and (zero? (:exit res)) (= errs "0") (= warns "0"))]
    (write-result!
     out-dir
     {:name "Static analyzer and clj-kondo lint report zero errors, cycles, or dead code"
      :lifecycle "pre-production" :technique "lint" :tool "clj-kondo"
      :status (if ok? "passed" "failed")
      :message (if ok? (str "0 errors, 0 warnings, " reach "/" tot " namespaces reachable, 0 cycles")
                   (str "analyze failed (exit " (:exit res) ")"))
      :start (:start res) :stop (:stop res) :labels (common-labels ctx)
      :parameters [{"name" "errors" "value" (or errs "?")} {"name" "warnings" "value" (or warns "?")}
                   {"name" "namespaces" "value" (or ns-cnt "?")}
                   {"name" "reachable" "value" (str (or reach "?") "/" (or tot "?"))}
                   {"name" "duplicateGroups" "value" (or dupes "?")}
                   {"name" "durationMs" "value" (str (:duration-ms res))}]
      :attachment-payloads [{:name "Static analysis summary"
                             :body {:exit (:exit res) :errors errs :warnings warns :namespaces ns-cnt
                                    :reachable reach :total tot :dupes dupes :output (str/trim out)}}]})))

(defn- check-regression [{:keys [repo out-dir] :as ctx}]
  (let [res (run-cmd [(plat/path repo "bin" "loyly-clj") "spec"] repo)
        [_ passed total] (re-find #"spec OK \((\d+)/(\d+) Gherkin scenarios" (str (:out res)))
        ok? (and (zero? (:exit res)) (some? passed) (= passed total))]
    (write-result!
     out-dir
     {:name "Executable Gherkin specification suite passes all scenarios"
      :lifecycle "pre-production" :technique "regression" :tool "loyly-clj spec"
      :status (if ok? "passed" "failed")
      :message (if ok? (str passed "/" total " Gherkin scenarios verified")
                   (str "spec check failed (exit " (:exit res) ")"))
      :start (:start res) :stop (:stop res) :labels (common-labels ctx)
      :parameters [{"name" "scenariosPassed" "value" (or passed "0")}
                   {"name" "scenariosTotal" "value" (or total "0")}
                   {"name" "durationMs" "value" (str (:duration-ms res))}]
      :attachment-payloads [{:name "Executable Gherkin spec log"
                             :body {:exit (:exit res) :passed passed :total total
                                    :duration_ms (:duration-ms res)
                                    :tail (vec (take-last 25 (str/split-lines (str (:out res)))))}}]})))

(defn- check-unit [{:keys [out-dir] :as ctx}]
  (let [res (run-compose-sh ctx "cp -R /candidate /tmp/run && /tmp/run/test.sh")
        out (str (:out res))
        [_ tests] (re-find #"(?m)^# tests (\d+)" out)
        [_ pass] (re-find #"(?m)^# pass (\d+)" out)
        [_ fail] (re-find #"(?m)^# fail (\d+)" out)
        [_ dur] (re-find #"(?m)^# duration_ms ([0-9.]+)" out)
        ok? (and (zero? (:exit res)) (= fail "0") (some? tests) (pos? (plat/parse-long-strict tests)))]
    (write-result!
     out-dir
     {:name "Candidate unit test suite passes inside offline Docker Compose sandbox"
      :lifecycle "pre-production" :technique "unit" :tool "node:test"
      :status (if ok? "passed" "failed")
      :message (if ok? (str pass "/" tests " tests passed in " dur "ms inside offline Compose sandbox")
                   (str "candidate unit tests failed (exit " (:exit res) ")"))
      :start (:start res) :stop (:stop res) :labels (common-labels ctx)
      :parameters [{"name" "tests" "value" (or tests "0")} {"name" "pass" "value" (or pass "0")}
                   {"name" "fail" "value" (or fail "?")} {"name" "runnerDurationMs" "value" (or dur "0")}]
      :attachment-payloads [{:name "Candidate node:test TAP output"
                             :body {:exit (:exit res) :tests tests :pass pass :fail fail
                                    :duration_ms dur :tap out}}]})))

(defn- check-coverage [{:keys [out-dir] :as ctx}]
  (let [res (run-compose-sh
             ctx
             "cp -R /candidate /tmp/run && cd /tmp/run && files=$(find /tmp/run -maxdepth 3 -name '*.test.mjs' -not -path '*/node_modules/*' | sort) && test -n \"$files\" && node --test --experimental-test-coverage $files")
        out (str (:out res))
        [_ line-pct branch-pct funcs-pct]
        (re-find #"(?m)^#\s+all files\s+\|\s+([0-9.]+)\s+\|\s+([0-9.]+)\s+\|\s+([0-9.]+)\s+\|" out)
        ok? (and (zero? (:exit res)) (some? line-pct))]
    (write-result!
     out-dir
     {:name "Candidate code coverage is measured across lines, branches, and functions"
      :lifecycle "pre-production" :technique "coverage" :tool "node:test"
      :status (if ok? "passed" "failed")
      :message (if ok? (str "Measured coverage: " line-pct "% lines, " branch-pct "% branches, " funcs-pct "% functions")
                   (str "coverage measurement failed (exit " (:exit res) ")"))
      :start (:start res) :stop (:stop res) :labels (common-labels ctx)
      :parameters [{"name" "linePct" "value" (or line-pct "0")} {"name" "branchPct" "value" (or branch-pct "0")}
                   {"name" "funcsPct" "value" (or funcs-pct "0")} {"name" "durationMs" "value" (str (:duration-ms res))}]
      :attachment-payloads [{:name "Node experimental test coverage report"
                             :body {:exit (:exit res) :line_pct line-pct :branch_pct branch-pct
                                    :funcs_pct funcs-pct :report (str/trim out)}}]})))

(defn- check-deploy-config [{:keys [repo cycle image out-dir] :as ctx}]
  (let [t0 (plat/now-ms)
        receipt (cycle-oci/verify-filed-receipt repo cycle)
        target-img (or image (get receipt "image"))
        insp (run-cmd ["docker" "image" "inspect" target-img])
        parsed (when (zero? (:exit insp)) (first (hjson/read-json (:out insp))))
        labels (get-in parsed ["Config" "Labels"] {})
        img-id (get parsed "Id")
        expected-pairs (into [["image_id" (get receipt "image_id") img-id]]
                             (for [[rk lk] [["cycle" "io.loyly.cycle"] ["slice" "io.loyly.slice"]
                                            ["score" "io.loyly.score"] ["panel_outcome" "io.loyly.panel-outcome"]
                                            ["candidate_sha256" "io.loyly.candidate-sha256"]
                                            ["checklist_sha256" "io.loyly.checklist-sha256"]
                                            ["scores_sha256" "io.loyly.scores-sha256"]
                                            ["source_commit" "org.opencontainers.image.revision"]]]
                               [lk (get receipt rk) (get labels lk)]))
        mismatches (vec (for [[k exp act] expected-pairs :when (not= exp act)]
                          {"field" k "expected" exp "actual" act}))
        ok? (and (zero? (:exit insp)) (empty? mismatches))]
    (write-result!
     out-dir
     {:name "OCI image metadata labels and image_id match filed harness/cycles receipt"
      :lifecycle "deploy" :technique "configuration" :tool "loyly-clj cycle-oci"
      :status (if ok? "passed" "failed")
      :message (if ok? (str (count expected-pairs) "/" (count expected-pairs) " OCI labels and image_id match filed oci.json")
                   (str "OCI configuration mismatch: " (count mismatches) " field(s) drifted"))
      :start t0 :stop (plat/now-ms) :labels (common-labels ctx)
      :parameters [{"name" "image" "value" target-img} {"name" "imageId" "value" (str img-id)}
                   {"name" "labelsChecked" "value" (str (count expected-pairs))}
                   {"name" "mismatches" "value" (str (count mismatches))}]
      :attachment-payloads [{:name "OCI label and receipt verification"
                             :body {:image target-img :image_id img-id :checked (count expected-pairs)
                                    :mismatches mismatches :labels labels}}]})))

(defn- check-audit-trail [{:keys [repo cycle app-dir cycle-dir contract-file layout-dir infra-state-layout out-dir] :as ctx}]
  (let [t0 (plat/now-ms)
        receipt (cycle-oci/verify-filed-receipt repo cycle)
        filed-dir (plat/path repo "harness" "cycles" cycle)
        filed-cl (d/file-sha256 (plat/path filed-dir "checklist.json"))
        filed-sc (d/file-sha256 (plat/path filed-dir "scores.json"))
        staged (when (and cycle-dir (plat/directory? cycle-dir)) (cycle-oci/validate-cycle-dir cycle-dir))
        cand-sha (when (and app-dir (plat/directory? app-dir)) (plat/tree-digest app-dir "impl"))
        contract (when (and contract-file (plat/regular-file? contract-file))
                   (hjson/read-json (plat/read-text contract-file)))
        ref-layout (or infra-state-layout layout-dir)
        prov-ver (when (and ref-layout (plat/directory? ref-layout) (get receipt "provenance_manifest_digest"))
                   (try (cycle-oci/verify-provenance-layout ref-layout)
                        (catch #?(:clj Exception :cljs :default) e {"ok" false "error" (ex-message e)})))
        infra-ver (when (and ref-layout (plat/directory? ref-layout) (get receipt "infra_state_manifest_digest"))
                    (try (cycle-oci/verify-infra-state-layout ref-layout)
                         (catch #?(:clj Exception :cljs :default) e {"ok" false "error" (ex-message e)})))
        links (cond-> [{"name" "oci.checklist_sha256 == filed checklist.json" "match" (= (get receipt "checklist_sha256") filed-cl)}
                       {"name" "oci.scores_sha256 == filed scores.json" "match" (= (get receipt "scores_sha256") filed-sc)}]
                staged (conj {"name" "staged /cycle/checklist.json == filed checklist.json" "match" (= (:checklist-sha256 staged) filed-cl)}
                             {"name" "staged /cycle/scores.json == filed scores.json" "match" (= (:scores-sha256 staged) filed-sc)})
                cand-sha (conj {"name" "candidate tree digest == oci.candidate_sha256" "match" (= cand-sha (get receipt "candidate_sha256"))})
                (get-in contract ["source" "checklist_sha256"])
                (conj {"name" "approved-contract checklist_sha256 == filed checklist.json" "match" (= (get-in contract ["source" "checklist_sha256"]) filed-cl)})
                (get-in contract ["source" "commit"])
                (conj {"name" "approved-contract source.commit == oci.source_commit" "match" (= (get-in contract ["source" "commit"]) (get receipt "source_commit"))})
                prov-ver
                (conj {"name" "oci.provenance_manifest_digest == OCI 1.1 provenance referrer"
                       "match" (and (true? (get prov-ver "ok"))
                                    (= (get receipt "provenance_manifest_digest")
                                       (get prov-ver "provenance_manifest_digest")))})
                infra-ver
                (conj {"name" "oci.infra_state_manifest_digest == OCI 1.1 infra-state referrer"
                       "match" (and (true? (get infra-ver "ok"))
                                    (= (get receipt "infra_state_manifest_digest")
                                       (get infra-ver "infra_state_manifest_digest"))
                                    (= (get receipt "infra_state_sha256")
                                       (get infra-ver "infra_state_sha256")))}))
        drift (count (remove #(true? (get % "match")) links))
        ok? (zero? drift)]
    (write-result!
     out-dir
     {:name "Cryptographic digest chain binds contract, candidate, staged /cycle, scores, and OCI receipt"
      :lifecycle "post-release" :technique "audit-trail" :tool "loyly-clj"
      :status (if ok? "passed" "failed")
      :message (if ok? (str (count links) "/" (count links) " digest bindings verified with 0 drift")
                   (str drift " digest binding(s) drifted"))
      :start t0 :stop (plat/now-ms) :labels (common-labels ctx)
      :parameters (cond-> [{"name" "bindingsChecked" "value" (str (count links))}
                           {"name" "driftCount" "value" (str drift)}
                           {"name" "scoresSha256" "value" filed-sc}
                           {"name" "candidateSha256" "value" (str (or cand-sha (get receipt "candidate_sha256")))}]
                    (get receipt "infra_state_manifest_digest")
                    (conj {"name" "infraStateManifestDigest" "value" (str (get receipt "infra_state_manifest_digest"))}))
      :attachment-payloads [{:name "Cryptographic audit trail report"
                             :body (cond-> {:cycle cycle :bindings links :drift_count drift
                                            :filed_checklist_sha256 filed-cl :filed_scores_sha256 filed-sc
                                            :candidate_sha256 cand-sha}
                                     prov-ver (assoc :provenance_referrer prov-ver)
                                     infra-ver (assoc :infra_state_referrer infra-ver))}]})))

(def ^:private core-probe-specs
  {"formal-verification"
   {:name "Formal examiner proves all sorts, properties, and cycle invariants"
    :lifecycle "pre-production" :technique "formal-verification" :tool "loyly-clj formal"
    :run (fn [{:keys [repo]}] (run-cmd [(plat/path repo "bin" "loyly-clj") "formal"] repo))
    :ok? (fn [_ d _] (true? (get d "ok")))
    :ok-msg (fn [_ d _] (str (get d "sorts") " sorts, " (get d "properties") " properties, "
                             (count (get d "invariants")) " invariants, "
                             (count (get-in d ["cycle" "invariants"])) " cycle conditions"))
    :fail-msg (fn [r _ _] (str "formal examiner failed (exit " (:exit r) ")"))
    :params (fn [r d _] [{"name" "sorts" "value" (str (get d "sorts" 0))}
                         {"name" "properties" "value" (str (get d "properties" 0))}
                         {"name" "invariants" "value" (str (count (get d "invariants" [])))}
                         {"name" "cycleConditions" "value" (str (count (get-in d ["cycle" "invariants"] [])))}
                         {"name" "registryDigest" "value" (str (get d "registry-digest" ""))}
                         {"name" "durationMs" "value" (str (:duration-ms r))}])
    :attachment "Formal verification certificate"}

   "type-check"
   {:name "TypeScript compiler type-checks harness/pi-durable with zero diagnostics"
    :lifecycle "pre-production" :technique "type-check" :tool "TypeScript"
    :run (fn [{:keys [repo]}] (run-cmd ["npm" "--prefix" (plat/path repo "harness" "pi-durable") "run" "check"] repo))
    :ok? (fn [_ _ _] true)
    :ok-msg (fn [r _ _] (str "tsc -p tsconfig.json exited 0 in " (:duration-ms r) "ms"))
    :fail-msg (fn [r _ _] (str "tsc failed (exit " (:exit r) ")"))
    :params (fn [r _ _] [{"name" "exitCode" "value" (str (:exit r))}
                         {"name" "durationMs" "value" (str (:duration-ms r))}])
    :attachment "TypeScript type-check output"
    :body-fn (fn [r _ _] {:exit (:exit r) :duration_ms (:duration-ms r)
                          :out (str/trim (:out r)) :err (str/trim (:err r))})}

   "network-isolation"
   {:name "Offline Docker Compose default network blocks external TCP egress"
    :lifecycle "pre-production" :technique "network-isolation" :tool "docker-compose"
    :run (fn [ctx] (run-compose-sh ctx (str "node -e " (pr-str js-net-probe))))
    :ok? (fn [_ d _] (true? (get d "blocked")))
    :ok-msg (fn [_ d _] (str "Egress to 1.1.1.1:443 blocked (" (get d "code") ")"))
    :fail-msg (fn [_ d _] (str "External egress was not blocked: " (pr-str d)))
    :params [["target" (constantly "1.1.1.1:443") ""] ["blocked" "blocked" :bool] ["errno" "code" "NONE"]]
    :attachment "Network isolation probe result"}

   "runtime-file-activity"
   {:name "Read-only candidate mount refuses filesystem mutation inside sandbox"
    :lifecycle "pre-production" :technique "runtime-file-activity" :tool "docker-compose"
    :run (fn [ctx] (run-compose-sh ctx (str "node -e " (pr-str js-ro-probe))))
    :ok? (fn [_ d _] (and (true? (get d "blocked")) (contains? #{"EROFS" "EACCES" "EPERM"} (get d "code"))))
    :ok-msg (fn [_ d _] (str "Write to /candidate refused by kernel (" (get d "code") ")"))
    :fail-msg (fn [_ d _] (str "Read-only candidate mount check failed: " (pr-str d)))
    :params [["mountPath" (constantly "/candidate") ""] ["blocked" "blocked" :bool] ["errno" "code" "NONE"]]
    :attachment "Read-only mount write probe"}

   "runtime-process-activity"
   {:name "Sandbox process runs non-root with zero effective Linux capabilities"
    :lifecycle "pre-production" :technique "runtime-process-activity" :tool "docker-compose"
    :run (fn [ctx] (run-compose-sh ctx (str "node -e " (pr-str js-proc-probe))))
    :ok? (fn [_ d _] (let [uid (get d "uid")]
                       (and (integer? uid) (pos? uid)
                            (= (get d "capEff") "0000000000000000")
                            (= (get d "capPrm") "0000000000000000"))))
    :ok-msg (fn [_ d _] (str "uid=" (get d "uid") ", CapEff=" (get d "capEff") ", CapPrm=" (get d "capPrm")))
    :fail-msg (fn [_ d _] (str "Process privilege check failed: " (pr-str d)))
    :params [["uid" "uid" ""] ["capEff" "capEff" ""] ["capPrm" "capPrm" ""] ["nodeVersion" "nodeVersion" ""]]
    :attachment "Process /proc/self/status snapshot"}

   "service-latency"
   {:name "Live HTTP service latency is measured over 50 sequential requests"
    :lifecycle "pre-production" :technique "service-latency" :tool "Node.js"
    :run (fn [ctx] (run-compose-sh ctx (str "cp -R /candidate /tmp/run && node -e " (pr-str js-latency-probe))))
    :ok? (fn [_ d _] (and (= (get d "ok") 50) (= (get d "errors") 0)))
    :ok-msg (fn [_ d _] (str "50/50 requests OK; p50=" (get d "p50_ms") "ms, p95=" (get d "p95_ms")
                             "ms, p99=" (get d "p99_ms") "ms, max=" (get d "max_ms") "ms (observational)"))
    :fail-msg (fn [r _ _] (str "Latency probe failed (exit " (:exit r) "): " (str/trim (:err r))))
    :params [["requests" "requests" 0] ["okCount" "ok" 0] ["p50Ms" "p50_ms" 0]
             ["p95Ms" "p95_ms" 0] ["p99Ms" "p99_ms" 0] ["maxMs" "max_ms" 0]]
    :attachment "HTTP service latency distribution"}

   "restore-verification"
   {:name "Persisted state and data digest survive SIGTERM and cold server restart"
    :lifecycle "pre-production" :technique "restore-verification" :tool "Node.js"
    :run (fn [ctx] (run-compose-sh ctx (str "cp -R /candidate /tmp/run && node -e " (pr-str js-restore-probe))))
    :ok? (fn [_ d _] (and (true? (get d "persisted_before")) (true? (get d "restored_after_restart"))
                          (true? (get d "data_sha256_match"))))
    :ok-msg (fn [_ d _] (str "Marker restored after SIGTERM restart via " (get d "action") " (data sha256 match)"))
    :fail-msg (fn [r _ _] (str "Restore verification failed (exit " (:exit r) "): " (str/trim (:err r))))
    :params [["formAction" "action" ""] ["postStatus" "post_status" 0]
             ["dataSha256Match" "data_sha256_match" :bool] ["restoredAfterRestart" "restored_after_restart" :bool]]
    :attachment "Restart persistence verification evidence"}

   "fuzz"
   {:name "Candidate HTTP endpoints survive 20 adversarial and malformed payloads without 5xx or XSS"
    :lifecycle "pre-production" :technique "fuzz" :tool "Node.js"
    :run (fn [ctx] (run-compose-sh ctx (str "cp -R /candidate /tmp/run && node -e " (pr-str js-fuzz-probe))))
    :ok? (fn [_ d _] (and (= (get d "five_xx_count") 0) (true? (get d "server_alive"))
                          (= (get d "final_get_status") 200) (false? (get d "xss_reflected"))))
    :ok-msg (fn [_ d _] (str (get d "cases_sent") " adversarial payloads handled with 0 5xx responses, process alive, XSS escaped"))
    :fail-msg (fn [r d _] (str "Fuzz probe failed (exit " (:exit r) "): " (pr-str d)))
    :params [["casesSent" "cases_sent" 0] ["fiveXxCount" "five_xx_count" -1]
             ["serverAlive" "server_alive" :bool] ["xssReflected" "xss_reflected" :bool]]
    :attachment "HTTP fuzzing matrix"}

   "smoke"
   {:name "Packaged cycle OCI image boots offline non-root, serves HTTP 200, and holds raw /cycle evidence"
    :lifecycle "deploy" :technique "smoke" :tool "docker"
    :run (fn [{:keys [image port]}]
           (when (or (not (string? image)) (str/blank? image))
             (throw (ex-info "deploy smoke check requires image in spec" {})))
           (let [p (or port 8901)
                 js (str "const {spawn}=require('node:child_process'),fs=require('node:fs'),crypto=require('node:crypto'),st=fs.readFileSync('/proc/self/status','utf8'),capEff=((st.match(/^CapEff:\\s*(.+)$/m)||[])[1]||'').trim(),uid=typeof process.getuid==='function'?process.getuid():-1,hasReport=fs.existsSync('/cycle/allure-report'),scoresSha=crypto.createHash('sha256').update(fs.readFileSync('/cycle/scores.json')).digest('hex'),resultsCount=fs.readdirSync('/cycle/allure-results').filter(f=>f.endsWith('-result.json')).length,cp=spawn('/app/start.sh',['" p "'],{env:{...process.env,LOYLY_DATA:'/tmp/smoke.json',LOYLY_DATA_FILE:'/tmp/smoke.json'},stdio:'ignore'});(async()=>{let status=0,bodyLen=0;const end=Date.now()+8000;while(Date.now()<end){try{const r=await fetch('http://127.0.0.1:" p "/');status=r.status;bodyLen=(await r.text()).length;if(status===200)break;}catch{}await new Promise(r=>setTimeout(r,100));}try{cp.kill('SIGTERM');}catch{}console.log(JSON.stringify({uid,capEff,hasReport,scoresSha,resultsCount,httpStatus:status,bodyLen}));})().catch(e=>{try{cp.kill('SIGKILL');}catch{}console.error(e);process.exit(1);});")]
             (run-cmd ["docker" "run" "--rm" "--network" "none" "--cap-drop" "ALL"
                       "--init" "--entrypoint" "node" image "-e" js])))
    :ok? (fn [_ d _] (and (integer? (get d "uid")) (pos? (get d "uid"))
                          (= (get d "capEff") "0000000000000000") (false? (get d "hasReport"))
                          (= (get d "httpStatus") 200) (pos? (or (get d "bodyLen") 0))
                          (pos? (or (get d "resultsCount") 0))))
    :ok-msg (fn [_ d ctx] (str (:image ctx) " booted offline (uid=" (get d "uid") ", HTTP 200, "
                               (get d "resultsCount") " raw Allure results, no allure-report/)"))
    :fail-msg (fn [r _ _] (str "OCI deploy smoke failed (exit " (:exit r) "): " (str/trim (:err r))))
    :params (fn [_ d ctx] [{"name" "image" "value" (:image ctx)}
                           {"name" "uid" "value" (str (get d "uid"))}
                           {"name" "httpStatus" "value" (str (get d "httpStatus" 0))}
                           {"name" "rawAllureResults" "value" (str (get d "resultsCount" 0))}
                           {"name" "hasAllureReport" "value" (str (boolean (get d "hasReport")))}])
    :attachment "OCI deploy smoke snapshot"}})

(def ^:private check-runners
  (merge
   (into {} (map (fn [[k spec]] [k (make-probe spec)]) core-probe-specs))
   {"lint" check-lint "regression" check-regression "unit" check-unit
    "coverage" check-coverage "configuration" check-deploy-config "audit-trail" check-audit-trail}
   (ext/build-runners
    {:write-result! write-result! :make-probe make-probe :run-cmd run-cmd
     :run-compose-sh run-compose-sh :last-json-line last-json-line
     :common-labels common-labels :js-boot-helpers js-boot-helpers})))

(defn resolve-checks
  "Expand :techniques/:checks, :profile, :lifecycle, or legacy :suite into validated Allure technique IDs."
  [{:keys [profile lifecycle suite techniques checks]}]
  (let [explicit (or (seq techniques) (seq checks))
        selected (cond
                   explicit (vec explicit)
                   profile
                   (or (when (= profile "all") ALL-CHECKS)
                       (get PROFILES profile)
                       (get BY-LIFECYCLE profile)
                       (throw (ex-info (str "unknown measurement profile: " profile
                                            " (valid: " (str/join ", " (keys PROFILES)) ", all)")
                                       {:profile profile})))
                   lifecycle
                   (or (get BY-LIFECYCLE lifecycle)
                       (throw (ex-info (str "unknown Allure lifecycle: " lifecycle) {:lifecycle lifecycle})))
                   :else
                   (or (get {"pre-build" PRE-BUILD-CHECKS "post-build" POST-BUILD-CHECKS "all" ALL-CHECKS} suite)
                       (get PROFILES suite)
                       (get BY-LIFECYCLE suite)
                       (get PROFILES DEFAULT-PROFILE)))]
    (doseq [c selected]
      (when-not (contains? check-runners c)
        (throw (ex-info (str "unknown measurement check: " c " (valid: " (str/join ", " ALL-CHECKS) ")")
                        {:check c}))))
    selected))

(defn run-suite!
  "Execute selected live Allure measurements and write validated results to :out-dir."
  [{:keys [out-dir] :as ctx}]
  (when (or (not (string? out-dir)) (str/blank? out-dir))
    (throw (ex-info "measure spec requires a non-blank out_dir" {})))
  (let [results (mapv #((get check-runners %) ctx) (resolve-checks ctx))
        passed (count (filter #(= "passed" (get % "status")) results))
        label-vals (fn [k] (vec (distinct (for [r results l (get r "labels") :when (= k (get l "name"))]
                                            (get l "value")))))]
    (array-map
     "schema" SCHEMA
     "out_dir" (plat/absolutize out-dir)
     "total" (count results)
     "passed" passed
     "failed" (- (count results) passed)
     "lifecycles" (label-vals "lifecycle")
     "techniques" (label-vals "technique")
     "results" (mapv (fn [r]
                       (array-map
                        "uuid" (get r "uuid")
                        "name" (get r "name")
                        "status" (get r "status")
                        "lifecycle" (some #(when (= "lifecycle" (get % "name")) (get % "value")) (get r "labels"))
                        "technique" (some #(when (= "technique" (get % "name")) (get % "value")) (get r "labels"))
                        "message" (get-in r ["statusDetails" "message"])))
                     results))))

;; ---------------------------------------------------------------- summary / diff

(defn- label-values [result k]
  (for [l (or (get result "labels") []) :when (= k (get l "name"))] (get l "value")))

(defn- parse-num-prefix [s]
  (when (string? s)
    (when-let [m (re-find #"^-?\d+(?:\.\d+)?" (str/trim s))]
      (try (plat/parse-double-strict m) (catch #?(:clj Exception :cljs :default) _ nil)))))

(defn summarize-dirs
  "Validate and aggregate raw *-result.json files across one or more Allure directories."
  [dirs]
  (when (empty? dirs)
    (throw (ex-info "summarize-dirs requires at least one Allure results directory" {})))
  (let [entries
        (vec (mapcat
              (fn [dir]
                (let [abs (plat/absolutize dir)]
                  (when-not (plat/directory? abs)
                    (throw (ex-info (str "Allure results directory does not exist: " abs) {:dir abs})))
                  (for [p (sort (plat/list-dir abs))
                        :let [fname (plat/file-name p)]
                        :when (and (plat/regular-file? p) (str/ends-with? fname "-result.json"))]
                    {:dir abs :name fname :result (hjson/read-json (plat/read-text p))})))
              dirs))
        acc (reduce
             (fn [st {:keys [dir name result]}]
               (let [err (try (schema/validate-allure-lifecycle result) nil
                              (catch #?(:clj Exception :cljs :default) e (or (ex-message e) (str e))))
                     miss (for [a (or (get result "attachments") [])
                                :let [src (get a "source")]
                                :when (not (and (string? src) (plat/regular-file? (plat/path dir src))))]
                            {"file" name "source" src})
                     status-k (case (get result "status") "passed" :passed "skipped" :skipped :failed)
                     techs (vec (label-values result "technique"))]
                 (cond-> (-> st
                             (update :missing into miss)
                             (update status-k inc)
                             (update :lifecycles #(reduce (fn [m k] (update m k (fnil inc 0))) % (label-values result "lifecycle")))
                             (update :techniques #(reduce (fn [m k] (update m k (fnil inc 0))) % techs)))
                   err (update :invalid conj {"file" name "error" err})
                   (first techs)
                   (update :kpis into (keep (fn [p]
                                              (when-let [pn (get p "name")]
                                                [(str (first techs) "." pn) (get p "value")]))
                                            (or (get result "parameters") []))))))
             {:invalid [] :missing [] :passed 0 :skipped 0 :failed 0
              :lifecycles (sorted-map) :techniques (sorted-map) :kpis (sorted-map)}
             entries)]
    (array-map
     "schema" "loyly.measure-summary.v1"
     "dirs" (mapv plat/absolutize dirs)
     "total" (count entries)
     "schema_valid" (- (count entries) (count (:invalid acc)))
     "invalid_results" (:invalid acc)
     "missing_attachments" (count (:missing acc))
     "passed" (:passed acc)
     "skipped" (:skipped acc)
     "failed" (:failed acc)
     "lifecycles_covered" (count (:lifecycles acc))
     "lifecycles" (:lifecycles acc)
     "techniques_covered" (count (:techniques acc))
     "techniques" (:techniques acc)
     "kpis" (:kpis acc))))

(defn diff-summaries
  "Compare a baseline measurement summary against a current summary (techniques, lifecycles, KPI deltas)."
  [baseline current]
  (let [b-techs (set (keys (get baseline "techniques")))
        c-techs (set (keys (get current "techniques")))
        b-lcs (set (keys (get baseline "lifecycles")))
        c-lcs (set (keys (get current "lifecycles")))
        b-kpis (or (get baseline "kpis") {})
        c-kpis (or (get current "kpis") {})
        kpi-diffs
        (into (sorted-map)
              (keep (fn [k]
                      (let [bv (get b-kpis k) cv (get c-kpis k)]
                        (when (not= bv cv)
                          (let [bn (parse-num-prefix bv) cn (parse-num-prefix cv)]
                            [k (cond-> (array-map "baseline" bv "current" cv)
                                 (and bn cn)
                                 (assoc "delta" (/ #?(:clj (Math/round (* (- cn bn) 100.0))
                                                      :cljs (js/Math.round (* (- cn bn) 100.0)))
                                                   100.0)))]))))
                    (sort (distinct (concat (keys b-kpis) (keys c-kpis))))))]
    (array-map
     "schema" "loyly.measure-diff.v1"
     "total_delta" (- (get current "total" 0) (get baseline "total" 0))
     "passed_delta" (- (get current "passed" 0) (get baseline "passed" 0))
     "failed_delta" (- (get current "failed" 0) (get baseline "failed" 0))
     "techniques_added" (vec (sort (remove b-techs c-techs)))
     "techniques_removed" (vec (sort (remove c-techs b-techs)))
     "lifecycles_added" (vec (sort (remove b-lcs c-lcs)))
     "lifecycles_removed" (vec (sort (remove c-lcs b-lcs)))
     "kpi_changes" kpi-diffs)))

(defn emit-infra-state-allure!
  "Emit a formal-model-valid Allure deploy/configuration result binding an OCI 1.1
   infra-state referrer layer (pulumi | terraform | kubernetes-sqlite | kubernetes-etcd | aws-cdk)."
  [out-dir {:keys [cycle slice attached summary]}]
  (let [engine (get attached "engine")
        tool (or (get attached "tool") engine "infra")
        stack (or (get attached "stack") "default")
        media-type (get attached "infra_state_media_type")
        layer-digest (get attached "infra_state_digest")
        manifest-digest (get attached "infra_state_manifest_digest")
        subject-digest (get attached "subject_digest")
        size-bytes (get attached "infra_state_size_bytes")
        redacted (boolean (get attached "redacted"))]
    (write-result!
     out-dir
     {:name (str "Infra state (" engine "/" stack ") sealed as verified OCI 1.1 referrer layer")
      :lifecycle "deploy"
      :technique "configuration"
      :tool tool
      :status "passed"
      :message (str "Verified OCI 1.1 " engine " infra-state layer " layer-digest
                    " (" size-bytes " bytes, redacted=" redacted ") bound to " subject-digest)
      :labels (into (common-labels {:cycle cycle :slice slice})
                    [{"name" "infraEngine" "value" (str engine)}
                     {"name" "infraStack" "value" (str stack)}])
      :parameters [{"name" "infraEngine" "value" (str engine)}
                   {"name" "infraStack" "value" (str stack)}
                   {"name" "ociArtifactType" "value" "application/vnd.loyly.infra-state.v1"}
                   {"name" "ociManifestDigest" "value" (str manifest-digest)}
                   {"name" "ociLayerMediaType" "value" (str media-type)}
                   {"name" "ociLayerDigest" "value" (str layer-digest)}
                   {"name" "ociLayerSizeBytes" "value" (str size-bytes)}
                   {"name" "subjectDigest" "value" (str subject-digest)}
                   {"name" "redacted" "value" (str redacted)}]
      :attachment-payloads
      [{:name (str "OCI infra-state layer binding (" engine ")")
        :body (cond-> {"schema" "loyly.allure-infra-state-binding.v1"
                       "engine" engine
                       "tool" tool
                       "stack" stack
                       "redacted" redacted
                       "oci_artifact_type" "application/vnd.loyly.infra-state.v1"
                       "oci_manifest_digest" manifest-digest
                       "subject_digest" subject-digest
                       "layer" {"mediaType" media-type
                                "title" (get attached "infra_state_title")
                                "digest" layer-digest
                                "sha256" (get attached "infra_state_sha256")
                                "size" size-bytes}
                       "layout_dir" (get attached "layout_dir")}
                (map? summary) (assoc "summary" summary))}]})))
