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
