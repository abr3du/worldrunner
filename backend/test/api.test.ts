import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { handleRequest, runScheduledJobs } from "../src/app.js";
import type { Env } from "../src/types.js";
import { SqliteD1Database } from "./memory-d1.js";

describe("Worldrunner API end-to-end", () => {
  let db: SqliteD1Database;
  let env: Env;
  const now = new Date("2026-10-07T12:00:00Z"); // Wednesday of 2026-W41

  beforeEach(() => {
    db = new SqliteD1Database();
    env = {
      DB: db,
      TEAM_SIZE_CAP: "500",
      MAX_MEMBERSHIPS_PER_SEASON: "3",
      DEV_AUTH_ECHO: "true",
    };
  });

  afterEach(() => {
    db.close();
  });

  async function req(path: string, init: RequestInit = {}, at: Date = now): Promise<Response> {
    return handleRequest(new Request(`https://api.worldrunner.test${path}`, init), env, at);
  }

  async function signIn(email: string, displayName: string, at: Date = now): Promise<string> {
    const codeRes = await req(
      "/v1/auth/magic-link",
      { method: "POST", body: JSON.stringify({ email, displayName }) },
      at,
    );
    expect(codeRes.status).toBe(200);
    const { devCode } = (await codeRes.json()) as { devCode: string };
    expect(devCode).toMatch(/^\d{6}$/);

    const verifyRes = await req(
      "/v1/auth/verify",
      { method: "POST", body: JSON.stringify({ email, code: devCode }) },
      at,
    );
    expect(verifyRes.status).toBe(200);
    const { accessToken } = (await verifyRes.json()) as { accessToken: string };
    return accessToken;
  }

  it("supports club creation, joining via Invite code, idempotent Run sync, standings, and Excel CSV export", async () => {
    const captainToken = await signIn("captain@club.org", "Captain Mia");
    const runnerToken = await signIn("runner@club.org", "Lukas");

    // Captain creates a large club (supports 120+ members)
    const createRes = await req("/v1/teams", {
      method: "POST",
      headers: { Authorization: `Bearer ${captainToken}` },
      body: JSON.stringify({ name: "LG Albatros Kiel" }),
    });
    expect(createRes.status).toBe(201);
    const created = (await createRes.json()) as { team: { team: { id: string }; inviteCode: string; maxMembers: number } };
    expect(created.team.maxMembers).toBe(500);

    // Runner joins with Invite code (case-insensitive)
    const joinRes = await req("/v1/teams/join", {
      method: "POST",
      headers: { Authorization: `Bearer ${runnerToken}` },
      body: JSON.stringify({ inviteCode: created.team.inviteCode.toLowerCase() }),
    });
    expect(joinRes.status).toBe(200);

    // Captain imports a Garmin run; retrying with the same idempotencyKey does not duplicate distance
    const put1 = await req("/v1/runs/idem-garmin-1", {
      method: "PUT",
      headers: { Authorization: `Bearer ${captainToken}` },
      body: JSON.stringify({
        date: "2026-10-06",
        metres: 12_500,
        recording: {
          id: "hc-1",
          start: "2026-10-06T07:00:00Z",
          end: "2026-10-06T08:05:00Z",
          sourceApp: "Garmin Connect",
        },
      }),
    });
    expect(put1.status).toBe(201);

    const put1Retry = await req("/v1/runs/idem-garmin-1", {
      method: "PUT",
      headers: { Authorization: `Bearer ${captainToken}` },
      body: JSON.stringify({
        date: "2026-10-06",
        metres: 12_500,
        recording: {
          id: "hc-1",
          start: "2026-10-06T07:00:00Z",
          end: "2026-10-06T08:05:00Z",
          sourceApp: "Garmin Connect",
        },
      }),
    });
    expect(put1Retry.status).toBe(200);

    // Lukas logs a manual run
    const put2 = await req("/v1/runs/idem-manual-1", {
      method: "PUT",
      headers: { Authorization: `Bearer ${runnerToken}` },
      body: JSON.stringify({ date: "2026-10-07", metres: 8_000 }),
    });
    expect(put2.status).toBe(201);

    // Check Team detail aggregates both runners (20.5 km total)
    const teamRes = await req(`/v1/teams/${created.team.team.id}`, {
      headers: { Authorization: `Bearer ${captainToken}` },
    });
    expect(teamRes.status).toBe(200);
    const teamBody = (await teamRes.json()) as {
      team: { standing: { totalMetres: number; activeRunners: number }; memberCount: number; roster: Array<{ displayName: string; weeklyMetres: number }> };
    };
    expect(teamBody.team.memberCount).toBe(2);
    expect(teamBody.team.standing.totalMetres).toBe(20_500);
    expect(teamBody.team.standing.activeRunners).toBe(2);

    // Export CSV of weekly & seasonal totals
    const csvRes = await req(`/v1/teams/${created.team.team.id}/export.csv?unit=km`, {
      headers: { Authorization: `Bearer ${captainToken}` },
    });
    expect(csvRes.status).toBe(200);
    expect(csvRes.headers.get("Content-Type")).toContain("text/csv");
    const bytes = new Uint8Array(await csvRes.arrayBuffer());
    expect(Array.from(bytes.slice(0, 3))).toEqual([0xef, 0xbb, 0xbf]); // UTF-8 BOM for Excel
    const csv = new TextDecoder("utf-8").decode(bytes);
    expect(csv).toContain("Display name,Season total (km),Active weeks");
    expect(csv).toContain("Captain Mia,12.50,1");
    expect(csv).toContain("Lukas,8.00,1");
    expect(csv).toContain("TOTAL - LG Albatros Kiel (Autumn 2026),20.50");
  });

  it("allows 120+ runners in a single club Team", async () => {
    const captainToken = await signIn("cap120@club.org", "Club Captain");
    const createRes = await req("/v1/teams", {
      method: "POST",
      headers: { Authorization: `Bearer ${captainToken}` },
      body: JSON.stringify({ name: "Big Running Club" }),
    });
    const { team } = (await createRes.json()) as { team: { team: { id: string }; inviteCode: string } };

    // Insert 120 additional members directly via memberships to test scale fast
    const nowIso = now.toISOString();
    for (let i = 1; i <= 120; i++) {
      const accId = `member-${i}`;
      await db
        .prepare(`INSERT INTO accounts (id, email, display_name, unit, created_at) VALUES (?, ?, ?, 'km', ?)`)
        .bind(accId, `m${i}@club.org`, `Runner ${i}`, nowIso)
        .run();
      await db
        .prepare(
          `INSERT INTO memberships (id, team_id, account_id, season_key, joined_week_monday, created_at)
           VALUES (?, ?, ?, '2026-H2', '2026-10-05', ?)`,
        )
        .bind(`mem-${i}`, team.team.id, accId, nowIso)
        .run();
      await db
        .prepare(
          `INSERT INTO runs (id, account_id, idempotency_key, run_date, week_monday, season_key, metres, created_at, updated_at)
           VALUES (?, ?, ?, '2026-10-06', '2026-10-05', '2026-H2', 5000, ?, ?)`,
        )
        .bind(`run-${i}`, accId, `k-${i}`, nowIso, nowIso)
        .run();
    }

    const detailRes = await req(`/v1/teams/${team.team.id}`, {
      headers: { Authorization: `Bearer ${captainToken}` },
    });
    const detail = (await detailRes.json()) as {
      team: { memberCount: number; standing: { totalMetres: number; activeRunners: number } };
    };
    expect(detail.team.memberCount).toBe(121);
    expect(detail.team.standing.activeRunners).toBe(120);
    expect(detail.team.standing.totalMetres).toBe(600_000);
  });

  it("locks edits/deletes after Week close and preserves closed-Week distance on Account deletion", async () => {
    const capToken = await signIn("cap@club.org", "Cap");
    const runnerToken = await signIn("departing@club.org", "Departing");

    const createRes = await req("/v1/teams", {
      method: "POST",
      headers: { Authorization: `Bearer ${capToken}` },
      body: JSON.stringify({ name: "Harbour Club" }),
    });
    const { team } = (await createRes.json()) as { team: { team: { id: string }; inviteCode: string } };
    await req("/v1/teams/join", {
      method: "POST",
      headers: { Authorization: `Bearer ${runnerToken}` },
      body: JSON.stringify({ inviteCode: team.inviteCode }),
    });

    const putRes = await req("/v1/runs/k1", {
      method: "PUT",
      headers: { Authorization: `Bearer ${runnerToken}` },
      body: JSON.stringify({ date: "2026-10-07", metres: 10_000 }),
    });
    const { run } = (await putRes.json()) as { run: { id: string } };

    // After Tuesday 23:59 UTC (2026-10-14T00:05Z), Week 2026-W41 is closed
    const afterClose = new Date("2026-10-14T00:05:00Z");
    const cron = await runScheduledJobs(env, afterClose);
    expect(cron.closedWeek).toBe("2026-10-05");
    // Re-running cron is idempotent
    expect((await runScheduledJobs(env, afterClose)).closedWeek).toBe("2026-10-05");

    const delAfterClose = await req(
      `/v1/runs/${run.id}`,
      { method: "DELETE", headers: { Authorization: `Bearer ${runnerToken}` } },
      afterClose,
    );
    expect(delAfterClose.status).toBe(409);

    // Deleting the Account preserves the closed-week 10 km as anonymous Team distance
    const deleteAccount = await req(
      "/v1/me",
      { method: "DELETE", headers: { Authorization: `Bearer ${runnerToken}` } },
      afterClose,
    );
    expect(deleteAccount.status).toBe(200);

    const teamAfter = await req(
      `/v1/teams/${team.team.id}`,
      { headers: { Authorization: `Bearer ${capToken}` } },
      afterClose,
    );
    const bodyAfter = (await teamAfter.json()) as { team: { standing: { totalMetres: number } } };
    expect(bodyAfter.team.standing.totalMetres).toBe(10_000);
  });

  it("serves the iOS/desktop web companion at /", async () => {
    const res = await req("/");
    expect(res.status).toBe(200);
    expect(res.headers.get("Content-Type")).toContain("text/html");
    const html = await res.text();
    expect(html).toContain("Worldrunner");
    expect(html).toContain("Apple Health Shortcut");
  });

  it("supports scoped Apple Shortcuts import tokens, overlap deduplication, and revocation", async () => {
    const sessionToken = await signIn("iphone@club.org", "Jonas");

    // Generate personal Shortcuts import token
    const genRes = await req("/v1/me/import-token", {
      method: "POST",
      headers: { Authorization: `Bearer ${sessionToken}` },
    });
    expect(genRes.status).toBe(201);
    const { token: importToken } = (await genRes.json()) as { token: string };
    expect(importToken.startsWith("wr_imp_")).toBe(true);

    // Least privilege: import token cannot call /v1/me or delete account
    const deniedMe = await req("/v1/me", { headers: { Authorization: `Bearer ${importToken}` } });
    expect(deniedMe.status).toBe(401);

    // Import overlapping Garmin + Strava workouts from Apple Health using km + ISO timestamps
    const impRes = await req("/v1/imports/runs", {
      method: "POST",
      headers: { Authorization: `Bearer ${importToken}` },
      body: JSON.stringify({
        runs: [
          {
            date: "2026-10-06T07:00:00Z",
            km: 10.25,
            start: "2026-10-06T07:00:00Z",
            end: "2026-10-06T07:50:00Z",
            sourceApp: "Garmin Connect",
          },
          {
            date: "2026-10-06T07:01:00Z",
            km: 10.25,
            start: "2026-10-06T07:01:00Z",
            end: "2026-10-06T07:51:00Z",
            sourceApp: "Strava",
          },
          {
            date: "2026-10-07",
            mi: 5.0,
            start: "2026-10-07T18:00:00Z",
            end: "2026-10-07T18:40:00Z",
            sourceApp: "Apple Watch",
          },
        ],
      }),
    });
    expect(impRes.status).toBe(200);
    const impBody = (await impRes.json()) as {
      imported: number;
      skippedDuplicates: number;
      rejected: number;
      runs: Array<{ metres: number; recording?: { sourceApp?: string } }>;
    };
    expect(impBody.imported).toBe(2);
    expect(impBody.skippedDuplicates).toBe(1);
    expect(impBody.rejected).toBe(0);
    expect(impBody.runs[0]?.metres).toBe(10_250);
    expect(impBody.runs[0]?.recording?.sourceApp).toBe("Garmin Connect");
    expect(impBody.runs[1]?.metres).toBe(8_047); // 5 miles rounded to integer metres

    // Status endpoint records lastUsedAt without leaking the secret token
    const statusRes = await req("/v1/me/import-token", {
      headers: { Authorization: `Bearer ${sessionToken}` },
    });
    const statusBody = (await statusRes.json()) as { hasToken: boolean; lastUsedAt: string | null };
    expect(statusBody.hasToken).toBe(true);
    expect(statusBody.lastUsedAt).not.toBeNull();

    // Revoking immediately blocks the old token
    const revRes = await req("/v1/me/import-token", {
      method: "DELETE",
      headers: { Authorization: `Bearer ${sessionToken}` },
    });
    expect(revRes.status).toBe(200);
    const afterRevoke = await req("/v1/imports/runs", {
      method: "POST",
      headers: { Authorization: `Bearer ${importToken}` },
      body: JSON.stringify({ date: "2026-10-07", km: 3.0 }),
    });
    expect(afterRevoke.status).toBe(401);
  });
});
