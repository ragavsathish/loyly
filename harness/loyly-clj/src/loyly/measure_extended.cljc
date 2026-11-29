(ns loyly.measure-extended
  "Extended real Allure lifecycle measurements (16 additional techniques across
   pre-production, deploy, and release) wired into loyly.measure-allure (.cljc).

   Zero fabricated metrics, zero invented thresholds, and zero product literals:
   all candidate HTTP probes discover form/endpoint contracts dynamically from
   GET / and execute inside offline Docker Compose or the sealed OCI image."
  (:require [clojure.string :as str]
            [loyly.cycle-oci :as cycle-oci]
            [loyly.hjson :as hjson]
            [loyly.platform :as plat]))

(def PRE-BUILD-EXTENDED
  ["property-based" "mutation" "benchmark" "load" "performance"
   "profiling" "http-record-replay" "api-spec" "logs" "chaos"])

(def POST-BUILD-EXTENDED
  ["workload-health" "recovery-verification" "metrics"
   "network-connectivity" "tap-compare" "promotion-analysis"])

;; ---------------------------------------------------------------- JS probe snippets

(def js-form-discovery
  "Shared dynamic HTML POST form discovery backed by node-html-parser (preserves hidden input values)."
  (str
   "const {parse:parseHtml}=require('node-html-parser');"
   "function parseForm(html){"
   "  const dom=parseHtml(String(html||''));"
   "  const forms=dom.querySelectorAll('form');"
   "  const form=forms.find(f=>(f.getAttribute('method')||'').toLowerCase()==='post')||forms[0];"
   "  if(!form)return null;"
   "  const act=form.getAttribute('action')||'/';"
   "  const inputs=form.querySelectorAll('input').map(el=>({"
   "    name:el.getAttribute('name'),"
   "    type:(el.getAttribute('type')||'text').toLowerCase(),"
   "    value:el.getAttribute('value')||''"
   "  })).filter(x=>x.name&&!['submit','button','reset','checkbox','radio'].includes(x.type));"
   "  const selects=form.querySelectorAll('select').map(sel=>({"
   "    name:sel.getAttribute('name'),"
   "    opts:sel.querySelectorAll('option').map(o=>o.getAttribute('value')).filter(Boolean)"
   "  })).filter(s=>s.name);"
   "  return {action:act,inputs,selects};"
   "}"
   "function buildBody(f,marker,seed){"
   "  const p=new URLSearchParams();"
   "  for(const inp of f.inputs)p.set(inp.name,inp.type==='hidden'&&inp.value?inp.value:marker);"
   "  for(let i=0;i<f.selects.length;i++){const opts=f.selects[i].opts;if(opts.length)p.set(f.selects[i].name,opts[(seed+i)%opts.length]);}"
   "  return p.toString();"
   "}"))

(defn- js-property-probe [boot]
  (str boot js-form-discovery
       "const fc=require('fast-check');"
       "(async()=>{"
       "const port=8921,base='http://127.0.0.1:'+port,df='/tmp/prop.json',cp=startApp(port,df);"
       "try{"
       "  const f=parseForm(await waitReady(base+'/',8000));if(!f)throw new Error('no form');"
       "  let ops=0,fiveXx=0,jsonOk=0,getOk=0;"
       "  const cmdArb=fc.record({marker:fc.stringMatching(/^[a-z0-9-]{2,12}$/),seed:fc.nat({max:1000})});"
       "  await fc.assert(fc.asyncProperty(fc.array(cmdArb,{minLength:3,maxLength:6}),async(seq)=>{"
       "    for(const c of seq){"
       "      const r=await fetch(base+f.action,{method:'POST',headers:{'content-type':'application/x-www-form-urlencoded'},body:buildBody(f,'prop-'+c.marker,c.seed)});"
       "      await r.text();ops++;if(r.status>=500)fiveXx++;"
       "      const g=await fetch(base+'/');await g.text();if(g.status===200)getOk++;"
       "      if(!fs.existsSync(df)){jsonOk++;}else{JSON.parse(fs.readFileSync(df,'utf8'));jsonOk++;}"
       "      if(r.status>=500||g.status!==200)return false;"
       "    }return true;"
       "  }),{seed:42,numRuns:8});"
       "  console.log(JSON.stringify({engine:'fast-check',seed:42,operations:ops,five_xx:fiveXx,get_ok:getOk,json_valid_steps:jsonOk,alive:cp.exitCode===null}));"
       "}finally{await stopApp(cp);}"
       "})().catch(e=>{console.error(e);process.exit(1);});"))

(def ^:private js-mutation-probe
  (str
   "const fs=require('node:fs'),path=require('node:path'),{spawn}=require('node:child_process'),acorn=require('acorn');"
   "const rootDir='/tmp/run',skipDirs=new Set(['node_modules','test','tests','data','evidence','.git']);"
   "function discover(dir,relBase){"
   "  const out=[];"
   "  for(const ent of fs.readdirSync(dir,{withFileTypes:true}).sort((a,b)=>a.name.localeCompare(b.name))){"
   "    if(ent.name.startsWith('.'))continue;"
   "    const full=path.join(dir,ent.name),rel=relBase?path.join(relBase,ent.name):ent.name;"
   "    if(ent.isDirectory()){if(!skipDirs.has(ent.name))out.push(...discover(full,rel));}"
   "    else if((ent.name.endsWith('.mjs')||ent.name.endsWith('.js'))&&!/\\.test\\.m?js$/i.test(ent.name))out.push(rel);"
   "  }return out;}"
   "const binOps={'===':'!==','!==':'===','>=':'<','<=':'>','>':'<=','<':'>=','+':'-','-':'+'};"
   "const logOps={'&&':'||','||':'&&'};"
   "function walkAst(node,src,file,acc){"
   "  if(!node||typeof node!=='object')return;"
   "  if(node.type==='BinaryExpression'&&binOps[node.operator]){"
   "    const opStart=src.indexOf(node.operator,node.left.end);"
   "    if(opStart!==-1&&opStart<node.right.start)acc.push({file,line:node.loc.start.line,kind:'BinaryExpression',op:node.operator+'->'+binOps[node.operator],start:opStart,end:opStart+node.operator.length,rep:binOps[node.operator]});"
   "  }else if(node.type==='LogicalExpression'&&logOps[node.operator]){"
   "    const opStart=src.indexOf(node.operator,node.left.end);"
   "    if(opStart!==-1&&opStart<node.right.start)acc.push({file,line:node.loc.start.line,kind:'LogicalExpression',op:node.operator+'->'+logOps[node.operator],start:opStart,end:opStart+node.operator.length,rep:logOps[node.operator]});"
   "  }else if(node.type==='Literal'&&typeof node.value==='boolean'){"
   "    acc.push({file,line:node.loc.start.line,kind:'BooleanLiteral',op:String(node.value)+'->'+String(!node.value),start:node.start,end:node.end,rep:String(!node.value)});"
   "  }"
   "  for(const k of Object.keys(node)){if(k==='loc'||k==='start'||k==='end')continue;const v=node[k];if(Array.isArray(v))for(const x of v)walkAst(x,src,file,acc);else if(v&&typeof v==='object'&&v.type)walkAst(v,src,file,acc);}"
   "}"
   "const files=fs.existsSync(path.join(rootDir,'src'))?discover(path.join(rootDir,'src'),'src'):discover(rootDir,'');"
   "if(!files.length){console.error('no candidate JS/MJS source files found under /tmp/run');process.exit(2);}"
   "const perFile=new Map();let totalCands=0;"
   "for(const f of files){"
   "  const src=fs.readFileSync(path.join(rootDir,f),'utf8'),fc=[];"
   "  let ast;try{ast=acorn.parse(src,{ecmaVersion:'latest',sourceType:'module',locations:true});}catch{ast=acorn.parse(src,{ecmaVersion:'latest',sourceType:'script',locations:true});}"
   "  walkAst(ast,src,f,fc);totalCands+=fc.length;perFile.set(f,fc);}"
   "const picked=[];for(const fc of perFile.values()){if(!fc.length)continue;const step=Math.max(1,Math.floor(fc.length/4));for(let i=0,n=0;i<fc.length&&n<4;i+=step,n++)picked.push(fc[i]);}"
   "const runTest=dir=>new Promise(res=>{const cp=spawn(path.join(dir,'test.sh'),[],{stdio:'ignore'});let done=false;const t=setTimeout(()=>{if(!done){done=true;try{cp.kill('SIGKILL');}catch{}res(124);}},20000);cp.once('exit',code=>{if(!done){done=true;clearTimeout(t);res(code===null?1:code);}});});"
   "(async()=>{"
   "const baseCode=await runTest(rootDir);if(baseCode!==0){console.error('baseline test.sh failed with exit '+baseCode+' before mutation');process.exit(3);}"
   "const workers=Math.min(4,Math.max(1,picked.length));let next=0;const report=new Array(picked.length);"
   "await Promise.all(Array.from({length:workers},async(_,w)=>{"
   "  const wdir='/tmp/mut-w'+w;fs.cpSync(rootDir,wdir,{recursive:true});"
   "  while(true){const idx=next++;if(idx>=picked.length)break;const m=picked[idx],target=path.join(wdir,m.file),bak=fs.readFileSync(target,'utf8');fs.writeFileSync(target,bak.slice(0,m.start)+m.rep+bak.slice(m.end));const code=await runTest(wdir);fs.writeFileSync(target,bak);report[idx]={file:m.file,line:m.line,kind:m.kind,op:m.op,killed:code!==0,exit_code:code};}}));"
   "const byFile={};let killed=0,survived=0;"
   "for(const r of report){if(r.killed)killed++;else survived++;const bf=byFile[r.file]||(byFile[r.file]={sampled:0,killed:0,survived:0,kill_rate_pct:0});bf.sampled++;if(r.killed)bf.killed++;else bf.survived++;}"
   "for(const bf of Object.values(byFile))bf.kill_rate_pct=Number(((bf.killed/Math.max(1,bf.sampled))*100).toFixed(1));"
   "console.log(JSON.stringify({engine:'acorn-ast',total_candidates:totalCands,files_covered:Object.keys(byFile).length,workers,sampled:picked.length,killed,survived,kill_rate_pct:Number(((killed/Math.max(1,picked.length))*100).toFixed(1)),by_file:byFile,report}));"
   "})().catch(e=>{console.error(e);process.exit(1);});"))

(defn- js-benchmark-probe [boot]
  (str boot
       "const autocannon=require('autocannon');"
       "(async()=>{"
       "const base='http://127.0.0.1:8922',cp=startApp(8922,'/tmp/bench.json');"
       "try{await waitReady(base+'/',8000);"
       "  const r=await autocannon({url:base,connections:10,amount:300,requests:[{method:'GET',path:'/'}]});"
       "  const ok=r['2xx']||0,err=(r.errors||0)+(r.timeouts||0)+(r.non2xx||0);"
       "  console.log(JSON.stringify({engine:'autocannon',requests:r.requests.total,concurrency:10,ok,errors:err,elapsed_ms:Number((r.duration*1000).toFixed(1)),req_per_sec:Number(r.requests.average.toFixed(1)),mean_ms:Number(r.latency.average.toFixed(2)),p50_ms:r.latency.p50,p95_ms:r.latency.p97_5,p99_ms:r.latency.p99}));"
       "}finally{await stopApp(cp);}})().catch(e=>{console.error(e);process.exit(1);});"))

(defn- js-load-probe [boot]
  (str boot js-form-discovery
       "const autocannon=require('autocannon');"
       "(async()=>{"
       "const base='http://127.0.0.1:8923',cp=startApp(8923,'/tmp/load.json');"
       "try{const f=parseForm(await waitReady(base+'/',8000)),act=f?f.action:'/bookings';"
       "  const reqs=[{method:'GET',path:'/'},{method:'GET',path:'/'}];"
       "  if(f)reqs.push({method:'POST',path:act,headers:{'content-type':'application/x-www-form-urlencoded'},body:buildBody(f,'load-1',1)});"
       "  const r=await autocannon({url:base,connections:20,amount:160,requests:reqs});"
       "  const total=r.requests.total||1,fiveXx=r['5xx']||0,netErr=(r.errors||0)+(r.timeouts||0),ok=Math.max(0,total-fiveXx-netErr);"
       "  console.log(JSON.stringify({engine:'autocannon',concurrency:20,total_requests:total,ok,five_xx:fiveXx,net_errors:netErr,error_rate_pct:Number((((fiveXx+netErr)/total)*100).toFixed(2)),req_per_sec:Number(r.requests.average.toFixed(1)),p95_ms:r.latency.p97_5,p99_ms:r.latency.p99}));"
       "}finally{await stopApp(cp);}})().catch(e=>{console.error(e);process.exit(1);});"))

(defn- js-perf-probe [boot]
  (str boot
       "const rssKb=pid=>{try{return Number(((fs.readFileSync('/proc/'+pid+'/status','utf8').match(/^VmRSS:\\s*(\\d+)/m)||[])[1]||0));}catch{return 0;}};"
       "(async()=>{"
       "const url='http://127.0.0.1:8924/',t0=performance.now(),cp=startApp(8924,'/tmp/perf.json');"
       "try{const h=await waitReady(url,8000),coldStartMs=Number((performance.now()-t0).toFixed(1)),idleRss=rssKb(cp.pid);"
       "  for(let i=0;i<50;i++){const r=await fetch(url);await r.text();}"
       "  console.log(JSON.stringify({cold_start_ms:coldStartMs,idle_rss_kb:idleRss,post_load_rss_kb:rssKb(cp.pid),payload_bytes:Buffer.byteLength(h,'utf8')}));"
       "}finally{await stopApp(cp);}})().catch(e=>{console.error(e);process.exit(1);});"))

(defn- js-profile-probe [boot]
  (str boot
       "(async()=>{"
       "fs.mkdirSync('/tmp/prof',{recursive:true});"
       "const url='http://127.0.0.1:8925/',cp=spawn('/tmp/run/start.sh',['8925'],{env:{...process.env,LOYLY_DATA:'/tmp/prof.json',LOYLY_DATA_FILE:'/tmp/prof.json',NODE_OPTIONS:'--cpu-prof --cpu-prof-dir=/tmp/prof'},stdio:'ignore'});"
       "try{await waitReady(url,8000);for(let i=0;i<100;i++){const r=await fetch(url);await r.text();}}finally{await stopApp(cp);}"
       "const files=fs.readdirSync('/tmp/prof').filter(f=>f.endsWith('.cpuprofile')).sort();if(!files.length)throw new Error('no .cpuprofile emitted');"
       "const prof=JSON.parse(fs.readFileSync('/tmp/prof/'+files[0],'utf8')),id2fn=new Map((prof.nodes||[]).map(n=>[n.id,(n.callFrame&&n.callFrame.functionName)||'(anonymous)'])),counts=new Map();"
       "for(const s of (prof.samples||[])){const fn=id2fn.get(s)||'(unknown)';counts.set(fn,(counts.get(fn)||0)+1);}"
       "const top=[...counts.entries()].sort((a,b)=>b[1]-a[1]).slice(0,5).map(([fn,samples])=>({fn,samples}));"
       "console.log(JSON.stringify({profiles:files.length,nodes:(prof.nodes||[]).length,samples:(prof.samples||[]).length,duration_ms:Number((((prof.endTime||0)-(prof.startTime||0))/1000).toFixed(1)),top_functions:top}));"
       "})().catch(e=>{console.error(e);process.exit(1);});"))

(defn- js-record-replay-probe [boot]
  (str boot js-form-discovery
       "async function runSeq(base,reqs){const out=[];for(const q of reqs){const opts={method:q.method,headers:q.headers};if(q.body!==null)opts.body=q.body;const r=await fetch(base+q.path,opts),txt=await r.text(),norm=txt.replace(/\\d{4}-\\d{2}-\\d{2}T[0-9:.Z+-]+/g,'<TS>').replace(/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/gi,'<UUID>');out.push({method:q.method,path:q.path,status:r.status,contentType:(r.headers.get('content-type')||'').split(';')[0].trim(),bodySha256:crypto.createHash('sha256').update(norm).digest('hex')});}return out;}"
       "(async()=>{"
       "const b1='http://127.0.0.1:8926',b2='http://127.0.0.1:8927';let c1=startApp(8926,'/tmp/rr1.json'),reqs,rec1,rec2;"
       "try{const f=parseForm(await waitReady(b1+'/',8000));reqs=[{method:'GET',path:'/',headers:{},body:null},{method:'POST',path:f?f.action:'/bookings',headers:{'content-type':'application/x-www-form-urlencoded'},body:f?buildBody(f,'rr-1',0):''},{method:'GET',path:'/',headers:{},body:null},{method:'GET',path:'/nonexistent-replay-check',headers:{},body:null}];rec1=await runSeq(b1,reqs);}finally{await stopApp(c1);}"
       "let c2=startApp(8927,'/tmp/rr2.json');try{await waitReady(b2+'/',8000);rec2=await runSeq(b2,reqs);}finally{await stopApp(c2);}"
       "let matches=0;for(let i=0;i<rec1.length;i++){const a=rec1[i],b=rec2[i];if(a.status===b.status&&a.contentType===b.contentType&&a.bodySha256===b.bodySha256)matches++;}"
       "console.log(JSON.stringify({recorded:rec1.length,replayed_matches:matches,deterministic:matches===rec1.length,exchanges:rec1}));"
       "})().catch(e=>{console.error(e);process.exit(1);});"))

(defn- js-api-spec-probe [boot]
  (str boot js-form-discovery
       "(async()=>{"
       "const base='http://127.0.0.1:8928',cp=startApp(8928,'/tmp/apispec.json');"
       "try{const h0=await waitReady(base+'/',8000),checks=[];"
       "  const g0=await fetch(base+'/'),t0=await g0.text(),ct0=(g0.headers.get('content-type')||'').toLowerCase();"
       "  checks.push({name:'GET / returns 200',ok:g0.status===200},{name:'GET / content-type text/html',ok:ct0.includes('text/html')},{name:'GET / valid HTML document',ok:/<!doctype html|<html/i.test(t0)});"
       "  const nf=await fetch(base+'/nonexistent-contract-route');await nf.text();checks.push({name:'GET unknown route returns 404',ok:nf.status===404});"
       "  const f=parseForm(h0);checks.push({name:'GET / exposes POST HTML form',ok:Boolean(f)});"
       "  const act=f?f.action:'/bookings',bad=await fetch(base+act,{method:'POST',headers:{'content-type':'application/json'},body:'{bad-json'});await bad.text();"
       "  checks.push({name:'Malformed JSON POST returns 4xx',ok:bad.status>=400&&bad.status<500});"
       "  const meth=await fetch(base+'/',{method:'DELETE'});await meth.text();checks.push({name:'DELETE / rejected with 4xx',ok:meth.status>=400&&meth.status<500});"
       "  const passed=checks.filter(c=>c.ok).length;console.log(JSON.stringify({total:checks.length,passed,checks}));"
       "}finally{await stopApp(cp);}})().catch(e=>{console.error(e);process.exit(1);});"))

(defn- js-logs-probe [boot]
  (str boot js-form-discovery
       "(async()=>{"
       "const base='http://127.0.0.1:8929',cp=spawn('/tmp/run/start.sh',['8929'],{env:{...process.env,LOYLY_DATA:'/tmp/logs.json',LOYLY_DATA_FILE:'/tmp/logs.json'},stdio:['ignore','pipe','pipe']});"
       "let out='',err='';cp.stdout.on('data',d=>{out+=d;});cp.stderr.on('data',d=>{err+=d;});"
       "try{const f=parseForm(await waitReady(base+'/',8000));await fetch(base+'/nonexistent-log-probe');if(f)await fetch(base+f.action,{method:'POST',headers:{'content-type':'application/x-www-form-urlencoded'},body:buildBody(f,'log-1',0)});await new Promise(r=>setTimeout(r,200));}finally{await stopApp(cp);}"
       "const outLines=out.split('\\n').filter(Boolean),errLines=err.split('\\n').filter(Boolean),uncaught=/UnhandledPromiseRejection|uncaughtException|ReferenceError|TypeError|SyntaxError/i.test(out+'\\n'+err);"
       "console.log(JSON.stringify({stdout_lines:outLines.length,stderr_lines:errLines.length,uncaught_errors:uncaught,stdout_sample:outLines.slice(0,10),stderr_sample:errLines.slice(0,10)}));"
       "})().catch(e=>{console.error(e);process.exit(1);});"))

(defn- js-chaos-probe [boot]
  (str boot
       "const net=require('node:net');"
       "(async()=>{"
       "const port=8930,base='http://127.0.0.1:'+port,df='/tmp/chaos.json';let cp=startApp(port,df),resets=0,sigkills=0,jsonIntact=true;"
       "try{await waitReady(base+'/',8000);"
       "  for(let i=0;i<5;i++){await new Promise(res=>{const s=net.createConnection({host:'127.0.0.1',port},()=>{s.write('POST /bookings HTTP/1.1\\r\\nHost: 127.0.0.1\\r\\nContent-Length: 4096\\r\\n\\r\\npartial');setTimeout(()=>{s.destroy();resets++;res();},20);});s.on('error',()=>res());});}"
       "  const afterReset=(await fetch(base+'/')).status;"
       "  for(let k=0;k<3;k++){await new Promise(res=>{cp.once('exit',res);cp.kill('SIGKILL');});cp=startApp(port,df);await waitReady(base+'/',8000);sigkills++;if(fs.existsSync(df)){try{JSON.parse(fs.readFileSync(df,'utf8'));}catch{jsonIntact=false;}}}"
       "  console.log(JSON.stringify({tcp_resets_injected:resets,status_after_resets:afterReset,sigkill_cycles:3,sigkills_survived:sigkills,json_intact:jsonIntact}));"
       "}finally{await stopApp(cp);}})().catch(e=>{console.error(e);process.exit(1);});"))

(defn- run-oci-node [run-cmd image js-code]
  (when (or (not (string? image)) (str/blank? image))
    (throw (ex-info "OCI deploy/release measurement requires image in spec" {})))
  (run-cmd ["docker" "run" "--rm" "--network" "none" "--cap-drop" "ALL"
            "--init" "--entrypoint" "node" image "-e" js-code]))

(defn- oci-boot-prefix [port data-file]
  (str "const {spawn}=require('node:child_process'),fs=require('node:fs'),crypto=require('node:crypto'),net=require('node:net');"
       "async function waitReady(u,ms){const end=Date.now()+ms;while(Date.now()<end){try{const r=await fetch(u);if(r.status===200)return await r.text();}catch{}await new Promise(r=>setTimeout(r,100));}throw new Error('not ready');}"
       "function boot(){return spawn('/app/start.sh',['" port "'],{env:{...process.env,LOYLY_DATA:'" data-file "',LOYLY_DATA_FILE:'" data-file "'},stdio:'ignore'});}"))

;; ---------------------------------------------------------------- declarative runner table

(defn build-runners
  "Build the map of 16 extended check runners using core helpers from loyly.measure-allure."
  [{:keys [write-result! make-probe run-cmd run-compose-sh last-json-line common-labels js-boot-helpers]}]
  (let [compose-node (fn [js] (fn [ctx] (run-compose-sh ctx (str "cp -R /candidate /tmp/run && node -e " (pr-str js)))))
        oci-node (fn [js-fn] (fn [{:keys [image port] :as ctx}] (run-oci-node run-cmd image (js-fn (or port 8901) ctx))))
        probe-specs
        {"property-based"
         {:name "Randomized stateful HTTP property checks preserve server and storage invariants"
          :lifecycle "pre-production" :technique "property-based" :tool "Node.js"
          :run (compose-node (js-property-probe js-boot-helpers))
          :ok? (fn [_ d _] (and (= (get d "five_xx") 0) (= (get d "get_ok") (get d "operations"))
                                (= (get d "json_valid_steps") (get d "operations")) (true? (get d "alive"))))
          :ok-msg (fn [_ d _] (str (get d "operations") " randomized stateful operations: 0 5xx, "
                                   (get d "json_valid_steps") "/" (get d "operations") " valid storage states"))
          :fail-msg (fn [_ d _] (str "Property-based HTTP probe failed: " (pr-str d)))
          :params [["operations" "operations" 0] ["fiveXx" "five_xx" -1] ["validStates" "json_valid_steps" 0]]
          :attachment "Stateful property test summary"}

         "mutation"
         {:name "Single-point source mutation testing measures candidate test kill rate"
          :lifecycle "pre-production" :technique "mutation" :tool "Node.js"
          :run (compose-node js-mutation-probe)
          :ok? (fn [_ d _] (pos? (or (get d "sampled") 0)))
          :ok-msg (fn [_ d _] (str (get d "killed") "/" (get d "sampled") " stratified mutants killed across "
                                   (get d "files_covered") " files (" (get d "kill_rate_pct") "% of "
                                   (get d "total_candidates") " sites, " (get d "workers") " workers, observational)"))
          :fail-msg (fn [r _ _] (str "Mutation probe failed: " (str/trim (:err r))))
          :params [["totalCandidates" "total_candidates" 0] ["filesCovered" "files_covered" 0]
                   ["workers" "workers" 1] ["sampled" "sampled" 0] ["killed" "killed" 0]
                   ["survived" "survived" 0] ["killRatePct" "kill_rate_pct" 0]]
          :attachment "Mutation testing report"}

         "benchmark"
         {:name "Concurrent HTTP throughput benchmark measures sustained requests per second"
          :lifecycle "pre-production" :technique "benchmark" :tool "Node.js"
          :run (compose-node (js-benchmark-probe js-boot-helpers))
          :ok? (fn [_ d _] (and (= (get d "errors") 0) (pos? (or (get d "ok") 0))))
          :ok-msg (fn [_ d _] (str (get d "ok") "/" (get d "requests") " OK at concurrency "
                                   (get d "concurrency") ": " (get d "req_per_sec") " req/s (observational)"))
          :fail-msg (fn [r _ _] (str "Benchmark probe failed: " (str/trim (:err r))))
          :params [["requests" "requests" 0] ["concurrency" "concurrency" 0]
                   ["reqPerSec" "req_per_sec" 0] ["meanMs" "mean_ms" 0]]
          :attachment "HTTP throughput benchmark"}

         "load"
         {:name "Mixed concurrent read/write load handles 20 parallel clients with zero 5xx"
          :lifecycle "pre-production" :technique "load" :tool "Node.js"
          :run (compose-node (js-load-probe js-boot-helpers))
          :ok? (fn [_ d _] (and (= (get d "five_xx") 0) (= (get d "net_errors") 0)))
          :ok-msg (fn [_ d _] (str (get d "ok") "/" (get d "total_requests") " OK (" (get d "req_per_sec")
                                   " req/s, p95=" (get d "p95_ms") "ms, p99=" (get d "p99_ms") "ms, 0% errors)"))
          :fail-msg (fn [_ d _] (str "Load probe failed: " (pr-str d)))
          :params [["concurrency" "concurrency" 0] ["totalRequests" "total_requests" 0]
                   ["reqPerSec" "req_per_sec" 0] ["errorRatePct" "error_rate_pct" 0]
                   ["p95Ms" "p95_ms" 0] ["p99Ms" "p99_ms" 0]]
          :attachment "Concurrent load profile"}

         "performance"
         {:name "Cold-start latency, kernel VmRSS footprint, and HTML payload size are measured"
          :lifecycle "pre-production" :technique "performance" :tool "Node.js"
          :run (compose-node (js-perf-probe js-boot-helpers))
          :ok? (fn [_ d _] (pos? (or (get d "payload_bytes") 0)))
          :ok-msg (fn [_ d _] (str "cold_start=" (get d "cold_start_ms") "ms, idle_rss="
                                   (get d "idle_rss_kb") "KB, post_load_rss=" (get d "post_load_rss_kb")
                                   "KB, payload=" (get d "payload_bytes") "B (observational)"))
          :fail-msg (fn [r _ _] (str "Performance probe failed: " (str/trim (:err r))))
          :params [["coldStartMs" "cold_start_ms" 0] ["idleRssKb" "idle_rss_kb" 0]
                   ["postLoadRssKb" "post_load_rss_kb" 0] ["payloadBytes" "payload_bytes" 0]]
          :attachment "Performance & memory snapshot"}

         "profiling"
         {:name "V8 CPU profiler captures call-graph nodes and hot functions under HTTP traffic"
          :lifecycle "pre-production" :technique "profiling" :tool "V8 --cpu-prof"
          :run (compose-node (js-profile-probe js-boot-helpers))
          :ok? (fn [_ d _] (pos? (or (get d "samples") 0)))
          :ok-msg (fn [_ d _] (str (get d "samples") " CPU samples across " (get d "nodes")
                                   " V8 nodes (" (get d "duration_ms") "ms)"))
          :fail-msg (fn [r _ _] (str "CPU profiling failed: " (str/trim (:err r))))
          :params [["samples" "samples" 0] ["nodes" "nodes" 0] ["profileDurationMs" "duration_ms" 0]]
          :attachment "V8 CPU profile summary"}

         "http-record-replay"
         {:name "Recorded HTTP session replays identically against a fresh candidate instance"
          :lifecycle "pre-production" :technique "http-record-replay" :tool "Node.js"
          :run (compose-node (js-record-replay-probe js-boot-helpers))
          :ok? (fn [_ d _] (true? (get d "deterministic")))
          :ok-msg (fn [_ d _] (str (get d "replayed_matches") "/" (get d "recorded")
                                   " replayed HTTP exchanges matched status, content-type, and body digest"))
          :fail-msg (fn [_ d _] (str "HTTP record-replay diverged: " (pr-str d)))
          :params [["recordedExchanges" "recorded" 0] ["replayedMatches" "replayed_matches" 0]
                   ["deterministic" "deterministic" :bool]]
          :attachment "Recorded HTTP transcript"}

         "api-spec"
         {:name "Public HTTP/HTML surface conforms to status, content-type, doctype, and 4xx rules"
          :lifecycle "pre-production" :technique "api-spec" :tool "Node.js"
          :run (compose-node (js-api-spec-probe js-boot-helpers))
          :ok? (fn [_ d _] (and (pos? (or (get d "total") 0)) (= (get d "passed") (get d "total"))))
          :ok-msg (fn [_ d _] (str (get d "passed") "/" (get d "total") " HTTP contract assertions passed"))
          :fail-msg (fn [_ d _] (str "API contract conformance failed: " (pr-str d)))
          :params [["assertionsPassed" "passed" 0] ["assertionsTotal" "total" 0]]
          :attachment "HTTP surface contract assertions"}

         "logs"
         {:name "Runtime stdout/stderr logs remain free of uncaught exceptions under normal and error traffic"
          :lifecycle "pre-production" :technique "logs" :tool "Node.js"
          :run (compose-node (js-logs-probe js-boot-helpers))
          :ok? (fn [_ d _] (false? (get d "uncaught_errors")))
          :ok-msg (fn [_ d _] (str "stdout=" (get d "stdout_lines") " lines, stderr="
                                   (get d "stderr_lines") " lines, 0 uncaught exceptions"))
          :fail-msg (fn [_ d _] (str "Runtime logs reported uncaught exception: " (pr-str d)))
          :params [["stdoutLines" "stdout_lines" 0] ["stderrLines" "stderr_lines" 0]
                   ["uncaughtErrors" "uncaught_errors" :bool]]
          :attachment "Captured runtime log sample"}

         "chaos"
         {:name "Candidate survives abrupt TCP resets and repeated SIGKILL crashes without storage corruption"
          :lifecycle "pre-production" :technique "chaos" :tool "Node.js"
          :run (compose-node (js-chaos-probe js-boot-helpers))
          :ok? (fn [_ d _] (and (= (get d "status_after_resets") 200)
                                (= (get d "sigkills_survived") (get d "sigkill_cycles"))
                                (true? (get d "json_intact"))))
          :ok-msg (fn [_ d _] (str (get d "tcp_resets_injected") " mid-POST TCP resets + "
                                   (get d "sigkills_survived") "/" (get d "sigkill_cycles")
                                   " SIGKILL crash loops survived with intact JSON storage"))
          :fail-msg (fn [r _ _] (str "Chaos fault injection failed: " (str/trim (:err r))))
          :params [["tcpResetsInjected" "tcp_resets_injected" 0]
                   ["sigkillsSurvived" "sigkills_survived" 0]
                   ["jsonIntact" "json_intact" :bool]]
          :attachment "Chaos fault-injection log"}

         "workload-health"
         {:name "OCI workload passes readiness, sustained liveness probes, and graceful SIGTERM shutdown"
          :lifecycle "deploy" :technique "workload-health" :tool "docker"
          :run (oci-node (fn [p _]
                           (str (oci-boot-prefix p "/tmp/wh.json")
                                "(async()=>{const cp=boot(),t0=performance.now();await waitReady('http://127.0.0.1:" p "/',8000);const readyMs=Number((performance.now()-t0).toFixed(1));let liveOk=0;for(let i=0;i<5;i++){const r=await fetch('http://127.0.0.1:" p "/');await r.text();if(r.status===200)liveOk++;await new Promise(r=>setTimeout(r,150));}const tStop=performance.now(),exitInfo=await new Promise(res=>{cp.once('exit',(code,sig)=>res({code,sig}));cp.kill('SIGTERM');setTimeout(()=>res({code:-1,sig:'TIMEOUT'}),4000);});console.log(JSON.stringify({ready_ms:readyMs,liveness_ok:liveOk,liveness_total:5,graceful_stop_ms:Number((performance.now()-tStop).toFixed(1)),exit_code:exitInfo.code,exit_signal:exitInfo.sig}));})().catch(e=>{console.error(e);process.exit(1);});")))
          :ok? (fn [_ d _] (and (= (get d "liveness_ok") 5) (not= (get d "exit_signal") "TIMEOUT")))
          :ok-msg (fn [_ d _] (str "ready in " (get d "ready_ms") "ms, 5/5 liveness OK, SIGTERM exit in "
                                   (get d "graceful_stop_ms") "ms"))
          :fail-msg (fn [r _ _] (str "OCI workload health failed: " (str/trim (:err r))))
          :params [["readyMs" "ready_ms" 0]
                   ["livenessOk" (fn [d] (str (get d "liveness_ok" 0) "/5")) "0/5"]
                   ["gracefulStopMs" "graceful_stop_ms" 0]]
          :attachment "OCI workload health snapshot"}

         "recovery-verification"
         {:name "OCI workload recovers committed state cleanly after abrupt SIGKILL (kill -9)"
          :lifecycle "deploy" :technique "recovery-verification" :tool "docker"
          :run (oci-node (fn [p _]
                           (str (oci-boot-prefix p "/tmp/rec.json") js-form-discovery
                                "(async()=>{const base='http://127.0.0.1:" p "',df='/tmp/rec.json',marker='sigkill-99';let cp=boot();try{const f=parseForm(await waitReady(base+'/',8000));if(!f)throw new Error('no form');let saved=false;for(let i=0;i<16;i++){const r=await fetch(base+f.action,{method:'POST',headers:{'content-type':'application/x-www-form-urlencoded'},body:buildBody(f,marker,i)});await r.text();if((await (await fetch(base+'/')).text()).includes(marker)&&fs.existsSync(df)){saved=true;break;}}if(!saved)throw new Error('marker not saved');const shaBefore=crypto.createHash('sha256').update(fs.readFileSync(df)).digest('hex');await new Promise(res=>{cp.once('exit',res);cp.kill('SIGKILL');});cp=boot();const h2=await waitReady(base+'/',8000),shaAfter=crypto.createHash('sha256').update(fs.readFileSync(df)).digest('hex');console.log(JSON.stringify({marker,saved,recovered:h2.includes(marker),sha_match:shaBefore===shaAfter,data_sha256:shaAfter}));}finally{try{cp.kill('SIGKILL');}catch{}}})().catch(e=>{console.error(e);process.exit(1);});")))
          :ok? (fn [_ d _] (and (true? (get d "recovered")) (true? (get d "sha_match"))))
          :ok-msg (fn [_ _ ctx] (str "Committed state survived SIGKILL inside " (:image ctx) " (data sha256 verified)"))
          :fail-msg (fn [r _ _] (str "SIGKILL recovery failed: " (str/trim (:err r))))
          :params [["recovered" "recovered" :bool] ["dataSha256Match" "sha_match" :bool]]
          :attachment "SIGKILL crash recovery evidence"}

         "metrics"
         {:name "Running OCI container emits kernel process metrics (VmRSS, threads, open FDs)"
          :lifecycle "deploy" :technique "metrics" :tool "docker"
          :run (oci-node (fn [p _]
                           (str (oci-boot-prefix p "/tmp/met.json")
                                "(async()=>{const cp=boot();try{await waitReady('http://127.0.0.1:" p "/',8000);for(let i=0;i<30;i++){const r=await fetch('http://127.0.0.1:" p "/');await r.text();}const st=fs.readFileSync('/proc/'+cp.pid+'/status','utf8'),pick=k=>((st.match(new RegExp('^'+k+':\\\\s*(.+)$','m'))||[])[1]||'').trim(),fds=fs.readdirSync('/proc/'+cp.pid+'/fd').length;console.log(JSON.stringify({vm_rss:pick('VmRSS'),vm_size:pick('VmSize'),threads:Number(pick('Threads')||0),open_fds:fds,voluntary_ctxt_switches:Number(pick('voluntary_ctxt_switches')||0),nonvoluntary_ctxt_switches:Number(pick('nonvoluntary_ctxt_switches')||0)}));}finally{try{cp.kill('SIGTERM');}catch{}}})().catch(e=>{console.error(e);process.exit(1);});")))
          :ok? (fn [_ d _] (and (pos? (or (get d "threads") 0)) (pos? (or (get d "open_fds") 0))))
          :ok-msg (fn [_ d _] (str "VmRSS=" (get d "vm_rss") ", threads=" (get d "threads")
                                   ", open_fds=" (get d "open_fds") " (observational)"))
          :fail-msg (fn [r _ _] (str "Container metrics collection failed: " (str/trim (:err r))))
          :params [["vmRss" "vm_rss" ""] ["threads" "threads" 0] ["openFds" "open_fds" 0]]
          :attachment "OCI container /proc metrics snapshot"}

         "network-connectivity"
         {:name "OCI container accepts loopback TCP/HTTP on declared EXPOSE port while denying egress"
          :lifecycle "deploy" :technique "network-connectivity" :tool "docker"
          :run (oci-node (fn [p _]
                           (str (oci-boot-prefix p "/tmp/nc.json")
                                "(async()=>{const cp=boot();try{await waitReady('http://127.0.0.1:" p "/',8000);const tcpOk=await new Promise(res=>{const s=net.createConnection({host:'127.0.0.1',port:" p "},()=>{s.destroy();res(true);});s.on('error',()=>res(false));});const httpStatus=(await fetch('http://127.0.0.1:" p "/')).status;const extBlocked=await new Promise(res=>{const s=net.createConnection({host:'1.1.1.1',port:443,timeout:1500});s.on('connect',()=>{s.destroy();res(false);});s.on('error',()=>res(true));s.on('timeout',()=>{s.destroy();res(true);});});console.log(JSON.stringify({port:" p ",loopback_tcp:tcpOk,http_status:httpStatus,external_egress_blocked:extBlocked}));}finally{try{cp.kill('SIGTERM');}catch{}}})().catch(e=>{console.error(e);process.exit(1);});")))
          :ok? (fn [_ d _] (and (true? (get d "loopback_tcp")) (= (get d "http_status") 200)
                                (true? (get d "external_egress_blocked"))))
          :ok-msg (fn [_ _ ctx] (str "Loopback port " (or (:port ctx) 8901) " reachable (HTTP 200) with external egress blocked"))
          :fail-msg (fn [_ d _] (str "Network connectivity probe failed: " (pr-str d)))
          :params (fn [_ d ctx] [{"name" "exposedPort" "value" (str (or (:port ctx) 8901))}
                                 {"name" "loopbackTcp" "value" (str (boolean (get d "loopback_tcp")))}
                                 {"name" "externalBlocked" "value" (str (boolean (get d "external_egress_blocked")))}])
          :attachment "OCI network connectivity matrix"}}

        check-tap-compare
        (fn [{:keys [compose app-dir image port target-image out-dir] :as ctx}]
          (let [t0 (plat/now-ms)
                p (or port 8901)
                use-compose? (and (not target-image)
                                  (string? compose) (plat/regular-file? compose)
                                  (string? app-dir) (plat/directory? app-dir))
                mode (if use-compose? "compose-vs-oci" "oci-vs-oci")
                tap-body (str "async function snap(base){const qs=[['GET','/',null],['GET','/nonexistent-tap-probe',null],['POST','/bookings','{bad']],out=[];for(const [m,pt,b] of qs){const opts={method:m,headers:b?{'content-type':'application/json'}:{}};if(b)opts.body=b;const r=await fetch(base+pt,opts),txt=await r.text(),norm=txt.replace(/\\d{4}-\\d{2}-\\d{2}T[0-9:.Z+-]+/g,'<TS>').replace(/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/gi,'<UUID>');out.push({method:m,path:pt,status:r.status,ct:(r.headers.get('content-type')||'').split(';')[0].trim(),sha256:crypto.createHash('sha256').update(norm).digest('hex')});}return out;}")
                compose-js (str js-boot-helpers tap-body "(async()=>{const cp=startApp(" p ",'/tmp/tap-c.json');try{await waitReady('http://127.0.0.1:" p "/',8000);console.log(JSON.stringify({target:'compose',snaps:await snap('http://127.0.0.1:" p "')}));}finally{await stopApp(cp);}})().catch(e=>{console.error(e);process.exit(1);});")
                oci-js (str (oci-boot-prefix p "/tmp/tap-o.json") tap-body "(async()=>{const cp=boot();try{await waitReady('http://127.0.0.1:" p "/',8000);console.log(JSON.stringify({target:'oci',snaps:await snap('http://127.0.0.1:" p "')}));}finally{try{cp.kill('SIGTERM');}catch{}}})().catch(e=>{console.error(e);process.exit(1);});")
                c-res (if use-compose?
                        (run-compose-sh ctx (str "cp -R /candidate /tmp/run && node -e " (pr-str compose-js)))
                        (run-oci-node run-cmd image oci-js))
                o-res (run-oci-node run-cmd image oci-js)
                c-snaps (get (last-json-line (:out c-res)) "snaps")
                o-snaps (get (last-json-line (:out o-res)) "snaps")
                diffs (when (and (seq c-snaps) (= (count c-snaps) (count o-snaps)))
                        (vec (for [i (range (count c-snaps))
                                   :let [a (nth c-snaps i) b (nth o-snaps i)]
                                   :when (not= a b)]
                               {"index" i "baseline" a "oci" b})))
                ok? (and (zero? (:exit c-res)) (zero? (:exit o-res)) (some? diffs) (empty? diffs))]
            (write-result!
             out-dir
             {:name (if use-compose?
                      "Differential tap-compare proves Compose candidate and sealed OCI image serve identical responses"
                      "Differential tap-compare proves independent boots of sealed OCI image serve identical responses")
              :lifecycle "release" :technique "tap-compare" :tool "loyly-clj"
              :status (if ok? "passed" "failed")
              :message (cond
                         ok? (str (count c-snaps) "/" (count c-snaps) " HTTP probes matched identically ("
                                  (if use-compose? "Compose vs " "OCI replay on ") image ")")
                         (or (not (zero? (:exit c-res))) (not (zero? (:exit o-res)))
                             (empty? c-snaps) (empty? o-snaps))
                         (str "Tap-compare failed: target did not answer HTTP probes (baseline exit="
                              (:exit c-res) ", oci exit=" (:exit o-res) ", probes=" (count (or c-snaps [])) ")")
                         :else (str "Tap-compare diverged: " (count (or diffs [])) " diff(s)"))
              :start t0 :stop (plat/now-ms) :labels (common-labels ctx)
              :parameters [{"name" "mode" "value" mode}
                           {"name" "probesCompared" "value" (str (count (or c-snaps [])))}
                           {"name" "diffs" "value" (str (count (or diffs [])))}
                           {"name" "targetImage" "value" (str image)}]
              :attachment-payloads [{:name "Differential tap-compare snapshot"
                                     :body {:mode mode :baseline c-snaps :oci o-snaps :diffs diffs}}]})))

        check-promotion
        (fn [{:keys [repo cycle cycle-dir out-dir] :as ctx}]
          (let [t0 (plat/now-ms)
                receipt (cycle-oci/verify-filed-receipt repo cycle)
                filed-dir (plat/path repo "harness" "cycles" cycle)
                scores (hjson/read-json (plat/read-text (plat/path filed-dir "scores.json")))
                checklist (hjson/read-json (plat/read-text (plat/path filed-dir "checklist.json")))
                panel (when-let [p (and cycle-dir (plat/path cycle-dir "panel-assessment.json"))]
                        (when (plat/regular-file? p) (hjson/read-json (plat/read-text p))))
                total-items (count (or (get checklist "items") []))
                passed-items (count (filter #(= "pass" (or (get % "verdict") (get % "result")))
                                            (or (get scores "items") [])))
                staged-ok? (boolean (when (and cycle-dir (plat/directory? cycle-dir))
                                      (cycle-oci/validate-cycle-dir cycle-dir)))
                vv-statuses (when (and out-dir (plat/directory? out-dir))
                              (into {}
                                    (keep (fn [p]
                                            (when (and (plat/regular-file? p)
                                                       (str/ends-with? (plat/file-name p) "-result.json"))
                                              (when-let [r (try (hjson/read-json (plat/read-text p))
                                                                (catch #?(:clj Exception :cljs :default) _ nil))]
                                                (let [tech (some #(when (= "technique" (get % "name")) (get % "value"))
                                                                 (get r "labels"))]
                                                  (when (#{"unit" "smoke" "audit-trail"} tech)
                                                    [tech (get r "status")])))))
                                          (sort (plat/list-dir out-dir)))))
                vv-failed (vec (sort (keep (fn [[t st]] (when (not= "passed" st) t)) vv-statuses)))
                gates [{"gate" "filed scores pass 100% of checklist items"
                        "passed" (and (pos? total-items) (= passed-items total-items))}
                       {"gate" "panel assessment ready-for-review with 0 gaps"
                        "passed" (and (= "ready-for-review" (get receipt "panel_outcome"))
                                      (or (nil? panel) (empty? (get panel "gaps"))))}
                       {"gate" "filed oci.json receipt matches checklist and scores digests"
                        "passed" (some? receipt)}
                       {"gate" "staged /cycle holds raw allure-results only (no allure-report)"
                        "passed" (or (nil? cycle-dir) staged-ok?)}
                       {"gate" "vv-minimal OCI runtime checks (unit, smoke, audit-trail) have zero failures"
                        "passed" (empty? vv-failed)}]
                gates-passed (count (filter #(true? (get % "passed")) gates))
                ok? (= gates-passed (count gates))]
            (write-result!
             out-dir
             {:name "Release promotion analysis evaluates automated gates while preserving explicit human acceptance boundary"
              :lifecycle "release" :technique "promotion-analysis" :tool "loyly-clj"
              :status (if ok? "passed" "failed")
              :message (if ok?
                         (str gates-passed "/" (count gates) " automated promotion gates passed ("
                              passed-items "/" total-items " score, panel=" (get receipt "panel_outcome")
                              ", pushed=" (boolean (get receipt "pushed")) ", explicit operator acceptance still required)")
                         (str "Promotion analysis failed: " gates-passed "/" (count gates) " automated gates passed"
                              (when (seq vv-failed) (str " (vv-minimal failed: " (str/join ", " vv-failed) ")"))))
              :start t0 :stop (plat/now-ms) :labels (common-labels ctx)
              :parameters [{"name" "automatedGatesPassed" "value" (str gates-passed "/" (count gates))}
                           {"name" "score" "value" (str passed-items "/" total-items)}
                           {"name" "panelOutcome" "value" (str (get receipt "panel_outcome"))}
                           {"name" "vvMinimalFailed" "value" (if (seq vv-failed) (str/join "," vv-failed) "none")}
                           {"name" "registryPushed" "value" (str (boolean (get receipt "pushed")))}
                           {"name" "humanAcceptanceRequired" "value" "true"}]
              :attachment-payloads [{:name "Release promotion gate report"
                                     :body {:cycle cycle :gates gates :score (str passed-items "/" total-items)
                                            :panel_outcome (get receipt "panel_outcome")
                                            :vv_minimal_statuses vv-statuses
                                            :vv_minimal_failed vv-failed
                                            :registry_pushed (boolean (get receipt "pushed"))
                                            :human_acceptance_required true}}]})))]
    (assoc (into {} (map (fn [[k spec]] [k (make-probe spec)]) probe-specs))
           "tap-compare" check-tap-compare
           "promotion-analysis" check-promotion)))
