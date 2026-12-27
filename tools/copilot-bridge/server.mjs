import http from "node:http";
import { CopilotClient } from "@github/copilot-sdk";

/**
 * Optional local/self-hosted bridge exposing the official GitHub Copilot SDK
 * as an OpenAI-compatible endpoint for VeloAgent (no model API key needed).
 *
 * Authentication: pass the user's official GitHub OAuth token (gho_ / ghu_)
 * in `Authorization: Bearer <token>` on each request.
 */
const PORT = Number(process.env.PORT || 8788);
const DEFAULT_MODEL = process.env.COPILOT_MODEL || "gpt-5.4";

const readBody = (req) =>
  new Promise((resolve, reject) => {
    let data = "";
    req.on("data", (chunk) => {
      data += chunk;
      if (data.length > 2_000_000) reject(new Error("Payload too large"));
    });
    req.on("end", () => resolve(data));
    req.on("error", reject);
  });

const sendJson = (res, status, obj) => {
  res.writeHead(status, { "Content-Type": "application/json; charset=utf-8" });
  res.end(JSON.stringify(obj));
};

const server = http.createServer(async (req, res) => {
  try {
    if (req.method === "GET" && req.url === "/health") {
      return sendJson(res, 200, { ok: true, service: "veloagent-copilot-bridge" });
    }
    if (req.method === "GET" && req.url === "/v1/models") {
      return sendJson(res, 200, {
        object: "list",
        data: [{ id: DEFAULT_MODEL, object: "model", owned_by: "github-copilot" }],
      });
    }
    if (req.method === "POST" && req.url === "/v1/chat/completions") {
      const auth = req.headers.authorization || "";
      const token = auth.startsWith("Bearer ") ? auth.slice(7).trim() : "";
      if (!token) {
        return sendJson(res, 401, { error: { message: "Missing GitHub OAuth token (gho_/ghu_)." } });
      }
      const body = JSON.parse((await readBody(req)) || "{}");
      const messages = Array.isArray(body.messages) ? body.messages : [];
      const prompt = messages
        .map((m) => `${(m.role || "user").toUpperCase()}: ${typeof m.content === "string" ? m.content : JSON.stringify(m.content)}`)
        .join("\n\n");
      const model = body.model || DEFAULT_MODEL;

      const client = new CopilotClient({
        gitHubToken: token,
        useLoggedInUser: false,
      });
      await client.start();
      try {
        const session = await client.createSession({ model });
        const reply = await session.sendAndWait({ prompt });
        const text =
          reply?.data?.content ??
          reply?.content ??
          (typeof reply === "string" ? reply : JSON.stringify(reply));
        return sendJson(res, 200, {
          id: `chatcmpl-${Date.now()}`,
          object: "chat.completion",
          created: Math.floor(Date.now() / 1000),
          model,
          choices: [{ index: 0, message: { role: "assistant", content: text }, finish_reason: "stop" }],
        });
      } finally {
        await client.stop().catch(() => {});
      }
    }
    return sendJson(res, 404, { error: { message: "Not found" } });
  } catch (err) {
    return sendJson(res, 500, { error: { message: err?.message || "Bridge error" } });
  }
});

server.listen(PORT, "127.0.0.1", () => {
  console.log(`VeloAgent Copilot Bridge listening on http://127.0.0.1:${PORT}/v1/`);
});
