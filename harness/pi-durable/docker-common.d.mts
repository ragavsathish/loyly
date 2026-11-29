import type { Context } from '@earendil-works/chord/context';
import type {
  FindOperations,
  GrepToolDetails,
  GrepToolInput,
  LsOperations,
} from '@earendil-works/pi-coding-agent';
import type { ExecutionEnv } from '@earendil-works/pi-durable/env';

export function inspectGuestManifest(manifestDir?: string): {
  ociImage?: string;
  hasOciImage: boolean;
  hasGondolinAssets: boolean;
};

export function readManifestOciImage(manifestDir?: string): string | undefined;

export function resolveGuestUser(explicit?: string): string;

export function isRootUser(user: string): boolean;

export function safeContainerTag(raw: string, maxLen: number, fallback: string): string;

export function parseDockerResources(opts: {
  prefix: string;
  memory?: string | undefined;
  cpus?: string | undefined;
  pidsLimit?: string | undefined;
  defaultMemory: string;
  defaultCpus: number;
}): { memory: string; cpus: string; pidsLimit: string };

export function parseMemoryBytes(spec: string): number;

export function parseDockerCapAdd(raw?: string): string[];

export function dockerHardeningArgs(opts: {
  containerName: string;
  network: string;
  memory: string;
  cpus: string;
  pidsLimit: string;
  user: string;
  interactive?: boolean;
  workdir?: string;
  capDrop?: string;
  capAdd?: string[];
  readOnlyRoot?: boolean;
}): string[];

export function must<T>(
  result: { ok: true; value: T } | { ok: false; error: { message?: string } },
  fallbackMsg?: string,
): T;

export function matchesToolGlob(relativePath: string, pattern: string): boolean;

export function listRemoteFiles(
  env: ExecutionEnv,
  root: string,
  context: Context,
  exclude?: string[],
): Promise<string[]>;

export function createRemoteLsOps(
  env: ExecutionEnv,
  context: Context,
  resolvePath?: (p: string) => string,
): LsOperations;

export function createRemoteFindOps(
  env: ExecutionEnv,
  context: Context,
  resolvePath?: (p: string) => string,
  exclude?: string[],
): FindOperations;

export function executeRemoteGrep(
  env: ExecutionEnv,
  root: string,
  params: GrepToolInput,
  context: Context,
  exclude?: string[],
): Promise<{
  content: Array<{ type: 'text'; text: string }>;
  details: GrepToolDetails | undefined;
}>;
