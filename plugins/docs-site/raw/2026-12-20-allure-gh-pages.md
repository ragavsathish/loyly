# Raw Addendum — Bundling Allure 3 Confidence & Gaps Report on GitHub Pages

Recorded: 2026-12-20
Scope: `plugins/docs-site` (`feat/gh-pages-spec`, `gh-pages`)
Status: Frozen immutable raw addendum (hashed in `plugins/docs-site/raw/SHA256SUMS`)

## Verbatim Operator Directives

1. > "Will allure be visible in gh pages"
2. > "Yes"
3. > "Like playwright trace dev , use mermaid live redirection in case of Marmaid files same for swagger for open json - where possible use status site render redirection to get the details in case of yaml or mmd"
4. > "Did we spec all of this"
5. > "Yes"

## Site Requirements Derived From These Directives (`@docs-site-016`)

1. The documentation site generator accepts an optional `--allure-dir <dir>` input pointing to a rendered multi-cycle Allure 3 report bundle.
2. When `--allure-dir` is supplied, the generator copies the static Allure 3 web artifacts (`index.html`, `awesome/`, `dashboard/`, `loylyGaps/`, `loylyReceipt/`, `artifacts/`, `quality-gate.json`, `test-results.json`, `artifacts.json` — excluding internal `agent/` scratch files) into `<out>/allure/` with zero host-path leaks.
3. When `<out>/allure/` is bundled, `cycles.html` renders a token-styled launch bar exposing four direct relative links (`allure/index.html`, `allure/awesome/index.html`, `allure/dashboard/index.html`, `allure/loylyGaps/index.html`), and every link resolves to a present file in `<out>` (zero broken links).
4. When `--allure-dir` is omitted, `cycles.html` omits the launch bar so standalone builds remain 100% self-contained with zero broken links.
