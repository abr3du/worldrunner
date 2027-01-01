import { randomSixDigitCode, randomToken, sha256Hex } from "./auth/crypto.js";
import { sendLoginCodeEmail } from "./auth/email.js";
import {
  formatIsoDateUtc,
  isValidIsoDate,
  isWeekOpenAt,
  parseSeasonKey,
  previousWeek,
  weekContaining,
  weeksInSeason,
} from "./domain/calendar.js";
import { buildTeamTotalsCsv, type CsvRunnerRow } from "./domain/csv.js";
import { generateInviteCode, normalizeInviteCode } from "./domain/invite.js";
import { routeProgressFor } from "./domain/route.js";
import { rankLeagueTeams } from "./domain/standings.js";
import { DEFAULT_RUN_LIMITS, validateRun } from "./domain/validation.js";
import type {
  ApiErrorBody,
  DistanceUnit,
  Env,
  LeagueViewDto,
  RunDto,
  RunnerDto,
  TeamDetailDto,
} from "./types.js";
import { renderWebCompanionHtml } from "./web/companion.js";

const SESSION_TTL_DAYS = 90;
const MAGIC_CODE_TTL_MINUTES = 15;
/** Wrong guesses allowed before a sign-in code stops working, and codes one email can request per hour. */
const MAX_CODE_ATTEMPTS = 5;
const MAX_CODES_PER_HOUR = 5;
const MAX_DISPLAY_NAME_LENGTH = 60;
const TEAMS_PER_LEAGUE = 10;

interface AccountRow {
  id: string;
  email: string;
  display_name: string;
  unit: DistanceUnit;
  created_at: string;
}

interface RunRow {
  id: string;
  account_id: string;
  idempotency_key: string;
  run_date: string;
  week_monday: string;
  season_key: string;
  metres: number;
  recording_id: string | null;
  recording_start: string | null;
  recording_end: string | null;
  source_app: string | null;
}

const CORS_HEADERS: Record<string, string> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, PUT, PATCH, DELETE, OPTIONS",
  "Access-Control-Allow-Headers": "Authorization, Content-Type",
};

function json(data: unknown, status = 200, extraHeaders: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      ...CORS_HEADERS,
      ...extraHeaders,
    },
  });
}

function errorJson(code: string, message: string, status: number, limitMetres?: number): Response {
  const body: ApiErrorBody = { error: { code, message, ...(limitMetres !== undefined ? { limitMetres } : {}) } };
  return json(body, status);
}

async function readJsonBody<T>(request: Request): Promise<T | null> {
  try {
    return (await request.json()) as T;
  } catch {
    return null;
  }
}

/** Trimmed text of a JSON field. Clients can send any type, so everything but a string reads as empty. */
function text(value: unknown): string {
  return typeof value === "string" ? value.trim() : "";
}

/** [value] as a UTC instant like 2026-10-06T05:00:00.000Z, the only form every Android version parses. */
function toUtcInstant(value: unknown): string | null {
  const raw = text(value);
  if (!/^\d{4}-\d{2}-\d{2}/.test(raw)) return null;
  const millis = Date.parse(raw);
  return Number.isNaN(millis) ? null : new Date(millis).toISOString();
}

function teamSizeCap(env: Env): number {
  const parsed = Number(env.TEAM_SIZE_CAP);
  return Number.isInteger(parsed) && parsed > 0 ? parsed : 500;
}

function maxMembershipsPerSeason(env: Env): number {
  const parsed = Number(env.MAX_MEMBERSHIPS_PER_SEASON);
  return Number.isInteger(parsed) && parsed > 0 ? parsed : 3;
}

function toRunnerDto(row: AccountRow): RunnerDto {
  return {
    id: row.id,
    displayName: row.display_name,
    unit: row.unit,
    email: row.email,
  };
}

function toRunDto(row: RunRow): RunDto {
  const start = toUtcInstant(row.recording_start);
  const end = toUtcInstant(row.recording_end);
  return {
    id: row.id,
    idempotencyKey: row.idempotency_key,
    date: row.run_date,
    weekMonday: row.week_monday,
    metres: Number(row.metres),
    status: "Confirmed",
    recording:
      row.recording_id && start && end
        ? {
            id: row.recording_id,
            start,
            end,
            sourceApp: row.source_app,
          }
        : null,
  };
}

async function authenticate(request: Request, env: Env, now: Date): Promise<AccountRow | null> {
  const header = request.headers.get("Authorization");
  if (!header || !header.startsWith("Bearer ")) return null;
  const token = header.slice("Bearer ".length).trim();
  if (!token) return null;
  const tokenHash = await sha256Hex(token);
  const row = await env.DB.prepare(
    `SELECT a.id, a.email, a.display_name, a.unit, a.created_at
     FROM sessions s
     JOIN accounts a ON a.id = s.account_id
     WHERE s.token_hash = ? AND s.expires_at > ? AND a.deleted_at IS NULL`,
  )
    .bind(tokenHash, now.toISOString())
    .first<AccountRow>();
  return row;
}

async function authenticateImportToken(request: Request, env: Env, now: Date): Promise<AccountRow | null> {
  const header = request.headers.get("Authorization");
  if (!header || !header.startsWith("Bearer ")) return null;
  const token = header.slice("Bearer ".length).trim();
  if (!token) return null;
  const tokenHash = await sha256Hex(token);
  const row = await env.DB.prepare(
    `SELECT a.id, a.email, a.display_name, a.unit, a.created_at, t.id AS token_id
     FROM import_tokens t
     JOIN accounts a ON a.id = t.account_id
     WHERE t.token_hash = ? AND a.deleted_at IS NULL`,
  )
    .bind(tokenHash)
    .first<AccountRow & { token_id: string }>();
  if (!row) return null;
  await env.DB.prepare(`UPDATE import_tokens SET last_used_at = ? WHERE id = ?`)
    .bind(now.toISOString(), row.token_id)
    .run();
  return row;
}

interface IncomingImportItem {
  date?: string;
  metres?: number;
  km?: number;
  mi?: number;
  start?: string | null;
  end?: string | null;
  recordingId?: string | null;
  sourceApp?: string | null;
}

function normalizeImportDate(raw: unknown, start: unknown): string | null {
  const candidate = text(raw ?? start);
  if (!candidate) return null;
  const isoDay = candidate.slice(0, 10);
  return isValidIsoDate(isoDay) ? isoDay : null;
}

function normalizeImportMetres(item: IncomingImportItem): number {
  if (typeof item.metres === "number" && Number.isFinite(item.metres)) return Math.round(item.metres);
  if (typeof item.km === "number" && Number.isFinite(item.km)) return Math.round(item.km * 1000);
  if (typeof item.mi === "number" && Number.isFinite(item.mi)) return Math.round(item.mi * 1609.344);
  return 0;
}

function intervalsOverlap(aStart: string, aEnd: string, bStart: string, bEnd: string): boolean {
  const as = Date.parse(aStart);
  const ae = Date.parse(aEnd);
  const bs = Date.parse(bStart);
  const be = Date.parse(bEnd);
  if (Number.isNaN(as) || Number.isNaN(ae) || Number.isNaN(bs) || Number.isNaN(be)) return false;
  return as < be && bs < ae;
}

async function handleBatchImport(request: Request, env: Env, account: AccountRow, now: Date): Promise<Response> {
  const body = await readJsonBody<{ runs?: IncomingImportItem[] } & IncomingImportItem>(request);
  if (!body) {
    return errorJson("INVALID_BODY", "Expected JSON object or { runs: [...] }.", 400);
  }
  const items: IncomingImportItem[] = Array.isArray(body.runs) ? body.runs : [body];
  if (items.length === 0 || items.length > 200) {
    return errorJson("INVALID_BATCH_SIZE", "Provide between 1 and 200 runs per import.", 400);
  }

  // Load existing non-deleted runs for this account across open/recent weeks for overlap & recording dedup
  const existingRes = await env.DB.prepare(
    `SELECT * FROM runs WHERE account_id = ? AND deleted_at IS NULL`,
  )
    .bind(account.id)
    .all<RunRow>();
  const existingRuns = [...existingRes.results];

  // Sort earliest start first so overlapping duplicates keep the earliest recording (matches ADR 0004)
  const sortKey = (item: IncomingImportItem) => toUtcInstant(item.start) ?? text(item.date);
  const ordered = items
    .map((item, index) => ({ item: item ?? {}, index }))
    .sort((a, b) => sortKey(a.item).localeCompare(sortKey(b.item)));

  let imported = 0;
  let skippedDuplicates = 0;
  let rejected = 0;
  const createdRuns: RunDto[] = [];
  const errors: Array<{ index: number; code: string; message: string }> = [];

  for (const { item, index } of ordered) {
    const date = normalizeImportDate(item.date, item.start);
    const metres = normalizeImportMetres(item);
    const rawStart = text(item.start);
    const rawEnd = text(item.end);
    const start = toUtcInstant(rawStart);
    const end = toUtcInstant(rawEnd);
    const sourceApp = text(item.sourceApp).slice(0, 60) || "Apple Health";
    const recordingId =
      text(item.recordingId) ||
      (rawStart && rawEnd ? `shortcut:${rawStart}:${rawEnd}` : null);

    if (!date) {
      rejected++;
      errors.push({ index, code: "INVALID_DATE", message: "Run date must be a valid YYYY-MM-DD or ISO timestamp." });
      continue;
    }

    const isDup = existingRuns.some((ex) => {
      if (recordingId && ex.recording_id && ex.recording_id === recordingId) return true;
      if (start && end && ex.recording_start && ex.recording_end) {
        return intervalsOverlap(start, end, ex.recording_start, ex.recording_end);
      }
      return false;
    });
    if (isDup) {
      skippedDuplicates++;
      continue;
    }

    const sameDayOther = existingRuns
      .filter((r) => r.run_date === date)
      .reduce((sum, r) => sum + Number(r.metres), 0);

    const check = validateRun({ metres, date, now, sameDayOtherMetres: sameDayOther });
    if (!check.ok) {
      rejected++;
      errors.push({ index, code: check.code, message: check.message });
      continue;
    }

    const week = weekContaining(date);
    const runId = crypto.randomUUID();
    const idempotencyKey = recordingId ? `imp:${recordingId}` : `imp:${runId}`;
    const nowIso = now.toISOString();

    // The key is taken if this recording was imported before and then deleted, or by a concurrent import.
    const inserted = await env.DB.prepare(
      `INSERT INTO runs (
         id, account_id, idempotency_key, run_date, week_monday, season_key, metres,
         recording_id, recording_start, recording_end, source_app, created_at, updated_at
       ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
       ON CONFLICT (account_id, idempotency_key) DO NOTHING
       RETURNING id`,
    )
      .bind(
        runId,
        account.id,
        idempotencyKey,
        date,
        week.monday,
        week.season.key,
        metres,
        recordingId,
        start,
        end,
        sourceApp,
        nowIso,
        nowIso,
      )
      .first<{ id: string }>();
    if (!inserted) {
      skippedDuplicates++;
      continue;
    }

    const row: RunRow = {
      id: runId,
      account_id: account.id,
      idempotency_key: idempotencyKey,
      run_date: date,
      week_monday: week.monday,
      season_key: week.season.key,
      metres,
      recording_id: recordingId,
      recording_start: start,
      recording_end: end,
      source_app: sourceApp,
    };
    existingRuns.push(row);
    createdRuns.push(toRunDto(row));
    imported++;
  }

  return json({ imported, skippedDuplicates, rejected, runs: createdRuns, errors });
}

/** Finds an open League in the lowest Tier for [seasonKey] with fewer than TEAMS_PER_LEAGUE Teams, or creates one. */
async function ensurePlacementLeague(env: Env, seasonKey: string, now: Date): Promise<{ id: string; name: string; tier: number }> {
  const existing = await env.DB.prepare(
    `SELECT l.id, l.name, l.tier, COUNT(lp.team_id) as team_count
     FROM leagues l
     LEFT JOIN league_placements lp ON lp.league_id = l.id
     WHERE l.season_key = ?
     GROUP BY l.id
     ORDER BY l.tier DESC, l.created_at ASC`,
  )
    .bind(seasonKey)
    .all<{ id: string; name: string; tier: number; team_count: number }>();

  const lowestTier = existing.results.length > 0 ? Number(existing.results[0]!.tier) : 1;
  const openLeague = existing.results.find(
    (l) => Number(l.tier) === lowestTier && Number(l.team_count) < TEAMS_PER_LEAGUE,
  );
  if (openLeague) {
    return { id: openLeague.id, name: openLeague.name, tier: Number(openLeague.tier) };
  }

  const countInTier = existing.results.filter((l) => Number(l.tier) === lowestTier).length;
  const letter = String.fromCharCode(65 + (countInTier % 26));
  const id = crypto.randomUUID();
  const name = `Tier ${lowestTier} · League ${letter}`;
  await env.DB.prepare(
    `INSERT INTO leagues (id, season_key, tier, name, created_at) VALUES (?, ?, ?, ?, ?)`,
  )
    .bind(id, seasonKey, lowestTier, name, now.toISOString())
    .run();
  return { id, name, tier: lowestTier };
}

/** Ensures every Team has a league placement in [seasonKey] so Season rollover transitions smoothly. */
async function ensureTeamPlacement(env: Env, teamId: string, seasonKey: string, now: Date): Promise<string> {
  const found = await env.DB.prepare(
    `SELECT league_id FROM league_placements WHERE team_id = ? AND season_key = ?`,
  )
    .bind(teamId, seasonKey)
    .first<{ league_id: string }>();
  if (found) return found.league_id;

  const league = await ensurePlacementLeague(env, seasonKey, now);
  await env.DB.prepare(
    `INSERT OR IGNORE INTO league_placements (league_id, team_id, season_key) VALUES (?, ?, ?)`,
  )
    .bind(league.id, teamId, seasonKey)
    .run();
  return league.id;
}

async function computeLeagueView(
  env: Env,
  teamId: string,
  viewerAccountId: string,
  now: Date,
): Promise<LeagueViewDto | null> {
  const currentWeek = weekContaining(formatIsoDateUtc(now));
  const seasonKey = currentWeek.season.key;

  const placement = await env.DB.prepare(
    `SELECT l.id, l.name, l.tier
     FROM league_placements lp
     JOIN leagues l ON l.id = lp.league_id
     WHERE lp.team_id = ? AND lp.season_key = ?`,
  )
    .bind(teamId, seasonKey)
    .first<{ id: string; name: string; tier: number }>();

  if (!placement) return null;

  const lowestTierRow = await env.DB.prepare(
    `SELECT MAX(tier) AS lowest_tier FROM leagues WHERE season_key = ?`,
  )
    .bind(seasonKey)
    .first<{ lowest_tier: number | null }>();
  const lowestTier = Number(lowestTierRow?.lowest_tier ?? placement.tier);

  const teamRows = await env.DB.prepare(
    `SELECT t.id, t.name, t.created_at,
            EXISTS(
              SELECT 1 FROM memberships m
              WHERE m.team_id = t.id AND m.account_id = ? AND m.season_key = ?
            ) AS is_mine
     FROM league_placements lp
     JOIN teams t ON t.id = lp.team_id
     WHERE lp.league_id = ?`,
  )
    .bind(viewerAccountId, seasonKey, placement.id)
    .all<{ id: string; name: string; created_at: string; is_mine: number }>();

  // Sum eligible Runs for every Team in this League (Runs whose week_monday >= membership.joined_week_monday)
  const runTotals = await env.DB.prepare(
    `SELECT m.team_id,
            COALESCE(SUM(r.metres), 0) AS total_metres,
            COUNT(DISTINCT CASE WHEN r.metres > 0 THEN m.account_id END) AS active_runners
     FROM league_placements lp
     JOIN memberships m ON m.team_id = lp.team_id AND m.season_key = lp.season_key
     LEFT JOIN runs r
       ON r.account_id = m.account_id
      AND r.season_key = m.season_key
      AND r.week_monday >= m.joined_week_monday
      AND r.deleted_at IS NULL
     WHERE lp.league_id = ?
     GROUP BY m.team_id`,
  )
    .bind(placement.id)
    .all<{ team_id: string; total_metres: number; active_runners: number }>();

  const anonTotals = await env.DB.prepare(
    `SELECT atd.team_id, COALESCE(SUM(atd.metres), 0) AS anon_metres
     FROM league_placements lp
     JOIN anonymous_team_distance atd ON atd.team_id = lp.team_id AND atd.season_key = lp.season_key
     WHERE lp.league_id = ?
     GROUP BY atd.team_id`,
  )
    .bind(placement.id)
    .all<{ team_id: string; anon_metres: number }>();

  const runMap = new Map(runTotals.results.map((r) => [r.team_id, r]));
  const anonMap = new Map(anonTotals.results.map((r) => [r.team_id, Number(r.anon_metres)]));

  const standings = rankLeagueTeams(
    teamRows.results.map((t) => {
      const rt = runMap.get(t.id);
      const total = Number(rt?.total_metres ?? 0) + (anonMap.get(t.id) ?? 0);
      return {
        id: t.id,
        name: t.name,
        isMine: Boolean(t.is_mine),
        totalMetres: total,
        activeRunners: Number(rt?.active_runners ?? 0),
        createdAt: t.created_at,
      };
    }),
    Number(placement.tier),
    lowestTier,
  );

  const focused = standings.find((s) => s.team.id === teamId) ?? standings[0];
  return {
    league: {
      id: placement.id,
      name: placement.name,
      tier: Number(placement.tier),
      standings,
    },
    routeProgress: routeProgressFor(focused?.totalMetres ?? 0),
  };
}

async function buildTeamDetail(
  env: Env,
  teamId: string,
  viewerAccountId: string,
  now: Date,
): Promise<TeamDetailDto | null> {
  const currentWeek = weekContaining(formatIsoDateUtc(now));
  const seasonKey = currentWeek.season.key;

  const team = await env.DB.prepare(
    `SELECT t.id, t.name, t.captain_account_id, t.invite_code, t.max_members
     FROM teams t
     JOIN memberships m ON m.team_id = t.id AND m.account_id = ? AND m.season_key = ?
     WHERE t.id = ?`,
  )
    .bind(viewerAccountId, seasonKey, teamId)
    .first<{
      id: string;
      name: string;
      captain_account_id: string | null;
      invite_code: string;
      max_members: number;
    }>();

  if (!team) return null;

  await ensureTeamPlacement(env, teamId, seasonKey, now);
  const leagueView = await computeLeagueView(env, teamId, viewerAccountId, now);
  if (!leagueView) return null;

  const standing = leagueView.league.standings.find((s) => s.team.id === teamId);
  if (!standing) return null;

  const rosterRows = await env.DB.prepare(
    `SELECT a.id AS account_id,
            a.display_name,
            COALESCE(SUM(CASE WHEN r.week_monday = ? THEN r.metres ELSE 0 END), 0) AS weekly_metres,
            COALESCE(SUM(r.metres), 0) AS season_metres
     FROM memberships m
     JOIN accounts a ON a.id = m.account_id AND a.deleted_at IS NULL
     LEFT JOIN runs r
       ON r.account_id = m.account_id
      AND r.season_key = m.season_key
      AND r.week_monday >= m.joined_week_monday
      AND r.deleted_at IS NULL
     WHERE m.team_id = ? AND m.season_key = ?
     GROUP BY a.id, a.display_name
     ORDER BY weekly_metres DESC, season_metres DESC, a.display_name ASC`,
  )
    .bind(currentWeek.monday, teamId, seasonKey)
    .all<{ account_id: string; display_name: string; weekly_metres: number; season_metres: number }>();

  return {
    team: standing.team,
    leagueName: leagueView.league.name,
    standing,
    inviteCode: team.invite_code,
    isCaptain: team.captain_account_id === viewerAccountId,
    memberCount: rosterRows.results.length,
    maxMembers: Number(team.max_members),
    roster: rosterRows.results.map((r) => ({
      displayName: r.display_name,
      weeklyMetres: Number(r.weekly_metres),
      seasonMetres: Number(r.season_metres),
      isMe: r.account_id === viewerAccountId,
    })),
  };
}

/** Idempotent Cron job: records Week close after Tuesday 23:59 UTC. */
export async function runScheduledJobs(env: Env, now: Date = new Date()): Promise<{ closedWeek: string | null }> {
  const current = weekContaining(formatIsoDateUtc(now));
  const prev = previousWeek(current);
  if (!isWeekOpenAt(prev, now)) {
    await env.DB.prepare(
      `INSERT OR IGNORE INTO week_closures (week_monday, season_key, closed_at) VALUES (?, ?, ?)`,
    )
      .bind(prev.monday, prev.season.key, now.toISOString())
      .run();
    return { closedWeek: prev.monday };
  }
  return { closedWeek: null };
}

export async function handleRequest(request: Request, env: Env, now: Date = new Date()): Promise<Response> {
  try {
    return await route(request, env, now);
  } catch (e) {
    if (e instanceof URIError) return errorJson("INVALID_PATH", "The request path is not valid.", 400);
    console.error(e);
    return errorJson("INTERNAL", "Something went wrong. Try again later.", 500);
  }
}

async function route(request: Request, env: Env, now: Date): Promise<Response> {
  if (request.method === "OPTIONS") {
    return new Response(null, { status: 204, headers: CORS_HEADERS });
  }

  const url = new URL(request.url);
  const path = url.pathname;
  const method = request.method;

  // Lightweight iPhone / desktop web companion
  if (method === "GET" && (path === "/" || path === "/app")) {
    return new Response(renderWebCompanionHtml(), {
      status: 200,
      headers: { "Content-Type": "text/html; charset=utf-8" },
    });
  }

  // Health + authoritative server clock / rules
  if (method === "GET" && path === "/v1/health") {
    const week = weekContaining(formatIsoDateUtc(now));
    return json({
      status: "ok",
      serverTime: now.toISOString(),
      currentWeek: {
        monday: week.monday,
        sunday: week.sunday,
        isoLabel: week.isoLabel,
        numberInSeason: week.numberInSeason,
        seasonKey: week.season.key,
        seasonLabel: week.season.label,
        closesAt: week.closesAt,
      },
      rules: {
        teamSizeCap: teamSizeCap(env),
        maxMembershipsPerSeason: maxMembershipsPerSeason(env),
        perRunLimitMetres: DEFAULT_RUN_LIMITS.perRunMetres,
        perDayLimitMetres: DEFAULT_RUN_LIMITS.perDayMetres,
      },
    });
  }

  // POST /v1/auth/magic-link
  if (method === "POST" && path === "/v1/auth/magic-link") {
    const body = await readJsonBody<{ email?: string; displayName?: string }>(request);
    const email = text(body?.email).toLowerCase();
    if (!email || !email.includes("@") || email.length > 254) {
      return errorJson("INVALID_EMAIL", "Enter a valid email address.", 400);
    }
    const displayName = text(body?.displayName).slice(0, MAX_DISPLAY_NAME_LENGTH) || null;
    const code = randomSixDigitCode();
    const codeHash = await sha256Hex(code);
    const expiresAt = new Date(now.getTime() + MAGIC_CODE_TTL_MINUTES * 60_000).toISOString();

    const hourAgo = new Date(now.getTime() - 3_600_000).toISOString();
    const stored = await env.DB.prepare(
      `INSERT INTO magic_codes (id, email, code_hash, display_name, expires_at, created_at)
       SELECT ?, ?, ?, ?, ?, ?
       WHERE (SELECT COUNT(*) FROM magic_codes WHERE email = ? AND created_at > ?) < ?
       RETURNING id`,
    )
      .bind(
        crypto.randomUUID(), email, codeHash, displayName, expiresAt, now.toISOString(),
        email, hourAgo, MAX_CODES_PER_HOUR,
      )
      .first<{ id: string }>();
    if (!stored) {
      return errorJson("TOO_MANY_CODES", "Too many sign-in codes requested. Try again in an hour.", 429);
    }

    try {
      const delivery = await sendLoginCodeEmail(env, email, code);
      return json({
        sent: true,
        expiresAt,
        ...(delivery.devCode ? { devCode: delivery.devCode } : {}),
      });
    } catch (e) {
      return errorJson("EMAIL_UNAVAILABLE", e instanceof Error ? e.message : "Could not send sign-in email.", 503);
    }
  }

  // POST /v1/auth/verify
  if (method === "POST" && path === "/v1/auth/verify") {
    const body = await readJsonBody<{ email?: string; code?: string; displayName?: string }>(request);
    const email = text(body?.email).toLowerCase();
    const code = text(body?.code);
    if (!email || !code) {
      return errorJson("INVALID_CREDENTIALS", "Email and 6-digit code are required.", 400);
    }

    const codeHash = await sha256Hex(code);
    // Count the attempt before checking it, so parallel guesses cannot get past the limit.
    const live = await env.DB.prepare(
      `UPDATE magic_codes SET attempts = attempts + 1
       WHERE email = ? AND used_at IS NULL AND expires_at > ? AND attempts < ?
       RETURNING id, code_hash, display_name`,
    )
      .bind(email, now.toISOString(), MAX_CODE_ATTEMPTS)
      .all<{ id: string; code_hash: string; display_name: string | null }>();
    const match = live.results.find((c) => c.code_hash === codeHash);

    // Only one request can use up a code.
    const record =
      match &&
      (await env.DB.prepare(`UPDATE magic_codes SET used_at = ? WHERE id = ? AND used_at IS NULL RETURNING display_name`)
        .bind(now.toISOString(), match.id)
        .first<{ display_name: string | null }>());
    if (!record) {
      return errorJson("INVALID_CODE", "That sign-in code is invalid or expired.", 401);
    }

    let account = await env.DB.prepare(
      `SELECT id, email, display_name, unit, created_at FROM accounts WHERE email = ? AND deleted_at IS NULL`,
    )
      .bind(email)
      .first<AccountRow>();

    if (!account) {
      const fallbackName = email.split("@")[0]?.slice(0, 40) || "Runner";
      const chosenName =
        text(body?.displayName).slice(0, MAX_DISPLAY_NAME_LENGTH) || record.display_name || fallbackName;
      const accountId = crypto.randomUUID();
      await env.DB.prepare(
        `INSERT INTO accounts (id, email, display_name, unit, created_at) VALUES (?, ?, ?, 'km', ?)`,
      )
        .bind(accountId, email, chosenName, now.toISOString())
        .run();
      account = {
        id: accountId,
        email,
        display_name: chosenName,
        unit: "km",
        created_at: now.toISOString(),
      };
    }

    const accessToken = randomToken(32);
    const tokenHash = await sha256Hex(accessToken);
    const sessionExpires = new Date(now.getTime() + SESSION_TTL_DAYS * 86_400_000).toISOString();
    await env.DB.prepare(
      `INSERT INTO sessions (id, account_id, token_hash, expires_at, created_at) VALUES (?, ?, ?, ?, ?)`,
    )
      .bind(crypto.randomUUID(), account.id, tokenHash, sessionExpires, now.toISOString())
      .run();

    return json({
      accessToken,
      expiresAt: sessionExpires,
      runner: toRunnerDto(account),
    });
  }

  // POST /v1/imports/runs accepts either a regular session token OR a scoped Apple Shortcuts import token
  if (method === "POST" && path === "/v1/imports/runs") {
    const importAccount = (await authenticate(request, env, now)) ?? (await authenticateImportToken(request, env, now));
    if (!importAccount) {
      return errorJson("UNAUTHORIZED", "Valid session or Apple Shortcuts import token required.", 401);
    }
    return handleBatchImport(request, env, importAccount, now);
  }

  // All routes below require full session authentication
  const account = await authenticate(request, env, now);
  if (!account) {
    return errorJson("UNAUTHORIZED", "Sign in to continue.", 401);
  }

  // GET /v1/me/import-token
  if (method === "GET" && path === "/v1/me/import-token") {
    const row = await env.DB.prepare(
      `SELECT created_at, last_used_at FROM import_tokens WHERE account_id = ?`,
    )
      .bind(account.id)
      .first<{ created_at: string; last_used_at: string | null }>();
    return json({
      hasToken: Boolean(row),
      createdAt: row?.created_at ?? null,
      lastUsedAt: row?.last_used_at ?? null,
    });
  }

  // POST /v1/me/import-token (creates or rotates a personal Apple Shortcuts sync token)
  if (method === "POST" && path === "/v1/me/import-token") {
    const plain = `wr_imp_${randomToken(24)}`;
    const hash = await sha256Hex(plain);
    const nowIso = now.toISOString();
    await env.DB.prepare(`DELETE FROM import_tokens WHERE account_id = ?`).bind(account.id).run();
    await env.DB.prepare(
      `INSERT INTO import_tokens (id, account_id, token_hash, created_at) VALUES (?, ?, ?, ?)`,
    )
      .bind(crypto.randomUUID(), account.id, hash, nowIso)
      .run();
    return json({ token: plain, createdAt: nowIso }, 201);
  }

  // DELETE /v1/me/import-token
  if (method === "DELETE" && path === "/v1/me/import-token") {
    await env.DB.prepare(`DELETE FROM import_tokens WHERE account_id = ?`).bind(account.id).run();
    return json({ revoked: true });
  }

  // POST /v1/auth/sign-out
  if (method === "POST" && path === "/v1/auth/sign-out") {
    const token = request.headers.get("Authorization")!.slice("Bearer ".length).trim();
    const tokenHash = await sha256Hex(token);
    await env.DB.prepare(`DELETE FROM sessions WHERE token_hash = ?`).bind(tokenHash).run();
    return json({ signedOut: true });
  }

  // GET /v1/me
  if (method === "GET" && path === "/v1/me") {
    const week = weekContaining(formatIsoDateUtc(now));
    return json({
      runner: toRunnerDto(account),
      serverTime: now.toISOString(),
      currentWeek: {
        monday: week.monday,
        sunday: week.sunday,
        isoLabel: week.isoLabel,
        numberInSeason: week.numberInSeason,
        seasonKey: week.season.key,
        seasonLabel: week.season.label,
        closesAt: week.closesAt,
      },
    });
  }

  // PATCH /v1/me
  if (method === "PATCH" && path === "/v1/me") {
    const body = await readJsonBody<{ displayName?: string; unit?: DistanceUnit }>(request);
    const nextName = body?.displayName !== undefined ? text(body.displayName) : account.display_name;
    const nextUnit = body?.unit ?? account.unit;
    if (!nextName || nextName.length > MAX_DISPLAY_NAME_LENGTH) {
      return errorJson("INVALID_DISPLAY_NAME", "Display name must be between 1 and 60 characters.", 400);
    }
    if (nextUnit !== "km" && nextUnit !== "mi") {
      return errorJson("INVALID_UNIT", "Unit must be 'km' or 'mi'.", 400);
    }
    await env.DB.prepare(`UPDATE accounts SET display_name = ?, unit = ? WHERE id = ?`)
      .bind(nextName, nextUnit, account.id)
      .run();
    return json({ runner: { ...toRunnerDto(account), displayName: nextName, unit: nextUnit } });
  }

  // DELETE /v1/me (preserves closed-Week Team distance as anonymous distance)
  if (method === "DELETE" && path === "/v1/me") {
    const closedRuns = await env.DB.prepare(
      `SELECT m.team_id, r.season_key, r.week_monday, SUM(r.metres) AS metres
       FROM memberships m
       JOIN runs r
         ON r.account_id = m.account_id
        AND r.season_key = m.season_key
        AND r.week_monday >= m.joined_week_monday
        AND r.deleted_at IS NULL
       WHERE m.account_id = ?
       GROUP BY m.team_id, r.season_key, r.week_monday`,
    )
      .bind(account.id)
      .all<{ team_id: string; season_key: string; week_monday: string; metres: number }>();

    // One transaction: a retry after a partial failure would credit the Team twice.
    const statements = closedRuns.results
      .filter((row) => !isWeekOpenAt(weekContaining(row.week_monday), now) && Number(row.metres) > 0)
      .map((row) =>
        env.DB.prepare(
          `INSERT INTO anonymous_team_distance (id, team_id, season_key, week_monday, metres, created_at)
           VALUES (?, ?, ?, ?, ?, ?)`,
        ).bind(crypto.randomUUID(), row.team_id, row.season_key, row.week_monday, Number(row.metres), now.toISOString()),
      );
    await env.DB.batch([
      ...statements,
      env.DB.prepare(`DELETE FROM magic_codes WHERE email = ?`).bind(account.email),
      env.DB.prepare(`DELETE FROM accounts WHERE id = ?`).bind(account.id),
    ]);
    return json({ deleted: true });
  }

  // GET /v1/runs?week=YYYY-MM-DD
  if (method === "GET" && path === "/v1/runs") {
    const weekParam = url.searchParams.get("week");
    const seasonParam = url.searchParams.get("season");
    let rows: RunRow[];
    if (weekParam) {
      if (!isValidIsoDate(weekParam)) {
        return errorJson("INVALID_DATE", "Query parameter 'week' must be YYYY-MM-DD.", 400);
      }
      const week = weekContaining(weekParam);
      const res = await env.DB.prepare(
        `SELECT * FROM runs WHERE account_id = ? AND week_monday = ? AND deleted_at IS NULL
         ORDER BY run_date DESC, created_at DESC`,
      )
        .bind(account.id, week.monday)
        .all<RunRow>();
      rows = res.results;
    } else if (seasonParam) {
      const res = await env.DB.prepare(
        `SELECT * FROM runs WHERE account_id = ? AND season_key = ? AND deleted_at IS NULL
         ORDER BY run_date DESC, created_at DESC`,
      )
        .bind(account.id, seasonParam)
        .all<RunRow>();
      rows = res.results;
    } else {
      const current = weekContaining(formatIsoDateUtc(now));
      const res = await env.DB.prepare(
        `SELECT * FROM runs WHERE account_id = ? AND week_monday = ? AND deleted_at IS NULL
         ORDER BY run_date DESC, created_at DESC`,
      )
        .bind(account.id, current.monday)
        .all<RunRow>();
      rows = res.results;
    }
    return json({ runs: rows.map(toRunDto) });
  }

  // PUT /v1/runs/:idempotencyKey
  const putRunMatch = /^\/v1\/runs\/([^/]+)$/.exec(path);
  if (method === "PUT" && putRunMatch) {
    const idempotencyKey = decodeURIComponent(putRunMatch[1]!);
    if (!idempotencyKey || idempotencyKey.length > 128) {
      return errorJson("INVALID_IDEMPOTENCY_KEY", "Idempotency key is required.", 400);
    }
    const body = await readJsonBody<{
      date?: string;
      metres?: number;
      recording?: { id?: unknown; start?: unknown; end?: unknown; sourceApp?: unknown } | null;
    }>(request);
    if (!body || typeof body.date !== "string" || typeof body.metres !== "number") {
      return errorJson("INVALID_BODY", "Expected JSON with 'date' (YYYY-MM-DD) and 'metres' (integer).", 400);
    }

    const recording = {
      id: text(body.recording?.id) || null,
      start: toUtcInstant(body.recording?.start),
      end: toUtcInstant(body.recording?.end),
      sourceApp: text(body.recording?.sourceApp).slice(0, 60) || null,
    };

    // Check existing run with same idempotencyKey (supports safe retries AND editing while Week is open)
    const existing = await env.DB.prepare(`SELECT * FROM runs WHERE account_id = ? AND idempotency_key = ?`)
      .bind(account.id, idempotencyKey)
      .first<RunRow & { deleted_at: string | null }>();

    // A late retry must not bring back a Run the Runner deleted since.
    if (existing?.deleted_at) {
      return errorJson("RUN_DELETED", "This Run was deleted.", 409);
    }

    if (existing) {
      const existingWeek = weekContaining(existing.run_date);
      if (!isWeekOpenAt(existingWeek, now)) {
        // Exact idempotent replay on an already-confirmed closed run returns it; changing it is rejected.
        if (existing.run_date === body.date && Number(existing.metres) === body.metres) {
          return json({ run: toRunDto(existing) });
        }
        return errorJson("WEEK_CLOSED", "Cannot modify a Run after its Week has closed.", 409);
      }
    }

    // Prevent importing the same recording twice under different idempotency keys
    if (recording.id && !existing) {
      const dupRecording = await env.DB.prepare(
        `SELECT * FROM runs WHERE account_id = ? AND recording_id = ? AND deleted_at IS NULL`,
      )
        .bind(account.id, recording.id)
        .first<RunRow>();
      if (dupRecording) {
        return json({ run: toRunDto(dupRecording) });
      }
    }

    const sameDayRow = await env.DB.prepare(
      `SELECT COALESCE(SUM(metres), 0) AS total
       FROM runs
       WHERE account_id = ? AND run_date = ? AND deleted_at IS NULL AND idempotency_key != ?`,
    )
      .bind(account.id, body.date, idempotencyKey)
      .first<{ total: number }>();

    const check = validateRun({
      metres: body.metres,
      date: body.date,
      now,
      sameDayOtherMetres: Number(sameDayRow?.total ?? 0),
    });
    if (!check.ok) {
      const status = check.code === "WEEK_CLOSED" ? 409 : 422;
      return errorJson(
        check.code,
        check.message,
        status,
        "limitMetres" in check ? check.limitMetres : undefined,
      );
    }

    const week = weekContaining(body.date);
    const nowIso = now.toISOString();

    if (existing) {
      await env.DB.prepare(
        `UPDATE runs
         SET run_date = ?, week_monday = ?, season_key = ?, metres = ?,
             recording_id = ?, recording_start = ?, recording_end = ?, source_app = ?, updated_at = ?
         WHERE id = ?`,
      )
        .bind(
          body.date,
          week.monday,
          week.season.key,
          body.metres,
          recording.id ?? existing.recording_id,
          recording.start ?? existing.recording_start,
          recording.end ?? existing.recording_end,
          recording.sourceApp ?? existing.source_app,
          nowIso,
          existing.id,
        )
        .run();
      const updated = await env.DB.prepare(`SELECT * FROM runs WHERE id = ?`).bind(existing.id).first<RunRow>();
      return json({ run: toRunDto(updated!) });
    }

    const runId = crypto.randomUUID();
    await env.DB.prepare(
      `INSERT INTO runs (
         id, account_id, idempotency_key, run_date, week_monday, season_key, metres,
         recording_id, recording_start, recording_end, source_app, created_at, updated_at
       ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
       ON CONFLICT (account_id, idempotency_key) DO NOTHING`,
    )
      .bind(
        runId,
        account.id,
        idempotencyKey,
        body.date,
        week.monday,
        week.season.key,
        body.metres,
        recording.id,
        recording.start,
        recording.end,
        recording.sourceApp,
        nowIso,
        nowIso,
      )
      .run();

    // Read by key: a concurrent retry with the same key may have created the Run first.
    const created = await env.DB.prepare(`SELECT * FROM runs WHERE account_id = ? AND idempotency_key = ?`)
      .bind(account.id, idempotencyKey)
      .first<RunRow>();
    return json({ run: toRunDto(created!) }, 201);
  }

  // DELETE /v1/runs/:runId
  const delRunMatch = /^\/v1\/runs\/([^/]+)$/.exec(path);
  if (method === "DELETE" && delRunMatch) {
    const runId = decodeURIComponent(delRunMatch[1]!);
    const existing = await env.DB.prepare(
      `SELECT * FROM runs WHERE id = ? AND account_id = ? AND deleted_at IS NULL`,
    )
      .bind(runId, account.id)
      .first<RunRow>();

    if (!existing) {
      return errorJson("NOT_FOUND", "Run not found.", 404);
    }
    const week = weekContaining(existing.run_date);
    if (!isWeekOpenAt(week, now)) {
      return errorJson("WEEK_CLOSED", "Cannot delete a Run after its Week has closed.", 409);
    }
    await env.DB.prepare(`UPDATE runs SET deleted_at = ?, updated_at = ? WHERE id = ?`)
      .bind(now.toISOString(), now.toISOString(), existing.id)
      .run();
    return json({ deleted: true, id: existing.id });
  }

  // GET /v1/teams
  if (method === "GET" && path === "/v1/teams") {
    const currentWeek = weekContaining(formatIsoDateUtc(now));
    const myMemberships = await env.DB.prepare(
      `SELECT team_id FROM memberships WHERE account_id = ? AND season_key = ? ORDER BY created_at ASC`,
    )
      .bind(account.id, currentWeek.season.key)
      .all<{ team_id: string }>();

    const details: TeamDetailDto[] = [];
    for (const m of myMemberships.results) {
      const d = await buildTeamDetail(env, m.team_id, account.id, now);
      if (d) details.push(d);
    }
    return json({ teams: details });
  }

  // POST /v1/teams
  if (method === "POST" && path === "/v1/teams") {
    const body = await readJsonBody<{ name?: string; maxMembers?: number }>(request);
    const name = text(body?.name);
    if (!name || name.length < 2 || name.length > 80) {
      return errorJson("INVALID_TEAM_NAME", "Team name must be between 2 and 80 characters.", 400);
    }

    const currentWeek = weekContaining(formatIsoDateUtc(now));
    const seasonKey = currentWeek.season.key;

    const myCount = await env.DB.prepare(
      `SELECT COUNT(*) AS cnt FROM memberships WHERE account_id = ? AND season_key = ?`,
    )
      .bind(account.id, seasonKey)
      .first<{ cnt: number }>();

    if (Number(myCount?.cnt ?? 0) >= maxMembershipsPerSeason(env)) {
      return errorJson("MEMBERSHIP_LIMIT", "You have reached the maximum number of Teams for this Season.", 409);
    }

    const cap = teamSizeCap(env);
    const requestedMax =
      body?.maxMembers && Number.isInteger(body.maxMembers) && body.maxMembers > 0
        ? Math.min(body.maxMembers, cap)
        : cap;

    const teamId = crypto.randomUUID();
    const inviteCode = generateInviteCode(name);
    const nowIso = now.toISOString();

    await env.DB.prepare(
      `INSERT INTO teams (id, name, captain_account_id, invite_code, max_members, created_at)
       VALUES (?, ?, ?, ?, ?, ?)`,
    )
      .bind(teamId, name, account.id, inviteCode, requestedMax, nowIso)
      .run();

    await ensureTeamPlacement(env, teamId, seasonKey, now);

    await env.DB.prepare(
      `INSERT INTO memberships (id, team_id, account_id, season_key, joined_week_monday, created_at)
       VALUES (?, ?, ?, ?, ?, ?)`,
    )
      .bind(crypto.randomUUID(), teamId, account.id, seasonKey, currentWeek.monday, nowIso)
      .run();

    const detail = await buildTeamDetail(env, teamId, account.id, now);
    return json({ team: detail }, 201);
  }

  // POST /v1/teams/join
  if (method === "POST" && path === "/v1/teams/join") {
    const body = await readJsonBody<{ inviteCode?: string }>(request);
    const code = normalizeInviteCode(text(body?.inviteCode));
    if (!code) {
      return errorJson("INVALID_INVITE_CODE", "Enter a Team Invite code.", 400);
    }

    const team = await env.DB.prepare(
      `SELECT id, max_members FROM teams WHERE invite_code = ?`,
    )
      .bind(code)
      .first<{ id: string; max_members: number }>();

    if (!team) {
      return errorJson("TEAM_NOT_FOUND", "No Team matches that Invite code.", 404);
    }

    const currentWeek = weekContaining(formatIsoDateUtc(now));
    const seasonKey = currentWeek.season.key;

    const alreadyMember = await env.DB.prepare(
      `SELECT id FROM memberships WHERE team_id = ? AND account_id = ? AND season_key = ?`,
    )
      .bind(team.id, account.id, seasonKey)
      .first<{ id: string }>();

    if (!alreadyMember) {
      const myCount = await env.DB.prepare(
        `SELECT COUNT(*) AS cnt FROM memberships WHERE account_id = ? AND season_key = ?`,
      )
        .bind(account.id, seasonKey)
        .first<{ cnt: number }>();
      if (Number(myCount?.cnt ?? 0) >= maxMembershipsPerSeason(env)) {
        return errorJson("MEMBERSHIP_LIMIT", "You have reached the maximum number of Teams for this Season.", 409);
      }

      const teamCount = await env.DB.prepare(
        `SELECT COUNT(*) AS cnt FROM memberships WHERE team_id = ? AND season_key = ?`,
      )
        .bind(team.id, seasonKey)
        .first<{ cnt: number }>();
      if (Number(teamCount?.cnt ?? 0) >= Number(team.max_members)) {
        return errorJson("TEAM_FULL", "This Team has reached its member limit for the Season.", 409);
      }

      await ensureTeamPlacement(env, team.id, seasonKey, now);
      await env.DB.prepare(
        `INSERT INTO memberships (id, team_id, account_id, season_key, joined_week_monday, created_at)
         VALUES (?, ?, ?, ?, ?, ?)`,
      )
        .bind(crypto.randomUUID(), team.id, account.id, seasonKey, currentWeek.monday, now.toISOString())
        .run();
    }

    const detail = await buildTeamDetail(env, team.id, account.id, now);
    return json({ team: detail });
  }

  // POST /v1/teams/:teamId/rotate-invite
  const rotateMatch = /^\/v1\/teams\/([^/]+)\/rotate-invite$/.exec(path);
  if (method === "POST" && rotateMatch) {
    const teamId = decodeURIComponent(rotateMatch[1]!);
    const team = await env.DB.prepare(`SELECT id, name, captain_account_id FROM teams WHERE id = ?`)
      .bind(teamId)
      .first<{ id: string; name: string; captain_account_id: string | null }>();
    if (!team) return errorJson("NOT_FOUND", "Team not found.", 404);
    if (team.captain_account_id !== account.id) {
      return errorJson("FORBIDDEN", "Only the Team Captain can rotate the Invite code.", 403);
    }
    const nextCode = generateInviteCode(team.name);
    await env.DB.prepare(`UPDATE teams SET invite_code = ? WHERE id = ?`).bind(nextCode, team.id).run();
    return json({ inviteCode: nextCode });
  }

  // GET /v1/teams/:teamId/export.csv
  const exportMatch = /^\/v1\/teams\/([^/]+)\/export\.csv$/.exec(path);
  if (method === "GET" && exportMatch) {
    const teamId = decodeURIComponent(exportMatch[1]!);
    const currentWeek = weekContaining(formatIsoDateUtc(now));
    const seasonParam = url.searchParams.get("season");
    const season = seasonParam ? parseSeasonKey(seasonParam) : currentWeek.season;
    if (!season) {
      return errorJson("INVALID_SEASON", "Season must be formatted like YYYY-H1 or YYYY-H2.", 400);
    }
    const unitParam = url.searchParams.get("unit");
    const unit: DistanceUnit = unitParam === "mi" ? "mi" : unitParam === "km" ? "km" : account.unit;

    const membership = await env.DB.prepare(
      `SELECT t.name FROM memberships m JOIN teams t ON t.id = m.team_id
       WHERE m.team_id = ? AND m.account_id = ? AND m.season_key = ?`,
    )
      .bind(teamId, account.id, season.key)
      .first<{ name: string }>();

    if (!membership) {
      return errorJson("FORBIDDEN", "Only Team members can export Team totals.", 403);
    }

    const throughMonday = season.key === currentWeek.season.key ? currentWeek.monday : undefined;
    const weeks = weeksInSeason(season, throughMonday);

    const memberRows = await env.DB.prepare(
      `SELECT a.id AS account_id, a.display_name
       FROM memberships m
       JOIN accounts a ON a.id = m.account_id AND a.deleted_at IS NULL
       WHERE m.team_id = ? AND m.season_key = ?`,
    )
      .bind(teamId, season.key)
      .all<{ account_id: string; display_name: string }>();

    const weeklyRunRows = await env.DB.prepare(
      `SELECT m.account_id, r.week_monday, COALESCE(SUM(r.metres), 0) AS metres
       FROM memberships m
       JOIN runs r
         ON r.account_id = m.account_id
        AND r.season_key = m.season_key
        AND r.week_monday >= m.joined_week_monday
        AND r.deleted_at IS NULL
       WHERE m.team_id = ? AND m.season_key = ?
       GROUP BY m.account_id, r.week_monday`,
    )
      .bind(teamId, season.key)
      .all<{ account_id: string; week_monday: string; metres: number }>();

    const byAccount = new Map<string, Record<string, number>>();
    for (const r of weeklyRunRows.results) {
      const rec = byAccount.get(r.account_id) ?? {};
      rec[r.week_monday] = Number(r.metres);
      byAccount.set(r.account_id, rec);
    }

    const csvRows: CsvRunnerRow[] = memberRows.results.map((m) => {
      const wm = byAccount.get(m.account_id) ?? {};
      let seasonMetres = 0;
      let activeWeeks = 0;
      for (const w of weeks) {
        const val = wm[w.monday] ?? 0;
        seasonMetres += val;
        if (val > 0) activeWeeks++;
      }
      return {
        displayName: m.display_name,
        weeklyMetres: wm,
        seasonMetres,
        activeWeeks,
      };
    });

    const anonRows = await env.DB.prepare(
      `SELECT week_monday, COALESCE(SUM(metres), 0) AS metres
       FROM anonymous_team_distance
       WHERE team_id = ? AND season_key = ?
       GROUP BY week_monday`,
    )
      .bind(teamId, season.key)
      .all<{ week_monday: string; metres: number }>();

    const anonymousWeeklyMetres: Record<string, number> = {};
    for (const a of anonRows.results) {
      anonymousWeeklyMetres[a.week_monday] = Number(a.metres);
    }

    const csv = buildTeamTotalsCsv({
      teamName: membership.name,
      seasonLabel: season.label,
      unit,
      weeks,
      rows: csvRows,
      anonymousWeeklyMetres,
    });

    const slug = membership.name.toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-|-$/g, "") || "team";
    return new Response(csv, {
      status: 200,
      headers: {
        "Content-Type": "text/csv; charset=utf-8",
        "Content-Disposition": `attachment; filename="${slug}-${season.key}.csv"`,
        ...CORS_HEADERS,
      },
    });
  }

  // GET /v1/teams/:teamId
  const teamDetailMatch = /^\/v1\/teams\/([^/]+)$/.exec(path);
  if (method === "GET" && teamDetailMatch) {
    const teamId = decodeURIComponent(teamDetailMatch[1]!);
    const detail = await buildTeamDetail(env, teamId, account.id, now);
    if (!detail) return errorJson("NOT_FOUND", "Team not found.", 404);
    return json({ team: detail });
  }

  // GET /v1/leagues/:teamId
  const leagueMatch = /^\/v1\/leagues\/([^/]+)$/.exec(path);
  if (method === "GET" && leagueMatch) {
    const teamId = decodeURIComponent(leagueMatch[1]!);
    const view = await computeLeagueView(env, teamId, account.id, now);
    if (!view) return errorJson("NOT_FOUND", "League not found for Team.", 404);
    return json(view);
  }

  return errorJson("NOT_FOUND", "Endpoint not found.", 404);
}
