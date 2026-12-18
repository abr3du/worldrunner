/**
 * Authoritative ISO Week, Season, and Week close calendar rules.
 * Mirrors android/core/model/.../Calendar.kt exactly.
 */

export type SeasonHalf = "First" | "Second";

export interface Season {
  year: number;
  half: SeasonHalf;
  key: string; // e.g. "2026-H1" or "2026-H2"
  label: string; // e.g. "Spring 2026" or "Autumn 2026"
  firstWeekMonday: string;
}

export interface Week {
  monday: string; // YYYY-MM-DD
  sunday: string; // YYYY-MM-DD
  thursday: string; // YYYY-MM-DD
  isoLabel: string; // e.g. "2026-W50"
  season: Season;
  numberInSeason: number;
  closesAt: string; // ISO-8601 UTC (Tuesday 23:59:00Z after the Week ends)
}

const DATE_RE = /^\d{4}-\d{2}-\d{2}$/;

export function isValidIsoDate(value: string): boolean {
  if (!DATE_RE.test(value)) return false;
  const parsed = parseIsoDateUtc(value);
  return formatIsoDateUtc(parsed) === value;
}

export function parseIsoDateUtc(isoDate: string): Date {
  const parts = isoDate.split("-").map(Number);
  return new Date(Date.UTC(parts[0]!, parts[1]! - 1, parts[2]!));
}

export function formatIsoDateUtc(date: Date): string {
  const y = date.getUTCFullYear().toString().padStart(4, "0");
  const m = (date.getUTCMonth() + 1).toString().padStart(2, "0");
  const d = date.getUTCDate().toString().padStart(2, "0");
  return `${y}-${m}-${d}`;
}

export function addDaysUtc(isoDate: string, days: number): string {
  const d = parseIsoDateUtc(isoDate);
  d.setUTCDate(d.getUTCDate() + days);
  return formatIsoDateUtc(d);
}

/** ISO day of week: Monday=1 ... Sunday=7. */
function isoDayOfWeek(date: Date): number {
  const day = date.getUTCDay();
  return day === 0 ? 7 : day;
}

export function mondayOf(isoDate: string): string {
  const d = parseIsoDateUtc(isoDate);
  const offset = isoDayOfWeek(d) - 1;
  d.setUTCDate(d.getUTCDate() - offset);
  return formatIsoDateUtc(d);
}

export function seasonForYearHalf(year: number, half: SeasonHalf): Season {
  const month = half === "First" ? 1 : 7;
  const start = new Date(Date.UTC(year, month - 1, 1));
  // First Thursday on or after Jan 1 / Jul 1
  const dow = isoDayOfWeek(start);
  const daysUntilThu = (4 - dow + 7) % 7;
  start.setUTCDate(start.getUTCDate() + daysUntilThu);
  const firstThursday = formatIsoDateUtc(start);
  const firstWeekMonday = mondayOf(firstThursday);
  return {
    year,
    half,
    key: `${year}-${half === "First" ? "H1" : "H2"}`,
    label: `${half === "First" ? "Spring" : "Autumn"} ${year}`,
    firstWeekMonday,
  };
}

export function seasonContainingDate(isoDate: string): Season {
  const d = parseIsoDateUtc(isoDate);
  const year = d.getUTCFullYear();
  const half: SeasonHalf = d.getUTCMonth() + 1 <= 6 ? "First" : "Second";
  return seasonForYearHalf(year, half);
}

export function isoWeekLabel(mondayIso: string): string {
  const thu = parseIsoDateUtc(addDaysUtc(mondayIso, 3));
  const weekYear = thu.getUTCFullYear();
  const jan4 = new Date(Date.UTC(weekYear, 0, 4));
  const jan4Monday = parseIsoDateUtc(mondayOf(formatIsoDateUtc(jan4)));
  const weekNum = Math.round((parseIsoDateUtc(mondayIso).getTime() - jan4Monday.getTime()) / (7 * 86_400_000)) + 1;
  return `${weekYear}-W${String(weekNum).padStart(2, "0")}`;
}

export function weekContaining(isoDate: string): Week {
  const monday = mondayOf(isoDate);
  const sunday = addDaysUtc(monday, 6);
  const thursday = addDaysUtc(monday, 3);
  const season = seasonContainingDate(thursday);
  const weeksBetween = Math.round(
    (parseIsoDateUtc(monday).getTime() - parseIsoDateUtc(season.firstWeekMonday).getTime()) / (7 * 86_400_000),
  );
  // Tuesday 23:59 UTC after the Week ends = Monday + 8 days at 23:59:00Z
  const closesDate = addDaysUtc(monday, 8);
  const closesAt = `${closesDate}T23:59:00.000Z`;
  return {
    monday,
    sunday,
    thursday,
    isoLabel: isoWeekLabel(monday),
    season,
    numberInSeason: weeksBetween + 1,
    closesAt,
  };
}

export function isWeekOpenAt(week: Week, now: Date): boolean {
  return now.getTime() <= Date.parse(week.closesAt);
}

export function previousWeek(week: Week): Week {
  return weekContaining(addDaysUtc(week.monday, -7));
}

/** Lists all Weeks from the start of [season] up to and including [throughWeek] (or all weeks of the season). */
export function weeksInSeason(season: Season, throughMonday?: string): Week[] {
  const weeks: Week[] = [];
  let cursor = season.firstWeekMonday;
  while (true) {
    const w = weekContaining(cursor);
    if (w.season.key !== season.key) break;
    if (throughMonday && w.monday > throughMonday) break;
    weeks.push(w);
    cursor = addDaysUtc(cursor, 7);
  }
  return weeks;
}

export function parseSeasonKey(key: string): Season | null {
  const m = /^(\d{4})-H([12])$/.exec(key);
  if (!m) return null;
  return seasonForYearHalf(Number(m[1]), m[2] === "1" ? "First" : "Second");
}
