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
