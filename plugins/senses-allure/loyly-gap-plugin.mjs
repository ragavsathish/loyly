import { existsSync, readFileSync } from 'node:fs';

const nonEmpty = (v) => typeof v === 'string' && v.length > 0;
const esc = (s) => String(s ?? '').replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
const safeJson = (obj) => JSON.stringify(obj).replace(/</g, '\\u003c').replace(/>/g, '\\u003e');

function readJsonOpt(p) {
  if (!nonEmpty(p) || !existsSync(p)) return null;
  try {
    return JSON.parse(readFileSync(p, 'utf8'));
  } catch {
    return null;
  }
}

function gapItemHtml(cls, title, detail) {
  const sub = nonEmpty(detail) ? `<div class="sub">${esc(detail)}</div>` : '';
  return `<div class="gap ${cls}"><strong>${esc(title)}</strong>${sub}</div>`;
}

function renderGapList(items, cls, emptyMsg) {
  if (!Array.isArray(items) || items.length === 0) return gapItemHtml('closed', emptyMsg, '');
  return items
    .map((item) => {
      const prefix = item.pillar || item.area || '';
      const heading = nonEmpty(prefix) ? `${prefix}: ${item.title ?? ''}` : item.title;
      return gapItemHtml(cls, heading, item.detail);
    })
    .join('');
}

const FAVICON = `<link rel="icon" href="data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 16 16'%3E%3Ccircle cx='8' cy='8' r='7' fill='%23C94C18'/%3E%3C/svg%3E">`;
const STUDIO_CSS = ':root{--bg:#FFFDFB;--surface:#F7F0EB;--card:#FFF;--sunken:#F0E6DF;--fg:#190F0A;--muted:#725E55;--primary:#C94C18;--secondary:#F9ECE1;--success:#1F6B46;--success-bg:#E1F2E7;--danger:#E7000B;--danger-bg:#FFEAE7;--border:#E6DCD4;--border-strong:#CBBAAF;--font:-apple-system,BlinkMacSystemFont,\'Segoe UI\',Roboto,sans-serif;--mono:ui-monospace,SFMono-Regular,Menlo,monospace}*{box-sizing:border-box}body{margin:0;padding:18px 22px;background:var(--bg);color:var(--fg);font-family:var(--font);font-size:13px;line-height:1.45}.top{display:flex;justify-content:space-between;align-items:center;flex-wrap:wrap;gap:10px;border-bottom:1px solid var(--border);padding-bottom:12px;margin-bottom:14px}h1{margin:0;font-size:17px}h2{margin:0 0 8px;font-size:14px}.sub{font-size:12px;color:var(--muted)}.btn{display:inline-flex;padding:6px 10px;border-radius:8px;border:1px solid var(--border-strong);background:var(--card);color:var(--fg);text-decoration:none;font-size:12px;font-weight:600;cursor:pointer}.grid-3{display:grid;grid-template-columns:repeat(auto-fit,minmax(280px,1fr));gap:12px;margin-bottom:14px}.grid-4{display:grid;grid-template-columns:repeat(auto-fit,minmax(170px,1fr));gap:10px;margin-bottom:12px}.card{background:var(--card);border:1px solid var(--border);border-radius:10px;padding:13px}.gap{border-left:3px solid var(--border-strong);padding:7px 9px;border-radius:0 8px 8px 0;margin-bottom:7px;background:var(--surface)}.gap.blocker{border-left-color:var(--danger);background:var(--danger-bg)}.gap.coverage{border-left-color:var(--primary);background:var(--secondary)}.gap.closed{border-left-color:var(--success);background:var(--success-bg)}.pill{display:inline-flex;padding:2px 8px;border-radius:999px;font-size:11px;font-weight:700}.pill.ok{background:var(--success-bg);color:var(--success)}.pill.bad{background:var(--danger-bg);color:var(--danger)}.pill.ember{background:var(--secondary);color:var(--primary)}.pill.muted{background:var(--sunken);color:var(--muted)}.toolbar{display:flex;gap:8px;flex-wrap:wrap;align-items:center;margin-bottom:10px}select{padding:6px 9px;border:1px solid var(--border-strong);border-radius:8px;background:#fff;font-size:12px}table{width:100%;border-collapse:collapse;background:#fff;border:1px solid var(--border);border-radius:10px;overflow:hidden}th,td{text-align:left;padding:7px 9px;border-bottom:1px solid var(--border);vertical-align:top}th{background:var(--surface);font-size:11px;text-transform:uppercase;color:var(--muted)}code{font-family:var(--mono);font-size:11.5px}';
const DIFF_SCRIPT = `const esc=s=>String(s??'').replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;');const selA=document.getElementById('selA'),selB=document.getElementById('selB'),flt=document.getElementById('flt');if(D.cycles.length){const opts=D.cycles.map(c=>'<option value="'+esc(c.cycle)+'">C'+esc(c.cycle)+' · '+esc(c.stack)+' ('+(c.specPassed||0)+'/'+(c.specTotal||0)+')</option>').join('');selA.innerHTML=opts;selB.innerHTML=opts;selA.value=D.cycles.length>1?D.cycles[D.cycles.length-2].cycle:D.cycles[0].cycle;selB.value=D.cycles[D.cycles.length-1].cycle;const render=()=>{const a=D.cycles.find(c=>c.cycle===selA.value),b=D.cycles.find(c=>c.cycle===selB.value);if(!a||!b)return;const mA=new Map((a.items||[]).map(x=>[x.historyId,x])),mB=new Map((b.items||[]).map(x=>[x.historyId,x]));const rows=[...new Set([...mA.keys(),...mB.keys()])].sort().map(k=>{const ia=mA.get(k),ib=mB.get(k);return{k,name:ib?.name||ia?.name||k,ia,ib,kind:!ia?'added':(!ib?'removed':(ia.status!==ib.status?'flipped':'same'))};});const vis=flt.value==='all'?rows:rows.filter(r=>r.kind!=='same');document.getElementById('kpis').innerHTML='<div class="card"><div class="sub">Gherkin Specs</div><strong>'+a.specPassed+'/'+a.specTotal+' → '+b.specPassed+'/'+b.specTotal+'</strong></div><div class="card"><div class="sub">Panel Probes</div><strong>'+a.panelPassed+'/'+a.panelTotal+' → '+b.panelPassed+'/'+b.panelTotal+'</strong></div><div class="card"><div class="sub">CodeScene</div><strong>'+esc(a.codeHealthSummary||'n/a')+' → '+esc(b.codeHealthSummary||'n/a')+'</strong></div>';const p=s=>!s?'<span class="pill muted">—</span>':'<span class="pill '+(s==='passed'?'ok':(s==='failed'?'bad':'muted'))+'">'+esc(s)+'</span>';document.getElementById('tbl').innerHTML='<table><thead><tr><th>historyId</th><th>Check</th><th>C'+esc(a.cycle)+'</th><th>C'+esc(b.cycle)+'</th><th>Delta</th></tr></thead><tbody>'+vis.map(r=>'<tr><td><code>'+esc(r.k)+'</code></td><td>'+esc(r.name)+'</td><td>'+p(r.ia?.status)+'</td><td>'+p(r.ib?.status)+'</td><td>'+esc(r.kind)+'</td></tr>').join('')+'</tbody></table>';const hA=new Map((a.codeHealthFiles||[]).map(f=>[f.path,f.score])),hB=new Map((b.codeHealthFiles||[]).map(f=>[f.path,f.score]));const hd=[...new Set([...hA.keys(),...hB.keys()])].sort().map(f=>({f,sa:hA.get(f),sb:hB.get(f)})).filter(x=>x.sa!==x.sb);document.getElementById('health').innerHTML=hd.length?'<h2>CodeScene Per-File Diff ('+hd.length+')</h2><table><thead><tr><th>File</th><th>C'+esc(a.cycle)+'</th><th>C'+esc(b.cycle)+'</th></tr></thead><tbody>'+hd.slice(0,30).map(x=>'<tr><td><code>'+esc(x.f)+'</code></td><td>'+(x.sa!=null?x.sa.toFixed(2):'—')+'</td><td><strong>'+(x.sb!=null?x.sb.toFixed(2):'—')+'</strong></td></tr>').join('')+'</tbody></table>':'';};selA.onchange=render;selB.onchange=render;flt.onchange=render;render();}`;

function buildGapHtml(reportName, latest, cycles) {
  const blockers = latest.blockers || [];
  const badgeCls = blockers.length > 0 ? 'bad' : 'ok';
  const badgeTxt = blockers.length > 0 ? `${blockers.length} BLOCKER` : 'READY';
  const topBar = `<div class="top"><div><h1>Löyly Gap Register & Cross-Cycle Diff <span class="pill ${badgeCls}">${badgeTxt}</span></h1><div class="sub">${esc(reportName)} · Thin Allure 3 extension</div></div><div style="display:flex;gap:8px"><a class="btn" href="../awesome/index.html">Allure Awesome ↗</a><a class="btn" href="../dashboard/index.html">Allure Dashboard ↗</a></div></div>`;
  const cards = `<div class="grid-3"><div class="card"><h2>Release Blockers</h2>${renderGapList(blockers, 'blocker', 'Zero release blockers')}</div><div class="card"><h2>Evidence & Coverage Blind Spots</h2>${renderGapList(latest.coverageGaps || [], 'coverage', 'No known blind spots')}</div><div class="card"><h2>Confidence Gained vs Prior Cycle</h2>${renderGapList(latest.closedGaps || [], 'closed', 'Baseline cycle')}</div></div>`;
  const compare = `<div class="card"><h2>Compare Cycles (Cross-Stack & CodeScene File Diff)</h2><div class="toolbar"><label>A: <select id="selA"></select></label><label>B: <select id="selB"></select></label><select id="flt"><option value="changed">Changed / Flipped / Added</option><option value="all">All items</option></select></div><div id="kpis" class="grid-4"></div><div id="tbl"></div><div id="health" style="margin-top:12px"></div></div>`;
  return `<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">${FAVICON}<title>${esc(reportName)} — Löyly Gap & Cross-Cycle Diff</title><style>${STUDIO_CSS}</style></head><body>${topBar}${cards}${compare}<script>const D=${safeJson({ cycles })};${DIFF_SCRIPT}</script></body></html>`;
}

function buildPillarChecks(c) {
  const ratio = (id, label, p = 0, t = 0) => ({ id, name: `${label} ${p}/${t}`, status: p === t ? 'passed' : 'failed' });
  const pushed = c.ociPushed === true;
  return [
    ratio('loyly.pillar.spec', 'Spec Conformance', c.specPassed || 0, c.specTotal || 0),
    ratio('loyly.pillar.panel', 'Specialist Panel', c.panelPassed || 0, c.panelTotal || 0),
    { id: 'loyly.pillar.codescene', name: `CodeScene ${c.codeHealthSummary || 'n/a'}`, status: c.codeHealthPassed === false ? 'failed' : 'passed' },
    { id: 'loyly.pillar.oci', name: pushed ? 'OCI 1.1 pushed to GHCR' : 'OCI 1.1 sealed locally (push pending)', status: pushed ? 'passed' : 'skipped' },
  ];
}

export class LoylyGapPlugin {
  constructor(options = {}) {
    this.options = options || {};
    this.latest = null;
    this.stats = null;
    this.overrideLedger = null;
  }

  loadLedger() {
    if (Array.isArray(this.overrideLedger)) return this.overrideLedger;
    const p = this.options.cycleLedgerPath || process.env.LOYLY_CYCLE_LEDGER || '';
    return readJsonOpt(p) || [];
  }

  async done(context, store) {
    this.stats = await store.testsStatistic();
    const cycles = this.loadLedger();
    this.latest = cycles.length > 0 ? cycles[cycles.length - 1] : {};
    const html = buildGapHtml(context.reportName, this.latest, cycles);
    return context.reportFiles.addFile('index.html', Buffer.from(html, 'utf8'));
  }

  async info(_context, store) {
    const stats = this.stats || (await store.testsStatistic());
    const c = this.latest || {};
    const blockers = c.blockers || [];
    return {
      name: this.options.name || 'Löyly Gaps & Cycle Diff',
      href: 'index.html',
      stats,
      status: blockers.length > 0 ? 'failed' : 'passed',
      duration: 0,
      checks: buildPillarChecks(c),
    };
  }
}

export default LoylyGapPlugin;
