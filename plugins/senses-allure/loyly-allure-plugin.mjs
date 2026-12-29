import { createHash } from 'node:crypto';
import { existsSync, readFileSync } from 'node:fs';
import * as path from 'node:path';

const nonEmpty = (v) => typeof v === 'string' && v.length > 0;
const sha256Bytes = (buf) => createHash('sha256').update(buf).digest('hex');

function readJsonWithDigest(filePath) {
  if (!nonEmpty(filePath) || !existsSync(filePath)) return null;
  try {
    const raw = readFileSync(filePath);
    return { path: path.resolve(filePath), sha256: sha256Bytes(raw), size_bytes: raw.length, data: JSON.parse(raw.toString('utf8')) };
  } catch {
    return null;
  }
}

export class LoylyAllurePlugin {
  constructor(options = {}) {
    this.options = options || {};
    this.receipt = null;
    this.stats = null;
  }

  async done(context, store) {
    this.stats = await store.testsStatistic();
    const dir = this.options.receiptDir || process.env.LOYLY_RECEIPT_DIR || '';
    const pick = (name) => (nonEmpty(dir) ? readJsonWithDigest(path.join(dir, name)) : null);
    this.receipt = {
      schema: 'loyly.allure-receipt.v1',
      reportName: context.reportName,
      stats: this.stats,
      scores: pick('scores.json'),
      oci: pick('oci.json'),
      codeHealth: pick('code-health.json'),
      panel: pick('panel-assessment.json'),
    };
    return context.reportFiles.addFile('loyly-receipt.json', Buffer.from(`${JSON.stringify(this.receipt, null, 2)}\n`, 'utf8'));
  }

  async info(_context, store) {
    const stats = this.stats || (await store.testsStatistic());
    return { name: this.options.name || 'Löyly cycle receipt', href: 'loyly-receipt.json', stats, status: 'passed', duration: 0 };
  }
}

export default LoylyAllurePlugin;
