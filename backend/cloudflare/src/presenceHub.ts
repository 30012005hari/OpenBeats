import { DurableObject } from "cloudflare:workers";
import { getConfig, type Env } from "./protocol";

export interface LiveCounts {
  online: number;
  android: number;
  pc: number;
  browser: number;
  updatedAt: number;
}

export class PresenceHub extends DurableObject<Env> {
  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    ctx.blockConcurrencyWhile(async () => {
      this.ctx.storage.sql.exec(`
        CREATE TABLE IF NOT EXISTS presence (
          id TEXT PRIMARY KEY,
          platform TEXT NOT NULL,
          last_ms INTEGER NOT NULL
        )
      `);
    });
  }

  private windowMs(): number {
    const cfg = getConfig(this.env);
    return (cfg.presenceIntervalSec + cfg.presenceGraceSec) * 1000;
  }

  async ping(id: string, platform: "android" | "pc" | "browser", open: boolean): Promise<number> {
    const now = Date.now();
    if (open) {
      this.ctx.storage.sql.exec(
        "INSERT OR REPLACE INTO presence (id, platform, last_ms) VALUES (?, ?, ?)",
        id,
        platform,
        now,
      );
    } else {
      this.ctx.storage.sql.exec("DELETE FROM presence WHERE id = ?", id);
    }
    return getConfig(this.env).presenceIntervalSec;
  }

  async counts(): Promise<LiveCounts> {
    const now = Date.now();
    const cutoff = now - this.windowMs();
    this.ctx.storage.sql.exec("DELETE FROM presence WHERE last_ms < ?", cutoff);
    const rows = this.ctx.storage.sql
      .exec<{ platform: string; cnt: number }>("SELECT platform, COUNT(*) as cnt FROM presence GROUP BY platform")
      .toArray();
    let android = 0;
    let pc = 0;
    let browser = 0;
    for (const row of rows) {
      if (row.platform === "android") android = row.cnt;
      else if (row.platform === "pc") pc = row.cnt;
      else if (row.platform === "browser") browser = row.cnt;
    }
    return {
      online: android + pc + browser,
      android,
      pc,
      browser,
      updatedAt: now,
    };
  }
}
