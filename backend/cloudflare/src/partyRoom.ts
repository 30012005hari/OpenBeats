import { DurableObject } from "cloudflare:workers";
import {
  ACTION_KICK,
  ACTION_NEXT,
  ACTION_PAUSE,
  ACTION_PLAY,
  ACTION_PREVIOUS,
  ACTION_QUEUE_ADD,
  ACTION_QUEUE_CLEAR,
  ACTION_QUEUE_MOVE,
  ACTION_QUEUE_REMOVE,
  ACTION_SEEK,
  ACTION_SET_AUTOPLAY,
  ACTION_SET_HOST_ONLY_CONTROL,
  ACTION_SET_MAX_MEMBERS,
  ACTION_SET_QUEUE,
  ACTION_SET_TRACK,
  CONTROL_ACTIONS,
  FRAME_ACTIVITY,
  FRAME_BYE,
  FRAME_CONTROL,
  FRAME_ERROR,
  FRAME_MEMBERS,
  FRAME_PING,
  FRAME_PONG,
  FRAME_QUEUE,
  FRAME_REPORT,
  FRAME_STATE,
  FRAME_SYNC,
  FRAME_SYNC_QUEUE,
  FRAME_WELCOME,
  SOCKET_PROTOCOL,
  constantTimeEqual,
  getConfig,
  isAllowedOrigin,
  offersSocketProtocol,
  parseSocketToken,
  randomHex,
  trackFromWire,
  type Env,
  type JoinRequest,
  type RuntimeConfig,
  type Track,
} from "./protocol";

interface MemberRecord {
  memberId: string;
  userId: string;
  deviceId: string;
  displayName: string;
  avatarUrl: string | null;
  token: string;
  isHost: boolean;
  connected: boolean;
  joinedAtMs: number;
  lastSeenMs: number;
}

interface PlaybackRecord {
  track: Track | null;
  queue: Track[];
  queueIndex: number;
  isPlaying: boolean;
  positionMs: number;
  anchorMs: number;
  seq: number;
  queueSeq: number;
  updatedBy: string | null;
  updatedAtMs: number;
  startedBy: string | null;
  startedByName: string | null;
  autoplayEnabled: boolean;
}

interface PartyRecord {
  code: string;
  members: Record<string, MemberRecord>;
  playback: PlaybackRecord;
  maxMembers: number;
  hostOnlyControl: boolean;
  createdAtMs: number;
  touchedAtMs: number;
  emptySinceMs: number | null;
}

export interface RpcError {
  ok: false;
  status: number;
  error: string;
  message: string;
}

export type RpcResult<T> = { ok: true; status: number; data: T } | RpcError;

interface Bucket {
  tokens: number;
  atMs: number;
}

interface SocketAttachment {
  memberId: string;
}

function positionAt(p: PlaybackRecord, serverMs: number): number {
  if (!p.isPlaying) return p.positionMs;
  const elapsed = Math.max(0, serverMs - p.anchorMs);
  const pos = p.positionMs + elapsed;
  if (p.track?.durationMs && p.track.durationMs > 0 && pos > p.track.durationMs) {
    return p.track.durationMs;
  }
  return pos;
}

function nearestIndexOf(queue: Track[], videoId: string, around: number): number {
  if (around + 1 >= 0 && around + 1 < queue.length && queue[around + 1].videoId === videoId) {
    return around + 1;
  }
  if (around - 1 >= 0 && around - 1 < queue.length && queue[around - 1].videoId === videoId) {
    return around - 1;
  }
  let best = -1;
  let bestDist = 0;
  for (let i = 0; i < queue.length; i++) {
    if (queue[i].videoId !== videoId) continue;
    let dist = i - around;
    if (dist < 0) dist = -dist * 2 + 1;
    if (best === -1 || dist < bestDist) {
      best = i;
      bestDist = dist;
    }
  }
  return best;
}

function withoutQueuedAutoplay(queue: Track[], queueIndex: number, tracks: Track[]): Track[] {
  const waiting = new Set<string>();
  for (let i = Math.max(0, queueIndex + 1); i < queue.length; i++) {
    waiting.add(queue[i].videoId);
  }
  const out: Track[] = [];
  for (const t of tracks) {
    if (t.fromAutoplay) {
      if (waiting.has(t.videoId)) continue;
      waiting.add(t.videoId);
    }
    out.push(t);
  }
  return out;
}

function upcomingIndexOf(p: PlaybackRecord, videoId: string): number {
  for (let i = Math.max(0, p.queueIndex + 1); i < p.queue.length; i++) {
    if (p.queue[i].videoId === videoId) return i;
  }
  return -1;
}

function memberToWire(m: MemberRecord) {
  return {
    memberId: m.memberId,
    userId: m.userId,
    displayName: m.displayName,
    avatarUrl: m.avatarUrl,
    isHost: m.isHost,
    connected: m.connected,
    joinedAtMs: m.joinedAtMs,
    lastSeenMs: m.lastSeenMs,
  };
}

function playbackToWire(p: PlaybackRecord, serverMs: number) {
  return {
    seq: p.seq,
    track: p.track,
    queueSeq: p.queueSeq,
    queueIndex: p.queueIndex,
    queueLength: p.queue.length,
    isPlaying: p.isPlaying,
    positionMs: p.positionMs,
    anchorMs: p.anchorMs,
    effectivePositionMs: positionAt(p, serverMs),
    updatedBy: p.updatedBy,
    startedBy: p.startedBy,
    startedByName: p.startedByName,
    autoplayEnabled: p.autoplayEnabled,
    updatedAtMs: p.updatedAtMs,
  };
}

function queueToWire(p: PlaybackRecord) {
  return {
    seq: p.queueSeq,
    index: p.queueIndex,
    items: p.queue,
  };
}

function orderedMembers(party: PartyRecord): MemberRecord[] {
  return Object.values(party.members).sort((a, b) => a.joinedAtMs - b.joinedAtMs);
}

function partyToWire(party: PartyRecord, now: number) {
  return {
    code: party.code,
    createdAtMs: party.createdAtMs,
    maxMembers: party.maxMembers,
    hostOnlyControl: party.hostOnlyControl,
    members: orderedMembers(party).map(memberToWire),
    playback: playbackToWire(party.playback, now),
    queue: queueToWire(party.playback),
    serverMs: now,
  };
}

function stateFrame(party: PartyRecord, now: number) {
  return {
    type: FRAME_STATE,
    playback: playbackToWire(party.playback, now),
    serverMs: now,
  };
}

function queueFrame(party: PartyRecord, now: number) {
  return {
    type: FRAME_QUEUE,
    queue: queueToWire(party.playback),
    serverMs: now,
  };
}

function membersFrame(party: PartyRecord, now: number) {
  return {
    type: FRAME_MEMBERS,
    members: orderedMembers(party).map(memberToWire),
    maxMembers: party.maxMembers,
    hostOnlyControl: party.hostOnlyControl,
    serverMs: now,
  };
}

function activityFrame(member: MemberRecord, action: string, frame: Record<string, unknown>, now: number) {
  let detail = action;
  const trackTitle = (raw: unknown): string => {
    if (raw && typeof raw === "object" && !Array.isArray(raw)) {
      const t = (raw as Record<string, unknown>).title;
      if (typeof t === "string") return t;
    }
    return "";
  };
  switch (action) {
    case ACTION_SET_TRACK: {
      const title = trackTitle(frame.track);
      if (title) detail = `Changed the song to "${title}"`;
      break;
    }
    case ACTION_QUEUE_ADD: {
      if (Array.isArray(frame.tracks) && frame.tracks.length > 0) {
        const title = trackTitle(frame.tracks[0]);
        if (title) {
          detail =
            frame.tracks.length === 1
              ? `Added "${title}" to the queue`
              : `Added "${title}" and ${frame.tracks.length - 1} more to the queue`;
        }
      }
      break;
    }
    case ACTION_SET_QUEUE:
      if (Array.isArray(frame.queue)) detail = `Replaced the queue with ${frame.queue.length} tracks`;
      break;
    case ACTION_QUEUE_REMOVE:
      detail = "Removed a track from the queue";
      break;
    case ACTION_QUEUE_CLEAR:
      detail = "Cleared upcoming tracks";
      break;
    case ACTION_QUEUE_MOVE:
      detail = "Reordered the upcoming queue";
      break;
    case ACTION_NEXT:
      detail = "Skipped to the next song";
      break;
    case ACTION_PREVIOUS:
      detail = "Went back to the previous song";
      break;
    case ACTION_PLAY:
      detail = "Started playback";
      break;
    case ACTION_PAUSE:
      detail = "Paused playback";
      break;
    case ACTION_SEEK:
      detail = "Changed the playback position";
      break;
    case ACTION_KICK:
      detail = "Removed a listener from the party";
      break;
    case ACTION_SET_MAX_MEMBERS:
      detail = "Changed the party size";
      break;
    case ACTION_SET_AUTOPLAY:
      detail = "Changed AutoPlay";
      break;
  }
  return { type: FRAME_ACTIVITY, action, by: member.displayName, detail, atMs: now };
}

export class PartyRoom extends DurableObject<Env> {
  private party: PartyRecord | null = null;
  private controlBuckets = new Map<string, Bucket>();
  private frameBuckets = new Map<string, Bucket>();

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    ctx.blockConcurrencyWhile(async () => {
      this.ctx.storage.sql.exec(`
        CREATE TABLE IF NOT EXISTS party_state (
          id INTEGER PRIMARY KEY CHECK (id = 1),
          data TEXT NOT NULL
        )
      `);
      this.loadState();
    });
  }

  private get cfg(): RuntimeConfig {
    return getConfig(this.env);
  }

  private loadState(): void {
    const rows = this.ctx.storage.sql
      .exec<{ data: string }>("SELECT data FROM party_state WHERE id = 1")
      .toArray();
    if (rows.length > 0) {
      this.party = JSON.parse(rows[0].data) as PartyRecord;
    } else {
      this.party = null;
    }
  }

  private saveState(): void {
    if (!this.party) {
      this.ctx.storage.sql.exec("DELETE FROM party_state WHERE id = 1");
      return;
    }
    this.ctx.storage.sql.exec(
      "INSERT OR REPLACE INTO party_state (id, data) VALUES (1, ?)",
      JSON.stringify(this.party),
    );
  }

  private isExpired(party: PartyRecord, now: number): boolean {
    const cfg = this.cfg;
    if (now - party.createdAtMs > cfg.partyMaxAgeMs) return true;
    if (party.emptySinceMs !== null && now - party.emptySinceMs > cfg.emptyPartyTtlMs) return true;
    return false;
  }

  private ensureFresh(now: number): PartyRecord | null {
    if (!this.party) return null;
    if (this.isExpired(this.party, now)) {
      this.clearParty();
      return null;
    }
    return this.party;
  }

  private clearParty(): void {
    this.party = null;
    this.saveState();
    for (const ws of this.ctx.getWebSockets()) {
      try {
        ws.close(1000, "party_expired");
      } catch {
        // Socket may already be closing.
      }
    }
    this.controlBuckets.clear();
    this.frameBuckets.clear();
  }

  private refreshEmptiness(party: PartyRecord, now: number): void {
    const anyConnected = Object.values(party.members).some((m) => m.connected);
    if (anyConnected) {
      party.emptySinceMs = null;
    } else if (party.emptySinceMs === null) {
      party.emptySinceMs = now;
    }
  }

  private removeMember(party: PartyRecord, memberId: string, now: number): MemberRecord | null {
    const m = party.members[memberId];
    if (!m) return null;
    delete party.members[memberId];
    this.controlBuckets.delete(memberId);
    this.frameBuckets.delete(memberId);
    if (m.isHost) {
      const remaining = orderedMembers(party);
      if (remaining.length > 0) remaining[0].isHost = true;
    }
    party.touchedAtMs = now;
    this.refreshEmptiness(party, now);
    return m;
  }

  private async authenticate(party: PartyRecord, token: string): Promise<MemberRecord | null> {
    if (!token) return null;
    for (const m of Object.values(party.members)) {
      if (await constantTimeEqual(m.token, token)) return m;
    }
    return null;
  }

  private spendBucket(map: Map<string, Bucket>, memberId: string, ratePerSec: number, now: number): boolean {
    const current = map.get(memberId) ?? { tokens: ratePerSec, atMs: now };
    const elapsedS = Math.max(0, (now - current.atMs) / 1000);
    const next = Math.min(ratePerSec, current.tokens + elapsedS * ratePerSec);
    if (next < 1) {
      map.set(memberId, { tokens: next, atMs: now });
      return false;
    }
    map.set(memberId, { tokens: next - 1, atMs: now });
    return true;
  }

  private broadcast(payload: unknown, excludeMemberId = ""): void {
    const encoded = JSON.stringify(payload);
    for (const ws of this.ctx.getWebSockets()) {
      const att = ws.deserializeAttachment() as SocketAttachment | null;
      if (excludeMemberId && att?.memberId === excludeMemberId) continue;
      try {
        ws.send(encoded);
      } catch {
        // Closed socket will be cleaned up on close event / alarm.
      }
    }
  }

  private sendToMember(memberId: string, payload: unknown): void {
    const encoded = JSON.stringify(payload);
    for (const ws of this.ctx.getWebSockets(memberId)) {
      try {
        ws.send(encoded);
      } catch {
        // Ignore broken sockets.
      }
    }
  }

  private closeMember(memberId: string, reason: string): void {
    for (const ws of this.ctx.getWebSockets(memberId)) {
      try {
        ws.close(1000, reason);
      } catch {
        // Ignore.
      }
    }
  }

  private async scheduleNextAlarm(): Promise<void> {
    const now = Date.now();
    if (!this.party) {
      await this.ctx.storage.deleteAlarm();
      return;
    }
    const cfg = this.cfg;
    const sockets = this.ctx.getWebSockets();
    if (sockets.length > 0) {
      await this.ctx.storage.setAlarm(now + cfg.stateHeartbeatMs);
      return;
    }
    const emptyBase = this.party.emptySinceMs ?? now;
    const emptyDue = emptyBase + cfg.emptyPartyTtlMs;
    const ageDue = this.party.createdAtMs + cfg.partyMaxAgeMs;
    const due = Math.min(emptyDue, ageDue);
    await this.ctx.storage.setAlarm(Math.max(now + 1000, due));
  }

  async alarm(): Promise<void> {
    const now = Date.now();
    const party = this.ensureFresh(now);
    if (!party) {
      await this.ctx.storage.deleteAlarm();
      return;
    }

    const cfg = this.cfg;
    // Sync actual connected state against live hibernatable sockets.
    const liveIds = new Set<string>();
    for (const ws of this.ctx.getWebSockets()) {
      const att = ws.deserializeAttachment() as SocketAttachment | null;
      if (att?.memberId) liveIds.add(att.memberId);
    }
    let membersChanged = false;
    for (const m of Object.values(party.members)) {
      const isLive = liveIds.has(m.memberId);
      if (m.connected && !isLive) {
        m.connected = false;
        m.lastSeenMs = now;
        membersChanged = true;
      }
    }

    // Expire disconnected members past grace window.
    for (const m of Object.values(party.members)) {
      if (!m.connected && now - m.lastSeenMs > cfg.disconnectGraceMs) {
        this.removeMember(party, m.memberId, now);
        membersChanged = true;
      }
    }
    this.refreshEmptiness(party, now);

    if (this.isExpired(party, now)) {
      this.clearParty();
      await this.ctx.storage.deleteAlarm();
      return;
    }

    if (membersChanged) {
      this.saveState();
      this.broadcast(membersFrame(party, now));
    }

    if (liveIds.size > 0) {
      this.broadcast(stateFrame(party, now));
    }

    await this.scheduleNextAlarm();
  }

  // --- RPC methods for REST API ---

  async createParty(code: string, req: JoinRequest): Promise<RpcResult<Record<string, unknown>>> {
    const now = Date.now();
    const existing = this.ensureFresh(now);
    if (existing) {
      return { ok: false, status: 409, error: "code_collision", message: "Party code already active." };
    }
    const cfg = this.cfg;
    const maxMembers = req.maxMembers ?? cfg.maxMembers;
    const party: PartyRecord = {
      code,
      members: {},
      playback: {
        track: null,
        queue: [],
        queueIndex: -1,
        isPlaying: false,
        positionMs: 0,
        anchorMs: now,
        seq: 0,
        queueSeq: 0,
        updatedBy: null,
        updatedAtMs: now,
        startedBy: null,
        startedByName: null,
        autoplayEnabled: req.autoplayEnabled ?? false,
      },
      maxMembers: maxMembers >= 2 && maxMembers <= 10 ? maxMembers : 5,
      hostOnlyControl: false,
      createdAtMs: now,
      touchedAtMs: now,
      emptySinceMs: now,
    };

    const member: MemberRecord = {
      memberId: randomHex(8),
      userId: req.userId,
      deviceId: req.deviceId,
      displayName: req.displayName,
      avatarUrl: req.avatarUrl ?? null,
      token: randomHex(24),
      isHost: true,
      connected: false,
      joinedAtMs: now,
      lastSeenMs: now,
    };
    party.members[member.memberId] = member;
    this.party = party;
    this.saveState();
    await this.scheduleNextAlarm();

    return {
      ok: true,
      status: 201,
      data: {
        code: party.code,
        token: member.token,
        you: memberToWire(member),
        party: partyToWire(party, now),
      },
    };
  }

  async joinParty(req: JoinRequest, rejoinToken: string): Promise<RpcResult<Record<string, unknown>>> {
    const now = Date.now();
    const party = this.ensureFresh(now);
    if (!party) {
      return { ok: false, status: 404, error: "no_such_party", message: "No party with that code." };
    }

    for (const m of Object.values(party.members)) {
      if (m.deviceId === req.deviceId) {
        const match = rejoinToken.length > 0 && (await constantTimeEqual(m.token, rejoinToken));
        if (!match) {
          return {
            ok: false,
            status: 401,
            error: "rejoin_denied",
            message: "This device is already in that party. Rejoin from the app it was joined from.",
          };
        }
        m.displayName = req.displayName;
        m.avatarUrl = req.avatarUrl ?? null;
        m.userId = req.userId;
        m.lastSeenMs = now;
        party.touchedAtMs = now;
        this.saveState();
        return {
          ok: true,
          status: 200,
          data: {
            code: party.code,
            token: m.token,
            you: memberToWire(m),
            party: partyToWire(party, now),
          },
        };
      }
    }

    const memberCount = Object.keys(party.members).length;
    if (memberCount >= party.maxMembers) {
      return {
        ok: false,
        status: 409,
        error: "party_full",
        message: `This party is full (${party.maxMembers} devices).`,
      };
    }

    const member: MemberRecord = {
      memberId: randomHex(8),
      userId: req.userId,
      deviceId: req.deviceId,
      displayName: req.displayName,
      avatarUrl: req.avatarUrl ?? null,
      token: randomHex(24),
      isHost: memberCount === 0,
      connected: false,
      joinedAtMs: now,
      lastSeenMs: now,
    };
    party.members[member.memberId] = member;
    party.touchedAtMs = now;
    this.saveState();
    await this.scheduleNextAlarm();

    return {
      ok: true,
      status: 200,
      data: {
        code: party.code,
        token: member.token,
        you: memberToWire(member),
        party: partyToWire(party, now),
      },
    };
  }

  async previewParty(): Promise<RpcResult<Record<string, unknown>>> {
    const now = Date.now();
    const party = this.ensureFresh(now);
    if (!party) {
      return { ok: false, status: 404, error: "no_such_party", message: "No party with that code." };
    }
    const ordered = orderedMembers(party);
    let hostName = "";
    const members = ordered.map((m) => {
      if (m.isHost) hostName = m.displayName;
      return { displayName: m.displayName, avatarUrl: m.avatarUrl, isHost: m.isHost };
    });
    return {
      ok: true,
      status: 200,
      data: {
        code: party.code,
        hostName,
        memberCount: ordered.length,
        maxMembers: party.maxMembers,
        isFull: ordered.length >= party.maxMembers,
        members,
      },
    };
  }

  async getParty(token: string): Promise<RpcResult<Record<string, unknown>>> {
    const now = Date.now();
    const party = this.ensureFresh(now);
    if (!party) {
      return { ok: false, status: 404, error: "no_such_party", message: "No party with that code." };
    }
    const member = await this.authenticate(party, token);
    if (!member) {
      return { ok: false, status: 401, error: "bad_token", message: "This device is not a member of that party." };
    }
    return { ok: true, status: 200, data: partyToWire(party, now) };
  }

  async leaveParty(token: string): Promise<RpcResult<Record<string, unknown>>> {
    const now = Date.now();
    const party = this.ensureFresh(now);
    if (!party) {
      return { ok: false, status: 404, error: "no_such_party", message: "No party with that code." };
    }
    const member = await this.authenticate(party, token);
    if (!member) {
      return { ok: false, status: 401, error: "bad_token", message: "This device is not a member of that party." };
    }
    const memberId = member.memberId;
    this.removeMember(party, memberId, now);
    this.saveState();
    this.sendToMember(memberId, { type: FRAME_BYE, reason: "left" });
    this.closeMember(memberId, "left");
    this.broadcast(membersFrame(party, now), memberId);
    await this.scheduleNextAlarm();
    return { ok: true, status: 200, data: { ok: true } };
  }

  async getInviteInfo(): Promise<{
    active: boolean;
    code?: string;
    memberCount?: number;
    currentSongTitle?: string;
    currentSongArtist?: string;
  }> {
    const party = this.ensureFresh(Date.now());
    if (!party) return { active: false };
    return {
      active: true,
      code: party.code,
      memberCount: Object.keys(party.members).length,
      currentSongTitle: party.playback.track?.title ?? "",
      currentSongArtist: party.playback.track?.artist ?? "",
    };
  }

  // --- WebSocket upgrade handler (Hibernation API) ---

  async fetch(request: Request): Promise<Response> {
    const upgradeHeader = request.headers.get("Upgrade");
    if (!upgradeHeader || upgradeHeader.toLowerCase() !== "websocket") {
      return new Response("Expected WebSocket upgrade", { status: 426 });
    }

    const origin = request.headers.get("Origin");
    const cfg = this.cfg;
    if (origin && !isAllowedOrigin(origin, cfg)) {
      return new Response("origin not allowed", { status: 403 });
    }

    const token = parseSocketToken(request);
    if (!token) {
      return new Response("missing token", { status: 401 });
    }

    const now = Date.now();
    const party = this.ensureFresh(now);
    if (!party) {
      return new Response("no such party", { status: 404 });
    }

    const member = await this.authenticate(party, token);
    if (!member) {
      return new Response("bad token", { status: 401 });
    }

    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);

    // Replace any stale socket held by this same memberId cleanly.
    for (const old of this.ctx.getWebSockets(member.memberId)) {
      try {
        old.close(1000, "replaced");
      } catch {
        // Ignore.
      }
    }

    this.ctx.acceptWebSocket(server, [member.memberId]);
    const attachment: SocketAttachment = { memberId: member.memberId };
    server.serializeAttachment(attachment);

    member.connected = true;
    member.lastSeenMs = now;
    party.touchedAtMs = now;
    this.refreshEmptiness(party, now);
    this.saveState();
    await this.scheduleNextAlarm();

    const welcome = {
      type: FRAME_WELCOME,
      you: memberToWire(member),
      party: partyToWire(party, now),
      serverMs: now,
    };
    server.send(JSON.stringify(welcome));
    this.broadcast(membersFrame(party, now));

    const headers = new Headers();
    if (offersSocketProtocol(request)) {
      headers.set("Sec-WebSocket-Protocol", SOCKET_PROTOCOL);
    }
    return new Response(null, { status: 101, webSocket: client, headers });
  }

  async webSocketMessage(ws: WebSocket, message: string | ArrayBuffer): Promise<void> {
    const cfg = this.cfg;
    const rawLen = typeof message === "string" ? message.length : message.byteLength;
    if (rawLen > cfg.webSocketMaxBytes) {
      ws.send(JSON.stringify({ type: FRAME_ERROR, error: "message_too_large", message: "Message too large." }));
      return;
    }

    const text = typeof message === "string" ? message : new TextDecoder().decode(message);
    let frame: Record<string, unknown>;
    try {
      const parsed = JSON.parse(text);
      if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) return;
      frame = parsed as Record<string, unknown>;
    } catch {
      return;
    }

    const kind = typeof frame.type === "string" ? frame.type : "";
    if (!kind) return;

    const now = Date.now();
    const party = this.ensureFresh(now);
    if (!party) {
      try {
        ws.close(1000, "party_expired");
      } catch {
        // Ignore.
      }
      return;
    }

    const att = ws.deserializeAttachment() as SocketAttachment | null;
    if (!att?.memberId) return;
    const member = party.members[att.memberId];
    if (!member) {
      try {
        ws.close(1000, "not_member");
      } catch {
        // Ignore.
      }
      return;
    }

    if (!this.spendBucket(this.frameBuckets, member.memberId, cfg.frameRatePerSecond, now)) {
      ws.send(JSON.stringify({ type: FRAME_ERROR, error: "rate_limited", message: "Too many messages at once." }));
      return;
    }

    member.lastSeenMs = now;
    member.connected = true;

    switch (kind) {
      case FRAME_PING:
        ws.send(
          JSON.stringify({
            type: FRAME_PONG,
            clientMs: frame.clientMs ?? null,
            serverMs: now,
          }),
        );
        break;

      case FRAME_SYNC:
        ws.send(JSON.stringify(stateFrame(party, now)));
        break;

      case FRAME_SYNC_QUEUE:
        ws.send(JSON.stringify(queueFrame(party, now)));
        break;

      case FRAME_REPORT:
        if (typeof frame.positionMs === "number" && party.playback.isPlaying) {
          const drift = Math.trunc(frame.positionMs) - positionAt(party.playback, now);
          if (drift > 1500 || drift < -1500) {
            console.log(JSON.stringify({ event: "drift", party: party.code, member: member.displayName, driftMs: drift }));
          }
        }
        break;

      case FRAME_CONTROL: {
        if (!this.spendBucket(this.controlBuckets, member.memberId, cfg.controlRatePerSecond, now)) {
          ws.send(JSON.stringify({ type: FRAME_ERROR, error: "rate_limited", message: "Too many controls at once." }));
          return;
        }
        const action = typeof frame.action === "string" ? frame.action : "";
        const queueBefore = party.playback.queueSeq;
        const result = this.applyControl(party, member, action, frame, now, cfg);
        if (result.ok) {
          party.touchedAtMs = now;
          this.saveState();
          if (party.playback.queueSeq !== queueBefore) {
            this.broadcast(queueFrame(party, now));
          }
          this.broadcast(stateFrame(party, now));
          if (
            action === ACTION_KICK ||
            action === ACTION_SET_MAX_MEMBERS ||
            action === ACTION_SET_HOST_ONLY_CONTROL
          ) {
            this.broadcast(membersFrame(party, now));
          }
          this.broadcast(activityFrame(member, action, frame, now));
        } else if (result.error) {
          ws.send(JSON.stringify({ type: FRAME_ERROR, error: result.error, message: result.message }));
        }
        break;
      }
    }
  }

  private applyControl(
    party: PartyRecord,
    member: MemberRecord,
    action: string,
    frame: Record<string, unknown>,
    now: number,
    cfg: RuntimeConfig,
  ): { ok: true } | { ok: false; error: string; message: string } {
    if (CONTROL_ACTIONS.has(action) && party.hostOnlyControl && !member.isHost) {
      return {
        ok: false,
        error: "host_only",
        message: "Only the host can control the music in this party.",
      };
    }

    const p = party.playback;
    const posPtr = typeof frame.positionMs === "number" && Number.isFinite(frame.positionMs) ? Math.trunc(frame.positionMs) : null;

    const touchState = () => {
      p.seq++;
      p.updatedBy = member.memberId;
      p.updatedAtMs = now;
    };
    const touchQueue = () => {
      p.queueSeq++;
      p.updatedBy = member.memberId;
      p.updatedAtMs = now;
    };
    const setTrack = (track: Track | null, pos: number, isPlaying: boolean, qIndex: number | null) => {
      p.track = track;
      p.positionMs = Math.max(0, pos);
      p.isPlaying = isPlaying && track !== null;
      p.anchorMs = now + (p.isPlaying ? cfg.playLeadMs : 0);
      if (qIndex !== null && qIndex >= 0 && qIndex < p.queue.length && track && p.queue[qIndex].videoId === track.videoId) {
        p.queueIndex = qIndex;
      } else if (track) {
        p.queueIndex = nearestIndexOf(p.queue, track.videoId, p.queueIndex);
      } else if (qIndex !== null) {
        p.queueIndex = qIndex;
      }
      p.startedBy = member.memberId;
      p.startedByName = member.displayName;
      touchState();
    };

    switch (action) {
      case ACTION_PLAY: {
        const startAt = Math.max(0, posPtr ?? positionAt(p, now));
        p.positionMs = startAt;
        p.isPlaying = true;
        p.anchorMs = now + cfg.playLeadMs;
        touchState();
        return { ok: true };
      }

      case ACTION_PAUSE: {
        const pauseAt = Math.max(0, posPtr ?? positionAt(p, now));
        p.positionMs = pauseAt;
        p.isPlaying = false;
        p.anchorMs = now;
        touchState();
        return { ok: true };
      }

      case ACTION_SEEK: {
        if (posPtr === null) {
          return { ok: false, error: "missing_position", message: "seek requires positionMs" };
        }
        p.positionMs = Math.max(0, posPtr);
        p.anchorMs = now + (p.isPlaying ? cfg.playLeadMs : 0);
        touchState();
        return { ok: true };
      }

      case ACTION_SET_TRACK: {
        const t = trackFromWire(frame.track);
        if (!t) {
          return { ok: false, error: "invalid_track", message: "Track must include videoId" };
        }
        const pos = posPtr ?? 0;
        const isPlaying = typeof frame.isPlaying === "boolean" ? frame.isPlaying : true;
        const qIndex = typeof frame.queueIndex === "number" && Number.isFinite(frame.queueIndex) ? Math.trunc(frame.queueIndex) : null;
        setTrack(t, pos, isPlaying, qIndex);
        return { ok: true };
      }

      case ACTION_SET_QUEUE: {
        const itemsRaw = Array.isArray(frame.queue) ? frame.queue : [];
        const tracks: Track[] = [];
        for (const item of itemsRaw) {
          const tr = trackFromWire(item);
          if (tr) tracks.push(tr);
        }
        let qIdx = typeof frame.queueIndex === "number" && Number.isFinite(frame.queueIndex) ? Math.trunc(frame.queueIndex) : -1;
        if (p.track) {
          if (qIdx < 0 || qIdx >= tracks.length || tracks[qIdx].videoId !== p.track.videoId) {
            qIdx = nearestIndexOf(tracks, p.track.videoId, qIdx);
          }
        }
        if (qIdx >= 0 && qIdx < tracks.length) {
          const pastAndCurrent = tracks.slice(0, qIdx + 1);
          const endUpcoming = Math.min(tracks.length, qIdx + 1 + cfg.maxUpcomingQueue);
          p.queue = [...pastAndCurrent, ...tracks.slice(qIdx + 1, endUpcoming)];
          p.queueIndex = qIdx;
        } else {
          p.queue = tracks.slice(0, cfg.maxQueueLength);
          p.queueIndex = qIdx >= 0 && qIdx < p.queue.length ? qIdx : -1;
        }
        touchQueue();
        return { ok: true };
      }

      case ACTION_QUEUE_ADD: {
        const incoming: Track[] = [];
        const single = trackFromWire(frame.track);
        if (single) {
          incoming.push(single);
        } else if (Array.isArray(frame.tracks)) {
          for (const item of frame.tracks) {
            const tr = trackFromWire(item);
            if (tr) incoming.push(tr);
          }
        }
        const currentUpcoming =
          p.queueIndex >= 0 ? Math.max(0, p.queue.length - 1 - p.queueIndex) : p.queue.length;
        const slotsLeft = cfg.maxUpcomingQueue - currentUpcoming;
        if (slotsLeft <= 0) {
          return {
            ok: false,
            error: "queue_full",
            message: `Queue is full (maximum ${cfg.maxUpcomingQueue} upcoming songs).`,
          };
        }
        let toAdd = withoutQueuedAutoplay(p.queue, p.queueIndex, incoming);
        if (toAdd.length === 0 && incoming.length > 0) {
          return { ok: true };
        }
        if (toAdd.length > slotsLeft) toAdd = toAdd.slice(0, slotsLeft);
        if (toAdd.length === 0) {
          return { ok: false, error: "no_tracks", message: "Could not add track to queue." };
        }
        const playNext = frame.playNext === true;
        if (playNext && p.queueIndex >= 0 && p.queueIndex < p.queue.length) {
          const insertAt = p.queueIndex + 1;
          p.queue = [...p.queue.slice(0, insertAt), ...toAdd, ...p.queue.slice(insertAt)];
        } else {
          p.queue = [...p.queue, ...toAdd];
        }
        touchQueue();
        return { ok: true };
      }

      case ACTION_QUEUE_REMOVE: {
        let vid = typeof frame.videoId === "string" ? frame.videoId : "";
        if (!vid && typeof frame.index === "number" && Number.isFinite(frame.index)) {
          const idx = Math.trunc(frame.index);
          if (idx >= 0 && idx < p.queue.length) vid = p.queue[idx].videoId;
        }
        if (!vid) {
          return { ok: false, error: "missing_track", message: "queueRemove requires videoId or index" };
        }
        const match = upcomingIndexOf(p, vid);
        if (match === -1) {
          return { ok: false, error: "not_found", message: "Track is not in the upcoming queue" };
        }
        p.queue.splice(match, 1);
        if (p.queueIndex > match) p.queueIndex--;
        touchQueue();
        return { ok: true };
      }

      case ACTION_QUEUE_CLEAR: {
        if (p.queueIndex >= 0) {
          if (p.queue.length <= p.queueIndex + 1) {
            return { ok: false, error: "no_upcoming", message: "No upcoming tracks to clear" };
          }
          p.queue = p.queue.slice(0, p.queueIndex + 1);
        } else {
          if (p.queue.length === 0) {
            return { ok: false, error: "no_upcoming", message: "No upcoming tracks to clear" };
          }
          p.queue = [];
        }
        touchQueue();
        return { ok: true };
      }

      case ACTION_QUEUE_MOVE: {
        if (typeof frame.fromIndex !== "number" || typeof frame.toIndex !== "number") {
          return { ok: false, error: "missing_indices", message: "queueMove requires fromIndex and toIndex" };
        }
        let fromIdx = Math.trunc(frame.fromIndex);
        const toIdx = Math.trunc(frame.toIndex);
        const videoId = typeof frame.videoId === "string" ? frame.videoId : "";
        if (videoId && !(fromIdx > p.queueIndex && fromIdx < p.queue.length && p.queue[fromIdx].videoId === videoId)) {
          const match = upcomingIndexOf(p, videoId);
          if (match === -1) return { ok: false, error: "invalid_move", message: "Invalid queue move indices" };
          fromIdx = match;
        }
        if (fromIdx < 0 || fromIdx >= p.queue.length || toIdx < 0 || toIdx >= p.queue.length) {
          return { ok: false, error: "invalid_move", message: "Invalid queue move indices" };
        }
        if (fromIdx <= p.queueIndex || toIdx <= p.queueIndex) {
          return { ok: false, error: "invalid_move", message: "Invalid queue move indices" };
        }
        if (fromIdx === toIdx) return { ok: true };
        const [item] = p.queue.splice(fromIdx, 1);
        p.queue.splice(toIdx, 0, item);
        touchQueue();
        return { ok: true };
      }

      case ACTION_NEXT: {
        const target = p.queueIndex + 1;
        if (target < 0 || target >= p.queue.length) {
          return { ok: false, error: "end_of_queue", message: "Already at the end of the queue." };
        }
        setTrack(p.queue[target], 0, true, target);
        return { ok: true };
      }

      case ACTION_PREVIOUS: {
        const target = p.queueIndex - 1;
        if (target < 0 || target >= p.queue.length) {
          return { ok: false, error: "start_of_queue", message: "Already at the beginning of the queue." };
        }
        setTrack(p.queue[target], 0, true, target);
        return { ok: true };
      }

      case ACTION_SET_MAX_MEMBERS: {
        if (typeof frame.maxMembers !== "number" || !Number.isFinite(frame.maxMembers)) {
          return { ok: false, error: "invalid_capacity", message: "Choose a party size between 2 and 10." };
        }
        const value = Math.trunc(frame.maxMembers);
        if (!member.isHost) {
          return { ok: false, error: "host_only", message: "Only the host can change the party size." };
        }
        if (value < 2 || value > 10) {
          return { ok: false, error: "invalid_capacity", message: "Party size must be between 2 and 10." };
        }
        if (value < Object.keys(party.members).length) {
          return { ok: false, error: "party_too_small", message: "Party size cannot be smaller than the current member count." };
        }
        party.maxMembers = value;
        party.touchedAtMs = now;
        return { ok: true };
      }

      case ACTION_SET_AUTOPLAY: {
        if (typeof frame.enabled !== "boolean") {
          return { ok: false, error: "invalid_autoplay", message: "AutoPlay must be enabled or disabled." };
        }
        if (p.autoplayEnabled !== frame.enabled) {
          p.autoplayEnabled = frame.enabled;
          p.updatedBy = member.memberId;
          p.updatedAtMs = now;
        }
        return { ok: true };
      }

      case ACTION_SET_HOST_ONLY_CONTROL: {
        if (typeof frame.enabled !== "boolean") {
          return { ok: false, error: "invalid_control_policy", message: "Host-only control must be enabled or disabled." };
        }
        if (!member.isHost) {
          return { ok: false, error: "host_only", message: "Only the host can change who controls the music." };
        }
        if (party.hostOnlyControl !== frame.enabled) {
          party.hostOnlyControl = frame.enabled;
          party.touchedAtMs = now;
        }
        return { ok: true };
      }

      case ACTION_KICK: {
        const targetId = typeof frame.memberId === "string" ? frame.memberId : "";
        if (!member.isHost) {
          return { ok: false, error: "host_only", message: "Only the host can remove listeners." };
        }
        if (!targetId || targetId === member.memberId) {
          return { ok: false, error: "invalid_member", message: "Choose another listener to remove." };
        }
        if (!this.removeMember(party, targetId, now)) {
          return { ok: false, error: "not_found", message: "That listener is no longer in this party." };
        }
        this.sendToMember(targetId, {
          type: FRAME_BYE,
          reason: "kicked",
          message: "The host removed you from this party.",
        });
        this.closeMember(targetId, "kicked");
        return { ok: true };
      }

      default:
        return { ok: false, error: "unknown_action", message: `Unknown control action '${action}'` };
    }
  }

  async webSocketClose(ws: WebSocket): Promise<void> {
    await this.handleSocketDrop(ws);
  }

  async webSocketError(ws: WebSocket): Promise<void> {
    await this.handleSocketDrop(ws);
  }

  private async handleSocketDrop(ws: WebSocket): Promise<void> {
    const att = ws.deserializeAttachment() as SocketAttachment | null;
    if (!att?.memberId) return;
    const now = Date.now();
    const party = this.party;
    if (!party) return;

    // Only mark disconnected if no newer replacement socket is open for this member.
    const stillOpen = this.ctx.getWebSockets(att.memberId).some((other) => other !== ws);
    if (stillOpen) return;

    const member = party.members[att.memberId];
    if (!member) return;
    member.connected = false;
    member.lastSeenMs = now;
    party.touchedAtMs = now;
    this.refreshEmptiness(party, now);
    this.saveState();
    this.broadcast(membersFrame(party, now));
    await this.scheduleNextAlarm();
  }
}
