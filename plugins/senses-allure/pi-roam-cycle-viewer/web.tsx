import { Button, Stack, Text } from "@earendil-works/elanor-react";
import { defineFacet, Translations } from "@earendil-works/pi-roam/v1";
import {
  AddIcon,
  ErrorLine,
  type ThingViewProps,
  thingPage,
  useAction,
  useMessages,
} from "@earendil-works/pi-roam/v1/web";
import { CycleBoardKind, CycleBoardView } from "./contract.ts";
import { messages } from "./messages.ts";

interface PhaseRow {
  phase: string;
  actor: string;
  status: string;
  summary: string;
}

interface RoleRow {
  role: string;
  model: string;
  lines: number;
  toolCalls: number;
  inputTokens: number;
  cacheReadTokens: number;
  outputTokens: number;
  topTools: string[];
}

interface CycleSnapshot {
  ok?: boolean;
  cycle?: string;
  phases?: PhaseRow[];
  roles?: RoleRow[];
  scores?: { passed: number; total: number };
  panelOutcome?: string;
  codeHealth?: { passed: boolean; files: number; min: number } | null;
}

function parseSnapshot(raw: string): CycleSnapshot {
  try {
    return JSON.parse(raw || "{}") as CycleSnapshot;
  } catch {
    return {};
  }
}

export default defineFacet((_host, self) => {
  thingPage(self, CycleBoardKind, {
    title: messages.message("kindTitle"),
    icon: AddIcon,
    views: [
      {
        id: CycleBoardView,
        title: messages.message("view"),
        area: "main",
        component: CycleBoardScreen,
        read: ["cycleDir", "allureUrl", "snapshotJson"],
      },
    ],
  });
  self.contribute(Translations, messages.translations);
});

function CycleBoardScreen({
  held,
}: ThingViewProps<typeof CycleBoardKind, ["cycleDir", "allureUrl", "snapshotJson"]>) {
  const { allureUrl, snapshotJson } = held.data;
  const configure = held.can.configure;
  const action = useAction(held);
  const { t } = useMessages(messages);
  const snap = parseSnapshot(snapshotJson);

  return (
    <Stack gap="small">
      <Text data-loyly-cycle-header>
        {snap.ok
          ? `Löyly Cycle ${snap.cycle} · Spec ${snap.scores?.passed ?? 0}/${snap.scores?.total ?? 0} · Panel ${snap.panelOutcome ?? "—"}`
          : t("emptyState")}
      </Text>
      {configure !== undefined && (
        <Button pending={action.pending} onClick={() => action.run((ctx) => configure.refresh(ctx))}>
          {t("refresh")}
        </Button>
      )}
      {allureUrl && (
        <a href={allureUrl} target="_blank" rel="noopener noreferrer">
          {t("openAllure")} ↗
        </a>
      )}
      {(snap.phases || []).map((p) => (
        <Text key={`${p.phase}-${p.actor}`}>
          [{p.status}] {p.phase} ({p.actor}) — {p.summary}
        </Text>
      ))}
      {(snap.roles || []).map((r) => (
        <Text key={r.role}>
          {r.role} · {r.model} · {r.lines} steps · {r.toolCalls} tools · out {r.outputTokens} tok
        </Text>
      ))}
      <ErrorLine text={action.error} />
    </Stack>
  );
}
