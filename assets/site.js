(() => {
  const setText = (el, text) => { if (el) { el.textContent = text; } };

  const applyTheme = (root, btn, mode) => {
    if (mode === 'dark') { root.setAttribute('data-theme', 'dark'); }
    else { root.removeAttribute('data-theme'); }
    setText(btn, mode === 'dark' ? 'Light' : 'Dark');
    localStorage.setItem('loyly-docs-theme', mode);
  };

  const initTheme = () => {
    const root = document.documentElement;
    const btn = document.getElementById('theme-toggle');
    const initial = localStorage.getItem('loyly-docs-theme') === 'dark' ? 'dark' : 'light';
    applyTheme(root, btn, initial);
    if (!btn) return;
    btn.addEventListener('click', () => {
      const next = root.getAttribute('data-theme') === 'dark' ? 'light' : 'dark';
      applyTheme(root, btn, next);
    });
  };

  const initArchitectureTabs = () => {
    const tabs = document.querySelectorAll('[data-tab]');
    const panels = document.querySelectorAll('[data-panel]');
    tabs.forEach((tab) => {
      tab.addEventListener('click', () => {
        const id = tab.getAttribute('data-tab');
        tabs.forEach((other) => other.setAttribute('aria-selected', String(other === tab)));
        panels.forEach((panel) => { panel.hidden = panel.getAttribute('data-panel') !== id; });
      });
    });
  };

  const initPluginFilter = () => {
    const buttons = document.querySelectorAll('[data-filter]');
    const cards = document.querySelectorAll('[data-tier]');
    const status = document.getElementById('filter-status');
    buttons.forEach((btn) => {
      btn.addEventListener('click', () => {
        const tier = btn.getAttribute('data-filter');
        buttons.forEach((other) => other.setAttribute('aria-pressed', String(other === btn)));
        cards.forEach((card) => { card.hidden = tier !== 'all' && card.getAttribute('data-tier') !== tier; });
        setText(status, 'Showing ' + tier + ' modules.');
      });
    });
  };

  const bindZoomTriggers = (open) => {
    document.querySelectorAll('img[data-zoom]').forEach((img) => {
      img.addEventListener('click', () => open(img.src, img.alt));
    });
    document.querySelectorAll('[data-zoom-src]').forEach((btn) => {
      btn.addEventListener('click', () => open(btn.getAttribute('data-zoom-src'), btn.getAttribute('data-zoom-alt')));
    });
  };

  const initLightbox = () => {
    const lb = document.getElementById('lightbox');
    const lbImg = document.getElementById('lightbox-img');
    const lbCap = document.getElementById('lightbox-caption');
    const lbClose = document.getElementById('lightbox-close');
    if (!lb || !lbImg) return;
    const open = (src, alt) => {
      lbImg.src = src;
      lbImg.alt = alt;
      setText(lbCap, alt);
      lb.classList.add('open');
      lbClose?.focus();
    };
    const close = () => {
      lb.classList.remove('open');
      lbImg.removeAttribute('src');
    };
    bindZoomTriggers(open);
    lbClose?.addEventListener('click', close);
    lb.addEventListener('click', (ev) => { if (ev.target === lb) close(); });
    document.addEventListener('keydown', (ev) => {
      if (ev.key === 'Escape' && lb.classList.contains('open')) close();
    });
  };

  initTheme();
  initArchitectureTabs();
  initPluginFilter();
  initLightbox();
})();

(() => {
  const esc = (s) => String(s ?? '')
    .replace(/&/g, '&amp;').replace(/</g, '&lt;')
    .replace(/>/g, '&gt;').replace(/"/g, '&quot;');

  const setText = (el, text) => { if (el) { el.textContent = text; } };
  const setHtml = (el, html) => { if (el) { el.innerHTML = html; } };

  const diffStats = (prev, cur) => {
    if (!prev) return { fixed: [], regressed: [], added: cur.items.map((i) => i.id) };
    const pm = new Map(prev.items.map((i) => [i.id, i.verdict]));
    const fixed = [];
    const regressed = [];
    const added = [];
    cur.items.forEach((it) => {
      if (!pm.has(it.id)) { added.push(it.id); return; }
      const wasPass = pm.get(it.id) === 'pass';
      const isPass = it.verdict === 'pass';
      if (!wasPass && isPass) { fixed.push(it.id); }
      if (wasPass && !isPass) { regressed.push(it.id); }
    });
    return { fixed, regressed, added };
  };

  const formatOciInfo = (cur) => {
    const tail = cur.image ? cur.image.split('/').pop() : '';
    if (!tail) return 'recorded';
    return tail + (cur.pushed ? ' · pushed' : ' · local');
  };

  const formatProvLabel = (cur) => {
    const base = cur.has_provenance ? 'Provenance SQLite' : 'Core scores';
    return cur.has_infra_state ? base + ' + Infra state' : base;
  };

  const renderSummaryHtml = (cur) => {
    const scoreCls = cur.failed === 0 ? 'ok' : 'warn';
    const commit = esc(cur.source_commit || '—');
    const cand = esc(cur.candidate_sha256 || '—');
    return [
      '<div class="stat-box"><span class="eyebrow">Generation ' + esc(cur.cycle) + '</span><span class="stat-val ' + scoreCls + '">' + esc(cur.score) + '</span><span class="card-meta">' + cur.passed + ' pass · ' + cur.failed + ' fail</span></div>',
      '<div class="stat-box"><span class="eyebrow">Slice</span><span class="stat-val" style="font-size:17px;"><code>' + esc(cur.slice) + '</code></span><span class="card-meta">Commit ' + commit + '</span></div>',
      '<div class="stat-box"><span class="eyebrow">Panel Outcome</span><span class="stat-val" style="font-size:17px;">' + esc(cur.panel_outcome) + '</span><span class="card-meta">' + formatProvLabel(cur) + '</span></div>',
      '<div class="stat-box"><span class="eyebrow">OCI Artifact</span><span class="stat-val" style="font-size:16px;"><code>' + esc(formatOciInfo(cur)) + '</code></span><span class="card-meta">Candidate ' + cand + '</span></div>'
    ].join('');
  };

  const deltaParts = (prev, cur, delta) => {
    if (!prev) return ['Baseline filed generation (' + cur.total + ' items).'];
    const parts = [];
    if (delta.fixed.length) { parts.push('Fixed vs cycle ' + prev.cycle + ': ' + delta.fixed.join(', ')); }
    if (delta.regressed.length) { parts.push('Regressed vs cycle ' + prev.cycle + ': ' + delta.regressed.join(', ')); }
    if (delta.added.length) {
      const tail = delta.added.length > 4 ? '…' : '';
      parts.push('New slice items (+' + delta.added.length + '): ' + delta.added.slice(0, 4).join(', ') + tail);
    }
    return parts.length ? parts : ['No verdict changes vs cycle ' + prev.cycle + ' (' + cur.score + ' held steady).'];
  };

  const changeBadge = (prevVerdict, verdict) => {
    if (!prevVerdict || prevVerdict === verdict) return '';
    return ' <span class="card-meta">(was ' + esc(prevVerdict) + ')</span>';
  };

  const renderItemRow = (it, prevVerdict, highlightItem) => {
    const isHi = it.id === highlightItem;
    const openAttr = (it.verdict !== 'pass' || isHi) ? ' open' : '';
    const hiCls = isHi ? ' item-row highlight' : ' item-row';
    const pillCls = it.verdict === 'pass' ? 'pass' : 'fail';
    const rule = esc(it.rule || '—');
    const src = esc(it.source || '');
    return '<tr class="' + hiCls + '" data-item-row="' + esc(it.id) + '">'
      + '<td><code>' + esc(it.id) + '</code></td>'
      + '<td><span class="v-pill ' + pillCls + '">' + esc(it.verdict) + '</span>' + changeBadge(prevVerdict, it.verdict) + '</td>'
      + '<td><details' + openAttr + '><summary class="item-summary">' + esc(it.name) + '</summary>'
      + '<div class="ev-detail">' + esc(it.evidence) + '</div>'
      + '<div class="card-meta" style="margin-top:6px;">Rule: ' + rule + ' · <code>' + src + '</code></div></details></td></tr>';
  };

  const filterItems = (items, vFilter, changedSet) => {
    if (vFilter === 'fail') return items.filter((it) => it.verdict !== 'pass');
    if (vFilter === 'changed') return items.filter((it) => changedSet.has(it.id));
    return items;
  };

  const renderDiffCell = (it) => {
    if (!it) return '<span class="v-pill none">not in slice</span>';
    const cls = it.verdict === 'pass' ? 'pass' : 'fail';
    return '<span class="v-pill ' + cls + '">' + esc(it.verdict) + '</span>'
      + '<div class="ev-detail">' + esc(it.evidence) + '</div>';
  };

  const renderDiffTable = (byId, dom) => {
    const a = byId.get(dom.fromSel.value);
    const b = byId.get(dom.toSel.value);
    if (!a || !b) return;
    const am = new Map(a.items.map((i) => [i.id, i]));
    const bm = new Map(b.items.map((i) => [i.id, i]));
    const ids = Array.from(new Set([...am.keys(), ...bm.keys()])).sort();
    const changed = ids.filter((id) => {
      const ia = am.get(id);
      const ib = bm.get(id);
      return !ia || !ib || ia.verdict !== ib.verdict;
    });
    setText(dom.diffStatus, 'Comparing generation ' + a.cycle + ' (' + a.score
      + ') to ' + b.cycle + ' (' + b.score + ') — ' + changed.length + ' verdict change(s).');
    if (!changed.length) {
      setHtml(dom.diffBody, '<tr><td colspan="3" class="card-meta">Identical item verdicts between generation '
        + esc(a.cycle) + ' and generation ' + esc(b.cycle) + '.</td></tr>');
      return;
    }
    const rows = changed.map((id) => {
      const ia = am.get(id);
      const ib = bm.get(id);
      return '<tr><td><code>' + esc(id) + '</code><div class="card-meta" style="margin-top:4px;">'
        + esc((ib || ia).name) + '</div></td><td>' + renderDiffCell(ia)
        + '</td><td>' + renderDiffCell(ib) + '</td></tr>';
    }).join('');
    setHtml(dom.diffBody, rows);
  };

  const setSelectIfKnown = (sel, val, byId) => {
    if (val && byId.has(val)) { sel.value = val; }
  };

  const hasDiffDom = (dom) => Boolean(dom.fromSel) && Boolean(dom.toSel) && Boolean(dom.diffBody);

  const bindDiffControls = (byId, params, dom) => {
    if (!hasDiffDom(dom)) return;
    setSelectIfKnown(dom.fromSel, params.get('from'), byId);
    setSelectIfKnown(dom.toSel, params.get('to'), byId);
    const refresh = () => renderDiffTable(byId, dom);
    dom.fromSel.addEventListener('change', refresh);
    dom.toSel.addEventListener('change', refresh);
    refresh();
  };

  const renderDeltaBanner = (dom, prev, cur, d) => {
    if (!dom.deltaEl) return;
    const isWarn = d.regressed.length > 0 || cur.failed > 0;
    dom.deltaEl.className = isWarn ? 'delta-banner warn' : 'delta-banner';
    dom.deltaEl.textContent = deltaParts(prev, cur, d).join(' · ');
  };

  const renderItemsBody = ({ dom, prev, cur, st, changedSet }) => {
    const pm = prev ? new Map(prev.items.map((i) => [i.id, i.verdict])) : new Map();
    const rows = filterItems(cur.items, st.vFilter, changedSet);
    const emptyRow = '<tr><td colspan="3" class="card-meta">No items match this filter in generation ' + esc(cur.cycle) + '.</td></tr>';
    const html = rows.length ? rows.map((it) => renderItemRow(it, pm.get(it.id), st.highlightItem)).join('') : emptyRow;
    setHtml(dom.tbodyEl, html);
  };

  const renderGenerationView = (cycles, st, dom) => {
    const cur = cycles[st.activeIdx];
    const prev = st.activeIdx > 0 ? cycles[st.activeIdx - 1] : null;
    const d = diffStats(prev, cur);
    const changedSet = new Set([...d.fixed, ...d.regressed, ...d.added]);
    dom.genBtns.forEach((b) => b.setAttribute('aria-pressed', String(b.getAttribute('data-cycle-btn') === cur.cycle)));
    setText(dom.statusEl, 'Showing generation ' + cur.cycle + ' (' + cur.score + ', ' + cur.slice + ').');
    setHtml(dom.summaryEl, renderSummaryHtml(cur));
    renderDeltaBanner(dom, prev, cur, d);
    renderItemsBody({ dom, prev, cur, st, changedSet });
  };

  const togglePlay = ({ cycles, st, dom, render, stopPlay }) => {
    if (st.timer) { stopPlay(); return; }
    if (st.activeIdx >= cycles.length - 1) { st.activeIdx = 0; }
    render();
    setText(dom.playBtn, 'Pause');
    st.timer = setInterval(() => {
      if (st.activeIdx >= cycles.length - 1) { stopPlay(); return; }
      st.activeIdx += 1;
      st.highlightItem = null;
      render();
    }, 1500);
  };

  const bindReplayButtons = (cycles, st, dom, render) => {
    const stopPlay = () => {
      if (st.timer) { clearInterval(st.timer); st.timer = null; }
      setText(dom.playBtn, 'Play Replay');
    };
    const jumpTo = (idx, item) => { stopPlay(); st.highlightItem = item; st.activeIdx = idx; render(); };
    dom.genBtns.forEach((b) => b.addEventListener('click', () => {
      jumpTo(Math.max(0, cycles.findIndex((c) => c.cycle === b.getAttribute('data-cycle-btn'))), null);
    }));
    dom.prevBtn?.addEventListener('click', () => jumpTo((st.activeIdx - 1 + cycles.length) % cycles.length, null));
    dom.nextBtn?.addEventListener('click', () => jumpTo((st.activeIdx + 1) % cycles.length, null));
    dom.playBtn?.addEventListener('click', () => togglePlay({ cycles, st, dom, render, stopPlay }));
    return stopPlay;
  };

  const queryDom = () => ({
    genBtns: document.querySelectorAll('[data-cycle-btn]'),
    playBtn: document.getElementById('replay-play'),
    prevBtn: document.getElementById('replay-prev'),
    nextBtn: document.getElementById('replay-next'),
    vBtns: document.querySelectorAll('[data-vfilter]'),
    summaryEl: document.getElementById('cycle-summary'),
    deltaEl: document.getElementById('cycle-delta'),
    tbodyEl: document.getElementById('cycle-items-body'),
    statusEl: document.getElementById('replay-status'),
    fromSel: document.getElementById('diff-from'),
    toSel: document.getElementById('diff-to'),
    diffBody: document.getElementById('diff-body'),
    diffStatus: document.getElementById('diff-status')
  });

  const initCyclesReplay = () => {
    const dataEl = document.getElementById('cycles-data');
    if (!dataEl) return;
    const cycles = JSON.parse(dataEl.textContent).cycles || [];
    const byId = new Map(cycles.map((c) => [c.cycle, c]));
    const params = new URLSearchParams(location.search);
    const qCycle = params.get('cycle');
    const initIdx = qCycle ? Math.max(0, cycles.findIndex((c) => c.cycle === qCycle)) : Math.max(0, cycles.length - 1);
    const st = { activeIdx: initIdx, vFilter: 'all', highlightItem: null, timer: null };
    const dom = queryDom();
    const render = () => renderGenerationView(cycles, st, dom);
    const stopPlay = bindReplayButtons(cycles, st, dom, render);
    dom.vBtns.forEach((b) => b.addEventListener('click', () => {
      st.vFilter = b.getAttribute('data-vfilter');
      dom.vBtns.forEach((x) => x.setAttribute('aria-pressed', String(x === b)));
      render();
    }));
    document.querySelectorAll('[data-jump-cycle]').forEach((cell) => {
      cell.addEventListener('click', () => {
        stopPlay();
        st.activeIdx = Math.max(0, cycles.findIndex((c) => c.cycle === cell.getAttribute('data-jump-cycle')));
        st.vFilter = 'all';
        dom.vBtns.forEach((x) => x.setAttribute('aria-pressed', String(x.getAttribute('data-vfilter') === 'all')));
        st.highlightItem = cell.getAttribute('data-jump-item');
        render();
        document.querySelector('[data-item-row="' + st.highlightItem + '"]')?.scrollIntoView({ behavior: 'smooth', block: 'center' });
      });
    });
    bindDiffControls(byId, params, dom);
    render();
  };

  initCyclesReplay();
})();

window.LoylyBioDom = (() => {
  const NS = 'http://www.w3.org/2000/svg';
  const mk = (tag, attrs) => {
    const el = document.createElementNS(NS, tag);
    Object.entries(attrs || {}).forEach(([k, v]) => el.setAttribute(k, v));
    return el;
  };

  const STAGES = [
    { id: 'dna', badge: 'Stage 01 · Germline DNA', title: 'Specifications are the genome — code is never the source of truth.',
      body: 'In biology, DNA endures across generations while tissues turn over. In Löyly, immutable raw/ evidence, stack-free docs/wiki/, Gherkin traces, Allium 3 models, affordances.yaml, and brand tokens.json form one pinned genome. One representation eliminates drift.',
      zones: ['zone-dna'] },
    { id: 'fence', badge: 'Stage 02 · Weismann Barrier (Clean-Room Fence)', title: 'Information flows one way: DNA transcribes the cell, never the reverse.',
      body: 'August Weismann showed that changes in somatic cells cannot rewrite germline DNA. harness/fence.sh and export-design-cut.bb enforce the same barrier: read-only transcription carries specs into the room, while reverse patches from impl/ bounce cleanly off the membrane.',
      zones: ['zone-dna', 'zone-fence'] },
    { id: 'cell', badge: 'Stage 03 · Disposable Cellular Turnover', title: 'Shedding impl/ and regrowing a fresh cell is measurement, not disaster.',
      body: 'A slice implementation (impl/ -> :cycle-NN) is a disposable somatic cell. Deleting it and growing a new cell from the exact same pinned DNA proves whether the specification carries the product — without accumulated patch debt or tribal folklore.',
      zones: ['zone-fence', 'zone-cell'] },
    { id: 'senses', badge: 'Stage 04 · Innate Immunity & Organism Organs', title: 'Enduring sensory organs outlive every cell they observe.',
      body: 'Two immune layers observe every living cell: universal Innate Immunity (26 domain-agnostic physics probes — fuzz, chaos, SIGKILL, EROFS) and Organism Organs (UX affordances, slot-race, blind refusal, libfaketime). When a cell dissolves, the organs remain alive and fire Allure 3 nerve impulses.',
      zones: ['zone-cell', 'zone-senses', 'zone-nerves'] },
    { id: 'brain', badge: 'Stage 05 · Bayesian Brain & OCI Fossil Record', title: 'Evolution happens deliberately across immutable generations.',
      body: 'Allure 3 nerve signals feed the Bayesian Brain (Scicloj Dawid-Skene / IRT 3PL posterior), separating heritable spec gaps (g_i) from noisy builder draws (delta_t). Each sealed generation settles into GHCR as an immutable OCI 1.1 fossil stratum, while humans revise the DNA for the next cycle.',
      zones: ['zone-nerves', 'zone-brain', 'zone-fossil', 'zone-return'] }
  ];

  const createHelix = () => {
    const dnaG = document.getElementById('dna-helix-dyn');
    const backG = mk('g', {});
    const strandB = mk('path', { fill: 'none', stroke: 'var(--ink)', 'stroke-width': '2.4', 'stroke-linecap': 'round' });
    const strandA = mk('path', { fill: 'none', stroke: 'var(--accent)', 'stroke-width': '3', 'stroke-linecap': 'round' });
    const frontG = mk('g', {});
    const polyRing = mk('ellipse', { rx: '34', ry: '11', fill: 'var(--accent-wash)', stroke: 'var(--accent)', 'stroke-width': '1.6', opacity: '0.75', filter: 'url(#bio-glow)' });
    const rungs = Array.from({ length: 12 }, () => {
      const line = mk('line', { stroke: 'var(--rule-hi)', 'stroke-width': '2', 'stroke-linecap': 'round' });
      const dotA = mk('circle', { r: '4', fill: 'var(--accent)' });
      const dotB = mk('circle', { r: '3.6', fill: 'var(--ink)' });
      backG.appendChild(line);
      frontG.appendChild(dotA);
      frontG.appendChild(dotB);
      return { line, dotA, dotB };
    });
    if (dnaG) { [polyRing, backG, strandB, strandA, frontG].forEach((n) => dnaG.appendChild(n)); }
    return { polyRing, strandA, strandB, rungs };
  };

  const createMrna = () => {
    const mrnaG = document.getElementById('mrna-particles');
    return Array.from({ length: 9 }, (_, i) => {
      const halo = mk('circle', { r: '6.5', fill: 'var(--accent)', opacity: '0.18' });
      const core = mk('circle', { r: '3.4', fill: 'var(--accent)', opacity: '0.9' });
      if (mrnaG) { mrnaG.appendChild(halo); mrnaG.appendChild(core); }
      return { halo, core, phase: i / 9, burstOnly: i >= 5 };
    });
  };

  const createCellParts = () => {
    const cellGroup = document.getElementById('bio-cell-body');
    const cellCore = document.getElementById('bio-cell-core');
    const blebG = document.getElementById('bio-blebs');
    const orgDots = Array.from({ length: 5 }, (_, i) => {
      const el = mk('circle', { r: i % 2 === 0 ? '4.4' : '3.4', fill: i % 2 === 0 ? 'var(--accent)' : 'var(--ring)', opacity: '0.82' });
      if (cellGroup && cellCore) { cellGroup.insertBefore(el, cellCore); }
      return { el, angle: (i * Math.PI * 2) / 5 + 0.3, rad: 60 + (i % 2) * 5 };
    });
    const blebs = Array.from({ length: 8 }, (_, i) => {
      const el = mk('circle', { r: (4 + (i % 3) * 1.8).toFixed(1), fill: 'var(--accent-wash)', stroke: 'var(--accent)', 'stroke-width': '1.4', opacity: '0' });
      if (blebG) { blebG.appendChild(el); }
      return { el, angle: (i / 8) * Math.PI * 2 + 0.2, dist: 28 + (i % 3) * 16 };
    });
    return {
      mem: document.getElementById('bio-cell-membrane'),
      inner: document.getElementById('bio-cell-inner'),
      core: cellCore,
      fossilCap: document.getElementById('bio-fossil-capsule'),
      orgDots,
      blebs
    };
  };

  const createImmuneParts = () => {
    const probeRing = document.getElementById('bio-probe-orbits');
    const scanG = document.getElementById('bio-scan-beams');
    const probeDots = Array.from({ length: 6 }, (_, i) => {
      const trails = [0.16, 0.10, 0.05].map((lag, j) => {
        const el = mk('circle', { r: (1.6 + j * 0.7).toFixed(1), fill: 'var(--ok)', opacity: (0.16 + j * 0.14).toFixed(2) });
        if (probeRing) { probeRing.appendChild(el); }
        return { el, lag };
      });
      const head = mk('circle', { r: '4.0', fill: 'var(--ok)', opacity: '0.92' });
      if (probeRing) { probeRing.appendChild(head); }
      return { head, trails, angle: (i * Math.PI * 2) / 6 };
    });
    const anchors = [
      { x: 486, y: 106, tx: 486, ty: 152 }, { x: 398, y: 224, tx: 414, ty: 224 },
      { x: 568, y: 224, tx: 558, ty: 224 }, { x: 486, y: 342, tx: 486, ty: 296 }
    ];
    const scanBeams = anchors.map((a, i) => {
      const ln = mk('line', { x1: a.x, y1: a.y, x2: a.tx, y2: a.ty, stroke: 'var(--ok)', 'stroke-width': '1.6', 'stroke-dasharray': '3 3', opacity: '0.2' });
      const dot = mk('circle', { cx: a.tx, cy: a.ty, r: '3.2', fill: 'var(--ok)', opacity: '0.2' });
      if (scanG) { scanG.appendChild(ln); scanG.appendChild(dot); }
      return { ln, dot, phase: i * 0.25 };
    });
    return { probeDots, scanBeams, organEls: [0, 1, 2, 3].map((i) => document.getElementById('organ-' + i)) };
  };

  const makeCometNodes = (nerveG, spec) => Array.from({ length: spec.count }, (_, k) => {
    const c = mk('circle', { r: spec.radiusFn(k).toFixed(1), fill: spec.color, opacity: spec.opFn(k).toFixed(2), filter: k === 0 ? 'url(#bio-glow)' : '' });
    if (nerveG) { nerveG.appendChild(c); }
    return c;
  });

  const createNerveAndFence = () => {
    const nerveG = document.getElementById('bio-nerve-pulses');
    const paths = ['axon-1', 'axon-2', 'axon-3'].map((id) => document.getElementById(id)).filter(Boolean);
    const nerveComets = paths.map((path, i) => ({
      path,
      phase: i * 0.33,
      nodes: makeCometNodes(nerveG, { count: 4, radiusFn: (k) => (k === 0 ? 4.6 : 3.6 - k * 0.75), opFn: (k) => (k === 0 ? 0.96 : 0.55 - k * 0.14), color: 'var(--ok)' })
    }));
    const revPath = document.getElementById('return-arc');
    const shardG = document.getElementById('weismann-shards');
    const shardEls = Array.from({ length: 7 }, () => {
      const c = mk('circle', { r: '3', fill: 'var(--warm)', opacity: '0' });
      if (shardG) { shardG.appendChild(c); }
      return c;
    });
    return {
      nerveComets,
      synRings: [0, 1, 2].map((i) => document.getElementById('synapse-' + i)),
      revPath,
      revNodes: revPath ? makeCometNodes(nerveG, { count: 3, radiusFn: (k) => 4.8 - k * 1.1, opFn: (k) => 0.95 - k * 0.28, color: 'var(--accent)' }) : [],
      evoNodes: revPath ? makeCometNodes(nerveG, { count: 4, radiusFn: (k) => 6.2 - k * 1.2, opFn: () => 0, color: 'var(--accent)' }) : [],
      fenceA: document.getElementById('fence-line-a'),
      fenceB: document.getElementById('fence-line-b'),
      bounceOrb: document.getElementById('weismann-bounce-orb'),
      bounceRing1: document.getElementById('weismann-shock-ring'),
      bounceRing2: document.getElementById('weismann-shock-ring-2'),
      bounceLbl: document.getElementById('weismann-refused-lbl'),
      shardEls
    };
  };

  return { STAGES, createHelix, createMrna, createCellParts, createImmuneParts, createNerveAndFence };
})();

(() => {
  const bioSvg = document.getElementById('bio-canvas');
  if (!bioSvg || !window.LoylyBioDom) return;

  const { STAGES, createHelix, createMrna, createCellParts, createImmuneParts, createNerveAndFence } = window.LoylyBioDom;
  const reduced = Boolean(window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches);
  const byId = (id) => document.getElementById(id);
  const setText = (el, val) => { if (el) { el.textContent = val; } };
  const setAttr = (el, name, val) => { if (el) { el.setAttribute(name, String(val)); } };

  const ui = {
    stageBtns: document.querySelectorAll('[data-bio-stage]'),
    zoneEls: Array.from(bioSvg.querySelectorAll('.bio-zone')),
    stageBox: bioSvg.parentElement,
    playBtn: byId('bio-play'), regenBtn: byId('bio-regen'), bounceBtn: byId('bio-bounce'),
    evolveBtn: byId('bio-evolve'), pauseBtn: byId('bio-pause'), speedBtn: byId('bio-speed'),
    titleEl: byId('bio-cap-title'), bodyEl: byId('bio-cap-body'), badgeEl: byId('bio-cap-badge'),
    statusEl: byId('bio-status'), genLabel: byId('bio-cell-gen'), dnaPinEl: byId('bio-dna-pin'),
    fossilLatest: byId('bio-fossil-latest'), fossilPrev: byId('bio-fossil-prev'),
    fossilOlder: byId('bio-fossil-older'), fossilFlashRect: byId('bio-fossil-flash'),
    barGi: byId('bar-gi'), barDt: byId('bar-dt'), brainMeta: byId('bio-brain-meta'),
    postCurve: byId('bio-post-curve'), postArea: byId('bio-post-area')
  };

  const parts = {
    helix: createHelix(), mrnaDots: createMrna(), cell: createCellParts(),
    immune: createImmuneParts(), nf: createNerveAndFence()
  };

  const st = {
    activeStage: -1, tourTimer: null, paused: false, speedMult: 1.0, simSec: 0,
    cellGen: 11, specRev: 0, giLevel: 0.28, dtLevel: 0.72, dnaWave: -1, fossilFlash: 0,
    regen: { active: false, t: 0, phase: 'idle', seed: 0, fossilStamped: false },
    bounce: { active: false, t: 0, shards: [] },
    evolve: { active: false, t: 0, upgraded: false }
  };

  const panStage = (idx) => {
    if (!ui.stageBox) return;
    const maxX = Math.max(0, ui.stageBox.scrollWidth - ui.stageBox.clientWidth);
    if (maxX <= 8) return;
    const ratios = { '-1': 0.48, '0': 0.0, '1': 0.16, '2': 0.50, '3': 0.50, '4': 1.0 };
    const target = Math.round(maxX * (ratios[String(idx)] ?? 0.5));
    ui.stageBox.scrollTo({ left: target, behavior: reduced ? 'auto' : 'smooth' });
  };

  const ensureRunning = () => {
    if (!st.paused) return;
    st.paused = false;
    setText(ui.pauseBtn, 'Pause');
    setAttr(ui.pauseBtn, 'aria-pressed', 'false');
  };

  const stopTour = () => {
    if (st.tourTimer) { clearInterval(st.tourTimer); st.tourTimer = null; }
    setText(ui.playBtn, 'Play Guided Tour');
  };

  const triggerRegen = () => {
    if (st.regen.active) return;
    st.regen = { active: true, t: 0, phase: 'bleb', seed: Math.random() * 6.28, fossilStamped: false };
    setText(ui.statusEl, 'Phase 1/4 Apoptosis: cell #' + st.cellGen + ' blebbing and sealing into OCI 1.1 fossil record...');
  };

  const triggerBounce = () => {
    const shards = Array.from({ length: 7 }, (_, i) => ({
      vx: 55 + Math.random() * 95,
      vy: -75 + (i / 6) * 150 + (Math.random() - 0.5) * 24,
      r: 2.2 + Math.random() * 2.2
    }));
    st.bounce = { active: true, t: 0, shards };
    setText(ui.statusEl, 'Weismann Barrier: somatic reverse patch launched toward DNA — watching barrier deflection...');
  };

  const triggerEvolve = () => {
    if (st.evolve.active) return;
    st.evolve = { active: true, t: 0, upgraded: false };
    setText(ui.statusEl, 'One-Way Human Spec Revision: Bayesian posterior insight travelling back to Germline DNA...');
  };

  const stageActions = { 1: triggerBounce, 2: triggerRegen, 4: triggerEvolve };

  const setCaption = (badge, title, body, status) => {
    setText(ui.badgeEl, badge);
    setText(ui.titleEl, title);
    setText(ui.bodyEl, body);
    setText(ui.statusEl, status);
  };

  const applyStage = (idx) => {
    st.activeStage = idx;
    ui.stageBtns.forEach((b) => b.setAttribute('aria-pressed', String(Number(b.getAttribute('data-bio-stage')) === idx)));
    panStage(idx);
    if (idx < 0) {
      ui.zoneEls.forEach((z) => z.classList.remove('dim'));
      setCaption(
        'Living Organism · Full Cycle',
        'DNA endures. Cells turn over. Organs remember. Generations evolve.',
        'Click any biological region in the diagram, play the guided tour, shed and regrow the cell, test a reverse patch against Weismann\'s Fence, or evolve the spec one-way.',
        'Showing full living organism (Generation #' + st.cellGen + ' · spec rev ' + st.specRev + ').'
      );
      return;
    }
    const stage = STAGES[idx];
    ui.zoneEls.forEach((z) => z.classList.toggle('dim', !stage.zones.includes(z.id)));
    setCaption(stage.badge, stage.title, stage.body, stage.badge + ' — ' + stage.title);
    stageActions[idx]?.();
  };

  const drawHelix = (sec, dt) => {
    const polyU = (sec * 0.16) % 1;
    parts.helix.polyRing.setAttribute('cx', '152');
    parts.helix.polyRing.setAttribute('cy', (88 + polyU * 276).toFixed(1));
    parts.helix.polyRing.setAttribute('opacity', (st.regen.active ? 0.92 : 0.52).toFixed(2));
    if (st.dnaWave >= 0) { st.dnaWave = st.dnaWave + dt * 0.95 > 1.3 ? -1 : st.dnaWave + dt * 0.95; }
    const ptsA = [];
    const ptsB = [];
    for (let i = 0; i <= 42; i++) {
      const u = i / 42;
      const y = (84 + u * 284).toFixed(1);
      const a = u * Math.PI * 3.2 + sec * 1.05;
      const amp = 27 + Math.exp(-Math.pow((u - polyU) / 0.08, 2)) * 5.5;
      const pfx = i === 0 ? 'M' : 'L';
      ptsA.push(pfx + (152 + Math.sin(a) * amp).toFixed(1) + ',' + y);
      ptsB.push(pfx + (152 - Math.sin(a) * amp).toFixed(1) + ',' + y);
    }
    parts.helix.strandA.setAttribute('d', ptsA.join(' '));
    parts.helix.strandB.setAttribute('d', ptsB.join(' '));
    parts.helix.rungs.forEach((r, i) => {
      const u = (i + 0.5) / parts.helix.rungs.length;
      const y = (84 + u * 284).toFixed(1);
      const a = u * Math.PI * 3.2 + sec * 1.05;
      const amp = 27 + Math.exp(-Math.pow((u - polyU) / 0.08, 2)) * 5.5;
      const xA = (152 + Math.sin(a) * amp).toFixed(1);
      const xB = (152 - Math.sin(a) * amp).toFixed(1);
      const depth = (Math.cos(a) + 1) * 0.5;
      const hit = st.dnaWave >= 0 ? Math.exp(-Math.pow(((1 - u) - st.dnaWave) / 0.14, 2)) : 0;
      r.line.setAttribute('x1', xA); r.line.setAttribute('y1', y);
      r.line.setAttribute('x2', xB); r.line.setAttribute('y2', y);
      r.line.setAttribute('stroke', hit > 0.35 ? 'var(--accent)' : 'var(--rule-hi)');
      r.line.setAttribute('stroke-width', (1.8 + hit * 2.2).toFixed(1));
      r.line.setAttribute('opacity', Math.min(1, 0.32 + depth * 0.55 + hit * 0.5).toFixed(2));
      r.dotA.setAttribute('cx', xA); r.dotA.setAttribute('cy', y);
      r.dotA.setAttribute('r', (2.8 + depth * 2.1 + hit * 2.4).toFixed(1));
      r.dotB.setAttribute('cx', xB); r.dotB.setAttribute('cy', y);
      r.dotB.setAttribute('r', (2.8 + (1 - depth) * 2.1 + hit * 1.8).toFixed(1));
    });
  };

  const drawMrna = (sec) => {
    const isBurst = st.regen.active && st.regen.t >= 0.7 && st.regen.t <= 1.85;
    const speed = isBurst ? 0.62 : 0.22;
    parts.mrnaDots.forEach((d, i) => {
      if (d.burstOnly && !isBurst) { setAttr(d.halo, 'opacity', '0'); setAttr(d.core, 'opacity', '0'); return; }
      const p = (sec * speed + d.phase) % 1;
      const x = (182 + p * 230).toFixed(1);
      const y = ((128 + (i % 5) * 46) * (1 - p) + 224 * p + Math.sin(p * Math.PI * 2 + i) * 7).toFixed(1);
      const op = Math.sin(p * Math.PI);
      d.halo.setAttribute('cx', x); d.halo.setAttribute('cy', y);
      d.halo.setAttribute('opacity', (op * (isBurst ? 0.35 : 0.2)).toFixed(2));
      d.core.setAttribute('cx', x); d.core.setAttribute('cy', y);
      d.core.setAttribute('opacity', (op * 0.92).toFixed(2));
    });
  };

  const stampFossil = () => {
    st.regen.fossilStamped = true;
    const oldGen = st.cellGen;
    st.cellGen += 1;
    st.fossilFlash = 1.0;
    setText(ui.genLabel, 'impl/ · :cycle-' + st.cellGen);
    setText(ui.fossilLatest, ':cycle-' + oldGen + ' · 23/23 sealed');
    setText(ui.fossilPrev, ':cycle-' + (oldGen - 1) + ' · :cycle-' + (oldGen - 2) + ' · :cycle-' + (oldGen - 3));
    setText(ui.fossilOlder, 'provenance · infra · QDPX');
    setText(ui.statusEl, 'Phase 2/4 Transcription: :cycle-' + oldGen + ' fossilized in GHCR; enduring organs stay online while mRNA seeds cell #' + st.cellGen + '...');
  };

  const phaseBleb = (rt) => {
    const k = rt / 0.85;
    setAttr(parts.cell.fossilCap, 'cx', (486 + k * 353).toFixed(1));
    setAttr(parts.cell.fossilCap, 'cy', (224 + k * 72 - Math.sin(k * Math.PI) * 34).toFixed(1));
    setAttr(parts.cell.fossilCap, 'opacity', Math.sin(k * Math.PI).toFixed(2));
    return { scale: 1 - k * 0.72, opacity: 1 - k * 0.88, blebAmt: Math.sin(k * Math.PI), shakeBoost: 1 + k * 2.4, immuneVolley: 0 };
  };

  const phaseGrow = (rt) => {
    if (st.regen.phase !== 'grow') {
      st.regen.phase = 'grow';
      setText(ui.statusEl, 'Phase 3/4 Mitosis: fresh disposable cell #' + st.cellGen + ' regrowing cleanly from untouched DNA...');
    }
    const k = (rt - 1.55) / 1.0;
    const spring = 1 - Math.exp(-5.2 * k) * Math.cos(k * Math.PI * 2.1);
    return { scale: 0.16 + spring * 0.84, opacity: Math.min(1, 0.2 + k * 0.95), blebAmt: 0, shakeBoost: 1.0, immuneVolley: 0 };
  };

  const phaseHandshake = (rt) => {
    if (st.regen.phase !== 'handshake') {
      st.regen.phase = 'handshake';
      st.dtLevel = Math.min(0.86, Math.max(0.58, st.dtLevel + (Math.random() - 0.45) * 0.08));
      setText(ui.statusEl, 'Phase 4/4 Immune Handshake: enduring organs verify cell #' + st.cellGen + ' and fire Allure 3 nerve signals.');
    }
    return { scale: 1.0, opacity: 1.0, blebAmt: 0, shakeBoost: 1.0, immuneVolley: Math.sin(((rt - 2.55) / 0.7) * Math.PI) };
  };

  const stepRegen = (dt) => {
    const base = { scale: 1.0, opacity: 1.0, blebAmt: 0, shakeBoost: 1.0, immuneVolley: 0 };
    if (!st.regen.active) { setAttr(parts.cell.fossilCap, 'opacity', '0'); return base; }
    st.regen.t += dt;
    const rt = st.regen.t;
    if (rt < 0.85) return phaseBleb(rt);
    setAttr(parts.cell.fossilCap, 'opacity', '0');
    if (rt < 1.55) { if (!st.regen.fossilStamped) { stampFossil(); } return { scale: 0.16, opacity: 0.14, blebAmt: 0, shakeBoost: 1.0, immuneVolley: 0 }; }
    if (rt < 2.55) return phaseGrow(rt);
    if (rt < 3.25) return phaseHandshake(rt);
    st.regen.active = false;
    setText(ui.statusEl, 'Regenerated fresh cell #' + st.cellGen + ' from untouched DNA (spec rev ' + st.specRev + '). Enduring organs never stopped.');
    return base;
  };

  const drawCell = (sec, phase) => {
    const { mem, inner, core, orgDots, blebs } = parts.cell;
    if (mem) {
      const pts = [];
      const innerPts = [];
      for (let i = 0; i < 32; i++) {
        const th = (i / 32) * Math.PI * 2;
        const wob = (Math.sin(th * 3 + sec * 1.45 + st.regen.seed) * 4.2 + Math.cos(th * 5 - sec * 0.95) * 2.4) * phase.shakeBoost;
        const r = (76 + wob) * phase.scale;
        const ir = (66 + wob * 0.5) * phase.scale;
        const pfx = i === 0 ? 'M' : 'L';
        pts.push(pfx + (486 + Math.cos(th) * r).toFixed(1) + ',' + (224 + Math.sin(th) * r).toFixed(1));
        innerPts.push(pfx + (486 + Math.cos(th) * ir).toFixed(1) + ',' + (224 + Math.sin(th) * ir).toFixed(1));
      }
      mem.setAttribute('d', pts.join(' ') + ' Z');
      mem.setAttribute('opacity', phase.opacity.toFixed(2));
      setAttr(inner, 'd', innerPts.join(' ') + ' Z');
      setAttr(inner, 'opacity', (phase.opacity * 0.45).toFixed(2));
    }
    setAttr(core, 'rx', (54 * phase.scale + Math.sin(sec * 2) * 1.2).toFixed(1));
    setAttr(core, 'ry', (29 * phase.scale + Math.sin(sec * 2) * 0.8).toFixed(1));
    setAttr(core, 'opacity', phase.opacity.toFixed(2));
    orgDots.forEach((d, i) => {
      const ang = d.angle + sec * (0.42 + i * 0.07) + st.regen.seed;
      d.el.setAttribute('cx', (486 + Math.cos(ang) * d.rad * phase.scale).toFixed(1));
      d.el.setAttribute('cy', (224 + Math.sin(ang) * d.rad * phase.scale).toFixed(1));
      d.el.setAttribute('opacity', (phase.opacity * 0.82).toFixed(2));
    });
    blebs.forEach((b) => {
      if (phase.blebAmt <= 0.02) { b.el.setAttribute('opacity', '0'); return; }
      const dist = 58 + phase.blebAmt * b.dist;
      b.el.setAttribute('cx', (486 + Math.cos(b.angle) * dist).toFixed(1));
      b.el.setAttribute('cy', (224 + Math.sin(b.angle) * dist).toFixed(1));
      b.el.setAttribute('opacity', (phase.blebAmt * 0.9).toFixed(2));
    });
  };

  const drawImmuneAndNerves = (sec, immuneVolley) => {
    parts.immune.probeDots.forEach((d) => {
      const ang = d.angle + sec * (st.regen.active ? 0.9 : 0.52);
      d.head.setAttribute('cx', (486 + Math.cos(ang) * 126).toFixed(1));
      d.head.setAttribute('cy', (224 + Math.sin(ang) * 126).toFixed(1));
      d.trails.forEach((tr) => {
        const ta = ang - tr.lag;
        tr.el.setAttribute('cx', (486 + Math.cos(ta) * 126).toFixed(1));
        tr.el.setAttribute('cy', (224 + Math.sin(ta) * 126).toFixed(1));
      });
    });
    parts.immune.scanBeams.forEach((sb, i) => {
      const ping = Math.max(immuneVolley, Math.pow(Math.max(0, Math.sin(sec * 1.4 + sb.phase * Math.PI * 2)), 6));
      sb.ln.setAttribute('opacity', (0.16 + ping * 0.72).toFixed(2));
      sb.dot.setAttribute('opacity', (0.18 + ping * 0.82).toFixed(2));
      sb.dot.setAttribute('r', (2.6 + ping * 2.4).toFixed(1));
      parts.immune.organEls[i]?.classList.toggle('firing', ping > 0.55);
    });
    let synBoost = immuneVolley;
    parts.nf.nerveComets.forEach((nc, idx) => {
      const len = nc.path.getTotalLength();
      const headP = (sec * (0.34 + immuneVolley * 0.25) + nc.phase) % 1;
      nc.nodes.forEach((node, k) => {
        const pt = nc.path.getPointAtLength(((headP - k * 0.036 + 1) % 1) * len);
        node.setAttribute('cx', pt.x.toFixed(1));
        node.setAttribute('cy', pt.y.toFixed(1));
      });
      const dock = headP > 0.86 ? (headP - 0.86) / 0.14 : (headP < 0.16 ? 1 - headP / 0.16 : 0);
      synBoost = Math.max(synBoost, dock);
      setAttr(parts.nf.synRings[idx], 'r', (4 + dock * 11).toFixed(1));
      setAttr(parts.nf.synRings[idx], 'opacity', (dock * 0.85).toFixed(2));
    });
    return synBoost;
  };

  const drawPosteriorCurve = (sec, synBoost) => {
    const mean = 0.22 + st.giLevel * 0.55;
    const sigma = Math.max(0.06, 0.12 + Math.sin(sec * 1.6) * 0.008 - synBoost * 0.012);
    const pts = [];
    for (let i = 0; i <= 26; i++) {
      const u = i / 26;
      const z = (u - mean) / sigma;
      const y = 212 - Math.exp(-0.5 * z * z) * (18 + synBoost * 4);
      pts.push((i === 0 ? 'M' : 'L') + (752 + u * 174).toFixed(1) + ',' + y.toFixed(1));
    }
    const dLine = pts.join(' ');
    setAttr(ui.postCurve, 'd', dLine);
    setAttr(ui.postArea, 'd', dLine + ' L926,212 L752,212 Z');
  };

  const drawPosterior = (sec, dt, synBoost) => {
    setAttr(ui.barGi, 'width', Math.max(8, Math.round(st.giLevel * 82)));
    setAttr(ui.barDt, 'width', Math.max(12, Math.round(st.dtLevel * 82)));
    setText(ui.brainMeta, '54 specs · gen #' + st.cellGen + ' · g_i=' + st.giLevel.toFixed(2));
    drawPosteriorCurve(sec, synBoost);
    if (st.fossilFlash > 0) {
      st.fossilFlash = Math.max(0, st.fossilFlash - dt * 1.1);
      setAttr(ui.fossilFlashRect, 'opacity', (st.fossilFlash * 0.45).toFixed(2));
    }
  };

  const completeEvolution = () => {
    st.evolve.upgraded = true;
    st.specRev += 1;
    st.giLevel = Math.max(0.08, st.giLevel * 0.68);
    st.dnaWave = 0;
    setText(ui.dnaPinEl, 'pinned SHA · rev +' + st.specRev);
    setText(ui.statusEl, 'DNA Evolved (rev +' + st.specRev + '): spec gap g_i dropped to ' + st.giLevel.toFixed(2) + ' — triggering clean-room cell regeneration!');
    setTimeout(() => { if (!st.regen.active) triggerRegen(); }, 450);
  };

  const drawReturnAndEvolve = (sec, dt) => {
    const { revPath, revNodes, evoNodes } = parts.nf;
    if (!revPath) return;
    const rlen = revPath.getTotalLength();
    const baseP = (sec * 0.14) % 1;
    revNodes.forEach((n, k) => {
      const pt = revPath.getPointAtLength(((baseP - k * 0.02 + 1) % 1) * rlen);
      n.setAttribute('cx', pt.x.toFixed(1)); n.setAttribute('cy', pt.y.toFixed(1));
    });
    if (!st.evolve.active) return;
    st.evolve.t += dt;
    const ep = Math.min(1, st.evolve.t / 1.45);
    evoNodes.forEach((n, k) => {
      const pt = revPath.getPointAtLength(Math.max(0, ep - k * 0.025) * rlen);
      n.setAttribute('cx', pt.x.toFixed(1)); n.setAttribute('cy', pt.y.toFixed(1));
      n.setAttribute('opacity', (ep < 1 ? 1 - k * 0.22 : 0).toFixed(2));
    });
    if (ep >= 1 && !st.evolve.upgraded) { completeEvolution(); }
    if (st.evolve.t > 1.7) { st.evolve.active = false; evoNodes.forEach((n) => setAttr(n, 'opacity', '0')); }
  };

  const clearBounceVisuals = (nf) => {
    [nf.bounceOrb, nf.bounceRing1, nf.bounceRing2, nf.bounceLbl].forEach((el) => setAttr(el, 'opacity', '0'));
    nf.shardEls.forEach((s) => setAttr(s, 'opacity', '0'));
  };

  const drawFenceImpact = (nf, tImp) => {
    const k = tImp / 1.13;
    const k2 = Math.max(0, k - 0.12);
    setAttr(nf.bounceOrb, 'opacity', '0');
    setAttr(nf.bounceRing1, 'r', (6 + k * 34).toFixed(1));
    setAttr(nf.bounceRing1, 'opacity', Math.max(0, 1 - k * 1.15).toFixed(2));
    setAttr(nf.bounceRing2, 'r', (4 + k2 * 44).toFixed(1));
    setAttr(nf.bounceRing2, 'opacity', Math.max(0, 0.85 - k2 * 1.1).toFixed(2));
    setAttr(nf.bounceLbl, 'opacity', (k < 0.78 ? 1 : Math.max(0, (1 - k) * 4.5)).toFixed(2));
    nf.shardEls.forEach((s, i) => {
      const sh = st.bounce.shards[i];
      if (!sh) return;
      s.setAttribute('cx', (262 + sh.vx * tImp).toFixed(1));
      s.setAttribute('cy', (292 + sh.vy * tImp + 68 * tImp * tImp).toFixed(1));
      s.setAttribute('r', sh.r.toFixed(1));
      s.setAttribute('opacity', Math.max(0, 1 - k * 1.25).toFixed(2));
    });
    if (tImp < 0.06) { setText(ui.statusEl, 'Weismann Barrier: reverse patch from impl/ deflected cleanly (EROFS / fence.sh) — germline DNA untouched.'); }
    return -18 * Math.exp(-5.5 * tImp) * Math.cos(tImp * 26);
  };

  const drawFenceBounce = (dt) => {
    const nf = parts.nf;
    let fenceBow = 0;
    if (st.bounce.active) {
      st.bounce.t += dt;
      const bt = st.bounce.t;
      if (bt < 0.42) {
        const k = bt / 0.42;
        clearBounceVisuals(nf);
        setAttr(nf.bounceOrb, 'cx', (406 - k * k * 144).toFixed(1));
        setAttr(nf.bounceOrb, 'cy', (292 - Math.sin(k * Math.PI) * 14).toFixed(1));
        setAttr(nf.bounceOrb, 'opacity', '1');
      } else if (bt < 1.55) {
        fenceBow = drawFenceImpact(nf, bt - 0.42);
      } else {
        st.bounce.active = false;
        clearBounceVisuals(nf);
      }
    }
    setAttr(nf.fenceA, 'd', 'M 250 42 L 250 220 Q ' + (250 + fenceBow).toFixed(1) + ' 292 250 364 L 250 396');
    setAttr(nf.fenceB, 'd', 'M 258 42 L 258 220 Q ' + (258 + fenceBow * 0.85).toFixed(1) + ' 292 258 364 L 258 396');
  };

  const drawFrame = (sec, dt) => {
    drawHelix(sec, dt);
    drawMrna(sec);
    const phase = stepRegen(dt);
    drawCell(sec, phase);
    const synBoost = drawImmuneAndNerves(sec, phase.immuneVolley);
    drawPosterior(sec, dt, synBoost);
    drawReturnAndEvolve(sec, dt);
    drawFenceBounce(dt);
  };

  const toggleTour = () => {
    if (st.tourTimer) { stopTour(); return; }
    ensureRunning();
    let next = st.activeStage < 0 || st.activeStage >= STAGES.length - 1 ? 0 : st.activeStage + 1;
    applyStage(next);
    setText(ui.playBtn, 'Pause Tour');
    st.tourTimer = setInterval(() => {
      next += 1;
      if (next >= STAGES.length) { stopTour(); applyStage(-1); return; }
      applyStage(next);
    }, 5200);
  };

  const bindZoneClicks = () => {
    ui.stageBtns.forEach((b) => b.addEventListener('click', () => { stopTour(); applyStage(Number(b.getAttribute('data-bio-stage'))); }));
    bioSvg.querySelectorAll('[data-zone-stage]').forEach((z) => {
      const pick = () => {
        stopTour();
        const stIdx = Number(z.getAttribute('data-zone-stage'));
        applyStage(st.activeStage === stIdx ? -1 : stIdx);
      };
      z.addEventListener('click', pick);
      z.addEventListener('keydown', (e) => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); pick(); } });
    });
  };

  const togglePause = () => {
    st.paused = !st.paused;
    setText(ui.pauseBtn, st.paused ? 'Resume' : 'Pause');
    setAttr(ui.pauseBtn, 'aria-pressed', String(st.paused));
  };

  const toggleSpeed = () => {
    st.speedMult = st.speedMult === 1.0 ? 0.5 : 1.0;
    setText(ui.speedBtn, st.speedMult === 0.5 ? '0.5× Slow' : '1× Speed');
    setAttr(ui.speedBtn, 'aria-pressed', String(st.speedMult === 0.5));
  };

  const bindActionButtons = () => {
    const runAction = (fn) => () => { stopTour(); ensureRunning(); fn(); };
    ui.regenBtn?.addEventListener('click', runAction(triggerRegen));
    ui.bounceBtn?.addEventListener('click', runAction(triggerBounce));
    ui.evolveBtn?.addEventListener('click', runAction(triggerEvolve));
    ui.pauseBtn?.addEventListener('click', togglePause);
    ui.speedBtn?.addEventListener('click', toggleSpeed);
    ui.playBtn?.addEventListener('click', toggleTour);
  };

  const bindControls = () => {
    bindZoneClicks();
    bindActionButtons();
  };

  bindControls();
  const qStage = new URLSearchParams(window.location.search).get('stage');
  applyStage(qStage ? STAGES.findIndex((s) => s.id === qStage) : -1);
  if (reduced) { drawFrame(1.4, 0); return; }
  let lastNow = performance.now();
  const loop = (now) => {
    const rawDt = Math.min(0.05, Math.max(0, (now - lastNow) / 1000));
    lastNow = now;
    const dt = st.paused ? 0 : rawDt * st.speedMult;
    st.simSec += dt;
    drawFrame(st.simSec, dt);
    requestAnimationFrame(loop);
  };
  requestAnimationFrame(loop);
})();
