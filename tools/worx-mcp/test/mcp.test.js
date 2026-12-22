import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { test } from "node:test";
import {
  MCP_PROTOCOL_LEGACY,
  MCP_PROTOCOL_STATELESS,
  WorxMcpServer,
} from "../server.js";

function createFixtureBridge() {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "worx-mcp-test-"));
  const manifest = {
    container_version: 1,
    min_supported_version: 1,
    app_owner: "linoworx",
    document_profile: "vector_ui",
    required_capabilities: ["vector", "layout", "style"],
    optional_capabilities: ["redline_audit"],
    schema_version: 1,
    revision: 1,
    mode: "code_consolidate",
    target_stack: "compose",
    mcp_protocol_version: MCP_PROTOCOL_STATELESS,
  };
  const scene = {
    schema_version: 1,
    revision: 1,
    css_sheet: ":root { --space-md: 16px; }\n",
    nodes: [
      {
        id: 1,
        name: "PrimaryButton",
        kind: "Frame",
        css_class: "btn-primary",
        bounds: { x: 10.1234, y: 20.5678, width: 120, height: 44 },
      },
    ],
    annotations: [
      {
        pin_number: 1,
        node_id: 1,
        bounds: { x: 10, y: 20, width: 120, height: 44 },
        category: "Spacing",
        note: "Check padding",
        status: "open",
        resolved: false,
        summary: null,
      },
    ],
  };
  const diff = {
    base_revision: 1,
    current_revision: 1,
    added: [],
    modified: [],
    removed_ids: [],
    css_changed: false,
    annotations_changed: false,
  };

  fs.writeFileSync(path.join(dir, "manifest.json"), JSON.stringify(manifest, null, 2));
  fs.writeFileSync(path.join(dir, "scene.json"), JSON.stringify(scene, null, 2));
  fs.writeFileSync(path.join(dir, "spec.css"), scene.css_sheet);
  fs.writeFileSync(path.join(dir, "diff.json"), JSON.stringify(diff, null, 2));
  // Minimal 1x1 PNG header bytes for annotated.png test coverage.
  const pngBytes = Buffer.from(
    "89504e470d0a1a0a0000000d49484452000000010000000108060000001f15c4890000000a49444154789c63000100000500010d0a2db40000000049454e44ae426082",
    "hex",
  );
  fs.writeFileSync(path.join(dir, "annotated.png"), pngBytes);

  return {
    dir,
    cleanup() {
      fs.rmSync(dir, { recursive: true, force: true });
    },
  };
}

function parseToolPayload(response) {
  assert.equal(response.error, undefined);
  assert.ok(response.result?.structuredContent);
  return response.result.structuredContent;
}

test("initialize & protocol auto discovery (stateless and legacy)", async () => {
  const fixture = createFixtureBridge();
  try {
    const server = new WorxMcpServer({ bridgeDir: fixture.dir, protocol: "auto" });

    // Legacy initialize handshake
    const initResp = await server.handleRequest({
      jsonrpc: "2.0",
      id: 1,
      method: "initialize",
      params: { protocolVersion: MCP_PROTOCOL_LEGACY },
    });
    assert.equal(initResp.result.protocolVersion, MCP_PROTOCOL_LEGACY);
    assert.equal(initResp.result._meta.protocol, "auto");
    assert.equal(initResp.result._meta.statelessSupported, true);

    // Notification returns null
    const notif = await server.handleRequest({
      jsonrpc: "2.0",
      method: "notifications/initialized",
    });
    assert.equal(notif, null);

    // Stateless 2026-07-28 call with _meta on fresh server instance
    const statelessServer = new WorxMcpServer({ bridgeDir: fixture.dir, protocol: "auto" });
    const statelessResp = await statelessServer.handleRequest({
      jsonrpc: "2.0",
      id: 2,
      method: "tools/list",
      _meta: { protocolVersion: MCP_PROTOCOL_STATELESS },
    });
    assert.equal(statelessResp.result._meta.mode, "stateless");
    assert.equal(statelessResp.result._meta.protocolVersion, MCP_PROTOCOL_STATELESS);
    assert.equal(statelessResp.result.tools.length, 9);
  } finally {
    fixture.cleanup();
  }
});

test("resources/list & resources/read for worx://active/*", async () => {
  const fixture = createFixtureBridge();
  try {
    const server = new WorxMcpServer({ bridgeDir: fixture.dir });
    const listResp = await server.handleRequest({
      jsonrpc: "2.0",
      id: 1,
      method: "resources/list",
    });
    const uris = listResp.result.resources.map((r) => r.uri);
    assert.deepEqual(uris, [
      "worx://active/manifest.json",
      "worx://active/spec.css",
      "worx://active/scene.json",
      "worx://active/diff.json",
      "worx://active/annotated.png",
    ]);

    for (const uri of uris) {
      const readResp = await server.handleRequest({
        jsonrpc: "2.0",
        id: uri,
        method: "resources/read",
        params: { uri },
      });
      assert.equal(readResp.error, undefined);
      assert.equal(readResp.result.contents.length, 1);
      assert.equal(readResp.result.contents[0].uri, uri);
      if (uri.endsWith(".png")) {
        assert.ok(readResp.result.contents[0].blob.length > 0);
      } else {
        assert.ok(readResp.result.contents[0].text.length > 0);
      }
    }
  } finally {
    fixture.cleanup();
  }
});

test("read tools: worx_list_apps, worx_active_doc, linoworx_get_node, linoworx_list_annotations", async () => {
  const fixture = createFixtureBridge();
  try {
    const server = new WorxMcpServer({ bridgeDir: fixture.dir });

    const apps = parseToolPayload(
      await server.handleRequest({
        jsonrpc: "2.0",
        id: 1,
        method: "tools/call",
        params: { name: "worx_list_apps", arguments: {} },
      }),
    );
    assert.equal(apps.apps[0].id, "linoworx");

    const activeDoc = parseToolPayload(
      await server.handleRequest({
        jsonrpc: "2.0",
        id: 2,
        method: "tools/call",
        params: { name: "worx_active_doc", arguments: {} },
      }),
    );
    assert.equal(activeDoc.revision, 1);
    assert.equal(activeDoc.node_count, 1);
    assert.equal(activeDoc.annotation_count, 1);

    const node = parseToolPayload(
      await server.handleRequest({
        jsonrpc: "2.0",
        id: 3,
        method: "tools/call",
        params: { name: "linoworx_get_node", arguments: { node_id: 1 } },
      }),
    );
    assert.equal(node.found, true);
    assert.equal(node.node.name, "PrimaryButton");
    assert.equal(node.node.bounds.x, 10.12);
    assert.equal(node.annotations.length, 1);

    const openNotes = parseToolPayload(
      await server.handleRequest({
        jsonrpc: "2.0",
        id: 4,
        method: "tools/call",
        params: {
          name: "linoworx_list_annotations",
          arguments: { status: "open", category: "Spacing" },
        },
      }),
    );
    assert.equal(openNotes.annotations.length, 1);
    assert.equal(openNotes.annotations[0].pin_number, 1);

    const resolvedNotes = parseToolPayload(
      await server.handleRequest({
        jsonrpc: "2.0",
        id: 5,
        method: "tools/call",
        params: {
          name: "linoworx_list_annotations",
          arguments: { status: "resolved" },
        },
      }),
    );
    assert.equal(resolvedNotes.annotations.length, 0);
  } finally {
    fixture.cleanup();
  }
});

test("write tools enforce base_rev, increment revision, and reject stale writes with fresh diff.json", async () => {
  const fixture = createFixtureBridge();
  try {
    const server = new WorxMcpServer({ bridgeDir: fixture.dir });

    // 1. Patch CSS (rev 1 -> 2)
    const cssOk = parseToolPayload(
      await server.handleRequest({
        jsonrpc: "2.0",
        id: 1,
        method: "tools/call",
        params: {
          name: "linoworx_patch_css",
          arguments: { base_rev: 1, css_patch: ".btn-primary { border-radius: 12px; }" },
        },
      }),
    );
    assert.equal(cssOk.applied, true);
    assert.equal(cssOk.revision, 2);

    // Stale patch CSS (base_rev 1 != current 2)
    const cssStale = parseToolPayload(
      await server.handleRequest({
        jsonrpc: "2.0",
        id: 2,
        method: "tools/call",
        params: {
          name: "linoworx_patch_css",
          arguments: { base_rev: 1, css_patch: ".btn-primary { opacity: 0.5; }" },
        },
      }),
    );
    assert.equal(cssStale.applied, false);
    assert.equal(cssStale.conflict, true);
    assert.equal(cssStale.expected_rev, 1);
    assert.equal(cssStale.current_revision, 2);
    assert.equal(cssStale.diff.css_changed, true);

    // 2. Upsert node (rev 2 -> 3)
    const upsertOk = parseToolPayload(
      await server.handleRequest({
        jsonrpc: "2.0",
        id: 3,
        method: "tools/call",
        params: {
          name: "linoworx_upsert_node",
          arguments: {
            base_rev: 2,
            node_spec: { id: 2, name: "Badge", kind: "Frame", bounds: { x: 4, y: 8, width: 48, height: 24 } },
          },
        },
      }),
    );
    assert.equal(upsertOk.applied, true);
    assert.equal(upsertOk.revision, 3);
    assert.equal(upsertOk.operation, "created");

    // Stale upsert node
    const upsertStale = parseToolPayload(
      await server.handleRequest({
        jsonrpc: "2.0",
        id: 4,
        method: "tools/call",
        params: {
          name: "linoworx_upsert_node",
          arguments: { base_rev: 2, node_spec: { id: 2, name: "Clobber" } },
        },
      }),
    );
    assert.equal(upsertStale.applied, false);
    assert.equal(upsertStale.conflict, true);
    assert.equal(upsertStale.current_revision, 3);
    assert.equal(upsertStale.diff.added.length, 1);

    // 3. Add annotation (rev 3 -> 4)
    const addAnnOk = parseToolPayload(
      await server.handleRequest({
        jsonrpc: "2.0",
        id: 5,
        method: "tools/call",
        params: {
          name: "linoworx_add_annotation",
          arguments: {
            base_rev: 3,
            bounds: { x: 4, y: 8, width: 48, height: 24 },
            category: "Radius",
            note: "Confirm pill radius",
          },
        },
      }),
    );
    assert.equal(addAnnOk.applied, true);
    assert.equal(addAnnOk.revision, 4);
    assert.equal(addAnnOk.annotation.pin_number, 2);

    // Stale add annotation
    const addAnnStale = parseToolPayload(
      await server.handleRequest({
        jsonrpc: "2.0",
        id: 6,
        method: "tools/call",
        params: {
          name: "linoworx_add_annotation",
          arguments: {
            base_rev: 3,
            bounds: { x: 0, y: 0, width: 10, height: 10 },
            category: "Color",
            note: "Should be rejected",
          },
        },
      }),
    );
    assert.equal(addAnnStale.applied, false);
    assert.equal(addAnnStale.conflict, true);
    assert.equal(addAnnStale.current_revision, 4);

    // 4. Resolve annotation (rev 4 -> 5)
    const resolveOk = parseToolPayload(
      await server.handleRequest({
        jsonrpc: "2.0",
        id: 7,
        method: "tools/call",
        params: {
          name: "linoworx_resolve_annotation",
          arguments: {
            base_rev: 4,
            pin_number: 2,
            summary: "Applied 12dp corner radius token",
          },
        },
      }),
    );
    assert.equal(resolveOk.applied, true);
    assert.equal(resolveOk.revision, 5);
    assert.equal(resolveOk.annotation.status, "resolved");
    assert.equal(resolveOk.annotation.resolved, true);

    // Stale resolve annotation
    const resolveStale = parseToolPayload(
      await server.handleRequest({
        jsonrpc: "2.0",
        id: 8,
        method: "tools/call",
        params: {
          name: "linoworx_resolve_annotation",
          arguments: { base_rev: 4, pin_number: 1, summary: "Stale attempt" },
        },
      }),
    );
    assert.equal(resolveStale.applied, false);
    assert.equal(resolveStale.conflict, true);
    assert.equal(resolveStale.current_revision, 5);
    assert.equal(resolveStale.diff.annotations_changed, true);

    // Invalid CSS syntax is rejected cleanly without incrementing revision
    const invalidCss = parseToolPayload(
      await server.handleRequest({
        jsonrpc: "2.0",
        id: 9,
        method: "tools/call",
        params: {
          name: "linoworx_patch_css",
          arguments: { base_rev: 5, css_patch: ".broken { color: red;" },
        },
      }),
    );
    assert.equal(invalidCss.applied, false);
    assert.equal(invalidCss.conflict, false);
    assert.equal(invalidCss.current_revision, 5);
    assert.ok(invalidCss.diagnostics.length > 0);
  } finally {
    fixture.cleanup();
  }
});

test("linoworx_export_bundle writes snapshot files", async () => {
  const fixture = createFixtureBridge();
  try {
    const server = new WorxMcpServer({ bridgeDir: fixture.dir });
    const exported = parseToolPayload(
      await server.handleRequest({
        jsonrpc: "2.0",
        id: 1,
        method: "tools/call",
        params: { name: "linoworx_export_bundle", arguments: { target_stack: "compose" } },
      }),
    );
    assert.equal(exported.exported, true);
    assert.equal(exported.target_stack, "compose");
    assert.equal(exported.revision, 1);
    for (const file of exported.files) {
      assert.ok(fs.existsSync(path.join(exported.bundle_dir, file)), `missing ${file}`);
    }
  } finally {
    fixture.cleanup();
  }
});
