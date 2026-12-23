import { editor, method, string, viewer } from "@earendil-works/pi-roam/v1";
import { messages } from "./messages.ts";
import { cycleViewerPlugin } from "./plugin.ts";

/** Primary pane view for a Löyly pi-durable cycle board. */
export const CycleBoardView = cycleViewerPlugin.view("cycle-board");

/** Read-only multiplayer board inspecting a Löyly pi-durable cycle directory. */
export const CycleBoardKind = cycleViewerPlugin.thing("cycle-board", {
  version: 1,
  make: { atLeast: editor },
  state: {
    cycleDir: string(),
    allureUrl: string(),
    snapshotJson: string(),
  },
  methods: {
    /** Re-read cycle-audit.sqlite, cycle-transcripts.sqlite, pi-durable SQLite, and receipts. */
    refresh: method(),
    /** Bind this board to a cycle scratch directory and optional Allure 3 URL. */
    configure: method({ cycleDir: string(), allureUrl: string() }),
  },
  ticks: {
    read: {
      label: messages.message("tickRead"),
      gives: ["cycleDir", "allureUrl", "snapshotJson"],
      atLeast: viewer,
    },
    configure: {
      label: messages.message("tickConfigure"),
      gives: ["read", "refresh", "configure"],
      atLeast: editor,
    },
  },
});
