import { PartyRoom, type RpcResult } from "./partyRoom";
import { PresenceHub } from "./presenceHub";
import {
  CODE_LENGTH,
  generatePartyCode,
  getConfig,
  isAllowedOrigin,
  isValidCode,
  isValidUuid,
  normaliseCode,
  parseBearerToken,
  validateJoinRequest,
  type Env,
  type RuntimeConfig,
} from "./protocol";

export { PartyRoom, PresenceHub };

function withCors(response: Response, request: Request, cfg: RuntimeConfig, openPublic = false): Response {
  const headers = new Headers(response.headers);
  const origin = request.headers.get("Origin");
  if (openPublic) {
    headers.set("Access-Control-Allow-Origin", "*");
  } else if (origin && isAllowedOrigin(origin, cfg)) {
    headers.set("Access-Control-Allow-Origin", origin);
    headers.set("Vary", "Origin");
    headers.set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
    headers.set("Access-Control-Allow-Headers", "Content-Type, Authorization");
  }
  return new Response(response.body, { status: response.status, headers });
}

function json(status: number, data: unknown, extraHeaders?: Record<string, string>): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      "Content-Type": "application/json",
      ...extraHeaders,
    },
  });
}

function jsonError(status: number, error: string, message: string): Response {
  return json(status, { error, message });
}

function fromRpc(res: RpcResult<Record<string, unknown>>): Response {
  if (res.ok) return json(res.status, res.data);
  return jsonError(res.status, res.error, res.message);
}

async function readJsonBody(request: Request, maxBytes: number): Promise<{ ok: true; data: unknown } | { ok: false; response: Response }> {
  const contentLength = request.headers.get("Content-Length");
  if (contentLength && Number.parseInt(contentLength, 10) > maxBytes) {
    return { ok: false, response: jsonError(413, "request_too_large", "Request body is too large.") };
  }
  let text: string;
  try {
    text = await request.text();
  } catch {
    return { ok: false, response: jsonError(422, "invalid_json", "Could not read JSON body.") };
  }
  if (new TextEncoder().encode(text).byteLength > maxBytes) {
    return { ok: false, response: jsonError(413, "request_too_large", "Request body is too large.") };
  }
  try {
    return { ok: true, data: JSON.parse(text) };
  } catch {
    return { ok: false, response: jsonError(422, "invalid_json", "Malformed JSON body.") };
  }
}

function escapeHtml(s: string): string {
  return s
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;")
    .replaceAll("'", "&#39;");
}

function renderInvitePage(params: {
  active: boolean;
  code: string;
  origin: string;
  memberCount?: number;
  currentSongTitle?: string;
  currentSongArtist?: string;
}): string {
  const safeCode = escapeHtml(params.code);
  if (!params.active) {
    return `<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0">
<title>OpenBeats Listen Together - Party ${safeCode}</title>
<style>
  *{box-sizing:border-box;margin:0;padding:0}
  body{background:#0b0b0e;color:#f3f3f7;font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;min-height:100vh;display:flex;align-items:center;justify-content:center;padding:24px}
  .card{background:rgba(22,22,30,.85);backdrop-filter:blur(24px);-webkit-backdrop-filter:blur(24px);border:1px solid rgba(255,255,255,.08);border-radius:28px;max-width:440px;width:100%;padding:36px 28px;text-align:center;box-shadow:0 20px 50px rgba(0,0,0,.5)}
  .badge{display:inline-flex;align-items:center;gap:6px;background:rgba(255,82,82,.15);color:#ff8a80;font-size:13px;font-weight:600;padding:6px 14px;border-radius:9999px;margin-bottom:20px}
  .dot{width:8px;height:8px;background:#ff5252;border-radius:50%}
  h1{font-size:24px;font-weight:700;margin-bottom:8px}
  p{color:#9e9ea7;font-size:15px;line-height:1.5;margin-bottom:20px}
  .code{background:rgba(255,255,255,.04);border:1px solid rgba(255,255,255,.1);border-radius:18px;padding:16px 20px;margin-bottom:20px;font-family:ui-monospace,SFMono-Regular,Menlo,Consolas,monospace;font-size:32px;font-weight:800;letter-spacing:6px;color:#a1a1aa}
</style>
</head>
<body>
  <div class="card">
    <div class="badge"><span class="dot"></span><span>Party Inactive</span></div>
    <h1>Party Not Found</h1>
    <p>This party code has expired or does not exist on this server.</p>
    <div class="code">${safeCode}</div>
    <p style="font-size:13px;color:#71717a;margin-bottom:0">Ask the host for a new invite link.</p>
  </div>
</body>
</html>`;
  }

  const encodedCode = encodeURIComponent(params.code);
  const encodedOrigin = encodeURIComponent(params.origin);
  const openBeatsDeepLink = `openbeats://party/${encodedCode}?server=${encodedOrigin}`;
  // Fallback intent uses bitchord scheme so existing OpenBeats v1.12.x installs also open seamlessly.
  const intentUri = `intent://party/${encodedCode}?server=${encodedOrigin}#Intent;scheme=bitchord;end`;
  const songLine = params.currentSongTitle
    ? `<div class="song">${escapeHtml(params.currentSongTitle)}${params.currentSongArtist ? " — " + escapeHtml(params.currentSongArtist) : ""}</div>`
    : "";

  return `<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0">
<title>OpenBeats Listen Together - Party ${safeCode}</title>
<style>
  *{box-sizing:border-box;margin:0;padding:0}
  body{background:#0b0b0e;color:#f3f3f7;font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;min-height:100vh;display:flex;align-items:center;justify-content:center;padding:24px}
  .card{background:rgba(22,22,30,.85);backdrop-filter:blur(24px);-webkit-backdrop-filter:blur(24px);border:1px solid rgba(255,255,255,.08);border-radius:28px;max-width:440px;width:100%;padding:36px 28px;text-align:center;box-shadow:0 20px 50px rgba(0,0,0,.5)}
  .badge{display:inline-flex;align-items:center;gap:6px;background:rgba(251,79,103,.15);color:#ff8ea0;font-size:13px;font-weight:600;padding:6px 14px;border-radius:9999px;margin-bottom:20px}
  .dot{width:8px;height:8px;background:#00e676;border-radius:50%;box-shadow:0 0 8px #00e676}
  h1{font-size:24px;font-weight:700;margin-bottom:8px}
  .sub{color:#9e9ea7;font-size:15px;line-height:1.5;margin-bottom:24px}
  .code-box{background:rgba(255,255,255,.04);border:1px solid rgba(255,255,255,.1);border-radius:18px;padding:16px 20px;margin-bottom:24px}
  .label{font-size:12px;color:#71717a;text-transform:uppercase;letter-spacing:1.5px;margin-bottom:6px}
  .code{font-family:ui-monospace,SFMono-Regular,Menlo,Consolas,monospace;font-size:32px;font-weight:800;letter-spacing:6px;color:#fff}
  .song{font-size:14px;color:#d1d1d6;margin-top:10px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
  .btn{display:block;width:100%;padding:16px 24px;background:linear-gradient(135deg,#fb4f67 0%,#ff7a59 100%);color:#fff;font-size:16px;font-weight:600;text-decoration:none;border-radius:16px;box-shadow:0 8px 24px rgba(251,79,103,.3)}
  .note{margin-top:22px;font-size:13px;color:#71717a;line-height:1.5}
  .note a{color:#ff8ea0;text-decoration:none}
</style>
</head>
<body>
  <div class="card">
    <div class="badge"><span class="dot"></span><span>Listen Together • ${params.memberCount ?? 1} in party</span></div>
    <h1>Join the Music Party</h1>
    <p class="sub">Opening OpenBeats to sync playback in real time.</p>
    <div class="code-box">
      <div class="label">Party Code</div>
      <div class="code">${safeCode}</div>
      ${songLine}
    </div>
    <a class="btn" href="${escapeHtml(intentUri)}">Join Party in OpenBeats</a>
    <p class="note">
      Didn't open automatically? Tap the button above.<br>
      Don't have OpenBeats yet? <a href="https://github.com/30012005hari/OpenBeats/releases/latest" target="_blank" rel="noopener">Download it here</a>.
    </p>
  </div>
  <script>
    setTimeout(function() {
      if (/Android/i.test(navigator.userAgent)) {
        window.location.href = ${JSON.stringify(intentUri)};
      } else {
        window.location.href = ${JSON.stringify(openBeatsDeepLink)};
      }
    }, 100);
  </script>
</body>
</html>`;
}

function liveBadgeSvg(online: number): string {
  const value = String(online);
  const valueWidth = 8.25 * value.length + 24;
  const width = 124.25 + valueWidth;
  const valueX = (124.25 + valueWidth / 2) * 10;
  const textLen = 82.5 * value.length;
  return `<svg xmlns="http://www.w3.org/2000/svg" width="${width}" height="28" role="img" aria-label="LISTENING NOW: ${value}"><title>LISTENING NOW: ${value}</title><g shape-rendering="crispEdges"><rect width="124.25" height="28" fill="#0d1117"/><rect x="124.25" width="${valueWidth}" height="28" fill="#fb4f67"/></g><g fill="#fff" text-anchor="middle" font-family="Verdana,Geneva,DejaVu Sans,sans-serif" text-rendering="geometricPrecision" font-size="100"><text transform="scale(.1)" x="621.25" y="175" textLength="1002.5">LISTENING NOW</text><text transform="scale(.1)" x="${valueX}" y="175" textLength="${textLen}" font-weight="bold">${value}</text></g></svg>`;
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const cfg = getConfig(env);
    const url = new URL(request.url);
    const path = url.pathname;
    const method = request.method.toUpperCase();

    if (method === "OPTIONS") {
      const origin = request.headers.get("Origin");
      if (origin && !isAllowedOrigin(origin, cfg)) {
        return new Response("origin not allowed", { status: 403 });
      }
      return withCors(new Response(null, { status: 204 }), request, cfg);
    }

    try {
      // Root & Health
      if (method === "GET" && path === "/") {
        return withCors(
          json(200, { service: "openbeats-listen-together", ok: true, serverMs: Date.now() }),
          request,
          cfg,
          true,
        );
      }
      if (method === "GET" && path === "/healthz") {
        return withCors(json(200, { ok: true, serverMs: Date.now() }), request, cfg, true);
      }
      if (method === "GET" && path === "/api/time") {
        return withCors(json(200, { serverMs: Date.now() }), request, cfg, true);
      }

      // Open-app presence
      if (method === "POST" && path === "/api/presence") {
        const body = await readJsonBody(request, cfg.requestMaxBytes);
        if (!body.ok) return withCors(body.response, request, cfg);
        const obj = body.data as Record<string, unknown> | null;
        const id = typeof obj?.id === "string" ? obj.id.trim() : "";
        const platform = typeof obj?.platform === "string" ? obj.platform.trim() : "";
        const open = obj?.open;
        if (!isValidUuid(id)) {
          return withCors(jsonError(422, "invalid_id", "id must be a UUID."), request, cfg);
        }
        if (platform !== "android" && platform !== "pc" && platform !== "browser") {
          return withCors(jsonError(422, "invalid_platform", "platform must be android, pc or browser."), request, cfg);
        }
        if (typeof open !== "boolean") {
          return withCors(jsonError(422, "invalid_open", "open must be true or false."), request, cfg);
        }
        const origin = request.headers.get("Origin");
        if ((platform === "browser") !== Boolean(origin) || (origin && !isAllowedOrigin(origin, cfg))) {
          return withCors(
            jsonError(403, "origin_not_allowed", "Presence is only accepted from the apps and the web player."),
            request,
            cfg,
          );
        }
        const hub = env.PRESENCE_HUB.getByName("global");
        const intervalSec = await hub.ping(id.toLowerCase(), platform, open);
        return withCors(json(200, { intervalSec }), request, cfg);
      }

      if (method === "GET" && path === "/api/stats/live") {
        const hub = env.PRESENCE_HUB.getByName("global");
        const counts = await hub.counts();
        return withCors(json(200, counts, { "Cache-Control": "public, max-age=15" }), request, cfg, true);
      }

      if (method === "GET" && path === "/api/stats/live/badge.svg") {
        const hub = env.PRESENCE_HUB.getByName("global");
        const counts = await hub.counts();
        return withCors(
          new Response(liveBadgeSvg(counts.online), {
            status: 200,
            headers: {
              "Content-Type": "image/svg+xml;charset=utf-8",
              "Cache-Control": "no-cache, no-store, must-revalidate, max-age=0",
            },
          }),
          request,
          cfg,
          true,
        );
      }

      // POST /api/parties
      if (method === "POST" && path === "/api/parties") {
        const body = await readJsonBody(request, cfg.requestMaxBytes);
        if (!body.ok) return withCors(body.response, request, cfg);
        const valid = validateJoinRequest(body.data);
        if (!valid.ok) {
          return withCors(jsonError(422, "validation_error", valid.message), request, cfg);
        }
        for (let attempt = 0; attempt < 12; attempt++) {
          const code = generatePartyCode();
          const stub = env.PARTY_ROOM.getByName(code);
          const res = await stub.createParty(code, valid.value);
          if (res.ok || res.error !== "code_collision") {
            return withCors(fromRpc(res), request, cfg);
          }
        }
        return withCors(jsonError(503, "code_exhausted", "Could not allocate a party code."), request, cfg);
      }

      // Party WebSocket: GET /ws/parties/{code}
      const wsMatch = /^\/ws\/parties\/([^/]+)$/.exec(path);
      if (method === "GET" && wsMatch) {
        const code = normaliseCode(decodeURIComponent(wsMatch[1]));
        if (!isValidCode(code)) {
          return new Response("no such party", { status: 404 });
        }
        const stub = env.PARTY_ROOM.getByName(code);
        return stub.fetch(request);
      }

      // Party invite landing: GET /invite/{code}
      const inviteMatch = /^\/invite\/([^/]+)$/.exec(path);
      if (method === "GET" && inviteMatch) {
        const rawCode = decodeURIComponent(inviteMatch[1]);
        const code = normaliseCode(rawCode);
        const origin = cfg.publicOrigin || `${url.protocol}//${url.host}`;
        if (code.length !== CODE_LENGTH || !isValidCode(code)) {
          return new Response(renderInvitePage({ active: false, code: rawCode, origin }), {
            status: 400,
            headers: { "Content-Type": "text/html; charset=utf-8" },
          });
        }
        const stub = env.PARTY_ROOM.getByName(code);
        const info = await stub.getInviteInfo();
        if (!info.active) {
          return new Response(renderInvitePage({ active: false, code, origin }), {
            status: 404,
            headers: { "Content-Type": "text/html; charset=utf-8" },
          });
        }
        return new Response(
          renderInvitePage({
            active: true,
            code,
            origin,
            memberCount: info.memberCount,
            currentSongTitle: info.currentSongTitle,
            currentSongArtist: info.currentSongArtist,
          }),
          {
            status: 200,
            headers: { "Content-Type": "text/html; charset=utf-8" },
          },
        );
      }

      // Party REST routes: /api/parties/{code}[/action]
      const partyMatch = /^\/api\/parties\/([^/]+)(?:\/(join|preview|leave))?$/.exec(path);
      if (partyMatch) {
        const code = normaliseCode(decodeURIComponent(partyMatch[1]));
        const sub = partyMatch[2] ?? "";
        if (!isValidCode(code)) {
          return withCors(jsonError(404, "no_such_party", "No party with that code."), request, cfg);
        }
        const stub = env.PARTY_ROOM.getByName(code);

        if (method === "POST" && sub === "join") {
          const body = await readJsonBody(request, cfg.requestMaxBytes);
          if (!body.ok) return withCors(body.response, request, cfg);
          const valid = validateJoinRequest(body.data);
          if (!valid.ok) {
            return withCors(jsonError(422, "validation_error", valid.message), request, cfg);
          }
          const res = await stub.joinParty(valid.value, parseBearerToken(request.headers.get("Authorization")));
          return withCors(fromRpc(res), request, cfg);
        }

        if (method === "GET" && sub === "preview") {
          const res = await stub.previewParty();
          return withCors(fromRpc(res), request, cfg);
        }

        if (method === "GET" && sub === "") {
          const token = parseBearerToken(request.headers.get("Authorization"));
          if (!token) return withCors(jsonError(401, "unauthorized", "Missing bearer token."), request, cfg);
          const res = await stub.getParty(token);
          return withCors(fromRpc(res), request, cfg);
        }

        if (method === "POST" && sub === "leave") {
          const token = parseBearerToken(request.headers.get("Authorization"));
          if (!token) return withCors(jsonError(401, "unauthorized", "Missing bearer token."), request, cfg);
          const res = await stub.leaveParty(token);
          return withCors(fromRpc(res), request, cfg);
        }
      }

      return withCors(jsonError(404, "not_found", "Not found."), request, cfg);
    } catch (err) {
      console.error(JSON.stringify({ event: "unhandled_error", path, method, error: String(err) }));
      return withCors(jsonError(500, "server_error", "Internal server error."), request, cfg);
    }
  },
};
