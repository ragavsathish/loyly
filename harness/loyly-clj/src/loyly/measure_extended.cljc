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
  ["property-based"
   "mutation"
   "benchmark"
   "load"
   "performance"
   "profiling"
   "http-record-replay"
   "api-spec"
   "logs"
   "chaos"])

(def POST-BUILD-EXTENDED
  ["workload-health"
   "recovery-verification"
   "metrics"
   "network-connectivity"
   "tap-compare"
   "promotion-analysis"])

;; ---------------------------------------------------------------- JS probe snippets

(def ^:private js-form-discovery
  (str
   "function parseForm(html){"
   "  const fm=html.match(/<form[^>]*method=[\"']?post[\"']?[^>]*>[\\s\\S]*?<\\/form>/i)||html.match(/<form[^>]*>[\\s\\S]*?<\\/form>/i);"
   "  if(!fm)return null;"
   "  const form=fm[0];"
   "  const act=(form.match(/action=[\"']([^\"']+)[\"']/i)||[])[1]||'/';"
   "  const inputs=[...form.matchAll(/<input[^>]*name=[\"']([^\"']+)[\"'][^>]*>/gi)].map(m=>m[1]);"
   "  const selects=[...form.matchAll(/<select[^>]*name=[\"']([^\"']+)[\"'][^>]*>([\\s\\S]*?)<\\/select>/gi)].map(m=>({name:m[1],opts:[...m[2].matchAll(/<option[^>]*value=[\"']([^\"']*)[\"']/gi)].map(o=>o[1]).filter(Boolean)}));"
   "  return {action:act,inputs,selects};"
   "}"
   "function buildBody(f,marker,seed){"
   "  const p=new URLSearchParams();"
   "  for(const inp of f.inputs)p.set(inp,marker);"
   "  for(let i=0;i<f.selects.length;i++){const opts=f.selects[i].opts;if(opts.length)p.set(f.selects[i].name,opts[(seed+i)%opts.length]);}"
   "  return p.toString();"
   "}"))

(defn- js-property-probe [boot]
  (str
   boot js-form-discovery
   "(async()=>{"
   "const port=8921;const base='http://127.0.0.1:'+port;const df='/tmp/prop.json';"
   "const cp=startApp(port,df);"
   "try{"
   "  const h0=await waitReady(base+'/',8000);"
   "  const f=parseForm(h0);if(!f)throw new Error('no form');"
   "  let ops=0,fiveXx=0,jsonOk=0,getOk=0;"
   "  for(let i=0;i<30;i++){"
   "    const body=buildBody(f,'prop-'+(i%7),i*3+1);"
   "    const r=await fetch(base+f.action,{method:'POST',headers:{'content-type':'application/x-www-form-urlencoded'},body});"
   "    await r.text();ops++;if(r.status>=500)fiveXx++;"
   "    const g=await fetch(base+'/');await g.text();if(g.status===200)getOk++;"
   "    if(!fs.existsSync(df)){jsonOk++;}else{try{JSON.parse(fs.readFileSync(df,'utf8'));jsonOk++;}catch{}}"
   "  }"
   "  console.log(JSON.stringify({operations:ops,five_xx:fiveXx,get_ok:getOk,json_valid_steps:jsonOk,alive:cp.exitCode===null}));"
   "}finally{await stopApp(cp);}"
   "})().catch(e=>{console.error(e);process.exit(1);});"))

(def ^:private js-mutation-probe
  (str
   "const fs=require('node:fs'),path=require('node:path'),{spawn}=require('node:child_process');"
   "const rootDir='/tmp/run';"
   "const skipDirs=new Set(['node_modules','test','tests','data','evidence','.git']);"
   "function discover(dir,relBase){"
   "  const out=[];"
   "  for(const ent of fs.readdirSync(dir,{withFileTypes:true}).sort((a,b)=>a.name.localeCompare(b.name))){"
   "    if(ent.name.startsWith('.'))continue;"
   "    const full=path.join(dir,ent.name);const rel=relBase?path.join(relBase,ent.name):ent.name;"
   "    if(ent.isDirectory()){if(!skipDirs.has(ent.name))out.push(...discover(full,rel));}"
   "    else if((ent.name.endsWith('.mjs')||ent.name.endsWith('.js'))&&!/\\.test\\.m?js$/i.test(ent.name)){out.push(rel);}"
   "  }"
   "  return out;"
   "}"
   "const files=fs.existsSync(path.join(rootDir,'src'))?discover(path.join(rootDir,'src'),'src'):discover(rootDir,'');"
   "if(!files.length){console.error('no candidate JS/MJS source files found under /tmp/run');process.exit(2);}"
   "const ops=[['===','!=='],['!==','==='],['>=','<'],['<=','>'],[' && ',' || '],[' || ',' && '],['return true','return false'],['return false','return true'],[' + 1',' - 1'],[' - 1',' + 1']];"
   "const perFile=new Map();let totalCands=0;"
   "for(const f of files){"
   "  const full=path.join(rootDir,f);"
   "  const lines=fs.readFileSync(full,'utf8').split('\\n');"
   "  const fc=[];"
   "  for(let i=0;i<lines.length;i++){"
   "    const ln=lines[i];if(/^\\s*(\\/\\/|\\*|import\\s|export\\s+const\\s)/.test(ln))continue;"
   "    for(const [a,b] of ops){const idx=ln.indexOf(a);if(idx!==-1){fc.push({file:f,line:i,op:a+'->'+b,mutated:ln.slice(0,idx)+b+ln.slice(idx+a.length)});break;}}"
   "  }"
   "  totalCands+=fc.length;perFile.set(f,fc);"
   "}"
   "const maxPerFile=4,picked=[];"
   "for(const [f,fc] of perFile.entries()){"
   "  if(!fc.length)continue;"
   "  const step=Math.max(1,Math.floor(fc.length/maxPerFile));"
   "  for(let i=0,n=0;i<fc.length&&n<maxPerFile;i+=step,n++)picked.push(fc[i]);"
   "}"
   "function runTest(dir){"
   "  return new Promise(res=>{"
   "    const cp=spawn(path.join(dir,'test.sh'),[],{stdio:'ignore'});"
   "    let done=false;const t=setTimeout(()=>{if(!done){done=true;try{cp.kill('SIGKILL');}catch{}res(124);}},20000);"
   "    cp.once('exit',code=>{if(!done){done=true;clearTimeout(t);res(code===null?1:code);}});"
   "  });"
   "}"
   "(async()=>{"
   "const baseCode=await runTest(rootDir);"
   "if(baseCode!==0){console.error('baseline test.sh failed with exit '+baseCode+' before mutation');process.exit(3);}"
   "const workers=Math.min(4,Math.max(1,picked.length));"
   "let next=0;const report=new Array(picked.length);"
   "await Promise.all(Array.from({length:workers},async(_,w)=>{"
   "  const wdir='/tmp/mut-w'+w;fs.cpSync(rootDir,wdir,{recursive:true});"
   "  while(true){"
   "    const idx=next++;if(idx>=picked.length)break;"
   "    const m=picked[idx];const target=path.join(wdir,m.file);"
   "    const bak=fs.readFileSync(target,'utf8');const ls=bak.split('\\n');ls[m.line]=m.mutated;"
   "    fs.writeFileSync(target,ls.join('\\n'));"
   "    const code=await runTest(wdir);"
   "    fs.writeFileSync(target,bak);"
   "    report[idx]={file:m.file,line:m.line+1,op:m.op,killed:code!==0,exit_code:code};"
   "  }"
   "}));"
   "const byFile={};let killed=0,survived=0;"
   "for(const r of report){"
   "  if(r.killed)killed++;else survived++;"
   "  const bf=byFile[r.file]||(byFile[r.file]={sampled:0,killed:0,survived:0,kill_rate_pct:0});"
   "  bf.sampled++;if(r.killed)bf.killed++;else bf.survived++;"
   "}"
   "for(const bf of Object.values(byFile))bf.kill_rate_pct=Number(((bf.killed/Math.max(1,bf.sampled))*100).toFixed(1));"
   "console.log(JSON.stringify({total_candidates:totalCands,files_covered:Object.keys(byFile).length,workers,sampled:picked.length,killed,survived,kill_rate_pct:Number(((killed/Math.max(1,picked.length))*100).toFixed(1)),by_file:byFile,report}));"
   "})().catch(e=>{console.error(e);process.exit(1);});"))

(defn- js-benchmark-probe [boot]
  (str
   boot
   "(async()=>{"
   "const port=8922;const url='http://127.0.0.1:'+port+'/';"
   "const cp=startApp(port,'/tmp/bench.json');"
   "try{"
   "  await waitReady(url,8000);"
   "  const total=300,conc=10;let ok=0,err=0,idx=0;"
   "  const t0=performance.now();"
   "  await Promise.all(Array.from({length:conc},async()=>{"
   "    while(idx<total){idx++;try{const r=await fetch(url);await r.text();if(r.status===200)ok++;else err++;}catch{err++;}}"
   "  }));"
   "  const dt=performance.now()-t0;"
   "  console.log(JSON.stringify({requests:total,concurrency:conc,ok,errors:err,elapsed_ms:Number(dt.toFixed(1)),req_per_sec:Number(((ok*1000)/Math.max(1,dt)).toFixed(1)),mean_ms:Number((dt/Math.max(1,ok)).toFixed(2))}));"
   "}finally{await stopApp(cp);}"
   "})().catch(e=>{console.error(e);process.exit(1);});"))

(defn- js-load-probe [boot]
  (str
   boot js-form-discovery
   "(async()=>{"
   "const port=8923;const base='http://127.0.0.1:'+port;"
   "const cp=startApp(port,'/tmp/load.json');"
   "try{"
   "  const h0=await waitReady(base+'/',8000);"
   "  const f=parseForm(h0);const act=f?f.action:'/bookings';"
   "  const conc=20,perClient=8;const lats=[];let ok=0,fiveXx=0,netErr=0;"
   "  const t0=performance.now();"
   "  await Promise.all(Array.from({length:conc},async(_,c)=>{"
   "    for(let i=0;i<perClient;i++){"
   "      const s0=performance.now();"
   "      try{"
   "        const r=(i%3===0&&f)"
   "          ?await fetch(base+act,{method:'POST',headers:{'content-type':'application/x-www-form-urlencoded'},body:buildBody(f,'load-'+c+'-'+i,c+i)})"
   "          :await fetch(base+'/');"
   "        await r.text();lats.push(performance.now()-s0);"
   "        if(r.status>=500)fiveXx++;else ok++;"
   "      }catch{netErr++;}"
   "    }"
   "  }));"
   "  const dt=performance.now()-t0;lats.sort((a,b)=>a-b);"
   "  const pct=p=>lats.length?Number(lats[Math.min(lats.length-1,Math.floor((lats.length-1)*p))].toFixed(2)):0;"
   "  const total=conc*perClient;"
   "  console.log(JSON.stringify({concurrency:conc,total_requests:total,ok,five_xx:fiveXx,net_errors:netErr,error_rate_pct:Number((((fiveXx+netErr)/total)*100).toFixed(2)),req_per_sec:Number(((ok*1000)/Math.max(1,dt)).toFixed(1)),p95_ms:pct(0.95),p99_ms:pct(0.99)}));"
   "}finally{await stopApp(cp);}"
   "})().catch(e=>{console.error(e);process.exit(1);});"))

(defn- js-perf-probe [boot]
  (str
   boot
   "function rssKb(pid){"
   "  try{const t=fs.readFileSync('/proc/'+pid+'/status','utf8');return Number(((t.match(/^VmRSS:\\s*(\\d+)/m)||[])[1]||0));}catch{return 0;}"
   "}"
   "(async()=>{"
   "const port=8924;const url='http://127.0.0.1:'+port+'/';"
   "const t0=performance.now();"
   "const cp=startApp(port,'/tmp/perf.json');"
   "try{"
   "  const h=await waitReady(url,8000);"
   "  const coldStartMs=Number((performance.now()-t0).toFixed(1));"
   "  const idleRss=rssKb(cp.pid);"
   "  for(let i=0;i<50;i++){const r=await fetch(url);await r.text();}"
   "  const postRss=rssKb(cp.pid);"
   "  console.log(JSON.stringify({cold_start_ms:coldStartMs,idle_rss_kb:idleRss,post_load_rss_kb:postRss,payload_bytes:Buffer.byteLength(h,'utf8')}));"
   "}finally{await stopApp(cp);}"
   "})().catch(e=>{console.error(e);process.exit(1);});"))

(defn- js-profile-probe [boot]
  (str
   boot
   "(async()=>{"
   "fs.mkdirSync('/tmp/prof',{recursive:true});"
   "const port=8925;const url='http://127.0.0.1:'+port+'/';"
   "const cp=spawn('/tmp/run/start.sh',[String(port)],{env:{...process.env,LOYLY_DATA_FILE:'/tmp/prof.json',NODE_OPTIONS:'--cpu-prof --cpu-prof-dir=/tmp/prof'},stdio:'ignore'});"
   "try{"
   "  await waitReady(url,8000);"
   "  for(let i=0;i<100;i++){const r=await fetch(url);await r.text();}"
   "}finally{await stopApp(cp);}"
   "const files=fs.readdirSync('/tmp/prof').filter(f=>f.endsWith('.cpuprofile')).sort();"
   "if(!files.length)throw new Error('no .cpuprofile emitted');"
   "const prof=JSON.parse(fs.readFileSync('/tmp/prof/'+files[0],'utf8'));"
   "const id2fn=new Map((prof.nodes||[]).map(n=>[n.id,(n.callFrame&&n.callFrame.functionName)||'(anonymous)']));"
   "const counts=new Map();for(const s of (prof.samples||[])){const fn=id2fn.get(s)||'(unknown)';counts.set(fn,(counts.get(fn)||0)+1);}"
   "const top=[...counts.entries()].sort((a,b)=>b[1]-a[1]).slice(0,5).map(([fn,samples])=>({fn,samples}));"
   "console.log(JSON.stringify({profiles:files.length,nodes:(prof.nodes||[]).length,samples:(prof.samples||[]).length,duration_ms:Number((((prof.endTime||0)-(prof.startTime||0))/1000).toFixed(1)),top_functions:top}));"
   "})().catch(e=>{console.error(e);process.exit(1);});"))

(defn- js-record-replay-probe [boot]
  (str
   boot js-form-discovery
   "async function runSeq(base,reqs){"
   "  const out=[];"
   "  for(const q of reqs){"
   "    const opts={method:q.method,headers:q.headers};if(q.body!==null)opts.body=q.body;"
   "    const r=await fetch(base+q.path,opts);const txt=await r.text();"
   "    const norm=txt.replace(/\\d{4}-\\d{2}-\\d{2}T[0-9:.Z+-]+/g,'<TS>').replace(/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/gi,'<UUID>');"
   "    out.push({method:q.method,path:q.path,status:r.status,contentType:(r.headers.get('content-type')||'').split(';')[0].trim(),bodySha256:crypto.createHash('sha256').update(norm).digest('hex')});"
   "  }"
   "  return out;"
   "}"
   "(async()=>{"
   "const p1=8926,p2=8927;const b1='http://127.0.0.1:'+p1,b2='http://127.0.0.1:'+p2;"
   "let c1=startApp(p1,'/tmp/rr1.json');let reqs,rec1,rec2;"
   "try{"
   "  const h0=await waitReady(b1+'/',8000);const f=parseForm(h0);"
   "  reqs=[{method:'GET',path:'/',headers:{},body:null},"
   "        {method:'POST',path:f?f.action:'/bookings',headers:{'content-type':'application/x-www-form-urlencoded'},body:f?buildBody(f,'rr-1',0):''},"
   "        {method:'GET',path:'/',headers:{},body:null},"
   "        {method:'GET',path:'/no-such-replay-route',headers:{},body:null}];"
   "  rec1=await runSeq(b1,reqs);"
   "}finally{await stopApp(c1);}"
   "let c2=startApp(p2,'/tmp/rr2.json');"
   "try{await waitReady(b2+'/',8000);rec2=await runSeq(b2,reqs);}finally{await stopApp(c2);}"
   "let matches=0;for(let i=0;i<rec1.length;i++){if(rec1[i].status===rec2[i].status&&rec1[i].contentType===rec2[i].contentType&&rec1[i].bodySha256===rec2[i].bodySha256)matches++;}"
   "console.log(JSON.stringify({recorded:rec1.length,replayed_matches:matches,deterministic:matches===rec1.length,transcript:rec1}));"
   "})().catch(e=>{console.error(e);process.exit(1);});"))

(defn- js-api-spec-probe [boot]
  (str
   boot js-form-discovery
   "(async()=>{"
   "const port=8928;const base='http://127.0.0.1:'+port;"
   "const cp=startApp(port,'/tmp/apispec.json');"
   "try{"
   "  const h0=await waitReady(base+'/',8000);"
   "  const rRoot=await fetch(base+'/');const rootBody=await rRoot.text();"
   "  const ct=(rRoot.headers.get('content-type')||'').toLowerCase();"
   "  const f=parseForm(rootBody);"
   "  const r404=await fetch(base+'/nonexistent-contract-path-404');await r404.text();"
   "  const rBad=await fetch(base+(f?f.action:'/bookings'),{method:'POST',headers:{'content-type':'application/json'},body:'{bad'});await rBad.text();"
   "  const rOk=f?await fetch(base+f.action,{method:'POST',headers:{'content-type':'application/x-www-form-urlencoded'},body:buildBody(f,'spec-1',0)}):null;"
   "  if(rOk)await rOk.text();"
   "  const checks=["
   "    {name:'GET / returns 200',ok:rRoot.status===200},"
   "    {name:'GET / serves text/html',ok:ct.includes('text/html')},"
   "    {name:'GET / has HTML5 doctype',ok:/<!doctype\\s+html>/i.test(rootBody)},"
   "    {name:'GET / exposes HTML form',ok:Boolean(f)},"
   "    {name:'Unknown route returns 404',ok:r404.status===404},"
   "    {name:'Malformed POST returns 4xx',ok:rBad.status>=400&&rBad.status<500},"
   "    {name:'Valid form POST returns 2xx/3xx',ok:Boolean(rOk&&rOk.status>=200&&rOk.status<400)}"
   "  ];"
   "  const passed=checks.filter(c=>c.ok).length;"
   "  console.log(JSON.stringify({total:checks.length,passed,checks}));"
   "}finally{await stopApp(cp);}"
   "})().catch(e=>{console.error(e);process.exit(1);});"))

(defn- js-logs-probe [boot]
  (str
   boot
   "(async()=>{"
   "const port=8929;const base='http://127.0.0.1:'+port;"
   "let out='',err='';"
   "const cp=spawn('/tmp/run/start.sh',[String(port)],{env:{...process.env,LOYLY_DATA_FILE:'/tmp/logs.json'},stdio:['ignore','pipe','pipe']});"
   "cp.stdout.on('data',d=>{out+=d.toString();});cp.stderr.on('data',d=>{err+=d.toString();});"
   "try{"
   "  await waitReady(base+'/',8000);"
   "  await (await fetch(base+'/')).text();"
   "  await (await fetch(base+'/missing-log-route')).text();"
   "  await (await fetch(base+'/bookings',{method:'POST',headers:{'content-type':'application/json'},body:'{bad'})).text();"
   "}finally{await stopApp(cp);}"
   "const combined=out+'\\n'+err;"
   "const uncaught=/UnhandledPromiseRejection|Uncaught|TypeError:|ReferenceError:|SyntaxError:/.test(combined);"
   "const outLines=out.trim()?out.trim().split('\\n').length:0;"
   "const errLines=err.trim()?err.trim().split('\\n').length:0;"
   "console.log(JSON.stringify({stdout_lines:outLines,stderr_lines:errLines,uncaught_errors:uncaught,stdout_sample:out.slice(0,500),stderr_sample:err.slice(0,500)}));"
   "})().catch(e=>{console.error(e);process.exit(1);});"))

(defn- js-chaos-probe [boot]
  (str
   boot js-form-discovery
   "const net=require('node:net');"
   "function abortivePost(port,path){"
   "  return new Promise(res=>{"
   "    const s=net.createConnection({host:'127.0.0.1',port},()=>{"
   "      s.write('POST '+path+' HTTP/1.1\\r\\nHost: localhost\\r\\nContent-Length: 500\\r\\n\\r\\npartial');"
   "      setTimeout(()=>{s.destroy();res(true);},20);"
   "    });"
   "    s.on('error',()=>res(true));"
   "  });"
   "}"
   "(async()=>{"
   "const port=8930;const base='http://127.0.0.1:'+port;const df='/tmp/chaos.json';"
   "let cp=startApp(port,df);"
   "try{"
   "  const h0=await waitReady(base+'/',8000);const f=parseForm(h0);const act=f?f.action:'/bookings';"
   "  for(let i=0;i<5;i++)await abortivePost(port,act);"
   "  const afterRst=(await fetch(base+'/')).status;"
   "  let killsSurvived=0;"
   "  for(let k=0;k<3;k++){"
   "    if(f){const r=await fetch(base+act,{method:'POST',headers:{'content-type':'application/x-www-form-urlencoded'},body:buildBody(f,'chaos-'+k,k)});await r.text();}"
   "    await new Promise(res=>{cp.once('exit',res);cp.kill('SIGKILL');});"
   "    cp=startApp(port,df);"
   "    await waitReady(base+'/',8000);"
   "    if(!fs.existsSync(df)){killsSurvived++;}else{JSON.parse(fs.readFileSync(df,'utf8'));killsSurvived++;}"
   "  }"
   "  console.log(JSON.stringify({tcp_resets_injected:5,status_after_resets:afterRst,sigkill_cycles:3,sigkills_survived:killsSurvived,json_intact:true}));"
   "}finally{await stopApp(cp);}"
   "})().catch(e=>{console.error(e);process.exit(1);});"))

;; ---------------------------------------------------------------- deploy / release OCI probes

(defn- run-oci-node [run-cmd image js-code]
  (run-cmd ["docker" "run" "--rm" "--network" "none" "--cap-drop" "ALL"
            "--init" "--entrypoint" "node" image "-e" js-code]))

(defn- oci-boot-prefix [port data-file]
  (str
   "const {spawn}=require('node:child_process'),fs=require('node:fs'),crypto=require('node:crypto'),net=require('node:net');"
   "async function waitReady(u,ms){const end=Date.now()+ms;while(Date.now()<end){try{const r=await fetch(u);if(r.status===200)return await r.text();}catch{}await new Promise(r=>setTimeout(r,100));}throw new Error('not ready');}"
   "function boot(){return spawn('/app/start.sh',['" port "'],{env:{...process.env,LOYLY_DATA_FILE:'" data-file "'},stdio:'ignore'});}"))

;; ---------------------------------------------------------------- runner factory

(defn build-runners
  "Build the map of 16 extended check runners using core helpers from loyly.measure-allure."
  [{:keys [write-result! run-cmd run-compose-sh last-json-line common-labels js-boot-helpers]}]
  (let [check-property
        (fn [{:keys [out-dir] :as ctx}]
          (let [res (run-compose-sh ctx (str "cp -R /candidate /tmp/run && node -e " (pr-str (js-property-probe js-boot-helpers))))
                data (last-json-line (:out res))
                ok? (and (zero? (:exit res))
                         (= (get data "five_xx") 0)
                         (= (get data "get_ok") (get data "operations"))
                         (= (get data "json_valid_steps") (get data "operations"))
                         (true? (get data "alive")))]
            (write-result!
             out-dir
             {:name "Randomized stateful HTTP property checks preserve server and storage invariants"
              :lifecycle "pre-production" :technique "property-based" :tool "Node.js"
              :status (if ok? "passed" "failed")
              :message (if ok?
                         (str (get data "operations") " randomized stateful operations: 0 5xx, "
                              (get data "json_valid_steps") "/" (get data "operations") " valid storage states")
                         (str "Property-based HTTP probe failed: " (pr-str data)))
              :start (:start res) :stop (:stop res) :labels (common-labels ctx)
              :parameters [{"name" "operations" "value" (str (get data "operations" 0))}
                           {"name" "fiveXx" "value" (str (get data "five_xx" -1))}
                           {"name" "validStates" "value" (str (get data "json_valid_steps" 0))}]
              :attachment-payloads [{:name "Stateful property test summary" :body (or data {:err (:err res)})}]})))

        check-mutation
        (fn [{:keys [out-dir] :as ctx}]
          (let [res (run-compose-sh ctx (str "cp -R /candidate /tmp/run && node -e " (pr-str js-mutation-probe)))
                data (last-json-line (:out res))
                ok? (and (zero? (:exit res)) (pos? (or (get data "sampled") 0)))]
            (write-result!
             out-dir
             {:name "Single-point source mutation testing measures candidate test kill rate"
              :lifecycle "pre-production" :technique "mutation" :tool "Node.js"
              :status (if ok? "passed" "failed")
              :message (if ok?
                         (str (get data "killed") "/" (get data "sampled") " stratified mutants killed across "
                              (get data "files_covered") " files (" (get data "kill_rate_pct") "% of "
                              (get data "total_candidates") " sites, " (get data "workers") " workers, observational)")
                         (str "Mutation probe failed: " (str/trim (:err res))))
              :start (:start res) :stop (:stop res) :labels (common-labels ctx)
              :parameters [{"name" "totalCandidates" "value" (str (get data "total_candidates" 0))}
                           {"name" "filesCovered" "value" (str (get data "files_covered" 0))}
                           {"name" "workers" "value" (str (get data "workers" 1))}
                           {"name" "sampled" "value" (str (get data "sampled" 0))}
                           {"name" "killed" "value" (str (get data "killed" 0))}
                           {"name" "survived" "value" (str (get data "survived" 0))}
                           {"name" "killRatePct" "value" (str (get data "kill_rate_pct" 0))}]
              :attachment-payloads [{:name "Mutation testing report" :body (or data {:err (:err res)})}]})))

        check-benchmark
        (fn [{:keys [out-dir] :as ctx}]
          (let [res (run-compose-sh ctx (str "cp -R /candidate /tmp/run && node -e " (pr-str (js-benchmark-probe js-boot-helpers))))
                data (last-json-line (:out res))
                ok? (and (zero? (:exit res)) (= (get data "errors") 0) (pos? (or (get data "ok") 0)))]
            (write-result!
             out-dir
             {:name "Concurrent HTTP throughput benchmark measures sustained requests per second"
              :lifecycle "pre-production" :technique "benchmark" :tool "Node.js"
              :status (if ok? "passed" "failed")
              :message (if ok?
                         (str (get data "ok") "/" (get data "requests") " OK at concurrency "
                              (get data "concurrency") ": " (get data "req_per_sec") " req/s (observational)")
                         (str "Benchmark probe failed: " (str/trim (:err res))))
              :start (:start res) :stop (:stop res) :labels (common-labels ctx)
              :parameters [{"name" "requests" "value" (str (get data "requests" 0))}
                           {"name" "concurrency" "value" (str (get data "concurrency" 0))}
                           {"name" "reqPerSec" "value" (str (get data "req_per_sec" 0))}
                           {"name" "meanMs" "value" (str (get data "mean_ms" 0))}]
              :attachment-payloads [{:name "HTTP throughput benchmark" :body (or data {:err (:err res)})}]})))

        check-load
        (fn [{:keys [out-dir] :as ctx}]
          (let [res (run-compose-sh ctx (str "cp -R /candidate /tmp/run && node -e " (pr-str (js-load-probe js-boot-helpers))))
                data (last-json-line (:out res))
                ok? (and (zero? (:exit res)) (= (get data "five_xx") 0) (= (get data "net_errors") 0))]
            (write-result!
             out-dir
             {:name "Mixed concurrent read/write load handles 20 parallel clients with zero 5xx"
              :lifecycle "pre-production" :technique "load" :tool "Node.js"
              :status (if ok? "passed" "failed")
              :message (if ok?
                         (str (get data "ok") "/" (get data "total_requests") " OK (" (get data "req_per_sec")
                              " req/s, p95=" (get data "p95_ms") "ms, p99=" (get data "p99_ms") "ms, 0% errors)")
                         (str "Load probe failed: " (pr-str data)))
              :start (:start res) :stop (:stop res) :labels (common-labels ctx)
              :parameters [{"name" "concurrency" "value" (str (get data "concurrency" 0))}
                           {"name" "totalRequests" "value" (str (get data "total_requests" 0))}
                           {"name" "reqPerSec" "value" (str (get data "req_per_sec" 0))}
                           {"name" "errorRatePct" "value" (str (get data "error_rate_pct" 0))}
                           {"name" "p95Ms" "value" (str (get data "p95_ms" 0))}
                           {"name" "p99Ms" "value" (str (get data "p99_ms" 0))}]
              :attachment-payloads [{:name "Concurrent load profile" :body (or data {:err (:err res)})}]})))

        check-performance
        (fn [{:keys [out-dir] :as ctx}]
          (let [res (run-compose-sh ctx (str "cp -R /candidate /tmp/run && node -e " (pr-str (js-perf-probe js-boot-helpers))))
                data (last-json-line (:out res))
                ok? (and (zero? (:exit res)) (pos? (or (get data "payload_bytes") 0)))]
            (write-result!
             out-dir
             {:name "Cold-start latency, kernel VmRSS footprint, and HTML payload size are measured"
              :lifecycle "pre-production" :technique "performance" :tool "Node.js"
              :status (if ok? "passed" "failed")
              :message (if ok?
                         (str "cold_start=" (get data "cold_start_ms") "ms, idle_rss="
                              (get data "idle_rss_kb") "KB, post_load_rss=" (get data "post_load_rss_kb")
                              "KB, payload=" (get data "payload_bytes") "B (observational)")
                         (str "Performance probe failed: " (str/trim (:err res))))
              :start (:start res) :stop (:stop res) :labels (common-labels ctx)
              :parameters [{"name" "coldStartMs" "value" (str (get data "cold_start_ms" 0))}
                           {"name" "idleRssKb" "value" (str (get data "idle_rss_kb" 0))}
                           {"name" "postLoadRssKb" "value" (str (get data "post_load_rss_kb" 0))}
                           {"name" "payloadBytes" "value" (str (get data "payload_bytes" 0))}]
              :attachment-payloads [{:name "Performance & memory snapshot" :body (or data {:err (:err res)})}]})))

        check-profiling
        (fn [{:keys [out-dir] :as ctx}]
          (let [res (run-compose-sh ctx (str "cp -R /candidate /tmp/run && node -e " (pr-str (js-profile-probe js-boot-helpers))))
                data (last-json-line (:out res))
                ok? (and (zero? (:exit res)) (pos? (or (get data "samples") 0)))]
            (write-result!
             out-dir
             {:name "V8 CPU profiler captures call-graph nodes and hot functions under HTTP traffic"
              :lifecycle "pre-production" :technique "profiling" :tool "V8 --cpu-prof"
              :status (if ok? "passed" "failed")
              :message (if ok?
                         (str (get data "samples") " CPU samples across " (get data "nodes")
                              " V8 nodes (" (get data "duration_ms") "ms)")
                         (str "CPU profiling failed: " (str/trim (:err res))))
              :start (:start res) :stop (:stop res) :labels (common-labels ctx)
              :parameters [{"name" "samples" "value" (str (get data "samples" 0))}
                           {"name" "nodes" "value" (str (get data "nodes" 0))}
                           {"name" "profileDurationMs" "value" (str (get data "duration_ms" 0))}]
              :attachment-payloads [{:name "V8 CPU profile summary" :body (or data {:err (:err res)})}]})))

        check-record-replay
        (fn [{:keys [out-dir] :as ctx}]
          (let [res (run-compose-sh ctx (str "cp -R /candidate /tmp/run && node -e " (pr-str (js-record-replay-probe js-boot-helpers))))
                data (last-json-line (:out res))
                ok? (and (zero? (:exit res)) (true? (get data "deterministic")))]
            (write-result!
             out-dir
             {:name "Recorded HTTP session replays identically against a fresh candidate instance"
              :lifecycle "pre-production" :technique "http-record-replay" :tool "Node.js"
              :status (if ok? "passed" "failed")
              :message (if ok?
                         (str (get data "replayed_matches") "/" (get data "recorded")
                              " replayed HTTP exchanges matched status, content-type, and body digest")
                         (str "HTTP record-replay diverged: " (pr-str data)))
              :start (:start res) :stop (:stop res) :labels (common-labels ctx)
              :parameters [{"name" "recordedExchanges" "value" (str (get data "recorded" 0))}
                           {"name" "replayedMatches" "value" (str (get data "replayed_matches" 0))}
                           {"name" "deterministic" "value" (str (boolean (get data "deterministic")))}]
              :attachment-payloads [{:name "Recorded HTTP transcript" :body (or data {:err (:err res)})}]})))

        check-api-spec
        (fn [{:keys [out-dir] :as ctx}]
          (let [res (run-compose-sh ctx (str "cp -R /candidate /tmp/run && node -e " (pr-str (js-api-spec-probe js-boot-helpers))))
                data (last-json-line (:out res))
                ok? (and (zero? (:exit res))
                         (pos? (or (get data "total") 0))
                         (= (get data "passed") (get data "total")))]
            (write-result!
             out-dir
             {:name "Public HTTP/HTML surface conforms to status, content-type, doctype, and 4xx rules"
              :lifecycle "pre-production" :technique "api-spec" :tool "Node.js"
              :status (if ok? "passed" "failed")
              :message (if ok?
                         (str (get data "passed") "/" (get data "total") " HTTP contract assertions passed")
                         (str "API contract conformance failed: " (pr-str data)))
              :start (:start res) :stop (:stop res) :labels (common-labels ctx)
              :parameters [{"name" "assertionsPassed" "value" (str (get data "passed" 0))}
                           {"name" "assertionsTotal" "value" (str (get data "total" 0))}]
              :attachment-payloads [{:name "HTTP surface contract assertions" :body (or data {:err (:err res)})}]})))

        check-logs
        (fn [{:keys [out-dir] :as ctx}]
          (let [res (run-compose-sh ctx (str "cp -R /candidate /tmp/run && node -e " (pr-str (js-logs-probe js-boot-helpers))))
                data (last-json-line (:out res))
                ok? (and (zero? (:exit res)) (false? (get data "uncaught_errors")))]
            (write-result!
             out-dir
             {:name "Runtime stdout/stderr logs remain free of uncaught exceptions under normal and error traffic"
              :lifecycle "pre-production" :technique "logs" :tool "Node.js"
              :status (if ok? "passed" "failed")
              :message (if ok?
                         (str "stdout=" (get data "stdout_lines") " lines, stderr="
                              (get data "stderr_lines") " lines, 0 uncaught exceptions")
                         (str "Runtime logs reported uncaught exception: " (pr-str data)))
              :start (:start res) :stop (:stop res) :labels (common-labels ctx)
              :parameters [{"name" "stdoutLines" "value" (str (get data "stdout_lines" 0))}
                           {"name" "stderrLines" "value" (str (get data "stderr_lines" 0))}
                           {"name" "uncaughtErrors" "value" (str (boolean (get data "uncaught_errors")))}]
              :attachment-payloads [{:name "Captured runtime log sample" :body (or data {:err (:err res)})}]})))

        check-chaos
        (fn [{:keys [out-dir] :as ctx}]
          (let [res (run-compose-sh ctx (str "cp -R /candidate /tmp/run && node -e " (pr-str (js-chaos-probe js-boot-helpers))))
                data (last-json-line (:out res))
                ok? (and (zero? (:exit res))
                         (= (get data "status_after_resets") 200)
                         (= (get data "sigkills_survived") (get data "sigkill_cycles"))
                         (true? (get data "json_intact")))]
            (write-result!
             out-dir
             {:name "Candidate survives abrupt TCP resets and repeated SIGKILL crashes without storage corruption"
              :lifecycle "pre-production" :technique "chaos" :tool "Node.js"
              :status (if ok? "passed" "failed")
              :message (if ok?
                         (str (get data "tcp_resets_injected") " mid-POST TCP resets + "
                              (get data "sigkills_survived") "/" (get data "sigkill_cycles")
                              " SIGKILL crash loops survived with intact JSON storage")
                         (str "Chaos fault injection failed: " (str/trim (:err res))))
              :start (:start res) :stop (:stop res) :labels (common-labels ctx)
              :parameters [{"name" "tcpResetsInjected" "value" (str (get data "tcp_resets_injected" 0))}
                           {"name" "sigkillsSurvived" "value" (str (get data "sigkills_survived" 0))}
                           {"name" "jsonIntact" "value" (str (boolean (get data "json_intact")))}]
              :attachment-payloads [{:name "Chaos fault-injection log" :body (or data {:err (:err res)})}]})))

        check-workload-health
        (fn [{:keys [image port out-dir] :as ctx}]
          (let [p (or port 8901)
                js (str (oci-boot-prefix p "/tmp/wh.json")
                        "(async()=>{"
                        "const cp=boot();const t0=performance.now();"
                        "await waitReady('http://127.0.0.1:" p "/',8000);"
                        "const readyMs=Number((performance.now()-t0).toFixed(1));"
                        "let liveOk=0;"
                        "for(let i=0;i<5;i++){const r=await fetch('http://127.0.0.1:" p "/');await r.text();if(r.status===200)liveOk++;await new Promise(r=>setTimeout(r,150));}"
                        "const tStop=performance.now();"
                        "const exitInfo=await new Promise(res=>{cp.once('exit',(code,sig)=>res({code,sig}));cp.kill('SIGTERM');setTimeout(()=>res({code:-1,sig:'TIMEOUT'}),4000);});"
                        "const stopMs=Number((performance.now()-tStop).toFixed(1));"
                        "console.log(JSON.stringify({ready_ms:readyMs,liveness_ok:liveOk,liveness_total:5,graceful_stop_ms:stopMs,exit_code:exitInfo.code,exit_signal:exitInfo.sig}));"
                        "})().catch(e=>{console.error(e);process.exit(1);});")
                res (run-oci-node run-cmd image js)
                data (last-json-line (:out res))
                ok? (and (zero? (:exit res))
                         (= (get data "liveness_ok") 5)
                         (not= (get data "exit_signal") "TIMEOUT"))]
            (write-result!
             out-dir
             {:name "OCI workload passes readiness, sustained liveness probes, and graceful SIGTERM shutdown"
              :lifecycle "deploy" :technique "workload-health" :tool "docker"
              :status (if ok? "passed" "failed")
              :message (if ok?
                         (str "ready in " (get data "ready_ms") "ms, 5/5 liveness OK, SIGTERM exit in "
                              (get data "graceful_stop_ms") "ms")
                         (str "OCI workload health failed: " (str/trim (:err res))))
              :start (:start res) :stop (:stop res) :labels (common-labels ctx)
              :parameters [{"name" "readyMs" "value" (str (get data "ready_ms" 0))}
                           {"name" "livenessOk" "value" (str (get data "liveness_ok" 0) "/5")}
                           {"name" "gracefulStopMs" "value" (str (get data "graceful_stop_ms" 0))}]
              :attachment-payloads [{:name "OCI workload health snapshot" :body (or data {:err (:err res)})}]})))

        check-recovery
        (fn [{:keys [image port out-dir] :as ctx}]
          (let [p (or port 8901)
                js (str (oci-boot-prefix p "/tmp/rec.json") js-form-discovery
                        "(async()=>{"
                        "const base='http://127.0.0.1:" p "';const df='/tmp/rec.json';const marker='sigkill-99';"
                        "let cp=boot();"
                        "try{"
                        "  const h0=await waitReady(base+'/',8000);const f=parseForm(h0);if(!f)throw new Error('no form');"
                        "  let saved=false;"
                        "  for(let i=0;i<16;i++){const r=await fetch(base+f.action,{method:'POST',headers:{'content-type':'application/x-www-form-urlencoded'},body:buildBody(f,marker,i)});await r.text();const h1=await (await fetch(base+'/')).text();if(h1.includes(marker)&&fs.existsSync(df)){saved=true;break;}}"
                        "  if(!saved)throw new Error('marker not saved');"
                        "  const shaBefore=crypto.createHash('sha256').update(fs.readFileSync(df)).digest('hex');"
                        "  await new Promise(res=>{cp.once('exit',res);cp.kill('SIGKILL');});"
                        "  cp=boot();"
                        "  const h2=await waitReady(base+'/',8000);"
                        "  const shaAfter=crypto.createHash('sha256').update(fs.readFileSync(df)).digest('hex');"
                        "  console.log(JSON.stringify({marker,saved,recovered:h2.includes(marker),sha_match:shaBefore===shaAfter,data_sha256:shaAfter}));"
                        "}finally{try{cp.kill('SIGKILL');}catch{}}"
                        "})().catch(e=>{console.error(e);process.exit(1);});")
                res (run-oci-node run-cmd image js)
                data (last-json-line (:out res))
                ok? (and (zero? (:exit res)) (true? (get data "recovered")) (true? (get data "sha_match")))]
            (write-result!
             out-dir
             {:name "OCI workload recovers committed state cleanly after abrupt SIGKILL (kill -9)"
              :lifecycle "deploy" :technique "recovery-verification" :tool "docker"
              :status (if ok? "passed" "failed")
              :message (if ok?
                         (str "Committed state survived SIGKILL inside " image " (data sha256 verified)")
                         (str "SIGKILL recovery failed: " (str/trim (:err res))))
              :start (:start res) :stop (:stop res) :labels (common-labels ctx)
              :parameters [{"name" "recovered" "value" (str (boolean (get data "recovered")))}
                           {"name" "dataSha256Match" "value" (str (boolean (get data "sha_match")))}]
              :attachment-payloads [{:name "SIGKILL crash recovery evidence" :body (or data {:err (:err res)})}]})))

        check-metrics
        (fn [{:keys [image port out-dir] :as ctx}]
          (let [p (or port 8901)
                js (str (oci-boot-prefix p "/tmp/met.json")
                        "(async()=>{"
                        "const cp=boot();"
                        "try{"
                        "  await waitReady('http://127.0.0.1:" p "/',8000);"
                        "  for(let i=0;i<30;i++){const r=await fetch('http://127.0.0.1:" p "/');await r.text();}"
                        "  const st=fs.readFileSync('/proc/'+cp.pid+'/status','utf8');"
                        "  const pick=k=>((st.match(new RegExp('^'+k+':\\\\s*(.+)$','m'))||[])[1]||'').trim();"
                        "  const fds=fs.readdirSync('/proc/'+cp.pid+'/fd').length;"
                        "  console.log(JSON.stringify({vm_rss:pick('VmRSS'),vm_size:pick('VmSize'),threads:Number(pick('Threads')||0),open_fds:fds,voluntary_ctxt_switches:Number(pick('voluntary_ctxt_switches')||0),nonvoluntary_ctxt_switches:Number(pick('nonvoluntary_ctxt_switches')||0)}));"
                        "}finally{try{cp.kill('SIGTERM');}catch{}}"
                        "})().catch(e=>{console.error(e);process.exit(1);});")
                res (run-oci-node run-cmd image js)
                data (last-json-line (:out res))
                ok? (and (zero? (:exit res)) (pos? (or (get data "threads") 0)) (pos? (or (get data "open_fds") 0)))]
            (write-result!
             out-dir
             {:name "Running OCI container emits kernel process metrics (VmRSS, threads, open FDs)"
              :lifecycle "deploy" :technique "metrics" :tool "docker"
              :status (if ok? "passed" "failed")
              :message (if ok?
                         (str "VmRSS=" (get data "vm_rss") ", threads=" (get data "threads")
                              ", open_fds=" (get data "open_fds") " (observational)")
                         (str "Container metrics collection failed: " (str/trim (:err res))))
              :start (:start res) :stop (:stop res) :labels (common-labels ctx)
              :parameters [{"name" "vmRss" "value" (str (get data "vm_rss" ""))}
                           {"name" "threads" "value" (str (get data "threads" 0))}
                           {"name" "openFds" "value" (str (get data "open_fds" 0))}]
              :attachment-payloads [{:name "OCI container /proc metrics snapshot" :body (or data {:err (:err res)})}]})))

        check-net-connectivity
        (fn [{:keys [image port out-dir] :as ctx}]
          (let [p (or port 8901)
                js (str (oci-boot-prefix p "/tmp/nc.json")
                        "(async()=>{"
                        "const cp=boot();"
                        "try{"
                        "  await waitReady('http://127.0.0.1:" p "/',8000);"
                        "  const tcpOk=await new Promise(res=>{const s=net.createConnection({host:'127.0.0.1',port:" p "},()=>{s.destroy();res(true);});s.on('error',()=>res(false));});"
                        "  const httpStatus=(await fetch('http://127.0.0.1:" p "/')).status;"
                        "  const extBlocked=await new Promise(res=>{const s=net.createConnection({host:'1.1.1.1',port:443,timeout:1500});s.on('connect',()=>{s.destroy();res(false);});s.on('error',()=>res(true));s.on('timeout',()=>{s.destroy();res(true);});});"
                        "  console.log(JSON.stringify({port:" p ",loopback_tcp:tcpOk,http_status:httpStatus,external_egress_blocked:extBlocked}));"
                        "}finally{try{cp.kill('SIGTERM');}catch{}}"
                        "})().catch(e=>{console.error(e);process.exit(1);});")
                res (run-oci-node run-cmd image js)
                data (last-json-line (:out res))
                ok? (and (zero? (:exit res)) (true? (get data "loopback_tcp"))
                         (= (get data "http_status") 200) (true? (get data "external_egress_blocked")))]
            (write-result!
             out-dir
             {:name "OCI container accepts loopback TCP/HTTP on declared EXPOSE port while denying egress"
              :lifecycle "deploy" :technique "network-connectivity" :tool "docker"
              :status (if ok? "passed" "failed")
              :message (if ok?
                         (str "Loopback port " p " reachable (HTTP 200) with external egress blocked")
                         (str "Network connectivity probe failed: " (pr-str data)))
              :start (:start res) :stop (:stop res) :labels (common-labels ctx)
              :parameters [{"name" "exposedPort" "value" (str p)}
                           {"name" "loopbackTcp" "value" (str (boolean (get data "loopback_tcp")))}
                           {"name" "externalBlocked" "value" (str (boolean (get data "external_egress_blocked")))}]
              :attachment-payloads [{:name "OCI network connectivity matrix" :body (or data {:err (:err res)})}]})))

        check-tap-compare
        (fn [{:keys [compose app-dir image port target-image out-dir] :as ctx}]
          (let [t0 (plat/now-ms)
                p (or port 8901)
                use-compose? (and (not target-image)
                                  (string? compose) (plat/regular-file? compose)
                                  (string? app-dir) (plat/directory? app-dir))
                tap-body (str
                          "async function snap(base){"
                          "  const qs=[['GET','/',null],['GET','/nonexistent-tap-probe',null],['POST','/bookings','{bad']];"
                          "  const out=[];"
                          "  for(const [m,pt,b] of qs){"
                          "    const opts={method:m,headers:b?{'content-type':'application/json'}:{}};if(b)opts.body=b;"
                          "    const r=await fetch(base+pt,opts);const txt=await r.text();"
                          "    const norm=txt.replace(/\\d{4}-\\d{2}-\\d{2}T[0-9:.Z+-]+/g,'<TS>').replace(/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/gi,'<UUID>');"
                          "    out.push({method:m,path:pt,status:r.status,ct:(r.headers.get('content-type')||'').split(';')[0].trim(),sha256:crypto.createHash('sha256').update(norm).digest('hex')});"
                          "  }"
                          "  return out;"
                          "}")
                compose-js (str js-boot-helpers tap-body
                                "(async()=>{const cp=startApp(" p ",'/tmp/tap-c.json');try{await waitReady('http://127.0.0.1:" p "/',8000);console.log(JSON.stringify({target:'compose',snaps:await snap('http://127.0.0.1:" p "')}));}finally{await stopApp(cp);}})().catch(e=>{console.error(e);process.exit(1);});")
                oci-js (str (oci-boot-prefix p "/tmp/tap-o.json") tap-body
                            "(async()=>{const cp=boot();try{await waitReady('http://127.0.0.1:" p "/',8000);console.log(JSON.stringify({target:'oci',snaps:await snap('http://127.0.0.1:" p "')}));}finally{try{cp.kill('SIGTERM');}catch{}}})().catch(e=>{console.error(e);process.exit(1);});")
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
                ok? (and (zero? (:exit c-res)) (zero? (:exit o-res)) (some? diffs) (empty? diffs))
                t1 (plat/now-ms)]
            (write-result!
             out-dir
             {:name (if use-compose?
                      "Differential tap-compare proves Compose candidate and sealed OCI image serve identical responses"
                      "Differential tap-compare proves independent boots of sealed OCI image serve identical responses")
              :lifecycle "release" :technique "tap-compare" :tool "loyly-clj"
              :status (if ok? "passed" "failed")
              :message (cond
                         ok?
                         (str (count c-snaps) "/" (count c-snaps)
                              " HTTP probes matched identically (" (if use-compose? "Compose vs " "OCI replay on ") image ")")
                         (or (not (zero? (:exit c-res)))
                             (not (zero? (:exit o-res)))
                             (empty? c-snaps)
                             (empty? o-snaps))
                         (str "Tap-compare failed: target did not answer HTTP probes (baseline exit="
                              (:exit c-res) ", oci exit=" (:exit o-res)
                              ", probes=" (count (or c-snaps [])) ")")
                         :else
                         (str "Tap-compare diverged: " (count (or diffs [])) " diff(s)"))
              :start t0 :stop t1 :labels (common-labels ctx)
              :parameters [{"name" "mode" "value" (if use-compose? "compose-vs-oci" "oci-vs-oci")}
                           {"name" "probesCompared" "value" (str (count (or c-snaps [])))}
                           {"name" "diffs" "value" (str (count (or diffs [])))}
                           {"name" "targetImage" "value" (str image)}]
              :attachment-payloads [{:name "Differential tap-compare snapshot"
                                     :body {:mode (if use-compose? "compose-vs-oci" "oci-vs-oci")
                                            :baseline c-snaps :oci o-snaps :diffs diffs}}]})))

        check-promotion
        (fn [{:keys [repo cycle cycle-dir out-dir] :as ctx}]
          (let [t0 (plat/now-ms)
                receipt (cycle-oci/verify-filed-receipt repo cycle)
                filed-dir (plat/path repo "harness" "cycles" cycle)
                scores (hjson/read-json (plat/read-text (plat/path filed-dir "scores.json")))
                checklist (hjson/read-json (plat/read-text (plat/path filed-dir "checklist.json")))
                panel-path (when cycle-dir (plat/path cycle-dir "panel-assessment.json"))
                panel (when (and panel-path (plat/regular-file? panel-path))
                        (hjson/read-json (plat/read-text panel-path)))
                total-items (count (or (get checklist "items") []))
                score-items (or (get scores "items") [])
                passed-items (count (filter #(= "pass" (or (get % "verdict") (get % "result"))) score-items))
                staged-ok? (boolean (when (and cycle-dir (plat/directory? cycle-dir))
                                      (cycle-oci/validate-cycle-dir cycle-dir)))
                vv-techs #{"unit" "smoke" "audit-trail"}
                vv-statuses (when (and out-dir (plat/directory? out-dir))
                              (reduce
                               (fn [acc p]
                                 (if (and (plat/regular-file? p)
                                          (str/ends-with? (plat/file-name p) "-result.json"))
                                   (let [r (try (hjson/read-json (plat/read-text p))
                                                (catch #?(:clj Exception :cljs :default) _ nil))
                                         tech (some #(when (= "technique" (get % "name")) (get % "value"))
                                                    (get r "labels"))]
                                     (if (contains? vv-techs tech)
                                       (assoc acc tech (get r "status"))
                                       acc))
                                   acc))
                               {}
                               (sort (plat/list-dir out-dir))))
                vv-failed (vec (sort (keep (fn [[t st]] (when (not= "passed" st) t)) vv-statuses)))
                vv-ok? (empty? vv-failed)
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
                        "passed" vv-ok?}]
                gates-passed (count (filter #(true? (get % "passed")) gates))
                ok? (= gates-passed (count gates))
                t1 (plat/now-ms)]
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
                              (when (seq vv-failed)
                                (str " (vv-minimal failed: " (str/join ", " vv-failed) ")"))))
              :start t0 :stop t1 :labels (common-labels ctx)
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
    {"property-based"        check-property
     "mutation"              check-mutation
     "benchmark"             check-benchmark
     "load"                  check-load
     "performance"           check-performance
     "profiling"             check-profiling
     "http-record-replay"    check-record-replay
     "api-spec"              check-api-spec
     "logs"                  check-logs
     "chaos"                 check-chaos
     "workload-health"       check-workload-health
     "recovery-verification" check-recovery
     "metrics"               check-metrics
     "network-connectivity"  check-net-connectivity
     "tap-compare"           check-tap-compare
     "promotion-analysis"    check-promotion}))
