# VeloAgent — Optional GitHub Copilot SDK Bridge

Use your official **GitHub Copilot** subscription from **VeloAgent** without any model API key.

## Why a bridge?
The official `@github/copilot-sdk` runs on desktop/server OSes (wrapping the Copilot CLI runtime). Running this tiny bridge on your laptop/PC (or private Tailscale server) keeps everything 100% official and ToS-safe.

## Quick Setup
```bash
npm init -y
npm install @github/copilot-sdk
node server.mjs
```
1. Sign in to GitHub via OAuth Device Flow (`gho_` / `ghu_` token) or `gh auth token`.
2. Expose over HTTPS (e.g., Tailscale Serve / Cloudflare Tunnel) — never expose plain HTTP to the public internet.
3. In **VeloAgent → Settings → AI models → OpenAI-compatible**, set:
   - **Base URL:** `https://<your-bridge-host>/v1/`
   - **Key / Token:** your GitHub OAuth token (`gho_...` or `ghu_...`)

> **Tip:** Prefer **OpenRouter (1-Tap OAuth PKCE)** in **VeloAgent Hub** if you want zero setup and no laptop/server running.
