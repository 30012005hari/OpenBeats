# OpenBeats Listen Together — Cloudflare Workers + Durable Objects

Always-on, zero-cold-start port of the Go backend (`../main.go`) using:

- **Cloudflare Workers** for REST endpoints (`/healthz`, `/api/time`, `/api/parties*`, `/api/presence`, `/api/stats/live*`, `/invite/{code}`)
- **SQLite-backed Durable Objects** (`PartyRoom` per party code + `PresenceHub`) with WebSocket Hibernation API and alarms for heartbeats and TTL cleanup
- **Exact wire parity** with the Go backend, so OpenBeats Android, TV, Wear OS, and OpenBeats-PC connect without protocol changes

## Local dev & deploy with Wrangler

```bash
npm install
npm run types
npm run dev      # local preview
npm run deploy   # deploy to Cloudflare
```

The existing Go backend (`../main.go` + `../render.yaml`) remains intact for Render, Railway, Koyeb, Fly.io, or local hosting.
