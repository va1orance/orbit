#!/usr/bin/env node
/**
 * Orbit Subscription CLI / ACP Bridge (Zero-Dependency Node.js 18+)
 *
 * ToS-compliant local bridge for Termux (Android) or macOS/Linux.
 * Invokes official, unmodified vendor CLIs using your existing official OAuth login:
 *   - model: "claude-cli" -> Anthropic Claude Code CLI (`claude -p`) [Claude Pro/Max]
 *   - model: "codex-cli"  -> OpenAI Codex CLI (`codex exec`)         [ChatGPT Plus/Pro]
 *   - model: "gemini-cli" -> Google Gemini CLI (`gemini -p`)         [Google AI Pro/Ultra]
 *
 * Security:
 *   - Binds strictly to 127.0.0.1 by default (override with ORBIT_BRIDGE_HOST for WireGuard).
 *   - Requires Bearer token authentication (auto-generated if ORBIT_BRIDGE_TOKEN is unset).
 *
 * Usage (in Termux or desktop):
 *   pkg install nodejs-lts
 *   npm i -g @anthropic-ai/claude-code @openai/codex @google/gemini-cli
 *   node orbit-cli-bridge.mjs
 */
import http from 'node:http';
import crypto from 'node:crypto';
import { spawn } from 'node:child_process';

const HOST = process.env.ORBIT_BRIDGE_HOST || '127.0.0.1';
const PORT = parseInt(process.env.ORBIT_BRIDGE_PORT || '8787', 10);
const TOKEN = process.env.ORBIT_BRIDGE_TOKEN || crypto.randomBytes(24).toString('hex');

const CLI_MAP = {
  'claude-cli': { bin: 'claude', args: (prompt) => ['-p', prompt] },
  'codex-cli':  { bin: 'codex',  args: (prompt) => ['exec', prompt] },
  'gemini-cli': { bin: 'gemini', args: (prompt) => ['-p', prompt] },
};

function formatMessages(messages) {
  if (!Array.isArray(messages)) return '';
  return messages.map((m) => {
    const role = (m.role || 'user').toUpperCase();
    const content = Array.isArray(m.content)
      ? m.content.filter((c) => c.type === 'text').map((c) => c.text).join('\n')
      : String(m.content || '');
    return `[${role}]\n${content}`;
  }).join('\n\n');
}

function sendSse(res, deltaText, finishReason = null) {
  const payload = {
    id: 'orbit-cli-' + Date.now(),
    object: 'chat.completion.chunk',
    created: Math.floor(Date.now() / 1000),
    choices: [{
      index: 0,
      delta: deltaText ? { content: deltaText } : {},
      finish_reason: finishReason,
    }],
  };
  res.write(`data: ${JSON.stringify(payload)}\n\n`);
}

const server = http.createServer((req, res) => {
  const auth = req.headers.authorization || '';
  if (auth !== `Bearer ${TOKEN}`) {
    res.writeHead(401, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ error: 'Unauthorized' }));
    return;
  }

  if (req.method === 'GET' && req.url === '/v1/models') {
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({
      object: 'list',
      data: Object.keys(CLI_MAP).map((id) => ({ id, object: 'model' })),
    }));
    return;
  }

  if (req.method === 'POST' && req.url === '/v1/chat/completions') {
    let raw = '';
    req.on('data', (c) => {
      raw += c;
      if (raw.length > 2_000_000) req.destroy();
    });
    req.on('end', () => {
      let body;
      try { body = JSON.parse(raw); } catch {
        res.writeHead(400, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ error: 'Invalid JSON' }));
        return;
      }
      const model = String(body.model || 'claude-cli').trim();
      const spec = CLI_MAP[model] || CLI_MAP['claude-cli'];
      const prompt = formatMessages(body.messages);

      res.writeHead(200, {
        'Content-Type': 'text/event-stream; charset=utf-8',
        'Cache-Control': 'no-cache',
        'Connection': 'keep-alive',
      });

      const child = spawn(spec.bin, spec.args(prompt), {
        stdio: ['ignore', 'pipe', 'pipe'],
        env: process.env,
      });

      let stderr = '';
      child.stdout.on('data', (chunk) => sendSse(res, chunk.toString('utf8')));
      child.stderr.on('data', (chunk) => { stderr += chunk.toString('utf8'); });
      req.on('close', () => { try { child.kill('SIGTERM'); } catch {} });

      child.on('error', (err) => {
        sendSse(res, `CLI error (${spec.bin}): ${err.message}. Install & sign in via Termux first.`);
        sendSse(res, null, 'stop');
        res.write('data: [DONE]\n\n');
        res.end();
      });

      child.on('close', (code) => {
        if (code !== 0 && stderr.trim()) {
          sendSse(res, `\n[${spec.bin} exited ${code}: ${stderr.trim().slice(0, 300)}]`);
        }
        sendSse(res, null, 'stop');
        res.write('data: [DONE]\n\n');
        res.end();
      });
    });
    return;
  }

  res.writeHead(404);
  res.end('Not found');
});

server.listen(PORT, HOST, () => {
  console.log(`Orbit Subscription CLI Bridge listening on http://${HOST}:${PORT}/v1`);
  console.log(`Bearer Token: ${TOKEN}`);
  console.log(`Models: ${Object.keys(CLI_MAP).join(', ')}`);
});
