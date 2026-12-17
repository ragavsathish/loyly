(() => {
  const root = document.documentElement;
  const themeBtn = document.getElementById('theme-toggle');
  const setTheme = (mode) => {
    if (mode === 'dark') root.setAttribute('data-theme', 'dark');
    else root.removeAttribute('data-theme');
    if (themeBtn) themeBtn.textContent = mode === 'dark' ? 'Light' : 'Dark';
    localStorage.setItem('loyly-docs-theme', mode);
  };
  setTheme(localStorage.getItem('loyly-docs-theme') === 'dark' ? 'dark' : 'light');
  if (themeBtn) {
    themeBtn.addEventListener('click', () => {
      setTheme(root.getAttribute('data-theme') === 'dark' ? 'light' : 'dark');
    });
  }

  const tabs = document.querySelectorAll('[data-tab]');
  const panels = document.querySelectorAll('[data-panel]');
  tabs.forEach((t) => t.addEventListener('click', () => {
    const id = t.getAttribute('data-tab');
    tabs.forEach((x) => x.setAttribute('aria-selected', String(x === t)));
    panels.forEach((p) => { p.hidden = p.getAttribute('data-panel') !== id; });
  }));

  const fBtns = document.querySelectorAll('[data-filter]');
  const cards = document.querySelectorAll('[data-tier]');
  const status = document.getElementById('filter-status');
  fBtns.forEach((b) => b.addEventListener('click', () => {
    const f = b.getAttribute('data-filter');
    fBtns.forEach((x) => x.setAttribute('aria-pressed', String(x === b)));
    cards.forEach((c) => { c.hidden = f !== 'all' && c.getAttribute('data-tier') !== f; });
    if (status) status.textContent = 'Showing ' + f + ' modules.';
  }));

  const lb = document.getElementById('lightbox');
  const lbImg = document.getElementById('lightbox-img');
  const lbCap = document.getElementById('lightbox-caption');
  const lbClose = document.getElementById('lightbox-close');
  const openLb = (src, alt) => {
    if (!lb || !lbImg) return;
    lbImg.src = src; lbImg.alt = alt;
    if (lbCap) lbCap.textContent = alt;
    lb.classList.add('open');
    if (lbClose) lbClose.focus();
  };
  const closeLb = () => { if (!lb) return; lb.classList.remove('open'); if (lbImg) lbImg.removeAttribute('src'); };
  document.querySelectorAll('img[data-zoom]').forEach((img) => img.addEventListener('click', () => openLb(img.src, img.alt)));
  document.querySelectorAll('[data-zoom-src]').forEach((btn) => btn.addEventListener('click', () => openLb(btn.getAttribute('data-zoom-src'), btn.getAttribute('data-zoom-alt'))));
  if (lbClose) lbClose.addEventListener('click', closeLb);
  if (lb) lb.addEventListener('click', (e) => { if (e.target === lb) closeLb(); });
  document.addEventListener('keydown', (e) => { if (e.key === 'Escape' && lb && lb.classList.contains('open')) closeLb(); });

  // Interactive Oracle Cycle Replay & Diff
  const dataEl = document.getElementById('cycles-data');
  if (dataEl) {
    const payload = JSON.parse(dataEl.textContent);
    const cycles = payload.cycles || [];
    const byId = new Map(cycles.map((c) => [c.cycle, c]));
    const esc = (s) => String(s ?? '').replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');

    const params = new URLSearchParams(location.search);
    let activeIdx = Math.max(0, cycles.findIndex((c) => c.cycle === params.get('cycle')));
    if (!params.get('cycle')) activeIdx = Math.max(0, cycles.length - 1);
    let vFilter = 'all';
    let highlightItem = null;
    let timer = null;

    const genBtns = document.querySelectorAll('[data-cycle-btn]');
    const playBtn = document.getElementById('replay-play');
    const prevBtn = document.getElementById('replay-prev');
    const nextBtn = document.getElementById('replay-next');
    const vBtns = document.querySelectorAll('[data-vfilter]');
    const summaryEl = document.getElementById('cycle-summary');
    const deltaEl = document.getElementById('cycle-delta');
    const tbodyEl = document.getElementById('cycle-items-body');
    const statusEl = document.getElementById('replay-status');

    const diffStats = (prev, cur) => {
      if (!prev) return { fixed: [], regressed: [], added: cur.items.map((i) => i.id) };
      const pm = new Map(prev.items.map((i) => [i.id, i.verdict]));
      const fixed = [], regressed = [], added = [];
      cur.items.forEach((it) => {
        if (!pm.has(it.id)) added.push(it.id);
        else if (pm.get(it.id) !== 'pass' && it.verdict === 'pass') fixed.push(it.id);
        else if (pm.get(it.id) === 'pass' && it.verdict !== 'pass') regressed.push(it.id);
      });
      return { fixed, regressed, added };
    };

    const renderActive = () => {
      const cur = cycles[activeIdx];
      const prev = activeIdx > 0 ? cycles[activeIdx - 1] : null;
      const d = diffStats(prev, cur);
      const changedSet = new Set([...d.fixed, ...d.regressed, ...d.added]);

      genBtns.forEach((b) => b.setAttribute('aria-pressed', String(b.getAttribute('data-cycle-btn') === cur.cycle)));
      if (statusEl) statusEl.textContent = 'Showing generation ' + cur.cycle + ' (' + cur.score + ', ' + cur.slice + ').';

      if (summaryEl) {
        const scoreCls = cur.failed === 0 ? 'ok' : 'warn';
        const ociInfo = cur.image ? cur.image.split('/').pop() + (cur.pushed ? ' · pushed' : ' · local') : 'recorded';
        summaryEl.innerHTML =
          '<div class="stat-box"><span class="eyebrow">Generation ' + esc(cur.cycle) + '</span><span class="stat-val ' + scoreCls + '">' + esc(cur.score) + '</span><span class="card-meta">' + cur.passed + ' pass · ' + cur.failed + ' fail</span></div>' +
          '<div class="stat-box"><span class="eyebrow">Slice</span><span class="stat-val" style="font-size:17px;"><code>' + esc(cur.slice) + '</code></span><span class="card-meta">Commit ' + esc(cur.source_commit || '—') + '</span></div>' +
          '<div class="stat-box"><span class="eyebrow">Panel Outcome</span><span class="stat-val" style="font-size:17px;">' + esc(cur.panel_outcome) + '</span><span class="card-meta">' + (cur.has_provenance ? 'Provenance SQLite' : 'Core scores') + (cur.has_infra_state ? ' + Infra state' : '') + '</span></div>' +
          '<div class="stat-box"><span class="eyebrow">OCI Artifact</span><span class="stat-val" style="font-size:16px;"><code>' + esc(ociInfo) + '</code></span><span class="card-meta">Candidate ' + esc(cur.candidate_sha256 || '—') + '</span></div>';
      }

      if (deltaEl) {
        const parts = [];
        if (!prev) parts.push('Baseline filed generation (' + cur.total + ' items).');
        else {
          if (d.fixed.length) parts.push('Fixed vs cycle ' + prev.cycle + ': ' + d.fixed.join(', '));
          if (d.regressed.length) parts.push('Regressed vs cycle ' + prev.cycle + ': ' + d.regressed.join(', '));
          if (d.added.length) parts.push('New slice items (+' + d.added.length + '): ' + d.added.slice(0, 4).join(', ') + (d.added.length > 4 ? '…' : ''));
          if (!parts.length) parts.push('No verdict changes vs cycle ' + prev.cycle + ' (' + cur.score + ' held steady).');
        }
        deltaEl.className = 'delta-banner' + (d.regressed.length || cur.failed > 0 ? ' warn' : '');
        deltaEl.textContent = parts.join(' · ');
      }

      if (tbodyEl) {
        const pm = prev ? new Map(prev.items.map((i) => [i.id, i.verdict])) : new Map();
        const rows = cur.items.filter((it) => {
          if (vFilter === 'fail') return it.verdict !== 'pass';
          if (vFilter === 'changed') return changedSet.has(it.id);
          return true;
        });
        if (!rows.length) {
          tbodyEl.innerHTML = '<tr><td colspan="3" class="card-meta">No items match this filter in generation ' + esc(cur.cycle) + '.</td></tr>';
        } else {
          tbodyEl.innerHTML = rows.map((it) => {
            const openAttr = (it.verdict !== 'pass' || it.id === highlightItem) ? ' open' : '';
            const hiCls = it.id === highlightItem ? ' item-row highlight' : ' item-row';
            const prevV = pm.get(it.id);
            const changeNote = prev && prevV && prevV !== it.verdict ? ' <span class="card-meta">(was ' + esc(prevV) + ')</span>' : '';
            return '<tr class="' + hiCls + '" data-item-row="' + esc(it.id) + '">' +
              '<td><code>' + esc(it.id) + '</code></td>' +
              '<td><span class="v-pill ' + (it.verdict === 'pass' ? 'pass' : 'fail') + '">' + esc(it.verdict) + '</span>' + changeNote + '</td>' +
              '<td><details' + openAttr + '><summary class="item-summary">' + esc(it.name) + '</summary>' +
              '<div class="ev-detail">' + esc(it.evidence) + '</div>' +
              '<div class="card-meta" style="margin-top:6px;">Rule: ' + esc(it.rule || '—') + ' · <code>' + esc(it.source || '') + '</code></div></details></td>' +
              '</tr>';
          }).join('');
        }
      }
    };

    const stopPlay = () => {
      if (timer) { clearInterval(timer); timer = null; }
      if (playBtn) playBtn.textContent = 'Play Replay';
    };

    genBtns.forEach((b) => b.addEventListener('click', () => {
      stopPlay();
      highlightItem = null;
      activeIdx = Math.max(0, cycles.findIndex((c) => c.cycle === b.getAttribute('data-cycle-btn')));
      renderActive();
    }));

    if (prevBtn) prevBtn.addEventListener('click', () => { stopPlay(); highlightItem = null; activeIdx = (activeIdx - 1 + cycles.length) % cycles.length; renderActive(); });
    if (nextBtn) nextBtn.addEventListener('click', () => { stopPlay(); highlightItem = null; activeIdx = (activeIdx + 1) % cycles.length; renderActive(); });
    if (playBtn) playBtn.addEventListener('click', () => {
      if (timer) { stopPlay(); return; }
      if (activeIdx >= cycles.length - 1) activeIdx = 0;
      renderActive();
      playBtn.textContent = 'Pause';
      timer = setInterval(() => {
        if (activeIdx >= cycles.length - 1) { stopPlay(); return; }
        activeIdx += 1;
        highlightItem = null;
        renderActive();
      }, 1500);
    });

    vBtns.forEach((b) => b.addEventListener('click', () => {
      vFilter = b.getAttribute('data-vfilter');
      vBtns.forEach((x) => x.setAttribute('aria-pressed', String(x === b)));
      renderActive();
    }));

    document.querySelectorAll('[data-jump-cycle]').forEach((cell) => {
      cell.addEventListener('click', () => {
        stopPlay();
        const cid = cell.getAttribute('data-jump-cycle');
        const iid = cell.getAttribute('data-jump-item');
        activeIdx = Math.max(0, cycles.findIndex((c) => c.cycle === cid));
        vFilter = 'all';
        vBtns.forEach((x) => x.setAttribute('aria-pressed', String(x.getAttribute('data-vfilter') === 'all')));
        highlightItem = iid;
        renderActive();
        const row = document.querySelector('[data-item-row="' + iid + '"]');
        if (row) row.scrollIntoView({ behavior: 'smooth', block: 'center' });
      });
    });

    // Side-by-side generation diff
    const fromSel = document.getElementById('diff-from');
    const toSel = document.getElementById('diff-to');
    const diffBody = document.getElementById('diff-body');
    const diffStatus = document.getElementById('diff-status');
    const renderDiff = () => {
      if (!fromSel || !toSel || !diffBody) return;
      const a = byId.get(fromSel.value);
      const b = byId.get(toSel.value);
      if (!a || !b) return;
      const am = new Map(a.items.map((i) => [i.id, i]));
      const bm = new Map(b.items.map((i) => [i.id, i]));
      const ids = Array.from(new Set([...am.keys(), ...bm.keys()])).sort();
      const changed = ids.filter((id) => {
        const ia = am.get(id), ib = bm.get(id);
        return !ia || !ib || ia.verdict !== ib.verdict;
      });
      if (diffStatus) diffStatus.textContent = 'Comparing generation ' + a.cycle + ' (' + a.score + ') to ' + b.cycle + ' (' + b.score + ') — ' + changed.length + ' verdict change(s).';
      if (!changed.length) {
        diffBody.innerHTML = '<tr><td colspan="3" class="card-meta">Identical item verdicts between generation ' + esc(a.cycle) + ' and generation ' + esc(b.cycle) + '.</td></tr>';
      } else {
        diffBody.innerHTML = changed.map((id) => {
          const ia = am.get(id), ib = bm.get(id);
          const name = (ib || ia).name;
          const cell = (it) => it
            ? '<span class="v-pill ' + (it.verdict === 'pass' ? 'pass' : 'fail') + '">' + esc(it.verdict) + '</span><div class="ev-detail">' + esc(it.evidence) + '</div>'
            : '<span class="v-pill none">not in slice</span>';
          return '<tr><td><code>' + esc(id) + '</code><div class="card-meta" style="margin-top:4px;">' + esc(name) + '</div></td><td>' + cell(ia) + '</td><td>' + cell(ib) + '</td></tr>';
        }).join('');
      }
    };
    if (fromSel && toSel) {
      if (params.get('from') && byId.has(params.get('from'))) fromSel.value = params.get('from');
      if (params.get('to') && byId.has(params.get('to'))) toSel.value = params.get('to');
      fromSel.addEventListener('change', renderDiff);
      toSel.addEventListener('change', renderDiff);
      renderDiff();
    }
    renderActive();
  }

  // Living Organism Biological Philosophy Animation (philosophy.html)
  const bioSvg = document.getElementById('bio-canvas');
  if (bioSvg) {
    const reduced = window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    const stages = [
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

    let activeStage = -1; // -1 = full living organism overview
    let tourTimer = null;
    let paused = false;
    let speedMult = 1.0;
    let simSec = 0;
    let cellGen = 11;
    let specRev = 0;
    let giLevel = 0.28; // spec gap posterior mean (shrinks on human evolution)
    let dtLevel = 0.72; // build noise separation
    let regenState = { active: false, t: 0, phase: 'idle', seed: 0, fossilStamped: false };
    let bounceState = { active: false, t: 0, impactTime: -10, shards: [] };
    let evolveState = { active: false, t: 0, upgraded: false };
    let dnaUpgradeWave = -1; // 0..1 wave travelling up the helix
    let fossilFlash = 0;

    const stageBtns = document.querySelectorAll('[data-bio-stage]');
    const playBtn = document.getElementById('bio-play');
    const regenBtn = document.getElementById('bio-regen');
    const bounceBtn = document.getElementById('bio-bounce');
    const evolveBtn = document.getElementById('bio-evolve');
    const pauseBtn = document.getElementById('bio-pause');
    const speedBtn = document.getElementById('bio-speed');
    const titleEl = document.getElementById('bio-cap-title');
    const bodyEl = document.getElementById('bio-cap-body');
    const badgeEl = document.getElementById('bio-cap-badge');
    const statusEl = document.getElementById('bio-status');
    const genLabel = document.getElementById('bio-cell-gen');
    const dnaPinEl = document.getElementById('bio-dna-pin');
    const fossilLatest = document.getElementById('bio-fossil-latest');
    const fossilPrev = document.getElementById('bio-fossil-prev');
    const fossilOlder = document.getElementById('bio-fossil-older');
    const fossilFlashRect = document.getElementById('bio-fossil-flash');
    const barGi = document.getElementById('bar-gi');
    const barDt = document.getElementById('bar-dt');
    const brainMeta = document.getElementById('bio-brain-meta');
    const postCurve = document.getElementById('bio-post-curve');
    const postArea = document.getElementById('bio-post-area');
    const organEls = [0, 1, 2, 3].map((i) => document.getElementById('organ-' + i));

    const zoneEls = Array.from(bioSvg.querySelectorAll('.bio-zone'));
    const stageBox = bioSvg.parentElement;
    const panStage = (idx) => {
      if (!stageBox) return;
      const maxX = Math.max(0, stageBox.scrollWidth - stageBox.clientWidth);
      if (maxX <= 8) return;
      const ratios = { '-1': 0.48, '0': 0.0, '1': 0.16, '2': 0.50, '3': 0.50, '4': 1.0 };
      const target = Math.round(maxX * (ratios[String(idx)] ?? 0.5));
      stageBox.scrollTo({ left: target, behavior: reduced ? 'auto' : 'smooth' });
    };
    const applyStage = (idx) => {
      activeStage = idx;
      stageBtns.forEach((b) => {
        const bi = Number(b.getAttribute('data-bio-stage'));
        b.setAttribute('aria-pressed', String(bi === idx));
      });
      panStage(idx);
      if (idx < 0) {
        zoneEls.forEach((z) => z.classList.remove('dim'));
        if (badgeEl) badgeEl.textContent = 'Living Organism · Full Cycle';
        if (titleEl) titleEl.textContent = 'DNA endures. Cells turn over. Organs remember. Generations evolve.';
        if (bodyEl) bodyEl.textContent = 'Click any biological region in the diagram, play the guided tour, shed and regrow the cell, test a reverse patch against Weismann\'s Fence, or evolve the spec one-way.';
        if (statusEl) statusEl.textContent = 'Showing full living organism (Generation #' + cellGen + ' · spec rev ' + specRev + ').';
      } else {
        const st = stages[idx];
        zoneEls.forEach((z) => z.classList.toggle('dim', !st.zones.includes(z.id)));
        if (badgeEl) badgeEl.textContent = st.badge;
        if (titleEl) titleEl.textContent = st.title;
        if (bodyEl) bodyEl.textContent = st.body;
        if (statusEl) statusEl.textContent = st.badge + ' — ' + st.title;
        if (idx === 1) triggerBounce();
        if (idx === 2) triggerRegen();
        if (idx === 4) triggerEvolve();
      }
    };

    const stopTour = () => {
      if (tourTimer) { clearInterval(tourTimer); tourTimer = null; }
      if (playBtn) playBtn.textContent = 'Play Guided Tour';
    };

    const triggerRegen = () => {
      if (regenState.active) return;
      regenState = { active: true, t: 0, phase: 'bleb', seed: Math.random() * 6.28, fossilStamped: false };
      if (statusEl) statusEl.textContent = 'Phase 1/4 Apoptosis: cell #' + cellGen + ' blebbing and sealing into OCI 1.1 fossil record...';
    };

    const triggerBounce = () => {
      const shards = Array.from({ length: 7 }, (_, i) => ({
        vx: 55 + Math.random() * 95,
        vy: -75 + (i / 6) * 150 + (Math.random() - 0.5) * 24,
        r: 2.2 + Math.random() * 2.2
      }));
      bounceState = { active: true, t: 0, impactTime: -10, shards };
      if (statusEl) statusEl.textContent = 'Weismann Barrier: somatic reverse patch launched toward DNA — watching barrier deflection...';
    };

    const triggerEvolve = () => {
      if (evolveState.active) return;
      evolveState = { active: true, t: 0, upgraded: false };
      if (statusEl) statusEl.textContent = 'One-Way Human Spec Revision: Bayesian posterior insight travelling back to Germline DNA...';
    };

    stageBtns.forEach((b) => b.addEventListener('click', () => {
      stopTour();
      applyStage(Number(b.getAttribute('data-bio-stage')));
    }));
    bioSvg.querySelectorAll('[data-zone-stage]').forEach((z) => {
      const pick = () => {
        stopTour();
        const stIdx = Number(z.getAttribute('data-zone-stage'));
        applyStage(activeStage === stIdx ? -1 : stIdx);
      };
      z.addEventListener('click', pick);
      z.addEventListener('keydown', (e) => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); pick(); } });
    });
    const ensureRunning = () => {
      if (paused) {
        paused = false;
        if (pauseBtn) { pauseBtn.textContent = 'Pause'; pauseBtn.setAttribute('aria-pressed', 'false'); }
      }
    };
    if (regenBtn) regenBtn.addEventListener('click', () => { stopTour(); ensureRunning(); triggerRegen(); });
    if (bounceBtn) bounceBtn.addEventListener('click', () => { stopTour(); ensureRunning(); triggerBounce(); });
    if (evolveBtn) evolveBtn.addEventListener('click', () => { stopTour(); ensureRunning(); triggerEvolve(); });
    if (pauseBtn) pauseBtn.addEventListener('click', () => {
      paused = !paused;
      pauseBtn.textContent = paused ? 'Resume' : 'Pause';
      pauseBtn.setAttribute('aria-pressed', String(paused));
    });
    if (speedBtn) speedBtn.addEventListener('click', () => {
      speedMult = speedMult === 1.0 ? 0.5 : 1.0;
      speedBtn.textContent = speedMult === 0.5 ? '0.5× Slow' : '1× Speed';
      speedBtn.setAttribute('aria-pressed', String(speedMult === 0.5));
    });
    if (playBtn) playBtn.addEventListener('click', () => {
      if (tourTimer) { stopTour(); return; }
      paused = false;
      if (pauseBtn) { pauseBtn.textContent = 'Pause'; pauseBtn.setAttribute('aria-pressed', 'false'); }
      let next = activeStage < 0 || activeStage >= stages.length - 1 ? 0 : activeStage + 1;
      applyStage(next);
      playBtn.textContent = 'Pause Tour';
      tourTimer = setInterval(() => {
        next += 1;
        if (next >= stages.length) { stopTour(); applyStage(-1); return; }
        applyStage(next);
      }, 5200);
    });

    // Procedural SVG helpers
    const ns = 'http://www.w3.org/2000/svg';
    const mk = (tag, attrs) => {
      const el = document.createElementNS(ns, tag);
      Object.entries(attrs || {}).forEach(([k, v]) => el.setAttribute(k, v));
      return el;
    };

    // 1. 3D Double Helix with z-depth beads + RNA Polymerase transcription ring
    const dnaG = document.getElementById('dna-helix-dyn');
    const rungs = [];
    const backG = mk('g', {});
    const strandB = mk('path', { fill: 'none', stroke: 'var(--ink)', 'stroke-width': '2.4', 'stroke-linecap': 'round' });
    const strandA = mk('path', { fill: 'none', stroke: 'var(--accent)', 'stroke-width': '3', 'stroke-linecap': 'round' });
    const frontG = mk('g', {});
    const polyRing = mk('ellipse', { rx: '34', ry: '11', fill: 'var(--accent-wash)', stroke: 'var(--accent)', 'stroke-width': '1.6', opacity: '0.75', filter: 'url(#bio-glow)' });
    for (let i = 0; i < 12; i++) {
      const line = mk('line', { stroke: 'var(--rule-hi)', 'stroke-width': '2', 'stroke-linecap': 'round' });
      const dotA = mk('circle', { r: '4', fill: 'var(--accent)' });
      const dotB = mk('circle', { r: '3.6', fill: 'var(--ink)' });
      rungs.push({ line, dotA, dotB });
      backG.appendChild(line);
      frontG.appendChild(dotA);
      frontG.appendChild(dotB);
    }
    if (dnaG) {
      dnaG.appendChild(polyRing);
      dnaG.appendChild(backG);
      dnaG.appendChild(strandB);
      dnaG.appendChild(strandA);
      dnaG.appendChild(frontG);
    }

    // 2. mRNA transcription vesicles (ambient + burst pool during stem-cell rebirth)
    const mrnaG = document.getElementById('mrna-particles');
    const mrnaDots = Array.from({ length: 9 }, (_, i) => {
      const halo = mk('circle', { r: '6.5', fill: 'var(--accent)', opacity: '0.18' });
      const core = mk('circle', { r: '3.4', fill: 'var(--accent)', opacity: '0.9' });
      if (mrnaG) { mrnaG.appendChild(halo); mrnaG.appendChild(core); }
      return { halo, core, phase: i / 9, burstOnly: i >= 5 };
    });

    // 3. Living Cell organic membrane, cytoskeleton, organelles, apoptotic blebs & fossil capsule
    const cellMem = document.getElementById('bio-cell-membrane');
    const cellInner = document.getElementById('bio-cell-inner');
    const cellCore = document.getElementById('bio-cell-core');
    const cellGroup = document.getElementById('bio-cell-body');
    const blebG = document.getElementById('bio-blebs');
    const fossilCap = document.getElementById('bio-fossil-capsule');
    const orgDots = Array.from({ length: 5 }, (_, i) => {
      const c = mk('circle', { r: i % 2 === 0 ? '4.4' : '3.4', fill: i % 2 === 0 ? 'var(--accent)' : 'var(--ring)', opacity: '0.82' });
      if (cellGroup && cellCore) cellGroup.insertBefore(c, cellCore);
      return { el: c, angle: (i * Math.PI * 2) / 5 + 0.3, rad: 60 + (i % 2) * 5 };
    });
    const blebs = Array.from({ length: 8 }, (_, i) => {
      const c = mk('circle', { r: (4 + (i % 3) * 1.8).toFixed(1), fill: 'var(--accent-wash)', stroke: 'var(--accent)', 'stroke-width': '1.4', opacity: '0' });
      if (blebG) blebG.appendChild(c);
      return { el: c, angle: (i / 8) * Math.PI * 2 + 0.2, dist: 28 + (i % 3) * 16 };
    });

    // 4. Innate immunity orbiting leukocytes (with trailing wakes) + Organism Organ scan tethers
    const probeRing = document.getElementById('bio-probe-orbits');
    const probeDots = Array.from({ length: 6 }, (_, i) => {
      const trails = [0.16, 0.10, 0.05].map((lag, j) => {
        const t = mk('circle', { r: (1.6 + j * 0.7).toFixed(1), fill: 'var(--ok)', opacity: (0.16 + j * 0.14).toFixed(2) });
        if (probeRing) probeRing.appendChild(t);
        return { el: t, lag };
      });
      const head = mk('circle', { r: '4.0', fill: 'var(--ok)', opacity: '0.92' });
      if (probeRing) probeRing.appendChild(head);
      return { head, trails, angle: (i * Math.PI * 2) / 6 };
    });
    const scanG = document.getElementById('bio-scan-beams');
    const organAnchors = [
      { x: 486, y: 106, tx: 486, ty: 152 }, // top UX Affordances
      { x: 398, y: 224, tx: 414, ty: 224 }, // left Blind Judge
      { x: 568, y: 224, tx: 558, ty: 224 }, // right Slot-Race
      { x: 486, y: 342, tx: 486, ty: 296 }  // bottom 26 Physics Probes
    ];
    const scanBeams = organAnchors.map((a, i) => {
      const ln = mk('line', { x1: a.x, y1: a.y, x2: a.tx, y2: a.ty, stroke: 'var(--ok)', 'stroke-width': '1.6', 'stroke-dasharray': '3 3', opacity: '0.2' });
      const dot = mk('circle', { cx: a.tx, cy: a.ty, r: '3.2', fill: 'var(--ok)', opacity: '0.2' });
      if (scanG) { scanG.appendChild(ln); scanG.appendChild(dot); }
      return { ln, dot, anchor: a, phase: i * 0.25 };
    });

    // 5. Luminous Action-Potential Comets along Allure 3 axons + Synaptic dock ripples
    const nerveG = document.getElementById('bio-nerve-pulses');
    const nervePaths = [
      document.getElementById('axon-1'),
      document.getElementById('axon-2'),
      document.getElementById('axon-3')
    ].filter(Boolean);
    const synRings = [0, 1, 2].map((i) => document.getElementById('synapse-' + i));
    const nerveComets = nervePaths.map((p, i) => {
      const nodes = [0, 1, 2, 3].map((k) => {
        const r = k === 0 ? 4.6 : (3.6 - k * 0.75);
        const op = k === 0 ? 0.96 : (0.55 - k * 0.14);
        const c = mk('circle', { r: r.toFixed(1), fill: 'var(--ok)', opacity: op.toFixed(2), filter: k === 0 ? 'url(#bio-glow)' : '' });
        if (nerveG) nerveG.appendChild(c);
        return c;
      });
      return { nodes, path: p, phase: i * 0.33, organIdx: i === 0 ? 0 : (i === 1 ? 2 : 3) };
    });

    // 6. One-Way Human Spec Revision comet + Evolution surge comet
    const revPath = document.getElementById('return-arc');
    const revNodes = [0, 1, 2].map((k) => {
      const c = mk('circle', { r: (4.8 - k * 1.1).toFixed(1), fill: 'var(--accent)', opacity: (0.95 - k * 0.28).toFixed(2), filter: k === 0 ? 'url(#bio-glow)' : '' });
      if (nerveG && revPath) nerveG.appendChild(c);
      return c;
    });
    const evoNodes = [0, 1, 2, 3].map((k) => {
      const c = mk('circle', { r: (6.2 - k * 1.2).toFixed(1), fill: 'var(--accent)', opacity: '0', filter: k === 0 ? 'url(#bio-glow)' : '' });
      if (nerveG && revPath) nerveG.appendChild(c);
      return c;
    });

    // 7. Reactive Weismann Fence paths + shatter shards
    const fenceA = document.getElementById('fence-line-a');
    const fenceB = document.getElementById('fence-line-b');
    const bounceOrb = document.getElementById('weismann-bounce-orb');
    const bounceRing1 = document.getElementById('weismann-shock-ring');
    const bounceRing2 = document.getElementById('weismann-shock-ring-2');
    const bounceLbl = document.getElementById('weismann-refused-lbl');
    const shardG = document.getElementById('weismann-shards');
    const shardEls = Array.from({ length: 7 }, () => {
      const c = mk('circle', { r: '3', fill: 'var(--warm)', opacity: '0' });
      if (shardG) shardG.appendChild(c);
      return c;
    });

    // Helper: Update Bayesian Brain posterior density curve & bars
    const renderPosterior = (sec, pulseBoost) => {
      if (barGi) barGi.setAttribute('width', Math.max(8, Math.round(giLevel * 82)).toString());
      if (barDt) barDt.setAttribute('width', Math.max(12, Math.round(dtLevel * 82)).toString());
      if (brainMeta) brainMeta.textContent = '54 specs · gen #' + cellGen + ' · g_i=' + giLevel.toFixed(2);
      if (postCurve && postArea) {
        // Draw smooth unimodal posterior bell inside x:[752..926], y:[192..214]
        const mean = 0.22 + giLevel * 0.55;
        const sigma = 0.12 + Math.sin(sec * 1.6) * 0.008 - pulseBoost * 0.012;
        const pts = [];
        for (let i = 0; i <= 26; i++) {
          const u = i / 26;
          const x = 752 + u * 174;
          const z = (u - mean) / Math.max(0.06, sigma);
          const h = Math.exp(-0.5 * z * z) * (18 + pulseBoost * 4);
          const y = 212 - h;
          pts.push((i === 0 ? 'M' : 'L') + x.toFixed(1) + ',' + y.toFixed(1));
        }
        const dLine = pts.join(' ');
        postCurve.setAttribute('d', dLine);
        postArea.setAttribute('d', dLine + ' L926,212 L752,212 Z');
      }
    };

    const drawFrame = (sec, dt) => {
      // 1. 3D Double Helix + RNA Polymerase gliding fork + DNA Upgrade Wave
      const polyU = (sec * 0.16) % 1;
      const polyY = 88 + polyU * 276;
      if (polyRing) {
        polyRing.setAttribute('cx', '152');
        polyRing.setAttribute('cy', polyY.toFixed(1));
        polyRing.setAttribute('opacity', (regenState.active ? 0.92 : 0.52).toFixed(2));
      }
      if (dnaUpgradeWave >= 0) {
        dnaUpgradeWave += dt * 0.95;
        if (dnaUpgradeWave > 1.3) dnaUpgradeWave = -1;
      }

      const ptsA = [], ptsB = [];
      for (let i = 0; i <= 42; i++) {
        const u = i / 42;
        const y = 84 + u * 284;
        const a = u * Math.PI * 3.2 + sec * 1.05;
        const unzip = Math.exp(-Math.pow((u - polyU) / 0.08, 2)) * 5.5;
        const amp = 27 + unzip;
        const xA = 152 + Math.sin(a) * amp;
        const xB = 152 - Math.sin(a) * amp;
        ptsA.push((i === 0 ? 'M' : 'L') + xA.toFixed(1) + ',' + y.toFixed(1));
        ptsB.push((i === 0 ? 'M' : 'L') + xB.toFixed(1) + ',' + y.toFixed(1));
      }
      strandA.setAttribute('d', ptsA.join(' '));
      strandB.setAttribute('d', ptsB.join(' '));
      rungs.forEach((r, i) => {
        const u = (i + 0.5) / rungs.length;
        const y = 84 + u * 284;
        const a = u * Math.PI * 3.2 + sec * 1.05;
        const unzip = Math.exp(-Math.pow((u - polyU) / 0.08, 2)) * 5.5;
        const amp = 27 + unzip;
        const xA = 152 + Math.sin(a) * amp;
        const xB = 152 - Math.sin(a) * amp;
        const depth = (Math.cos(a) + 1) * 0.5;
        const waveU = 1 - u; // wave travels bottom -> top
        const waveHit = dnaUpgradeWave >= 0 ? Math.exp(-Math.pow((waveU - dnaUpgradeWave) / 0.14, 2)) : 0;
        r.line.setAttribute('x1', xA.toFixed(1)); r.line.setAttribute('y1', y.toFixed(1));
        r.line.setAttribute('x2', xB.toFixed(1)); r.line.setAttribute('y2', y.toFixed(1));
        r.line.setAttribute('stroke', waveHit > 0.35 ? 'var(--accent)' : 'var(--rule-hi)');
        r.line.setAttribute('stroke-width', (1.8 + waveHit * 2.2).toFixed(1));
        r.line.setAttribute('opacity', Math.min(1, 0.32 + depth * 0.55 + waveHit * 0.5).toFixed(2));
        r.dotA.setAttribute('cx', xA.toFixed(1)); r.dotA.setAttribute('cy', y.toFixed(1));
        r.dotA.setAttribute('r', (2.8 + depth * 2.1 + waveHit * 2.4).toFixed(1));
        r.dotB.setAttribute('cx', xB.toFixed(1)); r.dotB.setAttribute('cy', y.toFixed(1));
        r.dotB.setAttribute('r', (2.8 + (1 - depth) * 2.1 + waveHit * 1.8).toFixed(1));
      });

      // 2. mRNA transcription vesicles (bursts heavily during Phase 2 of regeneration)
      const isBurst = regenState.active && regenState.t >= 0.7 && regenState.t <= 1.85;
      const mSpeed = isBurst ? 0.62 : 0.22;
      mrnaDots.forEach((d, i) => {
        if (d.burstOnly && !isBurst) {
          d.halo.setAttribute('opacity', '0');
          d.core.setAttribute('opacity', '0');
          return;
        }
        const p = (sec * mSpeed + d.phase) % 1;
        const x = 182 + p * 230;
        const startY = 128 + (i % 5) * 46;
        const y = startY * (1 - p) + 224 * p + Math.sin(p * Math.PI * 2 + i) * 7;
        const op = Math.sin(p * Math.PI);
        d.halo.setAttribute('cx', x.toFixed(1)); d.halo.setAttribute('cy', y.toFixed(1));
        d.halo.setAttribute('opacity', (op * (isBurst ? 0.35 : 0.2)).toFixed(2));
        d.core.setAttribute('cx', x.toFixed(1)); d.core.setAttribute('cy', y.toFixed(1));
        d.core.setAttribute('opacity', (op * 0.92).toFixed(2));
      });

      // 3. 4-Phase Living Cell Lifecycle (Apoptosis blebs -> Fossil Seal -> mRNA Burst -> Spring Mitosis -> Immune Handshake)
      let scale = 1.0, opacity = 1.0, blebAmt = 0, shakeBoost = 1.0, immuneVolley = 0;
      if (regenState.active) {
        regenState.t += dt;
        const rt = regenState.t;
        if (rt < 0.85) {
          // Phase 1: Apoptosis blebbing + fossil capsule launches to OCI stack
          const k = rt / 0.85;
          shakeBoost = 1.0 + k * 2.4;
          scale = 1 - k * 0.72;
          opacity = 1 - k * 0.88;
          blebAmt = Math.sin(k * Math.PI);
          if (fossilCap) {
            const fx = 486 + k * 353;
            const fy = 224 + k * 72 - Math.sin(k * Math.PI) * 34;
            fossilCap.setAttribute('cx', fx.toFixed(1));
            fossilCap.setAttribute('cy', fy.toFixed(1));
            fossilCap.setAttribute('opacity', Math.sin(k * Math.PI).toFixed(2));
          }
        } else if (rt < 1.55) {
          // Phase 2: Chamber clear, fossil sealed, mRNA transcription burst pours in
          if (!regenState.fossilStamped) {
            regenState.fossilStamped = true;
            const oldGen = cellGen;
            cellGen += 1;
            fossilFlash = 1.0;
            if (genLabel) genLabel.textContent = 'impl/ · :cycle-' + cellGen;
            if (fossilLatest) fossilLatest.textContent = ':cycle-' + oldGen + ' · 23/23 sealed';
            if (fossilPrev) fossilPrev.textContent = ':cycle-' + (oldGen - 1) + ' · :cycle-' + (oldGen - 2) + ' · :cycle-' + (oldGen - 3);
            if (fossilOlder) fossilOlder.textContent = 'provenance · infra · QDPX';
            if (statusEl) statusEl.textContent = 'Phase 2/4 Transcription: :cycle-' + oldGen + ' fossilized in GHCR; enduring organs stay online while mRNA seeds cell #' + cellGen + '...';
          }
          if (fossilCap) fossilCap.setAttribute('opacity', '0');
          scale = 0.16;
          opacity = 0.14;
        } else if (rt < 2.55) {
          // Phase 3: Spring-overshoot stem-cell mitosis
          if (regenState.phase !== 'grow') {
            regenState.phase = 'grow';
            if (statusEl) statusEl.textContent = 'Phase 3/4 Mitosis: fresh disposable cell #' + cellGen + ' regrowing cleanly from untouched DNA...';
          }
          const k = (rt - 1.55) / 1.0;
          // Damped spring overshoot: settles cleanly to 1.0 with slight elastic bloom
          const spring = 1 - Math.exp(-5.2 * k) * Math.cos(k * Math.PI * 2.1);
          scale = 0.16 + spring * 0.84;
          opacity = Math.min(1, 0.2 + k * 0.95);
        } else if (rt < 3.25) {
          // Phase 4: Synchronized immune handshake + posterior update
          if (regenState.phase !== 'handshake') {
            regenState.phase = 'handshake';
            dtLevel = Math.min(0.86, Math.max(0.58, dtLevel + (Math.random() - 0.45) * 0.08));
            if (statusEl) statusEl.textContent = 'Phase 4/4 Immune Handshake: enduring organs verify cell #' + cellGen + ' and fire Allure 3 nerve signals.';
          }
          immuneVolley = Math.sin(((rt - 2.55) / 0.7) * Math.PI);
          scale = 1.0;
          opacity = 1.0;
        } else {
          regenState.active = false;
          if (statusEl) statusEl.textContent = 'Regenerated fresh cell #' + cellGen + ' from untouched DNA (spec rev ' + specRev + '). Enduring organs never stopped.';
        }
      } else if (fossilCap) {
        fossilCap.setAttribute('opacity', '0');
      }

      // Draw organic breathing cell membrane + inner cytoskeleton
      if (cellMem) {
        const pts = [], innerPts = [];
        const N = 32;
        for (let i = 0; i < N; i++) {
          const th = (i / N) * Math.PI * 2;
          const wobble = (Math.sin(th * 3 + sec * 1.45 + regenState.seed) * 4.2 + Math.cos(th * 5 - sec * 0.95) * 2.4) * shakeBoost;
          const rad = (76 + wobble) * scale;
          const x = 486 + Math.cos(th) * rad;
          const y = 224 + Math.sin(th) * rad;
          pts.push((i === 0 ? 'M' : 'L') + x.toFixed(1) + ',' + y.toFixed(1));
          const irad = (66 + wobble * 0.5) * scale;
          innerPts.push((i === 0 ? 'M' : 'L') + (486 + Math.cos(th) * irad).toFixed(1) + ',' + (224 + Math.sin(th) * irad).toFixed(1));
        }
        cellMem.setAttribute('d', pts.join(' ') + ' Z');
        cellMem.setAttribute('opacity', opacity.toFixed(2));
        if (cellInner) {
          cellInner.setAttribute('d', innerPts.join(' ') + ' Z');
          cellInner.setAttribute('opacity', (opacity * 0.45).toFixed(2));
        }
      }
      if (cellCore) {
        cellCore.setAttribute('rx', (54 * scale + Math.sin(sec * 2) * 1.2).toFixed(1));
        cellCore.setAttribute('ry', (29 * scale + Math.sin(sec * 2) * 0.8).toFixed(1));
        cellCore.setAttribute('opacity', opacity.toFixed(2));
      }
      orgDots.forEach((d, i) => {
        const ang = d.angle + sec * (0.42 + i * 0.07) + regenState.seed;
        d.el.setAttribute('cx', (486 + Math.cos(ang) * d.rad * scale).toFixed(1));
        d.el.setAttribute('cy', (224 + Math.sin(ang) * d.rad * scale).toFixed(1));
        d.el.setAttribute('opacity', (opacity * 0.82).toFixed(2));
      });
      blebs.forEach((b) => {
        if (blebAmt > 0.02) {
          const dist = 58 + blebAmt * b.dist;
          b.el.setAttribute('cx', (486 + Math.cos(b.angle) * dist).toFixed(1));
          b.el.setAttribute('cy', (224 + Math.sin(b.angle) * dist).toFixed(1));
          b.el.setAttribute('opacity', (blebAmt * 0.9).toFixed(2));
        } else {
          b.el.setAttribute('opacity', '0');
        }
      });

      // 4. Innate Immunity orbiting leukocytes (with trailing wakes) + Active Organ Scan Beams
      probeDots.forEach((d) => {
        const ang = d.angle + sec * (regenState.active ? 0.9 : 0.52);
        d.head.setAttribute('cx', (486 + Math.cos(ang) * 126).toFixed(1));
        d.head.setAttribute('cy', (224 + Math.sin(ang) * 126).toFixed(1));
        d.trails.forEach((tr) => {
          const ta = ang - tr.lag;
          tr.el.setAttribute('cx', (486 + Math.cos(ta) * 126).toFixed(1));
          tr.el.setAttribute('cy', (224 + Math.sin(ta) * 126).toFixed(1));
        });
      });
      scanBeams.forEach((sb, i) => {
        const ping = Math.max(immuneVolley, Math.pow(Math.max(0, Math.sin((sec * 1.4 + sb.phase * Math.PI * 2))), 6));
        sb.ln.setAttribute('opacity', (0.16 + ping * 0.72).toFixed(2));
        sb.dot.setAttribute('opacity', (0.18 + ping * 0.82).toFixed(2));
        sb.dot.setAttribute('r', (2.6 + ping * 2.4).toFixed(1));
        if (organEls[i]) organEls[i].classList.toggle('firing', ping > 0.55);
      });

      // 5. Luminous Action-Potential Comets along Allure 3 Axons + Synaptic Dock Ripples
      let synBoost = immuneVolley;
      nerveComets.forEach((nc, idx) => {
        const len = nc.path.getTotalLength();
        const headP = (sec * (0.34 + immuneVolley * 0.25) + nc.phase) % 1;
        nc.nodes.forEach((node, k) => {
          const p = (headP - k * 0.036 + 1) % 1;
          const pt = nc.path.getPointAtLength(p * len);
          node.setAttribute('cx', pt.x.toFixed(1));
          node.setAttribute('cy', pt.y.toFixed(1));
        });
        // Ripple synaptic dock when comet arrives near end (headP > 0.86 or < 0.14)
        const dock = headP > 0.86 ? (headP - 0.86) / 0.14 : (headP < 0.16 ? 1 - headP / 0.16 : 0);
        if (dock > synBoost) synBoost = dock;
        const sr = synRings[idx];
        if (sr) {
          sr.setAttribute('r', (4 + dock * 11).toFixed(1));
          sr.setAttribute('opacity', (dock * 0.85).toFixed(2));
        }
      });

      // 6. Live Bayesian Brain Posterior + Fossil Flash
      renderPosterior(sec, synBoost);
      if (fossilFlash > 0) {
        fossilFlash = Math.max(0, fossilFlash - dt * 1.1);
        if (fossilFlashRect) fossilFlashRect.setAttribute('opacity', (fossilFlash * 0.45).toFixed(2));
      }

      // 7. One-Way Human Spec Revision ambient comet + triggered Evolution surge
      if (revPath) {
        const rlen = revPath.getTotalLength();
        const baseP = (sec * 0.14) % 1;
        revNodes.forEach((n, k) => {
          const p = (baseP - k * 0.02 + 1) % 1;
          const pt = revPath.getPointAtLength(p * rlen);
          n.setAttribute('cx', pt.x.toFixed(1));
          n.setAttribute('cy', pt.y.toFixed(1));
        });

        if (evolveState.active) {
          evolveState.t += dt;
          const ep = Math.min(1, evolveState.t / 1.45);
          evoNodes.forEach((n, k) => {
            const p = Math.max(0, ep - k * 0.025);
            const pt = revPath.getPointAtLength(p * rlen);
            n.setAttribute('cx', pt.x.toFixed(1));
            n.setAttribute('cy', pt.y.toFixed(1));
            n.setAttribute('opacity', (ep < 1 ? (1 - k * 0.22) : 0).toFixed(2));
          });
          if (ep >= 1 && !evolveState.upgraded) {
            evolveState.upgraded = true;
            specRev += 1;
            giLevel = Math.max(0.08, giLevel * 0.68);
            dnaUpgradeWave = 0;
            if (dnaPinEl) dnaPinEl.textContent = 'pinned SHA · rev +' + specRev;
            if (statusEl) statusEl.textContent = 'DNA Evolved (rev +' + specRev + '): spec gap g_i dropped to ' + giLevel.toFixed(2) + ' — triggering clean-room cell regeneration!';
            setTimeout(() => { if (!regenState.active) triggerRegen(); }, 450);
          }
          if (evolveState.t > 1.7) {
            evolveState.active = false;
            evoNodes.forEach((n) => n.setAttribute('opacity', '0'));
          }
        }
      }

      // 8. Reactive Elastic Weismann Fence + Shatter Physics on Reverse Patch
      let fenceBow = 0;
      if (bounceState.active) {
        bounceState.t += dt;
        const bt = bounceState.t;
        if (bt < 0.42) {
          // Projectile racing left from cell toward fence
          const k = bt / 0.42;
          const ease = k * k;
          if (bounceOrb) {
            bounceOrb.setAttribute('cx', (406 - ease * 144).toFixed(1));
            bounceOrb.setAttribute('cy', (292 - Math.sin(k * Math.PI) * 14).toFixed(1));
            bounceOrb.setAttribute('opacity', '1');
          }
          if (bounceRing1) bounceRing1.setAttribute('opacity', '0');
          if (bounceRing2) bounceRing2.setAttribute('opacity', '0');
          if (bounceLbl) bounceLbl.setAttribute('opacity', '0');
          shardEls.forEach((s) => s.setAttribute('opacity', '0'));
        } else if (bt < 1.55) {
          // Elastic barrier impact, bow oscillation, double shockwave & 7 rebounding shards!
          const tImp = bt - 0.42;
          const k = tImp / 1.13;
          fenceBow = -18 * Math.exp(-5.5 * tImp) * Math.cos(tImp * 26);
          if (bounceOrb) bounceOrb.setAttribute('opacity', '0');
          if (bounceRing1) {
            bounceRing1.setAttribute('r', (6 + k * 34).toFixed(1));
            bounceRing1.setAttribute('opacity', Math.max(0, 1 - k * 1.15).toFixed(2));
          }
          if (bounceRing2) {
            const k2 = Math.max(0, k - 0.12);
            bounceRing2.setAttribute('r', (4 + k2 * 44).toFixed(1));
            bounceRing2.setAttribute('opacity', Math.max(0, 0.85 - k2 * 1.1).toFixed(2));
          }
          if (bounceLbl) {
            bounceLbl.setAttribute('opacity', (k < 0.78 ? 1 : Math.max(0, (1 - k) * 4.5)).toFixed(2));
          }
          shardEls.forEach((s, i) => {
            const sh = bounceState.shards[i];
            if (!sh) return;
            const sx = 262 + sh.vx * tImp;
            const sy = 292 + sh.vy * tImp + 68 * tImp * tImp;
            s.setAttribute('cx', sx.toFixed(1));
            s.setAttribute('cy', sy.toFixed(1));
            s.setAttribute('r', sh.r.toFixed(1));
            s.setAttribute('opacity', Math.max(0, 1 - k * 1.25).toFixed(2));
          });
          if (tImp < 0.06 && statusEl) {
            statusEl.textContent = 'Weismann Barrier: reverse patch from impl/ deflected cleanly (EROFS / fence.sh) — germline DNA untouched.';
          }
        } else {
          bounceState.active = false;
          if (bounceOrb) bounceOrb.setAttribute('opacity', '0');
          if (bounceRing1) bounceRing1.setAttribute('opacity', '0');
          if (bounceRing2) bounceRing2.setAttribute('opacity', '0');
          if (bounceLbl) bounceLbl.setAttribute('opacity', '0');
          shardEls.forEach((s) => s.setAttribute('opacity', '0'));
        }
      }
      if (fenceA && fenceB) {
        const bx = (250 + fenceBow).toFixed(1);
        const bx2 = (258 + fenceBow * 0.85).toFixed(1);
        fenceA.setAttribute('d', 'M 250 42 L 250 220 Q ' + bx + ' 292 250 364 L 250 396');
        fenceB.setAttribute('d', 'M 258 42 L 258 220 Q ' + bx2 + ' 292 258 364 L 258 396');
      }
    };

    const qStage = new URLSearchParams(window.location.search).get('stage');
    const qIdx = qStage ? stages.findIndex((s) => s.id === qStage) : -1;
    applyStage(qIdx);
    if (reduced) {
      drawFrame(1.4, 0);
    } else {
      let lastNow = performance.now();
      const loop = (now) => {
        const rawDt = Math.min(0.05, Math.max(0, (now - lastNow) / 1000));
        lastNow = now;
        const dt = paused ? 0 : rawDt * speedMult;
        simSec += dt;
        drawFrame(simSec, dt);
        requestAnimationFrame(loop);
      };
      requestAnimationFrame(loop);
    }
  }
})();
