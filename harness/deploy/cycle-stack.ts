// Pulumi Automation API stack for Löyly:
//   - `build-oci`: BuildKit OCI image build/export/push via @pulumi/docker-build
//   - `deploy`:    Hardened Docker-Compose-as-Code multi-service stack via @pulumi/docker
//
// Uses a local `file://` Pulumi backend (zero Pulumi Cloud account required).
import { existsSync, mkdirSync, readFileSync } from 'node:fs';
import { homedir } from 'node:os';
import path from 'node:path';
import { parseArgs } from 'node:util';
import * as docker from '@pulumi/docker';
import * as dockerbuild from '@pulumi/docker-build';
import * as pulumi from '@pulumi/pulumi';
import { LocalWorkspace } from '@pulumi/pulumi/automation/index.js';

export interface BuildOciSpec {
  stack?: string;
  state_dir: string;
  context_dir: string;
  dockerfile?: string;
  image: string;
  push?: boolean;
  tar_out?: string;
  platforms?: string[];
  labels?: Record<string, string>;
}

export interface SidecarSpec {
  name: string;
  image: string;
  user?: string;
  command?: string[];
  env?: Record<string, string>;
  memory_mb?: number;
  cpus?: string;
  aliases?: string[];
}

export interface DeployStackSpec {
  stack: string;
  state_dir: string;
  cycle?: string;
  image: string;
  user?: string;
  port?: number;
  publish_port?: number;
  network?: 'none' | 'internal' | 'bridge';
  memory_mb?: number;
  cpus?: string;
  persist_volume?: boolean;
  env?: Record<string, string>;
  labels?: Record<string, string>;
  sidecars?: SidecarSpec[];
  export_state_out?: string;
}

function isRootUser(user?: string): boolean {
  const u = (user ?? '').trim();
  return !u || u === 'root' || u === '0' || u.startsWith('0:');
}

export function assertDeployPolicy(spec: DeployStackSpec): void {
  if (!spec.stack || !/^[a-z0-9][a-z0-9._-]{0,48}$/i.test(spec.stack)) {
    throw new Error(`invalid deploy stack name: ${spec.stack ?? ''}`);
  }
  if (!spec.image?.trim()) {
    throw new Error('deploy stack requires a pinned/sealed cycle image');
  }
  const runUser = spec.user ?? 'node';
  if (isRootUser(runUser)) {
    throw new Error(`policy violation: primary container user must be non-root (got ${runUser})`);
  }
  if (spec.memory_mb !== undefined && (!Number.isInteger(spec.memory_mb) || spec.memory_mb < 32)) {
    throw new Error(`policy violation: memory_mb must be an integer >= 32 (got ${spec.memory_mb})`);
  }
  if (spec.publish_port !== undefined && (!Number.isInteger(spec.publish_port) || spec.publish_port < 1 || spec.publish_port > 65535)) {
    throw new Error(`policy violation: publish_port must be 1..65535 (got ${spec.publish_port})`);
  }
  for (const sc of spec.sidecars ?? []) {
    if (!sc.name || !/^[a-z0-9][a-z0-9-]{0,32}$/.test(sc.name)) {
      throw new Error(`policy violation: invalid sidecar name ${sc.name ?? ''}`);
    }
    if (!sc.image?.trim()) {
      throw new Error(`policy violation: sidecar '${sc.name}' requires an explicit image`);
    }
    if (sc.user !== undefined && isRootUser(sc.user)) {
      throw new Error(`policy violation: sidecar '${sc.name}' user must be non-root`);
    }
  }
}

function pulumiEnv(stateDir: string): Record<string, string> {
  const absState = path.resolve(stateDir);
  mkdirSync(absState, { recursive: true });
  const pulumiBin = path.join(homedir(), '.pulumi', 'bin');
  const currentPath = process.env.PATH ?? '';
  const nextPath =
    existsSync(pulumiBin) && !currentPath.split(':').includes(pulumiBin)
      ? `${pulumiBin}:${currentPath}`
      : currentPath;
  process.env.PATH = nextPath;
  return {
    PATH: nextPath,
    PULUMI_BACKEND_URL: `file://${absState}`,
    PULUMI_CONFIG_PASSPHRASE: process.env.PULUMI_CONFIG_PASSPHRASE ?? '',
    PULUMI_SKIP_UPDATE_CHECK: 'true',
  };
}

function envRecordToList(env?: Record<string, string>): string[] {
  return Object.entries(env ?? {})
    .sort(([a], [b]) => a.localeCompare(b))
    .map(([k, v]) => `${k}=${v}`);
}

function labelsRecordToList(labels: Record<string, string>): Array<{ label: string; value: string }> {
  return Object.entries(labels)
    .sort(([a], [b]) => a.localeCompare(b))
    .map(([label, value]) => ({ label, value }));
}

function createBuildOciProgram(spec: BuildOciSpec) {
  return async () => {
    const contextDir = path.resolve(spec.context_dir);
    const dockerfile = spec.dockerfile ? path.resolve(spec.dockerfile) : path.join(contextDir, 'Dockerfile');
    if (!existsSync(dockerfile)) throw new Error(`Dockerfile not found: ${dockerfile}`);

    const exportsList: dockerbuild.types.input.ExportArgs[] = spec.tar_out && !spec.push
      ? [{ docker: { dest: path.resolve(spec.tar_out), tar: true } }]
      : [{ docker: {} }];

    const img = new dockerbuild.Image('loyly-cycle-image', {
      context: { location: contextDir },
      dockerfile: { location: dockerfile },
      tags: [spec.image],
      push: Boolean(spec.push),
      exports: exportsList,
      ...(spec.platforms?.length ? { platforms: spec.platforms as dockerbuild.Platform[] } : {}),
      ...(spec.labels ? { labels: spec.labels } : {}),
    });

    return {
      image: spec.image,
      digest: img.digest,
      ref: img.ref,
      contextHash: img.contextHash,
    };
  };
}

function createDeployProgram(spec: DeployStackSpec) {
  assertDeployPolicy(spec);
  return async () => {
    const prefix = `loyly-${spec.stack}`;
    const appPort = spec.port ?? 8901;
    const runUser = spec.user ?? 'node';
    const memoryMb = spec.memory_mb ?? 512;
    const cpus = spec.cpus ?? '1';
    const useInternalNet = spec.network !== 'none';

    const internalNet = useInternalNet
      ? new docker.Network(`${prefix}-net`, {
          name: `${prefix}-internal`,
          internal: spec.network !== 'bridge' && spec.publish_port === undefined,
        })
      : undefined;

    const dataVol = spec.persist_volume
      ? new docker.Volume(`${prefix}-data`, { name: `${prefix}-data` })
      : undefined;

    const sidecarResources: pulumi.Resource[] = [];
    const sidecarIds: Record<string, pulumi.Output<string>> = {};
    for (const sc of spec.sidecars ?? []) {
      const c = new docker.Container(`${prefix}-${sc.name}`, {
        name: `${prefix}-${sc.name}`,
        image: sc.image,
        ...(sc.user ? { user: sc.user } : {}),
        ...(sc.command ? { command: sc.command } : {}),
        init: true,
        memory: sc.memory_mb ?? 256,
        cpus: sc.cpus ?? '0.5',
        capabilities: { drops: ['ALL'] },
        securityOpts: ['no-new-privileges:true'],
        envs: envRecordToList(sc.env),
        ...(internalNet
          ? {
              networksAdvanced: [
                { name: internalNet.name, aliases: sc.aliases ?? [sc.name] },
              ],
            }
          : { networkMode: 'none' }),
        labels: labelsRecordToList({
          'io.loyly.stack': spec.stack,
          'io.loyly.role': 'sidecar',
          'io.loyly.managed-by': 'pulumi',
        }),
      });
      sidecarResources.push(c);
      sidecarIds[sc.name] = c.id;
    }

    const appEnv: Record<string, string> = {
      ...(dataVol
        ? { LOYLY_DATA_FILE: '/data/loyly-data.json', LOYLY_DATA: '/data/loyly-data.json' }
        : {}),
      ...(spec.env ?? {}),
    };

    const appLabels: Record<string, string> = {
      'io.loyly.stack': spec.stack,
      'io.loyly.role': 'app',
      'io.loyly.managed-by': 'pulumi',
      ...(spec.cycle ? { 'io.loyly.cycle': spec.cycle } : {}),
      ...(spec.labels ?? {}),
    };

    const app = new docker.Container(
      `${prefix}-app`,
      {
        name: `${prefix}-app`,
        image: spec.image,
        user: runUser,
        init: true,
        memory: memoryMb,
        cpus,
        capabilities: { drops: ['ALL'] },
        securityOpts: ['no-new-privileges:true'],
        envs: envRecordToList(appEnv),
        labels: labelsRecordToList(appLabels),
        ...(dataVol ? { volumes: [{ volumeName: dataVol.name, containerPath: '/data' }] } : {}),
        ...(spec.publish_port !== undefined
          ? { ports: [{ internal: appPort, external: spec.publish_port, ip: '127.0.0.1' }] }
          : {}),
        ...(internalNet
          ? { networksAdvanced: [{ name: internalNet.name, aliases: ['app'] }] }
          : { networkMode: 'none' }),
      },
      { dependsOn: sidecarResources },
    );

    return {
      stack: spec.stack,
      containerName: app.name,
      containerId: app.id,
      networkName: internalNet ? internalNet.name : 'none',
      volumeName: dataVol ? dataVol.name : null,
      endpoint: spec.publish_port !== undefined ? `http://127.0.0.1:${spec.publish_port}` : null,
      sidecars: sidecarIds,
    };
  };
}

async function runAction(opts: {
  projectName: string;
  stackName: string;
  stateDir: string;
  action: 'preview' | 'up' | 'destroy' | 'outputs';
  program: () => Promise<Record<string, unknown>>;
  exportStateOut?: string;
}) {
  const stack = await LocalWorkspace.createOrSelectStack(
    {
      projectName: opts.projectName,
      stackName: opts.stackName,
      program: opts.program,
    },
    {
      envVars: pulumiEnv(opts.stateDir),
    },
  );

  switch (opts.action) {
    case 'preview': {
      const res = await stack.preview({ onOutput: (s) => process.stderr.write(s) });
      return { action: 'preview', stack: opts.stackName, changeSummary: res.changeSummary };
    }
    case 'up': {
      const res = await stack.up({ onOutput: (s) => process.stderr.write(s) });
      const outputs = Object.fromEntries(
        Object.entries(res.outputs).map(([k, v]) => [k, v.value]),
      );
      let exportedStateFile: string | undefined;
      if (opts.exportStateOut) {
        const dest = path.resolve(opts.exportStateOut);
        mkdirSync(path.dirname(dest), { recursive: true });
        const exported = await stack.exportStack();
        const { writeFileSync } = await import('node:fs');
        writeFileSync(dest, `${JSON.stringify(exported, null, 2)}\n`, 'utf8');
        exportedStateFile = dest;
      }
      return {
        action: 'up',
        stack: opts.stackName,
        result: res.summary.result,
        resourceChanges: res.summary.resourceChanges ?? {},
        outputs,
        ...(exportedStateFile ? { stateFile: exportedStateFile } : {}),
      };
    }
    case 'destroy': {
      const res = await stack.destroy({ onOutput: (s) => process.stderr.write(s) });
      return {
        action: 'destroy',
        stack: opts.stackName,
        result: res.summary.result,
        resourceChanges: res.summary.resourceChanges ?? {},
      };
    }
    case 'outputs': {
      const raw = await stack.outputs();
      return {
        action: 'outputs',
        stack: opts.stackName,
        outputs: Object.fromEntries(Object.entries(raw).map(([k, v]) => [k, v.value])),
      };
    }
  }
}

async function main() {
  const { values } = parseArgs({
    args: process.argv.slice(2),
    options: {
      mode: { type: 'string' },
      action: { type: 'string', default: 'up' },
      spec: { type: 'string' },
      'check-policy': { type: 'boolean', default: false },
    },
    strict: true,
  });

  const mode = values.mode;
  const specPath = values.spec;
  const action = values.action as 'preview' | 'up' | 'destroy' | 'outputs';
  if (!mode || !specPath || !existsSync(specPath)) {
    throw new Error(
      'usage: cycle-stack.ts --mode build-oci|deploy --action preview|up|destroy|outputs --spec <spec.json> [--check-policy]',
    );
  }
  if (!['preview', 'up', 'destroy', 'outputs'].includes(action)) {
    throw new Error(`invalid action: ${action} (expected preview|up|destroy|outputs)`);
  }

  const parsed = JSON.parse(readFileSync(specPath, 'utf8')) as unknown;

  if (mode === 'deploy') {
    const spec = parsed as DeployStackSpec;
    assertDeployPolicy(spec);
    if (values['check-policy']) {
      process.stdout.write(`${JSON.stringify({ ok: true, stack: spec.stack, policy: 'passed' })}\n`);
      return;
    }
    const result = await runAction({
      projectName: 'loyly-cycle-deploy',
      stackName: spec.stack,
      stateDir: spec.state_dir,
      action,
      program: createDeployProgram(spec),
      ...(spec.export_state_out ? { exportStateOut: spec.export_state_out } : {}),
    });
    process.stdout.write(`${JSON.stringify(result)}\n`);
    return;
  }

  if (mode === 'build-oci') {
    const spec = parsed as BuildOciSpec;
    const stackName = spec.stack ?? 'cycle-oci-build';
    const result = await runAction({
      projectName: 'loyly-cycle-oci-build',
      stackName,
      stateDir: spec.state_dir,
      action,
      program: createBuildOciProgram(spec),
    });
    process.stdout.write(`${JSON.stringify(result)}\n`);
    return;
  }

  throw new Error(`unknown mode: ${mode} (expected build-oci|deploy)`);
}

main().catch((error) => {
  process.stderr.write(`cycle-stack: ${error instanceof Error ? error.message : String(error)}\n`);
  process.exit(1);
});
