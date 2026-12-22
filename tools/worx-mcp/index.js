#!/usr/bin/env node
import readline from "node:readline";
import { WorxMcpServer } from "./server.js";

const server = new WorxMcpServer({
  bridgeDir: process.env.BRIDGE_DIR || ".opencode/ui_bridge",
  tabletUrl: process.env.TABLET_URL || "",
  pairingToken: process.env.WORX_PAIRING_TOKEN || "",
  protocol: process.env.MCP_PROTOCOL || "auto",
});

const rl = readline.createInterface({
  input: process.stdin,
  crlfDelay: Infinity,
});

function send(message) {
  process.stdout.write(`${JSON.stringify(message)}\n`);
}

rl.on("line", async (line) => {
  const trimmed = line.trim();
  if (!trimmed) return;
  let request;
  try {
    request = JSON.parse(trimmed);
  } catch {
    send({
      jsonrpc: "2.0",
      id: null,
      error: { code: -32700, message: "Parse error" },
    });
    return;
  }

  const response = await server.handleRequest(request);
  if (response !== null) {
    send(response);
  }
});
