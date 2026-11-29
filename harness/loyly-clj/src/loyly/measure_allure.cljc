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

(def LIFECYCLES
  #{"pre-production" "deploy" "release" "post-release"})

(def DEFAULT-PROFILE "vv-minimal")

(def PROFILES
  "Tiered measurement profiles using exact Allure schema technique names.
   First-cycle ratification uses vv-minimal (plus grader acceptance, blind
   usability, and browser ui-ux); hardening and ops layer on top of the sealed
   OCI image afterward; instrument checks verify the harness itself."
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
  (into ["formal-verification"
         "lint"
         "type-check"
         "regression"
         "unit"
         "coverage"
         "network-isolation"
         "runtime-file-activity"
         "runtime-process-activity"
         "service-latency"
         "restore-verification"
         "fuzz"]
        ext/PRE-BUILD-EXTENDED))

(def POST-BUILD-CHECKS
  (into ["smoke"
         "configuration"
         "audit-trail"]
        ext/POST-BUILD-EXTENDED))

(def BY-LIFECYCLE
  "Measurements grouped by exact Allure schema lifecycle name."
  (array-map
   "pre-production" PRE-BUILD-CHECKS
   "deploy"         ["smoke" "configuration" "workload-health"
                     "recovery-verification" "metrics" "network-connectivity"]
   "release"        ["tap-compare" "promotion-analysis"]
   "post-release"   ["audit-trail"]))

(def ALL-CHECKS
  (into PRE-BUILD-CHECKS POST-BUILD-CHECKS))

(def ^:private attachment-source-re
  #"^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}-attachment\.[A-Za-z0-9]+(?:[._-][A-Za-z0-9]+)*$")

(defn- normalize-params [params]
  (mapv (fn [p]
          (let [nm (str (or (get p "name") (:name p)))
                val (str (if (contains? p "value") (get p "value") (:value p)))
                excl (if (contains? p "excluded")
                       (get p "excluded")
                       (if (contains? p :excluded) (:excluded p) true))]
            (array-map "name" nm "value" val "excluded" (boolean excl))))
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
    [(array-map "name" fallback-name
                "status" status
                "stage" "finished"
                "start" start
                "stop" stop)]))

(defn build-result
  "Construct and formally validate a canonical Allure lifecycle result map."
  [{:keys [uuid name full-name history-id test-case-id lifecycle technique tool
           status stage message start stop labels parameters steps attachments]
    :or {stage "finished"}}]
  (when-not (contains? LIFECYCLES lifecycle)
    (throw (ex-info (str "invalid Allure lifecycle: " lifecycle) {:lifecycle lifecycle})))
  (when (or (not (string? technique)) (str/blank? technique))
    (throw (ex-info "Allure technique label must be a non-empty string" {:technique technique})))
  (when (or (not (string? tool)) (str/blank? tool))
    (throw (ex-info "Allure tool label must be a non-empty string" {:tool tool})))
  (when (or (not (string? name)) (str/blank? name))
    (throw (ex-info "Allure result requires a non-empty name" {:name name})))
  (let [now (plat/now-ms)
        t0 (or start now)
        t1 (max t0 (or stop now))
        rid (or uuid (plat/random-uuid-str))
        id-base (or full-name (str "loyly.measure." lifecycle "." technique))
        atts (vec (or attachments []))]
    (doseq [a atts]
      (let [src (get a "source")]
        (when-not (and (string? src) (re-matches attachment-source-re src))
          (throw (ex-info (str "invalid canonical Allure attachment source: " src) {:attachment a})))))
    (let [base-labels [(array-map "name" "lifecycle" "value" lifecycle)
                       (array-map "name" "technique" "value" technique)
                       (array-map "name" "tool" "value" tool)]
          extra-labels (mapv (fn [l]
                               (array-map "name" (str (or (get l "name") (:name l)))
                                          "value" (str (or (get l "value") (:value l)))))
                             (or labels []))
          result (array-map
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
                  "labels" (into base-labels extra-labels)
                  "parameters" (normalize-params parameters)
                  "steps" (normalize-steps steps name status t0 t1)
                  "attachments" atts)]
      (schema/validate-allure-lifecycle result))))

(defn write-result!
  "Write attachment payloads and a validated {uuid}-result.json into out-dir."
  [out-dir {:keys [attachment-payloads] :as spec}]
  (plat/create-dirs out-dir)
  (let [written-atts
        (mapv (fn [{:keys [name ext type body]}]
                (let [fname (str (plat/random-uuid-str) "-attachment." (or ext "json"))
                      content (if (string? body)
                                body
                                (str (hjson/compact-json body) "\n"))]
                  (plat/write-text (plat/path out-dir fname) content)
                  (array-map "name" name
                             "source" fname
                             "type" (or type "application/json"))))
              (or attachment-payloads []))
        result (build-result (assoc spec :attachments (into (vec (:attachments spec)) written-atts)))
        out-file (plat/path out-dir (str (get result "uuid") "-result.json"))]
    (plat/write-text out-file (str (hjson/compact-json result) "\n"))
    result))

;; ---------------------------------------------------------------- env / exec

(defn- tool-env []
  (let [env (plat/getenv)
        home (or (get env "HOME") "")
        local-bin (when-not (str/blank? home) (plat/path home ".local" "bin"))
        cur-path (or (get env "PATH") "/usr/bin:/bin")
        next-path (if (and local-bin (not (str/includes? cur-path local-bin)))
                    (str local-bin ":" cur-path)
                    cur-path)]
    (assoc env "PATH" next-path)))

(defn- run-cmd [cmd-vec & [dir]]
  (let [t0 (plat/now-ms)
        res (plat/exec-sync cmd-vec (cond-> {:env (tool-env)}
                                      dir (assoc :dir dir)))
        t1 (plat/now-ms)]
    (assoc res :start t0 :stop t1 :duration-ms (- t1 t0))))

(defn- run-compose-sh [{:keys [compose service app-dir image target-image]} sh-script]
  (let [use-image? (and (string? image)
                        (not (str/blank? image))
                        (or target-image
                            (not (and (string? app-dir) (plat/directory? app-dir)))))]
    (if use-image?
      (let [adapted (str/replace sh-script "/candidate" "/app")]
        (run-cmd ["docker" "run" "--rm" "--network" "none" "--cap-drop" "ALL"
                  "--init" "--read-only" "--tmpfs" "/tmp:rw,exec,size=256m"
                  "--entrypoint" "sh" image "-c" adapted]))
      (do
        (when-not (and (string? compose) (plat/regular-file? compose))
          (throw (ex-info (str "missing compose file (or provide sealed OCI image): " compose) {:compose compose})))
        (when-not (and (string? app-dir) (plat/directory? app-dir))
          (throw (ex-info (str "missing app_dir (or provide sealed OCI image): " app-dir) {:app-dir app-dir})))
        (let [t0 (plat/now-ms)
              res (sandbox/exec!
                   {:backend "docker"
                    :compose compose
                    :service (or service sandbox/DEFAULT-COMPOSE-SERVICE)
                    :network "none"
                    :workdir "/tmp"
                    :mounts [{:host app-dir :guest "/candidate" :readonly? true}]
                    :cmd ["sh" "-c" sh-script]})
              t1 (plat/now-ms)]
          (assoc res :start t0 :stop t1 :duration-ms (- t1 t0)))))))

(defn- last-json-line [s]
  (let [lines (->> (str/split-lines (or s ""))
                   (map str/trim)
                   (filter #(str/starts-with? % "{")))]
    (when-let [line (last lines)]
      (try (hjson/read-json line)
           (catch #?(:clj Exception :cljs :default) _ nil)))))

(defn- common-labels [{:keys [cycle slice]}]
  (cond-> [{"name" "suite" "value" "loyly-measurements"}]
    cycle (conj {"name" "tag" "value" (str "@cycle-" cycle)})
    slice (conj {"name" "feature" "value" slice})))

;; ---------------------------------------------------------------- node probes

(def ^:private js-net-probe
  (str
   "const net = require('node:net');"
   "const s = net.createConnection({host:'1.1.1.1',port:443,timeout:2000});"
   "let done = false;"
   "function fin(o){if(done)return;done=true;console.log(JSON.stringify(o));process.exit(0);}"
   "s.on('connect',()=>{s.destroy();fin({blocked:false,code:'CONNECTED'});});"
   "s.on('error',(e)=>fin({blocked:true,code:e.code||'ERROR',message:e.message}));"
   "s.on('timeout',()=>{s.destroy();fin({blocked:true,code:'ETIMEDOUT',message:'timeout'});});"))

(def ^:private js-ro-probe
  (str
   "const fs = require('node:fs');"
   "try{fs.writeFileSync('/candidate/.loyly-ro-probe','x');"
   "console.log(JSON.stringify({blocked:false,code:'WRITTEN'}));}"
   "catch(e){console.log(JSON.stringify({blocked:true,code:e.code||'ERROR',message:e.message}));}"))

(def ^:private js-proc-probe
  (str
   "const fs = require('node:fs');"
   "const txt = fs.readFileSync('/proc/self/status','utf8');"
   "const pick = k => ((txt.match(new RegExp('^'+k+':\\\\s*(.+)$','m'))||[])[1]||'').trim();"
   "const uid = typeof process.getuid==='function'?process.getuid():-1;"
   "console.log(JSON.stringify({uid,gid:typeof process.getgid==='function'?process.getgid():-1,"
   "capEff:pick('CapEff'),capPrm:pick('CapPrm'),noNewPrivs:pick('NoNewPrivs'),nodeVersion:process.version}));"))

(def ^:private js-boot-helpers
  (str
   "const {spawn} = require('node:child_process');"
   "const fs = require('node:fs');"
   "const crypto = require('node:crypto');"
   "async function waitReady(url,ms){"
   "  const end=Date.now()+ms;"
   "  while(Date.now()<end){"
   "    try{const r=await fetch(url);if(r.status===200)return await r.text();}catch{}"
   "    await new Promise(r=>setTimeout(r,100));"
   "  }"
   "  throw new Error('server not ready at '+url);"
   "}"
   "function startApp(port,dataFile){"
   "  return spawn('/tmp/run/start.sh',[String(port)],{env:{...process.env,LOYLY_DATA_FILE:dataFile},stdio:'ignore'});"
   "}"
   "async function stopApp(cp){"
   "  if(!cp||cp.exitCode!==null)return;"
   "  await new Promise(res=>{cp.once('exit',res);cp.kill('SIGTERM');setTimeout(()=>{try{cp.kill('SIGKILL');}catch{}res();},3000);});"
   "}"))

(def ^:private js-latency-probe
  (str
   js-boot-helpers
   "(async()=>{"
   "const port=8911;const url='http://127.0.0.1:'+port+'/';"
   "const cp=startApp(port,'/tmp/lat.json');"
   "try{"
   "  await waitReady(url,8000);"
   "  const samples=[];let ok=0;let errors=0;"
   "  for(let i=0;i<50;i++){"
   "    const t0=performance.now();"
   "    try{const r=await fetch(url);await r.text();const dt=performance.now()-t0;samples.push(dt);if(r.status>=200&&r.status<500)ok++;else errors++;}"
   "    catch{errors++;}"
   "  }"
   "  samples.sort((a,b)=>a-b);"
   "  const pct=p=>samples.length?Number(samples[Math.min(samples.length-1,Math.floor((samples.length-1)*p))].toFixed(2)):0;"
   "  console.log(JSON.stringify({requests:50,ok,errors,min_ms:pct(0),p50_ms:pct(0.5),p95_ms:pct(0.95),p99_ms:pct(0.99),max_ms:pct(1)}));"
   "}finally{await stopApp(cp);}"
   "})().catch(e=>{console.error(e);process.exit(1);});"))

(def ^:private js-restore-probe
  (str
   js-boot-helpers
   "function parseForm(html){"
   "  const fm=html.match(/<form[^>]*method=[\"']?post[\"']?[^>]*>[\\s\\S]*?<\\/form>/i)||html.match(/<form[^>]*>[\\s\\S]*?<\\/form>/i);"
   "  if(!fm)return null;"
   "  const form=fm[0];"
   "  const act=(form.match(/action=[\"']([^\"']+)[\"']/i)||[])[1]||'/';"
   "  const inputs=[...form.matchAll(/<input[^>]*name=[\"']([^\"']+)[\"'][^>]*>/gi)].map(m=>m[1]);"
   "  const selects=[...form.matchAll(/<select[^>]*name=[\"']([^\"']+)[\"'][^>]*>([\\s\\S]*?)<\\/select>/gi)].map(m=>({name:m[1],opts:[...m[2].matchAll(/<option[^>]*value=[\"']([^\"']*)[\"']/gi)].map(o=>o[1]).filter(Boolean)}));"
   "  return {action:act,inputs,selects};"
   "}"
   "function combos(sels){"
   "  if(!sels.length)return [{}];"
   "  const [h,...t]=sels;const rest=combos(t);const out=[];"
   "  for(const v of h.opts.slice(0,4))for(const r of rest)out.push({[h.name]:v,...r});"
   "  return out.slice(0,32);"
   "}"
   "(async()=>{"
   "const port=8912;const base='http://127.0.0.1:'+port;const df='/tmp/restore-probe.json';const marker='restore-42';"
   "let cp=startApp(port,df);"
   "try{"
   "  const h0=await waitReady(base+'/',8000);"
   "  const f=parseForm(h0);if(!f)throw new Error('no HTML form discovered on /');"
   "  let saved=false;let chosen=null;let postStatus=0;"
   "  for(const c of combos(f.selects)){"
   "    const params=new URLSearchParams();"
   "    for(const inp of f.inputs)params.set(inp,marker);"
   "    for(const [k,v] of Object.entries(c))params.set(k,v);"
   "    const r=await fetch(base+f.action,{method:'POST',headers:{'content-type':'application/x-www-form-urlencoded'},body:params.toString()});"
   "    postStatus=r.status;await r.text();"
   "    const h1=await (await fetch(base+'/')).text();"
   "    if(h1.includes(marker)&&fs.existsSync(df)){saved=true;chosen=c;break;}"
   "  }"
   "  if(!saved)throw new Error('no form submission persisted marker '+marker);"
   "  const shaBefore=crypto.createHash('sha256').update(fs.readFileSync(df)).digest('hex');"
   "  await stopApp(cp);cp=null;"
   "  cp=startApp(port,df);"
   "  const hAfter=await waitReady(base+'/',8000);"
   "  const shaAfter=crypto.createHash('sha256').update(fs.readFileSync(df)).digest('hex');"
   "  const restored=hAfter.includes(marker)&&shaBefore===shaAfter;"
   "  console.log(JSON.stringify({action:f.action,chosen,post_status:postStatus,marker,persisted_before:saved,restored_after_restart:restored,data_sha256_match:shaBefore===shaAfter,data_sha256:shaAfter}));"
   "}finally{await stopApp(cp);}"
   "})().catch(e=>{console.error(e);process.exit(1);});"))

(def ^:private js-fuzz-probe
  (str
   js-boot-helpers
   "(async()=>{"
   "const port=8913;const base='http://127.0.0.1:'+port;"
   "const cp=startApp(port,'/tmp/fuzz.json');"
   "try{"
   "  const h0=await waitReady(base+'/',8000);"
   "  const act=(h0.match(/<form[^>]*action=[\"']([^\"']+)[\"']/i)||[])[1]||'/bookings';"
   "  const xss='<script>alert(1)</script>';"
   "  const cases=["
   "    ['POST',act,{'content-type':'application/json'},'{not-json'],"
   "    ['POST',act,{'content-type':'application/json'},'{\"a\":'],"
   "    ['POST',act,{'content-type':'application/json'},'null'],"
   "    ['POST',act,{'content-type':'application/json'},'[]'],"
   "    ['POST',act,{'content-type':'application/json'},'\"\"'],"
   "    ['POST',act,{'content-type':'application/x-www-form-urlencoded'},''],"
   "    ['POST',act,{'content-type':'application/x-www-form-urlencoded'},'household='+'A'.repeat(32768)],"
   "    ['POST',act,{'content-type':'application/x-www-form-urlencoded'},'household='+encodeURIComponent(xss)],"
   "    ['POST',act,{'content-type':'application/x-www-form-urlencoded'},'household='+encodeURIComponent(\"' OR 1=1 --\")],"
   "    ['POST',act,{'content-type':'application/x-www-form-urlencoded'},'household=%00%01%02&weekday=Noday&start=99:99'],"
   "    ['POST',act,{'content-type':'application/x-www-form-urlencoded'},'household=%E2%80%AEtest&resource=..%2F..%2Fetc'],"
   "    ['POST',act,{'content-type':'text/plain'},'raw-plain-body'],"
   "    ['GET','/../../../etc/passwd',{},null],"
   "    ['GET','/%FF%FE%00',{},null],"
   "    ['GET',act+'/nonexistent-id-9999',{},null],"
   "    ['DELETE',act+'/../../etc/passwd',{},null],"
   "    ['PUT',act,{'content-type':'application/json'},'{}'],"
   "    ['PATCH',act,{'content-type':'application/json'},'{}'],"
   "    ['POST','/nonexistent-endpoint',{'content-type':'application/json'},'{}'],"
   "    ['GET','/?q='+encodeURIComponent(xss),{},null]"
   "  ];"
   "  const statuses=[];let fiveXx=0;"
   "  for(const [m,p,h,b] of cases){"
   "    const opts={method:m,headers:h};if(b!==null)opts.body=b;"
   "    const r=await fetch(base+p,opts);await r.text();"
   "    statuses.push({method:m,path:p.slice(0,40),status:r.status});"
   "    if(r.status>=500)fiveXx++;"
   "  }"
   "  const fin=await fetch(base+'/');const finBody=await fin.text();"
   "  console.log(JSON.stringify({cases_sent:cases.length,five_xx_count:fiveXx,server_alive:cp.exitCode===null,final_get_status:fin.status,xss_reflected:finBody.includes(xss),statuses}));"
   "}finally{await stopApp(cp);}"
   "})().catch(e=>{console.error(e);process.exit(1);});"))

;; ---------------------------------------------------------------- individual checks

(defn- check-formal [{:keys [repo out-dir] :as ctx}]
  (let [res (run-cmd [(plat/path repo "bin" "loyly-clj") "formal"] repo)
        data (last-json-line (:out res))
        ok? (and (zero? (:exit res)) (true? (get data "ok")))]
    (write-result!
     out-dir
     {:name "Formal examiner proves all sorts, properties, and cycle invariants"
      :lifecycle "pre-production"
      :technique "formal-verification"
      :tool "loyly-clj formal"
      :status (if ok? "passed" "failed")
      :message (if ok?
                 (str (get data "sorts") " sorts, " (get data "properties")
                      " properties, " (count (get data "invariants")) " invariants, "
                      (count (get-in data ["cycle" "invariants"])) " cycle conditions")
                 (str "formal examiner failed (exit " (:exit res) ")"))
      :start (:start res) :stop (:stop res)
      :labels (common-labels ctx)
      :parameters [{"name" "sorts" "value" (str (get data "sorts" 0))}
                   {"name" "properties" "value" (str (get data "properties" 0))}
                   {"name" "invariants" "value" (str (count (get data "invariants" [])))}
                   {"name" "cycleConditions" "value" (str (count (get-in data ["cycle" "invariants"] [])))}
                   {"name" "registryDigest" "value" (str (get data "registry-digest" ""))}
                   {"name" "durationMs" "value" (str (:duration-ms res))}]
      :attachment-payloads [{:name "Formal verification certificate"
                             :body (or data {:exit (:exit res) :out (:out res) :err (:err res)})}]})))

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
      :lifecycle "pre-production"
      :technique "lint"
      :tool "clj-kondo"
      :status (if ok? "passed" "failed")
      :message (if ok?
                 (str "0 errors, 0 warnings, " reach "/" tot " namespaces reachable, 0 cycles")
                 (str "analyze failed (exit " (:exit res) ")"))
      :start (:start res) :stop (:stop res)
      :labels (common-labels ctx)
      :parameters [{"name" "errors" "value" (or errs "?")}
                   {"name" "warnings" "value" (or warns "?")}
                   {"name" "namespaces" "value" (or ns-cnt "?")}
                   {"name" "reachable" "value" (str (or reach "?") "/" (or tot "?"))}
                   {"name" "duplicateGroups" "value" (or dupes "?")}
                   {"name" "durationMs" "value" (str (:duration-ms res))}]
      :attachment-payloads [{:name "Static analysis summary"
                             :body {:exit (:exit res) :errors errs :warnings warns
                                    :namespaces ns-cnt :reachable reach :total tot
                                    :dupes dupes :output (str/trim out)}}]})))

(defn- check-type-check [{:keys [repo out-dir] :as ctx}]
  (let [pi-dir (plat/path repo "harness" "pi-durable")
        res (run-cmd ["npm" "--prefix" pi-dir "run" "check"] repo)
        ok? (zero? (:exit res))]
    (write-result!
     out-dir
     {:name "TypeScript compiler type-checks harness/pi-durable with zero diagnostics"
      :lifecycle "pre-production"
      :technique "type-check"
      :tool "TypeScript"
      :status (if ok? "passed" "failed")
      :message (if ok?
                 (str "tsc -p tsconfig.json exited 0 in " (:duration-ms res) "ms")
                 (str "tsc failed (exit " (:exit res) ")"))
      :start (:start res) :stop (:stop res)
      :labels (common-labels ctx)
      :parameters [{"name" "exitCode" "value" (str (:exit res))}
                   {"name" "durationMs" "value" (str (:duration-ms res))}]
      :attachment-payloads [{:name "TypeScript type-check output"
                             :body {:exit (:exit res) :duration_ms (:duration-ms res)
                                    :out (str/trim (:out res)) :err (str/trim (:err res))}}]})))

(defn- check-regression [{:keys [repo out-dir] :as ctx}]
  (let [res (run-cmd [(plat/path repo "bin" "loyly-clj") "spec"] repo)
        [_ passed total] (re-find #"spec OK \((\d+)/(\d+) Gherkin scenarios" (str (:out res)))
        ok? (and (zero? (:exit res)) (some? passed) (= passed total))]
    (write-result!
     out-dir
     {:name "Executable Gherkin specification suite passes all scenarios"
      :lifecycle "pre-production"
      :technique "regression"
      :tool "loyly-clj spec"
      :status (if ok? "passed" "failed")
      :message (if ok?
                 (str passed "/" total " Gherkin scenarios verified")
                 (str "spec check failed (exit " (:exit res) ")"))
      :start (:start res) :stop (:stop res)
      :labels (common-labels ctx)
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
      :lifecycle "pre-production"
      :technique "unit"
      :tool "node:test"
      :status (if ok? "passed" "failed")
      :message (if ok?
                 (str pass "/" tests " tests passed in " dur "ms inside offline Compose sandbox")
                 (str "candidate unit tests failed (exit " (:exit res) ")"))
      :start (:start res) :stop (:stop res)
      :labels (common-labels ctx)
      :parameters [{"name" "tests" "value" (or tests "0")}
                   {"name" "pass" "value" (or pass "0")}
                   {"name" "fail" "value" (or fail "?")}
                   {"name" "runnerDurationMs" "value" (or dur "0")}]
      :attachment-payloads [{:name "Candidate node:test TAP output"
                             :body {:exit (:exit res) :tests tests :pass pass :fail fail
                                    :duration_ms dur :tap out}}]})))

(defn- check-coverage [{:keys [out-dir] :as ctx}]
  (let [res (run-compose-sh ctx "cp -R /candidate /tmp/run && node --test --experimental-test-coverage /tmp/run/test/*.test.mjs")
        out (str (:out res))
        [_ line-pct branch-pct funcs-pct]
        (re-find #"(?m)^#\s+all files\s+\|\s+([0-9.]+)\s+\|\s+([0-9.]+)\s+\|\s+([0-9.]+)\s+\|" out)
        ok? (and (zero? (:exit res)) (some? line-pct))]
    (write-result!
     out-dir
     {:name "Candidate code coverage is measured across lines, branches, and functions"
      :lifecycle "pre-production"
      :technique "coverage"
      :tool "node:test"
      :status (if ok? "passed" "failed")
      :message (if ok?
                 (str "Measured coverage: " line-pct "% lines, " branch-pct "% branches, " funcs-pct "% functions")
                 (str "coverage measurement failed (exit " (:exit res) ")"))
      :start (:start res) :stop (:stop res)
      :labels (common-labels ctx)
      :parameters [{"name" "linePct" "value" (or line-pct "0")}
                   {"name" "branchPct" "value" (or branch-pct "0")}
                   {"name" "funcsPct" "value" (or funcs-pct "0")}
                   {"name" "durationMs" "value" (str (:duration-ms res))}]
      :attachment-payloads [{:name "Node experimental test coverage report"
                             :body {:exit (:exit res) :line_pct line-pct
                                    :branch_pct branch-pct :funcs_pct funcs-pct
                                    :report (str/trim out)}}]})))

(defn- check-network-isolation [{:keys [out-dir] :as ctx}]
  (let [res (run-compose-sh ctx (str "node -e " (pr-str js-net-probe)))
        data (last-json-line (:out res))
        ok? (and (zero? (:exit res)) (true? (get data "blocked")))]
    (write-result!
     out-dir
     {:name "Offline Docker Compose default network blocks external TCP egress"
      :lifecycle "pre-production"
      :technique "network-isolation"
      :tool "docker-compose"
      :status (if ok? "passed" "failed")
      :message (if ok?
                 (str "Egress to 1.1.1.1:443 blocked (" (get data "code") ")")
                 (str "External egress was not blocked: " (pr-str data)))
      :start (:start res) :stop (:stop res)
      :labels (common-labels ctx)
      :parameters [{"name" "target" "value" "1.1.1.1:443"}
                   {"name" "blocked" "value" (str (boolean (get data "blocked")))}
                   {"name" "errno" "value" (str (get data "code" "NONE"))}]
      :attachment-payloads [{:name "Network isolation probe result"
                             :body (or data {:exit (:exit res) :out (:out res) :err (:err res)})}]})))

(defn- check-ro-filesystem [{:keys [out-dir] :as ctx}]
  (let [res (run-compose-sh ctx (str "node -e " (pr-str js-ro-probe)))
        data (last-json-line (:out res))
        code (get data "code")
        ok? (and (zero? (:exit res))
                 (true? (get data "blocked"))
                 (contains? #{"EROFS" "EACCES" "EPERM"} code))]
    (write-result!
     out-dir
     {:name "Read-only candidate mount refuses filesystem mutation inside sandbox"
      :lifecycle "pre-production"
      :technique "runtime-file-activity"
      :tool "docker-compose"
      :status (if ok? "passed" "failed")
      :message (if ok?
                 (str "Write to /candidate refused by kernel (" code ")")
                 (str "Read-only candidate mount check failed: " (pr-str data)))
      :start (:start res) :stop (:stop res)
      :labels (common-labels ctx)
      :parameters [{"name" "mountPath" "value" "/candidate"}
                   {"name" "blocked" "value" (str (boolean (get data "blocked")))}
                   {"name" "errno" "value" (str (or code "NONE"))}]
      :attachment-payloads [{:name "Read-only mount write probe"
                             :body (or data {:exit (:exit res) :out (:out res) :err (:err res)})}]})))

(defn- check-proc-activity [{:keys [out-dir] :as ctx}]
  (let [res (run-compose-sh ctx (str "node -e " (pr-str js-proc-probe)))
        data (last-json-line (:out res))
        uid (get data "uid")
        cap-eff (get data "capEff")
        cap-prm (get data "capPrm")
        ok? (and (zero? (:exit res))
                 (integer? uid) (pos? uid)
                 (= cap-eff "0000000000000000")
                 (= cap-prm "0000000000000000"))]
    (write-result!
     out-dir
     {:name "Sandbox process runs non-root with zero effective Linux capabilities"
      :lifecycle "pre-production"
      :technique "runtime-process-activity"
      :tool "docker-compose"
      :status (if ok? "passed" "failed")
      :message (if ok?
                 (str "uid=" uid ", CapEff=" cap-eff ", CapPrm=" cap-prm)
                 (str "Process privilege check failed: " (pr-str data)))
      :start (:start res) :stop (:stop res)
      :labels (common-labels ctx)
      :parameters [{"name" "uid" "value" (str uid)}
                   {"name" "capEff" "value" (str cap-eff)}
                   {"name" "capPrm" "value" (str cap-prm)}
                   {"name" "nodeVersion" "value" (str (get data "nodeVersion" ""))}]
      :attachment-payloads [{:name "Process /proc/self/status snapshot"
                             :body (or data {:exit (:exit res) :out (:out res) :err (:err res)})}]})))

(defn- check-latency [{:keys [out-dir] :as ctx}]
  (let [res (run-compose-sh ctx (str "cp -R /candidate /tmp/run && node -e " (pr-str js-latency-probe)))
        data (last-json-line (:out res))
        ok? (and (zero? (:exit res))
                 (= (get data "ok") 50)
                 (= (get data "errors") 0))]
    (write-result!
     out-dir
     {:name "Live HTTP service latency is measured over 50 sequential requests"
      :lifecycle "pre-production"
      :technique "service-latency"
      :tool "Node.js"
      :status (if ok? "passed" "failed")
      :message (if ok?
                 (str "50/50 requests OK; p50=" (get data "p50_ms")
                      "ms, p95=" (get data "p95_ms") "ms, p99=" (get data "p99_ms")
                      "ms, max=" (get data "max_ms") "ms (observational)")
                 (str "Latency probe failed (exit " (:exit res) "): " (str/trim (:err res))))
      :start (:start res) :stop (:stop res)
      :labels (common-labels ctx)
      :parameters [{"name" "requests" "value" (str (get data "requests" 0))}
                   {"name" "okCount" "value" (str (get data "ok" 0))}
                   {"name" "p50Ms" "value" (str (get data "p50_ms" 0))}
                   {"name" "p95Ms" "value" (str (get data "p95_ms" 0))}
                   {"name" "p99Ms" "value" (str (get data "p99_ms" 0))}
                   {"name" "maxMs" "value" (str (get data "max_ms" 0))}]
      :attachment-payloads [{:name "HTTP service latency distribution"
                             :body (or data {:exit (:exit res) :out (:out res) :err (:err res)})}]})))

(defn- check-restore [{:keys [out-dir] :as ctx}]
  (let [res (run-compose-sh ctx (str "cp -R /candidate /tmp/run && node -e " (pr-str js-restore-probe)))
        data (last-json-line (:out res))
        ok? (and (zero? (:exit res))
                 (true? (get data "persisted_before"))
                 (true? (get data "restored_after_restart"))
                 (true? (get data "data_sha256_match")))]
    (write-result!
     out-dir
     {:name "Persisted state and data digest survive SIGTERM and cold server restart"
      :lifecycle "pre-production"
      :technique "restore-verification"
      :tool "Node.js"
      :status (if ok? "passed" "failed")
      :message (if ok?
                 (str "Marker restored after SIGTERM restart via " (get data "action")
                      " (data sha256 match)")
                 (str "Restore verification failed (exit " (:exit res) "): " (str/trim (:err res))))
      :start (:start res) :stop (:stop res)
      :labels (common-labels ctx)
      :parameters [{"name" "formAction" "value" (str (get data "action" ""))}
                   {"name" "postStatus" "value" (str (get data "post_status" 0))}
                   {"name" "dataSha256Match" "value" (str (boolean (get data "data_sha256_match")))}
                   {"name" "restoredAfterRestart" "value" (str (boolean (get data "restored_after_restart")))}]
      :attachment-payloads [{:name "Restart persistence verification evidence"
                             :body (or data {:exit (:exit res) :out (:out res) :err (:err res)})}]})))

(defn- check-fuzz [{:keys [out-dir] :as ctx}]
  (let [res (run-compose-sh ctx (str "cp -R /candidate /tmp/run && node -e " (pr-str js-fuzz-probe)))
        data (last-json-line (:out res))
        ok? (and (zero? (:exit res))
                 (= (get data "five_xx_count") 0)
                 (true? (get data "server_alive"))
                 (= (get data "final_get_status") 200)
                 (false? (get data "xss_reflected")))]
    (write-result!
     out-dir
     {:name "Candidate HTTP endpoints survive 20 adversarial and malformed payloads without 5xx or XSS"
      :lifecycle "pre-production"
      :technique "fuzz"
      :tool "Node.js"
      :status (if ok? "passed" "failed")
      :message (if ok?
                 (str (get data "cases_sent") " adversarial payloads handled with 0 5xx responses, process alive, XSS escaped")
                 (str "Fuzz probe failed (exit " (:exit res) "): " (pr-str data)))
      :start (:start res) :stop (:stop res)
      :labels (common-labels ctx)
      :parameters [{"name" "casesSent" "value" (str (get data "cases_sent" 0))}
                   {"name" "fiveXxCount" "value" (str (get data "five_xx_count" -1))}
                   {"name" "serverAlive" "value" (str (boolean (get data "server_alive")))}
                   {"name" "xssReflected" "value" (str (boolean (get data "xss_reflected")))}]
      :attachment-payloads [{:name "HTTP fuzzing matrix"
                             :body (or data {:exit (:exit res) :out (:out res) :err (:err res)})}]})))

(defn- check-deploy-smoke [{:keys [image port out-dir] :as ctx}]
  (when (or (not (string? image)) (str/blank? image))
    (throw (ex-info "deploy smoke check requires image in spec" {})))
  (let [p (or port 8901)
        js (str
            "const {spawn}=require('node:child_process');"
            "const fs=require('node:fs');"
            "const crypto=require('node:crypto');"
            "const st=fs.readFileSync('/proc/self/status','utf8');"
            "const capEff=((st.match(/^CapEff:\\s*(.+)$/m)||[])[1]||'').trim();"
            "const uid=typeof process.getuid==='function'?process.getuid():-1;"
            "const hasReport=fs.existsSync('/cycle/allure-report');"
            "const scoresSha=crypto.createHash('sha256').update(fs.readFileSync('/cycle/scores.json')).digest('hex');"
            "const resultsCount=fs.readdirSync('/cycle/allure-results').filter(f=>f.endsWith('-result.json')).length;"
            "const cp=spawn('/app/start.sh',['" p "'],{env:{...process.env,LOYLY_DATA_FILE:'/tmp/smoke.json'},stdio:'ignore'});"
            "(async()=>{"
            "  let status=0;let bodyLen=0;"
            "  const end=Date.now()+8000;"
            "  while(Date.now()<end){"
            "    try{const r=await fetch('http://127.0.0.1:" p "/');status=r.status;bodyLen=(await r.text()).length;if(status===200)break;}catch{}"
            "    await new Promise(r=>setTimeout(r,100));"
            "  }"
            "  try{cp.kill('SIGTERM');}catch{}"
            "  console.log(JSON.stringify({uid,capEff,hasReport,scoresSha,resultsCount,httpStatus:status,bodyLen}));"
            "})().catch(e=>{try{cp.kill('SIGKILL');}catch{}console.error(e);process.exit(1);});")
        res (run-cmd ["docker" "run" "--rm" "--network" "none" "--cap-drop" "ALL"
                      "--init" "--entrypoint" "node" image "-e" js])
        data (last-json-line (:out res))
        ok? (and (zero? (:exit res))
                 (integer? (get data "uid")) (pos? (get data "uid"))
                 (= (get data "capEff") "0000000000000000")
                 (false? (get data "hasReport"))
                 (= (get data "httpStatus") 200)
                 (pos? (or (get data "bodyLen") 0))
                 (pos? (or (get data "resultsCount") 0)))]
    (write-result!
     out-dir
     {:name "Packaged cycle OCI image boots offline non-root, serves HTTP 200, and holds raw /cycle evidence"
      :lifecycle "deploy"
      :technique "smoke"
      :tool "docker"
      :status (if ok? "passed" "failed")
      :message (if ok?
                 (str image " booted offline (uid=" (get data "uid") ", HTTP 200, "
                      (get data "resultsCount") " raw Allure results, no allure-report/)")
                 (str "OCI deploy smoke failed (exit " (:exit res) "): " (str/trim (:err res))))
      :start (:start res) :stop (:stop res)
      :labels (common-labels ctx)
      :parameters [{"name" "image" "value" image}
                   {"name" "uid" "value" (str (get data "uid"))}
                   {"name" "httpStatus" "value" (str (get data "httpStatus" 0))}
                   {"name" "rawAllureResults" "value" (str (get data "resultsCount" 0))}
                   {"name" "hasAllureReport" "value" (str (boolean (get data "hasReport")))}]
      :attachment-payloads [{:name "OCI deploy smoke snapshot"
                             :body (or data {:exit (:exit res) :out (:out res) :err (:err res)})}]})))

(defn- check-deploy-config [{:keys [repo cycle image out-dir] :as ctx}]
  (let [t0 (plat/now-ms)
        receipt (cycle-oci/verify-filed-receipt repo cycle)
        target-img (or image (get receipt "image"))
        insp (run-cmd ["docker" "image" "inspect" target-img])
        parsed (when (zero? (:exit insp))
                 (first (hjson/read-json (:out insp))))
        labels (get-in parsed ["Config" "Labels"] {})
        img-id (get parsed "Id")
        expected-pairs [["image_id" (get receipt "image_id") img-id]
                        ["io.loyly.cycle" (get receipt "cycle") (get labels "io.loyly.cycle")]
                        ["io.loyly.slice" (get receipt "slice") (get labels "io.loyly.slice")]
                        ["io.loyly.score" (get receipt "score") (get labels "io.loyly.score")]
                        ["io.loyly.panel-outcome" (get receipt "panel_outcome") (get labels "io.loyly.panel-outcome")]
                        ["io.loyly.candidate-sha256" (get receipt "candidate_sha256") (get labels "io.loyly.candidate-sha256")]
                        ["io.loyly.checklist-sha256" (get receipt "checklist_sha256") (get labels "io.loyly.checklist-sha256")]
                        ["io.loyly.scores-sha256" (get receipt "scores_sha256") (get labels "io.loyly.scores-sha256")]
                        ["org.opencontainers.image.revision" (get receipt "source_commit") (get labels "org.opencontainers.image.revision")]]
        mismatches (vec (for [[k exp act] expected-pairs :when (not= exp act)]
                          {"field" k "expected" exp "actual" act}))
        ok? (and (zero? (:exit insp)) (empty? mismatches))
        t1 (plat/now-ms)]
    (write-result!
     out-dir
     {:name "OCI image metadata labels and image_id match filed harness/cycles receipt"
      :lifecycle "deploy"
      :technique "configuration"
      :tool "loyly-clj cycle-oci"
      :status (if ok? "passed" "failed")
      :message (if ok?
                 (str (count expected-pairs) "/" (count expected-pairs)
                      " OCI labels and image_id match filed oci.json")
                 (str "OCI configuration mismatch: " (count mismatches) " field(s) drifted"))
      :start t0 :stop t1
      :labels (common-labels ctx)
      :parameters [{"name" "image" "value" target-img}
                   {"name" "imageId" "value" (str img-id)}
                   {"name" "labelsChecked" "value" (str (count expected-pairs))}
                   {"name" "mismatches" "value" (str (count mismatches))}]
      :attachment-payloads [{:name "OCI label and receipt verification"
                             :body {:image target-img :image_id img-id
                                    :checked (count expected-pairs)
                                    :mismatches mismatches
                                    :labels labels}}]})))

(defn- check-audit-trail [{:keys [repo cycle app-dir cycle-dir contract-file out-dir] :as ctx}]
  (let [t0 (plat/now-ms)
        receipt (cycle-oci/verify-filed-receipt repo cycle)
        filed-dir (plat/path repo "harness" "cycles" cycle)
        filed-cl (d/file-sha256 (plat/path filed-dir "checklist.json"))
        filed-sc (d/file-sha256 (plat/path filed-dir "scores.json"))
        staged (when (and cycle-dir (plat/directory? cycle-dir))
                 (cycle-oci/validate-cycle-dir cycle-dir))
        cand-sha (when (and app-dir (plat/directory? app-dir))
                   (plat/tree-digest app-dir "impl"))
        contract (when (and contract-file (plat/regular-file? contract-file))
                   (hjson/read-json (plat/read-text contract-file)))
        links (cond-> [{"name" "oci.checklist_sha256 == filed checklist.json"
                        "match" (= (get receipt "checklist_sha256") filed-cl)}
                       {"name" "oci.scores_sha256 == filed scores.json"
                        "match" (= (get receipt "scores_sha256") filed-sc)}]
                staged (conj {"name" "staged /cycle/checklist.json == filed checklist.json"
                              "match" (= (:checklist-sha256 staged) filed-cl)}
                             {"name" "staged /cycle/scores.json == filed scores.json"
                              "match" (= (:scores-sha256 staged) filed-sc)})
                cand-sha (conj {"name" "candidate tree digest == oci.candidate_sha256"
                                "match" (= cand-sha (get receipt "candidate_sha256"))})
                (get-in contract ["source" "checklist_sha256"])
                (conj {"name" "approved-contract checklist_sha256 == filed checklist.json"
                       "match" (= (get-in contract ["source" "checklist_sha256"]) filed-cl)})
                (get-in contract ["source" "commit"])
                (conj {"name" "approved-contract source.commit == oci.source_commit"
                       "match" (= (get-in contract ["source" "commit"]) (get receipt "source_commit"))}))
        drift (count (remove #(true? (get % "match")) links))
        ok? (zero? drift)
        t1 (plat/now-ms)]
    (write-result!
     out-dir
     {:name "Cryptographic digest chain binds contract, candidate, staged /cycle, scores, and OCI receipt"
      :lifecycle "post-release"
      :technique "audit-trail"
      :tool "loyly-clj"
      :status (if ok? "passed" "failed")
      :message (if ok?
                 (str (count links) "/" (count links) " digest bindings verified with 0 drift")
                 (str drift " digest binding(s) drifted"))
      :start t0 :stop t1
      :labels (common-labels ctx)
      :parameters [{"name" "bindingsChecked" "value" (str (count links))}
                   {"name" "driftCount" "value" (str drift)}
                   {"name" "scoresSha256" "value" filed-sc}
                   {"name" "candidateSha256" "value" (str (or cand-sha (get receipt "candidate_sha256")))}]
      :attachment-payloads [{:name "Cryptographic audit trail report"
                             :body {:cycle cycle :bindings links :drift_count drift
                                    :filed_checklist_sha256 filed-cl
                                    :filed_scores_sha256 filed-sc
                                    :candidate_sha256 cand-sha}}]})))

(def ^:private check-runners
  (merge
   {"formal-verification"      check-formal
    "lint"                     check-lint
    "type-check"               check-type-check
    "regression"               check-regression
    "unit"                     check-unit
    "coverage"                 check-coverage
    "network-isolation"        check-network-isolation
    "runtime-file-activity"    check-ro-filesystem
    "runtime-process-activity" check-proc-activity
    "service-latency"          check-latency
    "restore-verification"     check-restore
    "fuzz"                     check-fuzz
    "smoke"                    check-deploy-smoke
    "configuration"            check-deploy-config
    "audit-trail"              check-audit-trail}
   (ext/build-runners
    {:write-result!   write-result!
     :run-cmd         run-cmd
     :run-compose-sh  run-compose-sh
     :last-json-line  last-json-line
     :common-labels   common-labels
     :js-boot-helpers js-boot-helpers})))

(defn resolve-checks
  "Expand :techniques/:checks, :profile ('vv-minimal'|'hardening'|'ops'|'instrument'|'all'),
   :lifecycle ('pre-production'|'deploy'|'release'|'post-release'), or legacy :suite
   into validated Allure schema technique IDs. Defaults to minimal V&V ('vv-minimal')."
  [{:keys [profile lifecycle suite techniques checks]}]
  (let [explicit (or (seq techniques) (seq checks))
        selected (cond
                   explicit (vec explicit)
                   profile
                   (cond
                     (= profile "all") ALL-CHECKS
                     (contains? PROFILES profile) (get PROFILES profile)
                     (contains? BY-LIFECYCLE profile) (get BY-LIFECYCLE profile)
                     :else (throw (ex-info (str "unknown measurement profile: " profile
                                                " (valid: " (str/join ", " (keys PROFILES)) ", all)")
                                           {:profile profile})))
                   lifecycle
                   (if (contains? BY-LIFECYCLE lifecycle)
                     (get BY-LIFECYCLE lifecycle)
                     (throw (ex-info (str "unknown Allure lifecycle: " lifecycle) {:lifecycle lifecycle})))
                   (= suite "pre-build") PRE-BUILD-CHECKS
                   (= suite "post-build") POST-BUILD-CHECKS
                   (= suite "all") ALL-CHECKS
                   (and suite (contains? PROFILES suite)) (get PROFILES suite)
                   (and suite (contains? BY-LIFECYCLE suite)) (get BY-LIFECYCLE suite)
                   :else (get PROFILES DEFAULT-PROFILE))]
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
  (let [selected (resolve-checks ctx)
        results (mapv (fn [id]
                        ((get check-runners id) ctx))
                      selected)
        passed (count (filter #(= "passed" (get % "status")) results))
        failed (- (count results) passed)
        label-vals (fn [k]
                     (vec (distinct
                           (for [r results
                                 l (get r "labels")
                                 :when (= k (get l "name"))]
                             (get l "value")))))]
    (array-map
     "schema" SCHEMA
     "out_dir" (plat/absolutize out-dir)
     "total" (count results)
     "passed" passed
     "failed" failed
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
  (for [l (or (get result "labels") [])
        :when (= k (get l "name"))]
    (get l "value")))

(defn- parse-num-prefix [s]
  (when (string? s)
    (when-let [m (re-find #"^-?\d+(?:\.\d+)?" (str/trim s))]
      (try (plat/parse-double-strict m)
           (catch #?(:clj Exception :cljs :default) _ nil)))))

(defn summarize-dirs
  "Validate and aggregate raw *-result.json files across one or more Allure directories."
  [dirs]
  (when (empty? dirs)
    (throw (ex-info "summarize-dirs requires at least one Allure results directory" {})))
  (let [entries
        (vec
         (mapcat
          (fn [dir]
            (let [abs (plat/absolutize dir)]
              (when-not (plat/directory? abs)
                (throw (ex-info (str "Allure results directory does not exist: " abs) {:dir abs})))
              (for [p (sort (plat/list-dir abs))
                    :let [fname (plat/file-name p)]
                    :when (and (plat/regular-file? p) (str/ends-with? fname "-result.json"))]
                {:dir abs :file p :name fname :result (hjson/read-json (plat/read-text p))})))
          dirs))
        invalid (atom [])
        missing-atts (atom [])
        lifecycles (atom (sorted-map))
        techniques (atom (sorted-map))
        kpis (atom (sorted-map))
        counts (atom {:passed 0 :skipped 0 :failed 0})]
    (doseq [{:keys [dir name result]} entries]
      (try
        (schema/validate-allure-lifecycle result)
        (catch #?(:clj Exception :cljs :default) e
          (swap! invalid conj {"file" name "error" (or (ex-message e) (str e))})))
      (doseq [a (or (get result "attachments") [])]
        (let [src (get a "source")]
          (when-not (and (string? src) (plat/regular-file? (plat/path dir src)))
            (swap! missing-atts conj {"file" name "source" src}))))
      (let [st (get result "status")]
        (cond
          (= st "passed") (swap! counts update :passed inc)
          (= st "skipped") (swap! counts update :skipped inc)
          :else (swap! counts update :failed inc)))
      (doseq [lc (label-values result "lifecycle")]
        (swap! lifecycles update lc (fnil inc 0)))
      (let [techs (vec (label-values result "technique"))]
        (doseq [t techs]
          (swap! techniques update t (fnil inc 0)))
        (when-let [primary-tech (first techs)]
          (doseq [p (or (get result "parameters") [])]
            (when-let [pname (get p "name")]
              (swap! kpis assoc (str primary-tech "." pname) (get p "value")))))))
    (let [{:keys [passed skipped failed]} @counts]
      (array-map
       "schema" "loyly.measure-summary.v1"
       "dirs" (mapv plat/absolutize dirs)
       "total" (count entries)
       "schema_valid" (- (count entries) (count @invalid))
       "invalid_results" @invalid
       "missing_attachments" (count @missing-atts)
       "passed" passed
       "skipped" skipped
       "failed" failed
       "lifecycles_covered" (count @lifecycles)
       "lifecycles" @lifecycles
       "techniques_covered" (count @techniques)
       "techniques" @techniques
       "kpis" @kpis))))

(defn diff-summaries
  "Compare a baseline measurement summary against a current summary (techniques, lifecycles, KPI deltas)."
  [baseline current]
  (let [b-techs (set (keys (get baseline "techniques")))
        c-techs (set (keys (get current "techniques")))
        b-lcs (set (keys (get baseline "lifecycles")))
        c-lcs (set (keys (get current "lifecycles")))
        b-kpis (or (get baseline "kpis") {})
        c-kpis (or (get current "kpis") {})
        all-k (sort (distinct (concat (keys b-kpis) (keys c-kpis))))
        kpi-diffs
        (into (sorted-map)
              (keep (fn [k]
                      (let [bv (get b-kpis k)
                            cv (get c-kpis k)]
                        (when (not= bv cv)
                          (let [bn (parse-num-prefix bv)
                                cn (parse-num-prefix cv)]
                            [k (cond-> (array-map "baseline" bv "current" cv)
                                 (and bn cn)
                                 (assoc "delta"
                                        (/ #?(:clj (Math/round (* (- cn bn) 100.0))
                                              :cljs (js/Math.round (* (- cn bn) 100.0)))
                                           100.0)))]))))
                    all-k))]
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
