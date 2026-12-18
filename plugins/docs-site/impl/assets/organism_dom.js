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
