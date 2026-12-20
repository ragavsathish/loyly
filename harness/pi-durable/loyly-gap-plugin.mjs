import * as squint_core from 'squint-cljs/core.js';
import { existsSync, readFileSync } from 'node:fs';
var non_empty_QMARK_ = function (v) {
if (squint_core.string_QMARK_(v)) {
return (v.length > 0)} else {
return false};

};
var esc = function (s) {
return String(((squint_core.truth_(s)) ? (s) : (""))).replace((new RegExp("&", "g")), "&amp;").replace((new RegExp("<", "g")), "&lt;").replace((new RegExp(">", "g")), "&gt;").replace((new RegExp("\"", "g")), "&quot;");

};
var safe_json = function (obj) {
return JSON.stringify(obj).replace((new RegExp("<", "g")), "\\u003c").replace((new RegExp(">", "g")), "\\u003e");

};
var read_json_opt = function (p) {
if (squint_core.truth_((() => {
const and_1_2 = non_empty_QMARK_(p);
if (squint_core.truth_(and_1_2)) {
return existsSync(p)} else {
return and_1_2};

})())) {
try{
return JSON.parse(readFileSync(p, "utf8"));
}
catch(__3){
return null;
}
;
};

};
var gap_item_html = function (cls, title, detail) {
return `${"<div class=\"gap "}${cls??''}${"\"><strong>"}${esc(title)??''}${"</strong>"}${((squint_core.truth_(non_empty_QMARK_(detail))) ? (`${"<div class=\"sub\">"}${esc(detail)??''}${"</div>"}`) : (null))??''}${"</div>"}`;

};
var format_gap_row = function (cls, item) {
const prefix_1 = (() => {
const or_2_3 = item.pillar;
if (squint_core.truth_(or_2_3)) {
return or_2_3} else {
const or_4_5 = item.area;
if (squint_core.truth_(or_4_5)) {
return or_4_5} else {
return ""};
};

})();
const heading_6 = ((squint_core.truth_(non_empty_QMARK_(prefix_1))) ? (`${prefix_1??''}${": "}${item.title??''}`) : (item.title));
return gap_item_html(cls, heading_6, item.detail);

};
var render_gap_list = function (items, cls, empty_msg) {
if (squint_core.truth_((() => {
const and_1_2 = Array.isArray(items);
if (squint_core.truth_(and_1_2)) {
return (items.length > 0)} else {
return and_1_2};

})())) {
return items.map((function (x) {
return format_gap_row(cls, x);

})).join("")} else {
return gap_item_html("closed", empty_msg, "")};

};
var FAVICON = "<link rel=\"icon\" href=\"data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 16 16'%3E%3Ccircle cx='8' cy='8' r='7' fill='%23C94C18'/%3E%3C/svg%3E\">";
var STUDIO_CSS = `${":root{--bg:#FFFDFB;--surface:#F7F0EB;--card:#FFF;--sunken:#F0E6DF;--fg:#190F0A;--muted:#725E55;"}${"--primary:#C94C18;--secondary:#F9ECE1;--success:#1F6B46;--success-bg:#E1F2E7;--danger:#E7000B;--danger-bg:#FFEAE7;"}${"--border:#E6DCD4;--border-strong:#CBBAAF;--font:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;"}${"--mono:ui-monospace,SFMono-Regular,Menlo,monospace}"}${"*{box-sizing:border-box}body{margin:0;padding:18px 22px;background:var(--bg);color:var(--fg);font-family:var(--font);font-size:13px;line-height:1.45}"}${".top{display:flex;justify-content:space-between;align-items:center;flex-wrap:wrap;gap:10px;border-bottom:1px solid var(--border);padding-bottom:12px;margin-bottom:14px}"}${"h1{margin:0;font-size:17px}h2{margin:0 0 8px;font-size:14px}.sub{font-size:12px;color:var(--muted)}"}${".btn{display:inline-flex;padding:6px 10px;border-radius:8px;border:1px solid var(--border-strong);background:var(--card);color:var(--fg);text-decoration:none;font-size:12px;font-weight:600;cursor:pointer}"}${".grid-3{display:grid;grid-template-columns:repeat(auto-fit,minmax(280px,1fr));gap:12px;margin-bottom:14px}"}${".grid-4{display:grid;grid-template-columns:repeat(auto-fit,minmax(170px,1fr));gap:10px;margin-bottom:12px}"}${".card{background:var(--card);border:1px solid var(--border);border-radius:10px;padding:13px}"}${".gap{border-left:3px solid var(--border-strong);padding:7px 9px;border-radius:0 8px 8px 0;margin-bottom:7px;background:var(--surface)}"}${".gap.blocker{border-left-color:var(--danger);background:var(--danger-bg)}"}${".gap.coverage{border-left-color:var(--primary);background:var(--secondary)}"}${".gap.closed{border-left-color:var(--success);background:var(--success-bg)}"}${".pill{display:inline-flex;padding:2px 8px;border-radius:999px;font-size:11px;font-weight:700}"}${".pill.ok{background:var(--success-bg);color:var(--success)}.pill.bad{background:var(--danger-bg);color:var(--danger)}"}${".pill.ember{background:var(--secondary);color:var(--primary)}.pill.muted{background:var(--sunken);color:var(--muted)}"}${".toolbar{display:flex;gap:8px;flex-wrap:wrap;align-items:center;margin-bottom:10px}"}${"select{padding:6px 9px;border:1px solid var(--border-strong);border-radius:8px;background:#fff;font-size:12px}"}${"table{width:100%;border-collapse:collapse;background:#fff;border:1px solid var(--border);border-radius:10px;overflow:hidden}"}${"th,td{text-align:left;padding:7px 9px;border-bottom:1px solid var(--border);vertical-align:top}"}${"th{background:var(--surface);font-size:11px;text-transform:uppercase;color:var(--muted)}code{font-family:var(--mono);font-size:11.5px}"}`;
var DIFF_SCRIPT = `${"const esc=s=>String(s??'').replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;');"}${"const selA=document.getElementById('selA'),selB=document.getElementById('selB'),flt=document.getElementById('flt');"}${"if(D.cycles.length){"}${"const opts=D.cycles.map(c=>'<option value=\"'+esc(c.cycle)+'\">C'+esc(c.cycle)+' · '+esc(c.stack)+' ('+(c.specPassed||0)+'/'+(c.specTotal||0)+')</option>').join('');"}${"selA.innerHTML=opts;selB.innerHTML=opts;"}${"selA.value=D.cycles.length>1?D.cycles[D.cycles.length-2].cycle:D.cycles[0].cycle;"}${"selB.value=D.cycles[D.cycles.length-1].cycle;"}${"const render=()=>{"}${"const a=D.cycles.find(c=>c.cycle===selA.value),b=D.cycles.find(c=>c.cycle===selB.value);if(!a||!b)return;"}${"const mA=new Map((a.items||[]).map(x=>[x.historyId,x])),mB=new Map((b.items||[]).map(x=>[x.historyId,x]));"}${"const rows=[...new Set([...mA.keys(),...mB.keys()])].sort().map(k=>{const ia=mA.get(k),ib=mB.get(k);return{k,name:ib?.name||ia?.name||k,ia,ib,kind:!ia?'added':(!ib?'removed':(ia.status!==ib.status?'flipped':'same'))};});"}${"const vis=flt.value==='all'?rows:rows.filter(r=>r.kind!=='same');"}${"document.getElementById('kpis').innerHTML='<div class=\"card\"><div class=\"sub\">Gherkin Specs</div><strong>'+a.specPassed+'/'+a.specTotal+' → '+b.specPassed+'/'+b.specTotal+'</strong></div><div class=\"card\"><div class=\"sub\">Panel Probes</div><strong>'+a.panelPassed+'/'+a.panelTotal+' → '+b.panelPassed+'/'+b.panelTotal+'</strong></div><div class=\"card\"><div class=\"sub\">CodeScene</div><strong>'+esc(a.codeHealthSummary||'n/a')+' → '+esc(b.codeHealthSummary||'n/a')+'</strong></div>';"}${"const p=s=>!s?'<span class=\"pill muted\">—</span>':'<span class=\"pill '+(s==='passed'?'ok':(s==='failed'?'bad':'muted'))+'\">'+esc(s)+'</span>';"}${"document.getElementById('tbl').innerHTML='<table><thead><tr><th>historyId</th><th>Check</th><th>C'+esc(a.cycle)+'</th><th>C'+esc(b.cycle)+'</th><th>Delta</th></tr></thead><tbody>'+vis.map(r=>'<tr><td><code>'+esc(r.k)+'</code></td><td>'+esc(r.name)+'</td><td>'+p(r.ia?.status)+'</td><td>'+p(r.ib?.status)+'</td><td>'+esc(r.kind)+'</td></tr>').join('')+'</tbody></table>';"}${"const hA=new Map((a.codeHealthFiles||[]).map(f=>[f.path,f.score])),hB=new Map((b.codeHealthFiles||[]).map(f=>[f.path,f.score]));"}${"const hd=[...new Set([...hA.keys(),...hB.keys()])].sort().map(f=>({f,sa:hA.get(f),sb:hB.get(f)})).filter(x=>x.sa!==x.sb);"}${"document.getElementById('health').innerHTML=hd.length?'<h2>CodeScene Per-File Diff ('+hd.length+')</h2><table><thead><tr><th>File</th><th>C'+esc(a.cycle)+'</th><th>C'+esc(b.cycle)+'</th></tr></thead><tbody>'+hd.slice(0,30).map(x=>'<tr><td><code>'+esc(x.f)+'</code></td><td>'+(x.sa!=null?x.sa.toFixed(2):'—')+'</td><td><strong>'+(x.sb!=null?x.sb.toFixed(2):'—')+'</strong></td></tr>').join('')+'</tbody></table>':'';"}${"};selA.onchange=render;selB.onchange=render;flt.onchange=render;render();}"}`;
var top_bar_html = function (report_name, blocker_count) {
const blocked_QMARK__1 = (blocker_count > 0);
const badge_cls_2 = ((blocked_QMARK__1) ? ("bad") : ("ok"));
const badge_txt_3 = ((blocked_QMARK__1) ? (`${blocker_count??''}${" BLOCKER"}`) : ("READY"));
return `${"<div class=\"top\"><div><h1>Löyly Gap Register & Cross-Cycle Diff "}${"<span class=\"pill "}${badge_cls_2??''}${"\">"}${badge_txt_3??''}${"</span></h1>"}${"<div class=\"sub\">"}${esc(report_name)??''}${" · Thin Allure 3 extension</div></div>"}${"<div style=\"display:flex;gap:8px\"><a class=\"btn\" href=\"../awesome/index.html\">Allure Awesome ↗</a>"}${"<a class=\"btn\" href=\"../dashboard/index.html\">Allure Dashboard ↗</a></div></div>"}`;

};
var gap_cards_html = function (latest) {
const blockers_1 = (() => {
const or_2_3 = latest.blockers;
if (squint_core.truth_(or_2_3)) {
return or_2_3} else {
return []};

})();
const coverage_4 = (() => {
const or_5_6 = latest.coverageGaps;
if (squint_core.truth_(or_5_6)) {
return or_5_6} else {
return []};

})();
const closed_7 = (() => {
const or_8_9 = latest.closedGaps;
if (squint_core.truth_(or_8_9)) {
return or_8_9} else {
return []};

})();
return `${"<div class=\"grid-3\">"}${"<div class=\"card\"><h2>Release Blockers</h2>"}${render_gap_list(blockers_1, "blocker", "Zero release blockers")??''}${"</div>"}${"<div class=\"card\"><h2>Evidence & Coverage Blind Spots</h2>"}${render_gap_list(coverage_4, "coverage", "No known blind spots")??''}${"</div>"}${"<div class=\"card\"><h2>Confidence Gained vs Prior Cycle</h2>"}${render_gap_list(closed_7, "closed", "Baseline cycle")??''}${"</div>"}${"</div>"}`;

};
var COMPARE_CARD_HTML = `${"<div class=\"card\"><h2>Compare Cycles (Cross-Stack & CodeScene File Diff)</h2>"}${"<div class=\"toolbar\"><label>A: <select id=\"selA\"></select></label>"}${"<label>B: <select id=\"selB\"></select></label>"}${"<select id=\"flt\"><option value=\"changed\">Changed / Flipped / Added</option><option value=\"all\">All items</option></select></div>"}${"<div id=\"kpis\" class=\"grid-4\"></div><div id=\"tbl\"></div><div id=\"health\" style=\"margin-top:12px\"></div></div>"}`;
var build_gap_html = function (report_name, latest, cycles) {
const blockers_1 = (() => {
const or_2_3 = latest.blockers;
if (squint_core.truth_(or_2_3)) {
return or_2_3} else {
return []};

})();
return `${"<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">"}${"<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"}${FAVICON??''}${"<title>"}${esc(report_name)??''}${" — Löyly Gap & Cross-Cycle Diff</title>"}${"<style>"}${STUDIO_CSS??''}${"</style></head><body>"}${top_bar_html(report_name, blockers_1.length)??''}${gap_cards_html(latest)??''}${COMPARE_CARD_HTML??''}${"<script>const D="}${safe_json(({"cycles": cycles}))??''}${";"}${DIFF_SCRIPT??''}${"</script></body></html>"}`;

};
var ratio_check = function (id, label, passed, total) {
const p_1 = ((squint_core.truth_(passed)) ? (passed) : (0));
const t_2 = ((squint_core.truth_(total)) ? (total) : (0));
return ({"id": id, "name": `${label??''}${" "}${p_1??''}${"/"}${t_2??''}`, "status": ((squint_core._EQ_(p_1, t_2)) ? ("passed") : ("failed"))});

};
var codescene_check = function (c) {
return ({"id": "loyly.pillar.codescene", "name": `${"CodeScene "}${(() => {
const or_1_2 = c.codeHealthSummary;
if (squint_core.truth_(or_1_2)) {
return or_1_2} else {
return "n/a"};

})()??''}`, "status": ((squint_core.false_QMARK_(c.codeHealthPassed)) ? ("failed") : ("passed"))});

};
var oci_check = function (c) {
const pushed_QMARK__1 = squint_core.true_QMARK_(c.ociPushed);
return ({"id": "loyly.pillar.oci", "name": ((pushed_QMARK__1) ? ("OCI 1.1 pushed to GHCR") : ("OCI 1.1 sealed locally (push pending)")), "status": ((pushed_QMARK__1) ? ("passed") : ("skipped"))});

};
var build_pillar_checks = function (c) {
return [ratio_check("loyly.pillar.spec", "Spec Conformance", c.specPassed, c.specTotal), ratio_check("loyly.pillar.panel", "Specialist Panel", c.panelPassed, c.panelTotal), codescene_check(c), oci_check(c)];

};
var load_ledger = function (plugin) {
const override_1 = plugin.overrideLedger;
const opts_2 = plugin.options;
const p_3 = (() => {
const or_4_5 = opts_2.cycleLedgerPath;
if (squint_core.truth_(or_4_5)) {
return or_4_5} else {
const or_6_7 = process.env["LOYLY_CYCLE_LEDGER"];
if (squint_core.truth_(or_6_7)) {
return or_6_7} else {
return ""};
};

})();
if (squint_core.truth_(Array.isArray(override_1))) {
return override_1} else {
const or_8_9 = read_json_opt(p_3);
if (squint_core.truth_(or_8_9)) {
return or_8_9} else {
return []};
};

};
var latest_cycle = function (cycles) {
if ((cycles.length > 0)) {
return cycles[(cycles.length - 1)]} else {
return ({})};

};
var run_done = async function (plugin, context, store) {
const stats_1 = (await store.testsStatistic());
const cycles_2 = load_ledger(plugin);
const latest_3 = latest_cycle(cycles_2);
const html_4 = build_gap_html(context.reportName, latest_3, cycles_2);
plugin.stats = stats_1;
plugin.latest = latest_3;
return (await context.reportFiles.addFile("index.html", Buffer.from(html_4, "utf8")));

};
var build_info = async function (plugin, store) {
const stats_1 = (await (async () => {
const or_2_3 = plugin.stats;
if (squint_core.truth_(or_2_3)) {
return or_2_3} else {
return (await store.testsStatistic())};

})());
const c_4 = (await (async () => {
const or_5_6 = plugin.latest;
if (squint_core.truth_(or_5_6)) {
return or_5_6} else {
return ({})};

})());
const blockers_7 = (await (async () => {
const or_8_9 = c_4.blockers;
if (squint_core.truth_(or_8_9)) {
return or_8_9} else {
return []};

})());
return ({"name": (await (async () => {
const or_10_11 = plugin.options.name;
if (squint_core.truth_(or_10_11)) {
return or_10_11} else {
return "Löyly Gaps & Cycle Diff"};

})()), "href": "index.html", "stats": stats_1, "status": (((blockers_7.length > 0)) ? ("failed") : ("passed")), "duration": 0, "checks": build_pillar_checks(c_4)});

};
class LoylyGapPlugin$ {
options;
latest;
stats;
overrideLedger;
  constructor(options) {
const self__ = this;
const this$ = this;
this$.options = ((squint_core.truth_(options)) ? (options) : (({})));
this$.latest = null;
this$.stats = null;
this$.overrideLedger = null  }
async done(context, store) { 
const this$ = this;
const self__ = this;return (await run_done(this$, context, store))
}
async info(_context, store) { 
const this$ = this;
const self__ = this;return (await build_info(this$, store))
}};
var LoylyGapPlugin = LoylyGapPlugin$;
var default$ = LoylyGapPlugin;

export { LoylyGapPlugin }
export default default$
