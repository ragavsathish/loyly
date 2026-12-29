#!/usr/bin/env bash
set -euo pipefail
DIR="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$DIR/../.." && pwd)"
cd "$DIR"
bb -e '
(require (quote [loyly.code-health :as ch]))
(let [ok (ch/evaluate-code-health {:cycle "02" :min-score 9.5
                                   :files [{"path" "impl/a.clj" "score" 10.0} {"path" "impl/b.clj" "score" 9.5}]})
      fail (ch/evaluate-code-health {:cycle "02" :min-score 9.5
                                     :files [{"path" "impl/a.clj" "score" 10.0} {"path" "impl/bad.clj" "score" 7.8}]})]
  (ch/validate-code-health-receipt ok)
  (ch/validate-code-health-receipt fail)
  (assert (true? (get ok "passed")))
  (assert (false? (get fail "passed")))
  (assert (= ["impl/bad.clj"] (mapv #(get % "path") (get fail "below_floor"))))
  (let [tampered (try (ch/validate-code-health-receipt (assoc fail "passed" true)) false (catch Exception _ true))]
    (assert tampered "tampered passed flag must throw")))
(println "  ok    @cycle-029 (receipt)")
'
TOOL_FILE="$DIR/codescene-tool.ts"
if [[ ! -f "$TOOL_FILE" ]]; then
  TOOL_FILE="$REPO/harness/pi-durable/codescene-tool.ts"
fi
node --input-type=module -e "
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
const mod = await import(pathToFileURL('$TOOL_FILE').href);
const root = fs.mkdtempSync(path.join(os.tmpdir(), 'loyly-ch-'));
try {
  fs.mkdirSync(path.join(root, 'impl'), { recursive: true });
  fs.writeFileSync(path.join(root, 'impl', 'app.clj'), '(ns app)\n');
  const okPath = mod.resolveRoomFile({ workspace: '/workspace', roomRoot: root, filePath: '/workspace/impl/app.clj' });
  if (!okPath.endsWith('/impl/app.clj')) throw new Error('expected resolved path');
  let escaped = false;
  try { mod.resolveRoomFile({ workspace: '/workspace', roomRoot: root, filePath: '../etc/passwd' }); } catch { escaped = true; }
  let missing = false;
  try { mod.resolveRoomFile({ workspace: '/workspace', roomRoot: root, filePath: '/workspace/impl/nope.clj' }); } catch { missing = true; }
  if (!escaped || !missing) throw new Error('fencing check failed');
  console.log('  ok    @cycle-029 (room fencing)');
} finally {
  fs.rmSync(root, { recursive: true, force: true });
}
"
echo "codescene-health plugin OK (1/1)"
