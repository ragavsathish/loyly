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
  const closeLb = () => { if (!lb) return; lb.classList.remove('open'); if (lbImg) lbImg.src = ''; };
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
})();
