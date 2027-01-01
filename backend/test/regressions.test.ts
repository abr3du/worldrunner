import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { handleRequest } from "../src/app.js";
import type { Env, RunDto } from "../src/types.js";
import type { D1Database, D1PreparedStatement } from "../src/db/d1.js";
import { SqliteD1Database } from "./memory-d1.js";

/** Adds latency after each statement, as D1 has, so concurrent requests interleave between their statements. */
function withLatency(db: D1Database): D1Database {
  const wait = async <T>(result: Promise<T>): Promise<T> => {
    const value = await result;
    await new Promise((resolve) => setTimeout(resolve, 5));
    return value;
  };
  const wrap = (stmt: D1PreparedStatement): D1PreparedStatement => ({
    bind: (...values) => wrap(stmt.bind(...values)),
    first: (col?: string) => wait(stmt.first(col)) as never,
    run: () => wait(stmt.run()),
    all: () => wait(stmt.all()) as never,
  });
  return { prepare: (query) => wrap(db.prepare(query)), batch: (statements) => db.batch(statements) };
}

describe("API regressions", () => {
  let db: SqliteD1Database;
  let env: Env;
  const now = new Date("2026-10-07T12:00:00Z"); // Wednesday of 2026-W41

  beforeEach(() => {
    db = new SqliteD1Database();
    env = { DB: db, DEV_AUTH_ECHO: "true" };
  });

  afterEach(() => db.close());

  async function call(method: string, path: string, token?: string, body?: unknown, at: Date = now): Promise<Response> {
    return handleRequest(
      new Request(`https://api.worldrunner.test${path}`, {
        method,
        headers: token ? { Authorization: `Bearer ${token}` } : {},
        body: body === undefined ? undefined : JSON.stringify(body),
      }),
      env,
      at,
    );
  }

  async function requestCode(email: string, at: Date = now): Promise<string> {
    const res = await call("POST", "/v1/auth/magic-link", undefined, { email }, at);
    expect(res.status).toBe(200);
    return ((await res.json()) as { devCode: string }).devCode;
  }

  async function signIn(email: string): Promise<string> {
    const res = await call("POST", "/v1/auth/verify", undefined, { email, code: await requestCode(email) });
    expect(res.status).toBe(200);
    return ((await res.json()) as { accessToken: string }).accessToken;
  }

  const wrongCode = (code: string) => (code === "000000" ? "000001" : "000000");

  describe("sign-in codes", () => {
    it("stops accepting a code after five wrong guesses", async () => {
      const code = await requestCode("victim@club.org");
      for (let i = 0; i < 5; i++) {
        const res = await call("POST", "/v1/auth/verify", undefined, { email: "victim@club.org", code: wrongCode(code) });
        expect(res.status).toBe(401);
      }
      const res = await call("POST", "/v1/auth/verify", undefined, { email: "victim@club.org", code });
      expect(res.status).toBe(401);

      // A fresh code still works, so the Runner is not locked out.
      await signIn("victim@club.org");
    });

    it("limits how many codes one email can request per hour", async () => {
      for (let i = 0; i < 5; i++) await requestCode("victim@club.org");
      const blocked = await call("POST", "/v1/auth/magic-link", undefined, { email: "victim@club.org" });
      expect(blocked.status).toBe(429);
      await requestCode("other@club.org");
      await requestCode("victim@club.org", new Date(now.getTime() + 61 * 60_000));
    });

    it("signs in only once when the same code is verified twice at the same time", async () => {
      const code = await requestCode("a@club.org");
      env.DB = withLatency(db);
      const both = await Promise.all(
        [1, 2].map(() => call("POST", "/v1/auth/verify", undefined, { email: "a@club.org", code })),
      );
      expect(both.map((r) => r.status).sort()).toEqual([200, 401]);
    });

    it("caps the Display name given at verification", async () => {
      const code = await requestCode("long@club.org");
      const res = await call("POST", "/v1/auth/verify", undefined, {
        email: "long@club.org",
        code,
        displayName: "x".repeat(5_000),
      });
      const { runner } = (await res.json()) as { runner: { displayName: string } };
      expect(runner.displayName).toHaveLength(60);
    });
  });

  describe("Run writes", () => {
    it("does not fail or resurrect a deleted Run when its create is retried", async () => {
      const token = await signIn("a@club.org");
      const body = { date: "2026-10-06", metres: 5_000 };
      const { run } = (await (await call("PUT", "/v1/runs/k1", token, body)).json()) as { run: RunDto };
      expect((await call("DELETE", `/v1/runs/${run.id}`, token)).status).toBe(200);

      const retry = await call("PUT", "/v1/runs/k1", token, body);
      expect(retry.status).toBe(409);
      expect(((await retry.json()) as { error: { code: string } }).error.code).toBe("RUN_DELETED");
      const { runs } = (await (await call("GET", "/v1/runs", token)).json()) as { runs: RunDto[] };
      expect(runs).toEqual([]);
    });

    it("answers concurrent creates with the same idempotency key with the same Run", async () => {
      const token = await signIn("a@club.org");
      env.DB = withLatency(db);
      const responses = await Promise.all(
        [1, 2].map(() => call("PUT", "/v1/runs/k1", token, { date: "2026-10-06", metres: 5_000 })),
      );
      const runs = await Promise.all(responses.map(async (r) => ((await r.json()) as { run: RunDto }).run));
      expect(responses.every((r) => r.ok)).toBe(true);
      expect(runs[0]!.id).toBe(runs[1]!.id);
    });

    it("skips a recording that was imported before and then deleted", async () => {
      const token = await signIn("a@club.org");
      const item = { date: "2026-10-06", km: 5, start: "2026-10-06T07:00:00Z", end: "2026-10-06T07:30:00Z" };
      const other = { date: "2026-10-05", km: 6, start: "2026-10-05T07:00:00Z", end: "2026-10-05T07:30:00Z" };
      const first = (await (await call("POST", "/v1/imports/runs", token, item)).json()) as { runs: RunDto[] };
      await call("DELETE", `/v1/runs/${first.runs[0]!.id}`, token);

      const res = await call("POST", "/v1/imports/runs", token, { runs: [item, other] });
      expect(res.status).toBe(200);
      expect(await res.json()).toMatchObject({ imported: 1, skippedDuplicates: 1, rejected: 0 });
    });

    it("returns recording times as UTC instants, which the Android client can parse", async () => {
      const token = await signIn("a@club.org");
      await call("POST", "/v1/imports/runs", token, {
        runs: [
          { date: "2026-10-06", km: 5, start: "2026-10-06T07:00:00+02:00", end: "2026-10-06T07:30:00+02:00" },
          { date: "2026-10-05", km: 5, start: "yesterday", end: "later" },
        ],
      });
      const { runs } = (await (await call("GET", "/v1/runs", token)).json()) as { runs: RunDto[] };
      expect(runs).toHaveLength(2);
      expect(runs[0]!.recording).toMatchObject({
        start: "2026-10-06T05:00:00.000Z",
        end: "2026-10-06T05:30:00.000Z",
      });
      expect(runs[1]!.recording).toBeNull();
    });

    it("also repairs offset recording times stored before they were normalized", async () => {
      const token = await signIn("a@club.org");
      const { run } = (await (
        await call("PUT", "/v1/runs/k1", token, { date: "2026-10-06", metres: 5_000 })
      ).json()) as { run: RunDto };
      await db
        .prepare(`UPDATE runs SET recording_id = 'r', recording_start = ?, recording_end = ? WHERE id = ?`)
        .bind("2026-10-06T07:00:00+02:00", "2026-10-06T07:30:00+02:00", run.id)
        .run();
      const { runs } = (await (await call("GET", "/v1/runs", token)).json()) as { runs: RunDto[] };
      expect(runs[0]!.recording?.start).toBe("2026-10-06T05:00:00.000Z");
    });

    it("reports import errors against the caller's item order", async () => {
      const token = await signIn("a@club.org");
      const res = await call("POST", "/v1/imports/runs", token, {
        runs: [
          { date: "2026-10-07", km: 0 },
          { date: "2026-10-05", km: 5 },
        ],
      });
      const { errors } = (await res.json()) as { errors: Array<{ index: number; code: string }> };
      expect(errors).toEqual([expect.objectContaining({ index: 0, code: "NOT_POSITIVE" })]);
    });
  });

  it("answers wrongly typed input with a 4xx instead of throwing", async () => {
    const token = await signIn("a@club.org");
    const statuses = [
      await call("POST", "/v1/auth/magic-link", undefined, { email: 5 }),
      await call("POST", "/v1/auth/verify", undefined, { email: "a@club.org", code: 123456 }),
      await call("PATCH", "/v1/me", token, { displayName: 5 }),
      await call("POST", "/v1/teams", token, { name: 5 }),
      await call("POST", "/v1/teams/join", token, { inviteCode: 5 }),
      await call("GET", "/v1/teams/%E0%A4%A", token),
    ].map((r) => r.status);
    expect(statuses.every((s) => s >= 400 && s < 500)).toBe(true);

    const res = await call("POST", "/v1/imports/runs", token, { runs: [null, { date: 5, start: 6, recordingId: 7, km: 1 }] });
    expect(await res.json()).toMatchObject({ imported: 0, rejected: 2 });
  });

  it("deletes the Account atomically, so a failed attempt never double-counts Team distance", async () => {
    const captain = await signIn("cap@club.org");
    const runner = await signIn("runner@club.org");
    const { team } = (await (await call("POST", "/v1/teams", captain, { name: "Club" })).json()) as {
      team: { team: { id: string }; inviteCode: string };
    };
    await call("POST", "/v1/teams/join", runner, { inviteCode: team.inviteCode });
    await call("PUT", "/v1/runs/k1", runner, { date: "2026-10-07", metres: 10_000 });

    const afterClose = new Date("2026-10-14T00:05:00Z");
    await db.exec(`CREATE TRIGGER fail_delete BEFORE DELETE ON accounts BEGIN SELECT RAISE(ABORT, 'boom'); END`);
    expect((await call("DELETE", "/v1/me", runner, undefined, afterClose)).status).toBe(500);
    await db.exec(`DROP TRIGGER fail_delete`);
    expect((await call("DELETE", "/v1/me", runner, undefined, afterClose)).status).toBe(200);

    const detail = (await (await call("GET", `/v1/teams/${team.team.id}`, captain, undefined, afterClose)).json()) as {
      team: { standing: { totalMetres: number } };
    };
    expect(detail.team.standing.totalMetres).toBe(10_000);

    const codes = await db.prepare(`SELECT COUNT(*) AS n FROM magic_codes WHERE email = 'runner@club.org'`).first<{ n: number }>();
    expect(codes!.n).toBe(0);
  });
});
