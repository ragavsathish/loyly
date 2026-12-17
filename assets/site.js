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
})();
