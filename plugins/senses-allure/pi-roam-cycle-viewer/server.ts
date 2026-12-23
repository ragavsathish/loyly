import { defineFacet, string } from "@earendil-works/pi-roam/v1";
import { thingServer } from "@earendil-works/pi-roam/v1/server";
import { CycleBoardKind } from "./contract.ts";
import { cycleViewerPlugin } from "./plugin.ts";
import { readCycleSnapshot } from "./reader.mjs";

const CycleDir = cycleViewerPlugin.thingValue(CycleBoardKind, "cycleDir", {
  version: 1,
  schema: string(),
  empty: "",
});
const AllureUrl = cycleViewerPlugin.thingValue(CycleBoardKind, "allureUrl", {
  version: 1,
  schema: string(),
  empty: "",
});
const SnapshotJson = cycleViewerPlugin.thingValue(CycleBoardKind, "snapshotJson", {
  version: 1,
  schema: string(),
  empty: "{}",
});

export default defineFacet((host) => {
  thingServer(host, CycleBoardKind, {
    values: [CycleDir, AllureUrl, SnapshotJson],
    implement: ({ thing, self }) => {
      const cycleDir = CycleDir.at(self, thing);
      const allureUrl = AllureUrl.at(self, thing);
      const snapshotJson = SnapshotJson.at(self, thing);
      return {
        cycleDir: () => cycleDir.value,
        allureUrl: () => allureUrl.value,
        snapshotJson: () => snapshotJson.value,
        refresh: async (ctx) => {
          const snap = readCycleSnapshot(cycleDir.value);
          await snapshotJson.set(JSON.stringify(snap), ctx);
        },
        configure: async (args, ctx) => {
          await cycleDir.set(args.cycleDir, ctx);
          await allureUrl.set(args.allureUrl, ctx);
          const snap = readCycleSnapshot(args.cycleDir);
          await snapshotJson.set(JSON.stringify(snap), ctx);
        },
      };
    },
  });
});
