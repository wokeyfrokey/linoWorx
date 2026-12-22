import fs from "node:fs";
import http from "node:http";
import https from "node:https";
import path from "node:path";

export const MCP_PROTOCOL_STATELESS = "2026-07-28";
export const MCP_PROTOCOL_LEGACY = "2024-11-05";

export const SERVER_INFO = {
  name: "worx-mcp",
  version: "0.1.0",
  mcp_protocol_version: MCP_PROTOCOL_STATELESS,
};

export const RESOURCE_DEFS = [
  {
    uri: "worx://active/manifest.json",
    name: "manifest.json",
    description: "Active Worx document manifest, capabilities, target stack, and monotonic revision.",
    mimeType: "application/json",
  },
  {
    uri: "worx://active/spec.css",
    name: "spec.css",
    description: "Live semantic :root tokens and consolidated CSS rulesets.",
    mimeType: "text/css",
  },
  {
    uri: "worx://active/scene.json",
    name: "scene.json",
    description: "Flat scene tree with resolved layout bounding boxes and annotations.",
    mimeType: "application/json",
  },
  {
    uri: "worx://active/diff.json",
    name: "diff.json",
    description: "Deterministic delta relative to the baseline scene snapshot.",
    mimeType: "application/json",
  },
  {
    uri: "worx://active/annotated.png",
    name: "annotated.png",
    description: "Flattened screenshot underlay with redlines and numbered annotation pins.",
    mimeType: "image/png",
  },
];

export const TOOL_DEFS = [
  {
    name: "worx_list_apps",
    description: "List available Worx Suite apps exposed through this MCP router.",
    inputSchema: {
      type: "object",
      properties: {},
      additionalProperties: false,
    },
  },
  {
    name: "worx_active_doc",
    description: "Return metadata and current monotonic revision for the active document.",
    inputSchema: {
      type: "object",
      properties: {},
      additionalProperties: false,
    },
  },
  {
    name: "linoworx_get_node",
    description: "Inspect a single scene node by node_id without loading the entire document.",
    inputSchema: {
      type: "object",
      properties: {
        node_id: { type: ["integer", "string"] },
      },
      required: ["node_id"],
      additionalProperties: false,
    },
  },
  {
    name: "linoworx_list_annotations",
    description: "List RedlineNote annotation pins filtered by status and optional category.",
    inputSchema: {
      type: "object",
      properties: {
        status: { type: "string", enum: ["open", "resolved", "all"] },
        category: { type: "string" },
      },
      required: ["status"],
      additionalProperties: false,
    },
  },
  {
    name: "linoworx_patch_css",
    description: "Apply a CSS patch guarded by optimistic base_rev concurrency checking.",
    inputSchema: {
      type: "object",
      properties: {
        base_rev: { type: "integer" },
        css_patch: { type: "string" },
      },
      required: ["base_rev", "css_patch"],
      additionalProperties: false,
    },
  },
  {
    name: "linoworx_upsert_node",
    description: "Create or update a node in scene.json guarded by optimistic base_rev.",
    inputSchema: {
      type: "object",
      properties: {
        base_rev: { type: "integer" },
        node_spec: { type: "object" },
      },
      required: ["base_rev", "node_spec"],
      additionalProperties: false,
    },
  },
  {
    name: "linoworx_add_annotation",
    description: "Add a feedback annotation pin onto the active document guarded by base_rev.",
    inputSchema: {
      type: "object",
      properties: {
        base_rev: { type: "integer" },
        bounds: { type: "object" },
        category: { type: "string" },
        note: { type: "string" },
      },
      required: ["base_rev", "bounds", "category", "note"],
      additionalProperties: false,
    },
  },
  {
    name: "linoworx_resolve_annotation",
    description: "Mark an existing annotation pin resolved with a summary guarded by base_rev.",
    inputSchema: {
      type: "object",
      properties: {
        base_rev: { type: "integer" },
        pin_number: { type: "integer" },
        summary: { type: "string" },
      },
      required: ["base_rev", "pin_number", "summary"],
      additionalProperties: false,
    },
  },
  {
    name: "linoworx_export_bundle",
    description: "Write a clean Handoff Bundle snapshot for the requested target stack.",
    inputSchema: {
      type: "object",
      properties: {
        target_stack: { type: "string" },
      },
      required: ["target_stack"],
      additionalProperties: false,
    },
  },
];

const RESOURCE_FILES = {
  "worx://active/manifest.json": "manifest.json",
  "worx://active/spec.css": "spec.css",
  "worx://active/scene.json": "scene.json",
  "worx://active/diff.json": "diff.json",
  "worx://active/annotated.png": "annotated.png",
};

function round2(value) {
  if (typeof value !== "number" || !Number.isFinite(value)) return value;
  if (Number.isInteger(value)) return value;
  return Math.round(value * 100) / 100;
}

export function canonicalize(value) {
  if (Array.isArray(value)) {
    return value.map((item) => canonicalize(item));
  }
  if (value !== null && typeof value === "object") {
    const out = {};
    for (const key of Object.keys(value).sort()) {
      out[key] = canonicalize(value[key]);
    }
    return out;
  }
  if (typeof value === "number") {
    return round2(value);
  }
  return value;
}

export function canonicalJson(value) {
  return `${JSON.stringify(canonicalize(value), null, 2)}\n`;
}

export function atomicWriteFile(targetPath, data) {
  fs.mkdirSync(path.dirname(targetPath), { recursive: true });
  const suffix = `${process.pid}.${Date.now()}.${Math.random().toString(16).slice(2)}`;
  const tmpPath = `${targetPath}.${suffix}.tmp`;
  const fd = fs.openSync(tmpPath, "w");
  try {
    if (Buffer.isBuffer(data)) {
      fs.writeSync(fd, data);
    } else {
      fs.writeSync(fd, data, 0, "utf8");
    }
    fs.fsyncSync(fd);
  } finally {
    fs.closeSync(fd);
  }
  fs.renameSync(tmpPath, targetPath);
}

function readJsonIfExists(filePath, fallback) {
  if (!fs.existsSync(filePath)) return fallback;
  const raw = fs.readFileSync(filePath, "utf8");
  return JSON.parse(raw);
}

function readTextIfExists(filePath, fallback) {
  if (!fs.existsSync(filePath)) return fallback;
  return fs.readFileSync(filePath, "utf8");
}

function defaultManifest() {
  return {
    container_version: 1,
    min_supported_version: 1,
    app_owner: "linoworx",
    document_profile: "vector_ui",
    required_capabilities: ["vector", "layout", "style"],
    optional_capabilities: ["redline_audit"],
    schema_version: 1,
    revision: 0,
    mode: "code_consolidate",
    target_stack: "compose",
    mcp_protocol_version: MCP_PROTOCOL_STATELESS,
  };
}

function defaultScene(revision = 0) {
  return {
    schema_version: 1,
    revision,
    css_sheet: "",
    nodes: [],
    annotations: [],
  };
}

function defaultDiff(revision = 0) {
  return {
    base_revision: revision,
    current_revision: revision,
    added: [],
    modified: [],
    removed_ids: [],
    css_changed: false,
    annotations_changed: false,
  };
}

function validateCssBraces(cssText) {
  const diagnostics = [];
  let depth = 0;
  let line = 1;
  let col = 1;
  for (let i = 0; i < cssText.length; i += 1) {
    const ch = cssText[i];
    if (ch === "{") {
      depth += 1;
    } else if (ch === "}") {
      depth -= 1;
      if (depth < 0) {
        diagnostics.push({
          line,
          column: col,
          message: "Unexpected closing brace '}'",
        });
        depth = 0;
      }
    }
    if (ch === "\n") {
      line += 1;
      col = 1;
    } else {
      col += 1;
    }
  }
  if (depth > 0) {
    diagnostics.push({
      line,
      column: col,
      message: `Unclosed brace '{' (${depth} remaining)`,
    });
  }
  return diagnostics;
}

function httpGetText(urlString, headers = {}, timeoutMs = 400) {
  return new Promise((resolve, reject) => {
    let parsed;
    try {
      parsed = new URL(urlString);
    } catch (err) {
      reject(err);
      return;
    }
    const client = parsed.protocol === "https:" ? https : http;
    const req = client.request(
      parsed,
      {
        method: "GET",
        headers,
        timeout: timeoutMs,
      },
      (res) => {
        const chunks = [];
        res.on("data", (chunk) => chunks.push(chunk));
        res.on("end", () => {
          const body = Buffer.concat(chunks);
          resolve({ statusCode: res.statusCode ?? 0, body });
        });
      },
    );
    req.on("timeout", () => {
      req.destroy(new Error("timeout"));
    });
    req.on("error", reject);
    req.end();
  });
}

function sanitizeSegment(input) {
  return String(input)
    .toLowerCase()
    .replace(/[^a-z0-9._-]+/g, "-")
    .replace(/^-+|-+$/g, "") || "default";
}

function isStatelessRequest(msg) {
  return Boolean(msg && (msg._meta || (msg.params && msg.params._meta)));
}

export class WorxMcpServer {
  constructor(options = {}) {
    this.bridgeDir = path.resolve(
      options.bridgeDir ?? process.env.BRIDGE_DIR ?? ".opencode/ui_bridge",
    );
    this.tabletUrl = options.tabletUrl ?? process.env.TABLET_URL ?? "";
    this.pairingToken = options.pairingToken ?? process.env.WORX_PAIRING_TOKEN ?? "";
    this.protocol = options.protocol ?? process.env.MCP_PROTOCOL ?? "auto";
    this.initialized = false;
    this.negotiatedProtocol = MCP_PROTOCOL_STATELESS;
  }

  bridgePath(filename) {
    return path.join(this.bridgeDir, filename);
  }

  authHeaders() {
    if (!this.pairingToken) return {};
    return { "X-Worx-Token": this.pairingToken };
  }

  loadState() {
    const manifest = readJsonIfExists(this.bridgePath("manifest.json"), defaultManifest());
    const scene = readJsonIfExists(this.bridgePath("scene.json"), defaultScene(manifest.revision ?? 0));
    const css = readTextIfExists(this.bridgePath("spec.css"), scene.css_sheet ?? "");
    const diff = readJsonIfExists(this.bridgePath("diff.json"), defaultDiff(manifest.revision ?? 0));
    if (!Array.isArray(scene.nodes)) scene.nodes = [];
    if (!Array.isArray(scene.annotations)) scene.annotations = [];
    const currentRevision = Number.isInteger(manifest.revision)
      ? manifest.revision
      : Number.isInteger(scene.revision)
        ? scene.revision
        : 0;
    manifest.revision = currentRevision;
    scene.revision = currentRevision;
    diff.current_revision = currentRevision;
    return { manifest, scene, css, diff, currentRevision };
  }

  saveState({ manifest, scene, css, diff }) {
    fs.mkdirSync(this.bridgeDir, { recursive: true });
    atomicWriteFile(this.bridgePath("manifest.json"), canonicalJson(manifest));
    atomicWriteFile(this.bridgePath("scene.json"), canonicalJson(scene));
    if (typeof css === "string") {
      atomicWriteFile(this.bridgePath("spec.css"), css);
    }
    atomicWriteFile(this.bridgePath("diff.json"), canonicalJson(diff));
  }

  checkBaseRev(baseRev, state) {
    if (!Number.isInteger(baseRev)) {
      return {
        ok: false,
        response: {
          applied: false,
          conflict: true,
          expected_rev: baseRev,
          current_revision: state.currentRevision,
          error: "base_rev must be an integer",
          diff: canonicalize(state.diff),
        },
      };
    }
    if (baseRev !== state.currentRevision) {
      return {
        ok: false,
        response: {
          applied: false,
          conflict: true,
          expected_rev: baseRev,
          current_revision: state.currentRevision,
          diff: canonicalize(state.diff),
        },
      };
    }
    return { ok: true };
  }

  async tryFetchTabletResource(uri) {
    if (!this.tabletUrl) return null;
    try {
      const target = `${this.tabletUrl.replace(/\/+$/, "")}/resource?uri=${encodeURIComponent(uri)}`;
      const res = await httpGetText(target, this.authHeaders(), 300);
      if (res.statusCode === 200) {
        return res.body;
      }
      return null;
    } catch {
      return null;
    }
  }

  async readResource(uri) {
    const filename = RESOURCE_FILES[uri];
    if (!filename) {
      const err = new Error(`Resource not found: ${uri}`);
      err.code = -32002;
      throw err;
    }
    const def = RESOURCE_DEFS.find((r) => r.uri === uri);
    const liveBody = await this.tryFetchTabletResource(uri);

    if (filename === "annotated.png") {
      if (liveBody) {
        return {
          contents: [
            {
              uri,
              mimeType: def.mimeType,
              blob: liveBody.toString("base64"),
            },
          ],
        };
      }
      const filePath = this.bridgePath(filename);
      if (!fs.existsSync(filePath)) {
        const err = new Error(`Resource not available: ${uri}`);
        err.code = -32002;
        throw err;
      }
      const buf = fs.readFileSync(filePath);
      return {
        contents: [
          {
            uri,
            mimeType: def.mimeType,
            blob: buf.toString("base64"),
          },
        ],
      };
    }

    if (liveBody) {
      return {
        contents: [
          {
            uri,
            mimeType: def.mimeType,
            text: liveBody.toString("utf8"),
          },
        ],
      };
    }

    const filePath = this.bridgePath(filename);
    if (!fs.existsSync(filePath)) {
      const state = this.loadState();
      if (filename === "manifest.json") {
        return { contents: [{ uri, mimeType: def.mimeType, text: canonicalJson(state.manifest) }] };
      }
      if (filename === "scene.json") {
        return { contents: [{ uri, mimeType: def.mimeType, text: canonicalJson(state.scene) }] };
      }
      if (filename === "diff.json") {
        return { contents: [{ uri, mimeType: def.mimeType, text: canonicalJson(state.diff) }] };
      }
      if (filename === "spec.css") {
        return { contents: [{ uri, mimeType: def.mimeType, text: state.css }] };
      }
    }

    return {
      contents: [
        {
          uri,
          mimeType: def.mimeType,
          text: fs.readFileSync(filePath, "utf8"),
        },
      ],
    };
  }

  async callTool(name, args = {}) {
    switch (name) {
      case "worx_list_apps": {
        return {
          apps: [
            {
              id: "linoworx",
              name: "LinoWorx",
              document_profile: "vector_ui",
              capabilities: ["vector", "layout", "style", "redline_audit"],
              tool_prefix: "linoworx_",
            },
          ],
          mcp_protocol_version: MCP_PROTOCOL_STATELESS,
        };
      }

      case "worx_active_doc": {
        const state = this.loadState();
        return {
          app_owner: state.manifest.app_owner ?? "linoworx",
          document_profile: state.manifest.document_profile ?? "vector_ui",
          mode: state.manifest.mode ?? "code_consolidate",
          target_stack: state.manifest.target_stack ?? "compose",
          schema_version: state.manifest.schema_version ?? 1,
          container_version: state.manifest.container_version ?? 1,
          revision: state.currentRevision,
          node_count: state.scene.nodes.length,
          annotation_count: state.scene.annotations.length,
          bridge_dir: this.bridgeDir,
        };
      }

      case "linoworx_get_node": {
        const state = this.loadState();
        const targetId = String(args.node_id);
        const node = state.scene.nodes.find((n) => String(n.id) === targetId);
        if (!node) {
          return { found: false, node_id: args.node_id, revision: state.currentRevision };
        }
        return {
          found: true,
          revision: state.currentRevision,
          node: canonicalize(node),
          annotations: canonicalize(
            state.scene.annotations.filter(
              (a) => a.node_id !== undefined && String(a.node_id) === targetId,
            ),
          ),
        };
      }

      case "linoworx_list_annotations": {
        const state = this.loadState();
        const status = args.status ?? "open";
        const category = args.category;
        const filtered = state.scene.annotations.filter((ann) => {
          const isResolved = Boolean(ann.resolved) || ann.status === "resolved";
          const matchesStatus =
            status === "all" || (status === "resolved" ? isResolved : !isResolved);
          const matchesCategory = !category || ann.category === category;
          return matchesStatus && matchesCategory;
        });
        return {
          revision: state.currentRevision,
          status,
          category: category ?? null,
          annotations: canonicalize(filtered),
        };
      }

      case "linoworx_patch_css": {
        const state = this.loadState();
        const check = this.checkBaseRev(args.base_rev, state);
        if (!check.ok) return check.response;

        const cssPatch = typeof args.css_patch === "string" ? args.css_patch : "";
        const diagnostics = validateCssBraces(cssPatch);
        if (diagnostics.length > 0) {
          return {
            applied: false,
            conflict: false,
            current_revision: state.currentRevision,
            diagnostics,
          };
        }

        const nextRev = state.currentRevision + 1;
        const trimmedExisting = state.css.trimEnd();
        const nextCss = trimmedExisting
          ? `${trimmedExisting}\n\n${cssPatch.trim()}\n`
          : `${cssPatch.trim()}\n`;

        state.manifest.revision = nextRev;
        state.scene.revision = nextRev;
        state.scene.css_sheet = nextCss;
        state.diff.base_revision = state.diff.base_revision ?? state.currentRevision;
        state.diff.current_revision = nextRev;
        state.diff.css_changed = true;
        this.saveState({ manifest: state.manifest, scene: state.scene, css: nextCss, diff: state.diff });

        return {
          applied: true,
          conflict: false,
          previous_revision: state.currentRevision,
          revision: nextRev,
          css_changed: true,
        };
      }

      case "linoworx_upsert_node": {
        const state = this.loadState();
        const check = this.checkBaseRev(args.base_rev, state);
        if (!check.ok) return check.response;

        const spec = args.node_spec && typeof args.node_spec === "object" ? { ...args.node_spec } : null;
        if (!spec) {
          return {
            applied: false,
            conflict: false,
            current_revision: state.currentRevision,
            error: "node_spec must be an object",
          };
        }

        if (spec.id === undefined || spec.id === null) {
          const maxId = state.scene.nodes.reduce((max, n) => {
            const num = Number(n.id);
            return Number.isFinite(num) && num > max ? num : max;
          }, 0);
          spec.id = maxId + 1;
        }

        const nextRev = state.currentRevision + 1;
        const existingIdx = state.scene.nodes.findIndex((n) => String(n.id) === String(spec.id));
        const normalizedSpec = canonicalize(spec);
        let operation;
        if (existingIdx >= 0) {
          const prev = state.scene.nodes[existingIdx];
          const merged = canonicalize({ ...prev, ...normalizedSpec });
          state.scene.nodes[existingIdx] = merged;
          const changes = {};
          for (const key of Object.keys(merged)) {
            if (JSON.stringify(prev[key]) !== JSON.stringify(merged[key])) {
              changes[key] = merged[key];
            }
          }
          if (!Array.isArray(state.diff.modified)) state.diff.modified = [];
          const diffIdx = state.diff.modified.findIndex((m) => String(m.node_id) === String(merged.id));
          const entry = {
            node_id: merged.id,
            name: merged.name ?? String(merged.id),
            changes,
          };
          if (diffIdx >= 0) {
            state.diff.modified[diffIdx] = entry;
          } else {
            state.diff.modified.push(entry);
          }
          operation = "updated";
        } else {
          state.scene.nodes.push(normalizedSpec);
          if (!Array.isArray(state.diff.added)) state.diff.added = [];
          state.diff.added.push(normalizedSpec);
          operation = "created";
        }

        state.manifest.revision = nextRev;
        state.scene.revision = nextRev;
        state.diff.base_revision = state.diff.base_revision ?? state.currentRevision;
        state.diff.current_revision = nextRev;
        this.saveState({ manifest: state.manifest, scene: state.scene, css: state.css, diff: state.diff });

        return {
          applied: true,
          conflict: false,
          operation,
          previous_revision: state.currentRevision,
          revision: nextRev,
          node_id: spec.id,
        };
      }

      case "linoworx_add_annotation": {
        const state = this.loadState();
        const check = this.checkBaseRev(args.base_rev, state);
        if (!check.ok) return check.response;

        const maxPin = state.scene.annotations.reduce((max, a) => {
          const pin = Number(a.pin_number);
          return Number.isFinite(pin) && pin > max ? pin : max;
        }, 0);
        const pinNumber = maxPin + 1;
        const annotation = canonicalize({
          pin_number: pinNumber,
          bounds: args.bounds ?? {},
          category: String(args.category ?? "General"),
          note: String(args.note ?? ""),
          status: "open",
          resolved: false,
          summary: null,
        });

        const nextRev = state.currentRevision + 1;
        state.scene.annotations.push(annotation);
        state.manifest.revision = nextRev;
        state.scene.revision = nextRev;
        state.diff.base_revision = state.diff.base_revision ?? state.currentRevision;
        state.diff.current_revision = nextRev;
        state.diff.annotations_changed = true;
        this.saveState({ manifest: state.manifest, scene: state.scene, css: state.css, diff: state.diff });

        return {
          applied: true,
          conflict: false,
          previous_revision: state.currentRevision,
          revision: nextRev,
          annotation,
        };
      }

      case "linoworx_resolve_annotation": {
        const state = this.loadState();
        const check = this.checkBaseRev(args.base_rev, state);
        if (!check.ok) return check.response;

        const targetPin = Number(args.pin_number);
        const ann = state.scene.annotations.find((a) => Number(a.pin_number) === targetPin);
        if (!ann) {
          return {
            applied: false,
            conflict: false,
            current_revision: state.currentRevision,
            error: "annotation_not_found",
            pin_number: args.pin_number,
          };
        }

        const nextRev = state.currentRevision + 1;
        ann.status = "resolved";
        ann.resolved = true;
        ann.summary = String(args.summary ?? "");

        state.manifest.revision = nextRev;
        state.scene.revision = nextRev;
        state.diff.base_revision = state.diff.base_revision ?? state.currentRevision;
        state.diff.current_revision = nextRev;
        state.diff.annotations_changed = true;
        this.saveState({ manifest: state.manifest, scene: state.scene, css: state.css, diff: state.diff });

        return {
          applied: true,
          conflict: false,
          previous_revision: state.currentRevision,
          revision: nextRev,
          annotation: canonicalize(ann),
        };
      }

      case "linoworx_export_bundle": {
        const state = this.loadState();
        const targetStack = String(args.target_stack ?? state.manifest.target_stack ?? "compose");
        const stackSlug = sanitizeSegment(targetStack);
        const bundleDir = path.join(this.bridgeDir, "exports", `${stackSlug}-rev-${state.currentRevision}`);
        fs.mkdirSync(bundleDir, { recursive: true });

        const exportManifest = {
          ...state.manifest,
          target_stack: targetStack,
          revision: state.currentRevision,
        };
        const files = ["manifest.json", "spec.css", "scene.json", "diff.json", "handoff_prompt.md"];

        atomicWriteFile(path.join(bundleDir, "manifest.json"), canonicalJson(exportManifest));
        atomicWriteFile(path.join(bundleDir, "spec.css"), state.css);
        atomicWriteFile(path.join(bundleDir, "scene.json"), canonicalJson(state.scene));
        atomicWriteFile(path.join(bundleDir, "diff.json"), canonicalJson(state.diff));

        const openAnnotations = state.scene.annotations.filter(
          (a) => !(Boolean(a.resolved) || a.status === "resolved"),
        );
        const promptLines = [
          `# LinoWorx OpenCode Handoff Bundle`,
          ``,
          `- Target Stack: \`${targetStack}\``,
          `- Revision: \`${state.currentRevision}\``,
          `- Nodes: \`${state.scene.nodes.length}\``,
          `- Open Annotations: \`${openAnnotations.length}\``,
          ``,
          `Inspect \`diff.json\`, \`spec.css\`, and \`scene.json\` before applying code changes.`,
          ``,
        ];
        atomicWriteFile(path.join(bundleDir, "handoff_prompt.md"), promptLines.join("\n"));

        const annotatedSrc = this.bridgePath("annotated.png");
        if (fs.existsSync(annotatedSrc)) {
          fs.copyFileSync(annotatedSrc, path.join(bundleDir, "annotated.png"));
          files.push("annotated.png");
        }

        return {
          exported: true,
          target_stack: targetStack,
          revision: state.currentRevision,
          bundle_dir: bundleDir,
          files,
        };
      }

      default: {
        const err = new Error(`Unknown tool: ${name}`);
        err.code = -32601;
        throw err;
      }
    }
  }

  async handleRequest(msg) {
    if (!msg || typeof msg !== "object" || Array.isArray(msg)) {
      return {
        jsonrpc: "2.0",
        id: null,
        error: { code: -32600, message: "Invalid Request" },
      };
    }

    const { id, method, params = {} } = msg;
    const isNotification = id === undefined || id === null;
    const stateless = this.protocol === "auto" && isStatelessRequest(msg);
    const metaVersion =
      msg._meta?.protocolVersion ?? params?._meta?.protocolVersion ?? MCP_PROTOCOL_STATELESS;

    const attachMeta = (result) => {
      if (stateless || this.protocol === "stateless") {
        return {
          ...result,
          _meta: {
            protocolVersion: metaVersion,
            mode: "stateless",
          },
        };
      }
      return result;
    };

    try {
      if (method === "notifications/initialized" || method?.startsWith("notifications/")) {
        return null;
      }

      if (method === "initialize") {
        const requested = params?.protocolVersion;
        const supported = [MCP_PROTOCOL_STATELESS, MCP_PROTOCOL_LEGACY];
        this.negotiatedProtocol =
          requested && supported.includes(requested)
            ? requested
            : this.protocol === "legacy"
              ? MCP_PROTOCOL_LEGACY
              : MCP_PROTOCOL_STATELESS;
        this.initialized = true;
        return {
          jsonrpc: "2.0",
          id,
          result: {
            protocolVersion: this.negotiatedProtocol,
            capabilities: {
              resources: {},
              tools: {},
            },
            serverInfo: SERVER_INFO,
            _meta: {
              protocol: this.protocol,
              statelessSupported: true,
              supportedProtocolVersions: supported,
            },
          },
        };
      }

      if (method === "ping") {
        return { jsonrpc: "2.0", id, result: attachMeta({}) };
      }

      if (method === "resources/list") {
        return {
          jsonrpc: "2.0",
          id,
          result: attachMeta({ resources: RESOURCE_DEFS }),
        };
      }

      if (method === "resources/read") {
        const uri = params?.uri;
        if (!uri) {
          return {
            jsonrpc: "2.0",
            id,
            error: { code: -32602, message: "Missing resource uri" },
          };
        }
        const readResult = await this.readResource(uri);
        return {
          jsonrpc: "2.0",
          id,
          result: attachMeta(readResult),
        };
      }

      if (method === "tools/list") {
        return {
          jsonrpc: "2.0",
          id,
          result: attachMeta({ tools: TOOL_DEFS }),
        };
      }

      if (method === "tools/call") {
        const name = params?.name;
        const toolArgs = params?.arguments ?? {};
        if (!name) {
          return {
            jsonrpc: "2.0",
            id,
            error: { code: -32602, message: "Missing tool name" },
          };
        }
        const payload = await this.callTool(name, toolArgs);
        return {
          jsonrpc: "2.0",
          id,
          result: attachMeta({
            content: [
              {
                type: "text",
                text: canonicalJson(payload),
              },
            ],
            structuredContent: canonicalize(payload),
            isError: false,
          }),
        };
      }

      if (isNotification) return null;

      return {
        jsonrpc: "2.0",
        id,
        error: { code: -32601, message: `Method not found: ${method}` },
      };
    } catch (err) {
      if (isNotification) return null;
      return {
        jsonrpc: "2.0",
        id,
        error: {
          code: err?.code ?? -32603,
          message: err?.message ?? "Internal error",
        },
      };
    }
  }
}
