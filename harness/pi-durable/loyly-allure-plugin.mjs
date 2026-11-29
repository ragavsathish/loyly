// Custom Allure 3 Plugin (@allurereport/plugin-api) that binds Löyly cycle
// receipts (OCI image, OCI 1.1 provenance & infra-state referrers, filed
// scores.json, score-input.json, and blind review) into the Allure report.
import { createHash } from "node:crypto";
import { existsSync, readFileSync } from "node:fs";
import path from "node:path";

const sha256Bytes = (buf) => createHash("sha256").update(buf).digest("hex");

const readJsonWithDigest = (filePath) => {
  if (!filePath || !existsSync(filePath)) return null;
  try {
    const raw = readFileSync(filePath);
    return {
      path: path.resolve(filePath),
      sha256: sha256Bytes(raw),
      size_bytes: raw.length,
      data: JSON.parse(raw.toString("utf8")),
    };
  } catch {
    return null;
  }
};

const pickFirstExisting = (candidates) => candidates.find((p) => p && existsSync(p)) ?? null;

const readOciLayoutSummary = (layoutDir) => {
  if (!layoutDir) return null;
  const idx = readJsonWithDigest(path.join(layoutDir, "index.json"));
  if (!idx) return null;
  const manifests = Array.isArray(idx.data?.manifests) ? idx.data.manifests : [];
  return {
    layout_dir: path.resolve(layoutDir),
    index_sha256: idx.sha256,
    manifests: manifests.map((m) => ({
      digest: m.digest ?? null,
      mediaType: m.mediaType ?? null,
      artifactType: m.artifactType ?? null,
      size: m.size ?? null,
      annotations: m.annotations ?? {},
    })),
  };
};

const collectReceipt = (options = {}) => {
  const receiptDir = options.receiptDir || process.env.LOYLY_RECEIPT_DIR || "";
  const ociFile = pickFirstExisting([
    options.ociReceipt,
    process.env.LOYLY_OCI_RECEIPT,
    receiptDir ? path.join(receiptDir, "oci.json") : null,
  ]);
  const scoresFile = pickFirstExisting([
    options.scoresFile,
    process.env.LOYLY_SCORES_FILE,
    receiptDir ? path.join(receiptDir, "scores.json") : null,
  ]);
  const scoreInputFile = pickFirstExisting([
    receiptDir ? path.join(receiptDir, "score-input.json") : null,
  ]);
  const blindReviewFile = pickFirstExisting([
    receiptDir ? path.join(receiptDir, "blind-agent-review.json") : null,
    receiptDir ? path.join(receiptDir, "blind-review.json") : null,
  ]);

  const oci = readJsonWithDigest(ociFile);
  const scores = readJsonWithDigest(scoresFile);
  const scoreInput = readJsonWithDigest(scoreInputFile);
  const blindReview = readJsonWithDigest(blindReviewFile);
  const provenanceLayout = readOciLayoutSummary(
    options.provenanceLayout || process.env.LOYLY_PROVENANCE_LAYOUT || "",
  );
  const infraStateLayout = readOciLayoutSummary(
    options.infraStateLayout || process.env.LOYLY_INFRA_STATE_LAYOUT || "",
  );

  const bound = Boolean(oci || scores || scoreInput || blindReview || provenanceLayout || infraStateLayout);

  return {
    schema: "loyly.allure-receipt-plugin.v1",
    receipt_bound: bound,
    source_commit: oci?.data?.source_commit ?? scoreInput?.data?.source_commit ?? null,
    cycle: oci?.data?.cycle ?? scores?.data?.cycle ?? null,
    slice: oci?.data?.slice ?? null,
    candidate_sha256: oci?.data?.candidate_sha256 ?? scoreInput?.data?.candidate_sha256 ?? null,
    checklist_sha256: oci?.data?.checklist_sha256 ?? scoreInput?.data?.checklist_sha256 ?? null,
    scores_sha256: scores?.sha256 ?? oci?.data?.scores_sha256 ?? null,
    score: oci?.data?.score ?? null,
    panel_outcome: oci?.data?.panel_outcome ?? null,
    oci: oci
      ? {
          sha256: oci.sha256,
          image: oci.data?.image ?? null,
          image_id: oci.data?.image_id ?? null,
          image_digest: oci.data?.image_digest ?? null,
          pushed: Boolean(oci.data?.pushed),
          provenance_manifest_digest: oci.data?.provenance_manifest_digest ?? null,
          pi_audit_sqlite_sha256: oci.data?.pi_audit_sqlite_sha256 ?? null,
          infra_state_manifest_digest: oci.data?.infra_state_manifest_digest ?? null,
          infra_state_sha256: oci.data?.infra_state_sha256 ?? null,
        }
      : null,
    blind_review: blindReview
      ? {
          sha256: blindReview.sha256,
          verdict: blindReview.data?.verdict ?? null,
          reviewer: blindReview.data?.reviewer ?? null,
        }
      : null,
    referrers: {
      provenance: provenanceLayout,
      infra_state: infraStateLayout,
    },
    files: {
      score_input_sha256: scoreInput?.sha256 ?? null,
      scores_sha256: scores?.sha256 ?? null,
      oci_receipt_sha256: oci?.sha256 ?? null,
      blind_review_sha256: blindReview?.sha256 ?? null,
    },
  };
};

const summarizeTests = async (store) => {
  const results = await store.allTestResults();
  const stats = { total: results.length };
  let duration = 0;
  for (const tr of results) {
    const st = tr.status || "unknown";
    stats[st] = (stats[st] || 0) + 1;
    duration += Number(tr.duration || 0);
  }
  const status =
    (stats.failed || 0) > 0
      ? "failed"
      : (stats.broken || 0) > 0
        ? "broken"
        : (stats.passed || 0) > 0
          ? "passed"
          : "skipped";
  return { stats, status, duration };
};

export default class LoylyReceiptPlugin {
  constructor(options = {}) {
    this.options = options;
    this.receipt = null;
  }

  async done(context, store) {
    const receipt = collectReceipt(this.options);
    const { stats, status, duration } = await summarizeTests(store);
    this.receipt = {
      ...receipt,
      report_uuid: context.reportUuid,
      report_name: context.reportName,
      allure_version: context.allureVersion,
      stats,
      status,
      duration,
    };
    await context.reportFiles.addFile(
      "loyly-receipt.json",
      Buffer.from(`${JSON.stringify(this.receipt, null, 2)}\n`, "utf8"),
    );
  }

  async info(_context, store) {
    const { stats, status, duration } = await summarizeTests(store);
    const receipt = this.receipt ?? collectReceipt(this.options);
    const checks = [];
    if (receipt.candidate_sha256) {
      checks.push({ id: "loyly.candidate", name: `Candidate ${receipt.candidate_sha256.slice(0, 12)}`, status: "passed" });
    }
    if (receipt.scores_sha256) {
      checks.push({ id: "loyly.scores", name: `Scores ${receipt.scores_sha256.slice(0, 12)}`, status: "passed" });
    }
    if (receipt.oci?.provenance_manifest_digest || receipt.referrers?.provenance) {
      checks.push({ id: "loyly.provenance", name: "OCI 1.1 provenance referrer bound", status: "passed" });
    }
    if (receipt.oci?.infra_state_manifest_digest || receipt.referrers?.infra_state) {
      checks.push({ id: "loyly.infra-state", name: "OCI 1.1 infra-state referrer bound", status: "passed" });
    }
    return {
      name: this.options.name || "Löyly cycle receipt",
      stats,
      status,
      duration,
      checks,
      meta: receipt,
    };
  }
}
