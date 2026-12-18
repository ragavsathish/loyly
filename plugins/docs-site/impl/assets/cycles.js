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
