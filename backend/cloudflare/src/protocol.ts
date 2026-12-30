export interface Env {
  PARTY_ROOM: DurableObjectNamespace<import("./partyRoom").PartyRoom>;
  PRESENCE_HUB: DurableObjectNamespace<import("./presenceHub").PresenceHub>;
  JAM_MAX_MEMBERS?: string;
  JAM_STATE_HEARTBEAT_MS?: string;
  JAM_PLAY_LEAD_MS?: string;
  JAM_DISCONNECT_GRACE_MS?: string;
  JAM_EMPTY_PARTY_TTL_MS?: string;
  JAM_PARTY_MAX_AGE_MS?: string;
  JAM_CONTROL_RATE_PER_SECOND?: string;
  JAM_FRAME_RATE_PER_SECOND?: string;
  JAM_MAX_UPCOMING_QUEUE?: string;
  JAM_MAX_QUEUE_LENGTH?: string;
  JAM_REQUEST_MAX_BYTES?: string;
  JAM_WEBSOCKET_MAX_BYTES?: string;
  JAM_PRESENCE_INTERVAL_SEC?: string;
  JAM_PRESENCE_GRACE_SEC?: string;
  JAM_ALLOWED_ORIGINS?: string;
  JAM_PUBLIC_ORIGIN?: string;
}

export interface RuntimeConfig {
  maxMembers: number;
  stateHeartbeatMs: number;
  playLeadMs: number;
  disconnectGraceMs: number;
  emptyPartyTtlMs: number;
  partyMaxAgeMs: number;
  controlRatePerSecond: number;
  frameRatePerSecond: number;
  maxUpcomingQueue: number;
  maxQueueLength: number;
  requestMaxBytes: number;
  webSocketMaxBytes: number;
  presenceIntervalSec: number;
  presenceGraceSec: number;
  allowedOrigins: string[];
  publicOrigin: string;
}

function intEnv(val: string | undefined, fallback: number): number {
  if (!val) return fallback;
  const n = Number.parseInt(val.trim(), 10);
  return Number.isFinite(n) ? n : fallback;
}

export function getConfig(env: Env): RuntimeConfig {
  const maxUpcomingQueue = intEnv(env.JAM_MAX_UPCOMING_QUEUE, 25);
  const allowedOrigins = (env.JAM_ALLOWED_ORIGINS ?? "")
    .split(",")
    .map((s) => s.trim())
    .filter(Boolean);
  return {
    maxMembers: intEnv(env.JAM_MAX_MEMBERS, 5),
    stateHeartbeatMs: Math.max(1000, intEnv(env.JAM_STATE_HEARTBEAT_MS, 5000)),
    playLeadMs: intEnv(env.JAM_PLAY_LEAD_MS, 350),
    disconnectGraceMs: intEnv(env.JAM_DISCONNECT_GRACE_MS, 45_000),
    emptyPartyTtlMs: intEnv(env.JAM_EMPTY_PARTY_TTL_MS, 120_000),
    partyMaxAgeMs: intEnv(env.JAM_PARTY_MAX_AGE_MS, 12 * 60 * 60 * 1000),
    controlRatePerSecond: intEnv(env.JAM_CONTROL_RATE_PER_SECOND, 25),
    frameRatePerSecond: intEnv(env.JAM_FRAME_RATE_PER_SECOND, 30),
    maxUpcomingQueue,
    maxQueueLength: intEnv(env.JAM_MAX_QUEUE_LENGTH, 1 + maxUpcomingQueue),
    requestMaxBytes: intEnv(env.JAM_REQUEST_MAX_BYTES, 16 * 1024),
    webSocketMaxBytes: intEnv(env.JAM_WEBSOCKET_MAX_BYTES, 16 * 1024),
    presenceIntervalSec: intEnv(env.JAM_PRESENCE_INTERVAL_SEC, 300),
    presenceGraceSec: intEnv(env.JAM_PRESENCE_GRACE_SEC, 90),
    allowedOrigins,
    publicOrigin: (env.JAM_PUBLIC_ORIGIN ?? "").trim().replace(/\/+$/, ""),
  };
}

export function isAllowedOrigin(origin: string, cfg: RuntimeConfig): boolean {
  return cfg.allowedOrigins.includes(origin);
}

// Server -> Client frame types
export const FRAME_WELCOME = "welcome";
export const FRAME_STATE = "state";
export const FRAME_QUEUE = "queue";
export const FRAME_MEMBERS = "members";
export const FRAME_PONG = "pong";
export const FRAME_ERROR = "error";
export const FRAME_BYE = "bye";
export const FRAME_ACTIVITY = "activity";

// Client -> Server frame types
export const FRAME_PING = "ping";
export const FRAME_CONTROL = "control";
export const FRAME_SYNC = "sync";
export const FRAME_SYNC_QUEUE = "syncQueue";
export const FRAME_REPORT = "report";

// Control actions
export const ACTION_PLAY = "play";
export const ACTION_PAUSE = "pause";
export const ACTION_SEEK = "seek";
export const ACTION_SET_TRACK = "setTrack";
export const ACTION_SET_QUEUE = "setQueue";
export const ACTION_QUEUE_ADD = "queueAdd";
export const ACTION_QUEUE_REMOVE = "queueRemove";
export const ACTION_QUEUE_CLEAR = "queueClear";
export const ACTION_QUEUE_MOVE = "queueMove";
export const ACTION_NEXT = "next";
export const ACTION_PREVIOUS = "previous";
export const ACTION_KICK = "kick";
export const ACTION_SET_MAX_MEMBERS = "setMaxMembers";
export const ACTION_SET_AUTOPLAY = "setAutoplay";
export const ACTION_SET_HOST_ONLY_CONTROL = "setHostOnlyControl";

export const CONTROL_ACTIONS = new Set<string>([
  ACTION_PLAY,
  ACTION_PAUSE,
  ACTION_SEEK,
  ACTION_SET_TRACK,
  ACTION_SET_QUEUE,
  ACTION_QUEUE_ADD,
  ACTION_QUEUE_REMOVE,
  ACTION_QUEUE_CLEAR,
  ACTION_QUEUE_MOVE,
  ACTION_NEXT,
  ACTION_PREVIOUS,
  ACTION_SET_AUTOPLAY,
]);

export const SOCKET_PROTOCOL = "bitchord.v1";
export const SOCKET_TOKEN_PREFIX = "bitchord.token.";

export const CODE_ALPHABET = "0123456789ABCDEFGHJKMNPQRSTUVWXYZ";
export const CODE_LENGTH = 6;

export function generatePartyCode(): string {
  const buf = new Uint8Array(CODE_LENGTH);
  crypto.getRandomValues(buf);
  let out = "";
  for (let i = 0; i < CODE_LENGTH; i++) {
    out += CODE_ALPHABET[buf[i] % CODE_ALPHABET.length];
  }
  return out;
}

export function normaliseCode(raw: string): string {
  const upper = raw.trim().toUpperCase();
  let out = "";
  for (let i = 0; i < upper.length; i++) {
    const ch = upper[i];
    if (!/[A-Z0-9]/.test(ch)) continue;
    if (ch === "I" || ch === "L") out += "1";
    else if (ch === "O") out += "0";
    else out += ch;
  }
  return out;
}

export function isValidCode(code: string): boolean {
  if (code.length !== CODE_LENGTH) return false;
  for (let i = 0; i < CODE_LENGTH; i++) {
    if (!CODE_ALPHABET.includes(code[i])) return false;
  }
  return true;
}

export function randomHex(bytes: number): string {
  const buf = new Uint8Array(bytes);
  crypto.getRandomValues(buf);
  let hex = "";
  for (let i = 0; i < buf.length; i++) {
    hex += buf[i].toString(16).padStart(2, "0");
  }
  return hex;
}

/** Constant-time string comparison using SHA-256 digests so lengths never leak. */
export async function constantTimeEqual(a: string, b: string): Promise<boolean> {
  const enc = new TextEncoder();
  const [ha, hb] = await Promise.all([
    crypto.subtle.digest("SHA-256", enc.encode(a)),
    crypto.subtle.digest("SHA-256", enc.encode(b)),
  ]);
  const ba = new Uint8Array(ha);
  const bb = new Uint8Array(hb);
  let diff = 0;
  for (let i = 0; i < ba.length; i++) {
    diff |= ba[i] ^ bb[i];
  }
  return diff === 0;
}

export interface JoinRequest {
  userId: string;
  deviceId: string;
  displayName: string;
  avatarUrl?: string | null;
  maxMembers?: number | null;
  autoplayEnabled?: boolean | null;
}

export function validateJoinRequest(raw: unknown): { ok: true; value: JoinRequest } | { ok: false; message: string } {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) {
    return { ok: false, message: "Request body must be a JSON object." };
  }
  const obj = raw as Record<string, unknown>;
  const userId = typeof obj.userId === "string" ? obj.userId.trim() : "";
  if (!userId || userId.length > 128) {
    return { ok: false, message: "userId must be between 1 and 128 characters" };
  }
  const deviceId = typeof obj.deviceId === "string" ? obj.deviceId.trim() : "";
  if (!deviceId || deviceId.length > 128) {
    return { ok: false, message: "deviceId must be between 1 and 128 characters" };
  }
  const displayName = typeof obj.displayName === "string" ? obj.displayName.trim() : "";
  if (!displayName || displayName.length > 80) {
    return { ok: false, message: "displayName must be between 1 and 80 characters" };
  }

  let avatarUrl: string | null = null;
  if (typeof obj.avatarUrl === "string") {
    const trimmed = obj.avatarUrl.trim();
    if (trimmed.length > 0) {
      if (trimmed.length > 1000) {
        return { ok: false, message: "avatarUrl must not exceed 1000 characters" };
      }
      if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
        return { ok: false, message: "avatarUrl must be an http(s) URL" };
      }
      avatarUrl = trimmed;
    }
  } else if (obj.avatarUrl !== undefined && obj.avatarUrl !== null) {
    return { ok: false, message: "avatarUrl must be a string" };
  }

  let maxMembers: number | null = null;
  if (obj.maxMembers !== undefined && obj.maxMembers !== null) {
    if (typeof obj.maxMembers !== "number" || !Number.isInteger(obj.maxMembers) || obj.maxMembers < 2 || obj.maxMembers > 10) {
      return { ok: false, message: "maxMembers must be between 2 and 10" };
    }
    maxMembers = obj.maxMembers;
  }

  let autoplayEnabled: boolean | null = null;
  if (obj.autoplayEnabled !== undefined && obj.autoplayEnabled !== null) {
    if (typeof obj.autoplayEnabled !== "boolean") {
      return { ok: false, message: "autoplayEnabled must be a boolean" };
    }
    autoplayEnabled = obj.autoplayEnabled;
  }

  return {
    ok: true,
    value: { userId, deviceId, displayName, avatarUrl, maxMembers, autoplayEnabled },
  };
}

export interface Track {
  videoId: string;
  title: string;
  artist: string;
  thumbnailUrl?: string | null;
  durationMs?: number | null;
  fromAutoplay: boolean;
}

export function trackFromWire(raw: unknown): Track | null {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return null;
  const obj = raw as Record<string, unknown>;
  let videoId = typeof obj.videoId === "string" ? obj.videoId : "";
  if (!videoId) return null;
  if (videoId.length > 128) videoId = videoId.slice(0, 128);

  let title = typeof obj.title === "string" ? obj.title : "";
  if (title.length > 300) title = title.slice(0, 300);

  let artist = typeof obj.artist === "string" ? obj.artist : "";
  if (artist.length > 300) artist = artist.slice(0, 300);

  let thumbnailUrl: string | undefined;
  if (typeof obj.thumbnailUrl === "string" && obj.thumbnailUrl.length > 0) {
    thumbnailUrl = obj.thumbnailUrl.length > 1000 ? obj.thumbnailUrl.slice(0, 1000) : obj.thumbnailUrl;
  }

  let durationMs: number | undefined;
  if (typeof obj.durationMs === "number" && Number.isFinite(obj.durationMs) && obj.durationMs > 0) {
    durationMs = Math.trunc(obj.durationMs);
  }

  const fromAutoplay = obj.fromAutoplay === true;
  const track: Track = { videoId, title, artist, fromAutoplay };
  if (thumbnailUrl !== undefined) track.thumbnailUrl = thumbnailUrl;
  if (durationMs !== undefined) track.durationMs = durationMs;
  return track;
}

export function parseBearerToken(header: string | null): string {
  if (!header) return "";
  const idx = header.indexOf(" ");
  if (idx <= 0) return "";
  const scheme = header.slice(0, idx);
  if (scheme.toLowerCase() !== "bearer") return "";
  return header.slice(idx + 1).trim();
}

export function parseSocketToken(req: Request): string {
  const bearer = parseBearerToken(req.headers.get("Authorization"));
  if (bearer) return bearer;
  const protoHeader = req.headers.get("Sec-WebSocket-Protocol") ?? "";
  for (const part of protoHeader.split(",")) {
    const trimmed = part.trim();
    if (trimmed.startsWith(SOCKET_TOKEN_PREFIX)) {
      return trimmed.slice(SOCKET_TOKEN_PREFIX.length);
    }
  }
  return "";
}

export function offersSocketProtocol(req: Request): boolean {
  const protoHeader = req.headers.get("Sec-WebSocket-Protocol") ?? "";
  return protoHeader
    .split(",")
    .map((s) => s.trim())
    .includes(SOCKET_PROTOCOL);
}

export function isValidUuid(s: string): boolean {
  return /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(s);
}
