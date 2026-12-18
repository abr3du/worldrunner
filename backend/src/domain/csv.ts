import type { DistanceUnit } from "../types.js";
import type { Week } from "./calendar.js";

export interface CsvRunnerRow {
  displayName: string;
  weeklyMetres: Record<string, number>; // keyed by week.monday
  seasonMetres: number;
  activeWeeks: number;
}

const METRES_PER_MILE = 1609.344;

function formatDistanceValue(metres: number, unit: DistanceUnit): string {
  const val = unit === "mi" ? metres / METRES_PER_MILE : metres / 1000;
  return val.toFixed(2);
}

/** Neutralizes Excel formula injection and applies RFC 4180 CSV escaping. */
function escapeCsvCell(raw: string): string {
  const safe = /^[=+\-@\t\r]/.test(raw) ? `'${raw}` : raw;
  if (/[",\r\n]/.test(safe)) {
    return `"${safe.replace(/"/g, '""')}"`;
  }
  return safe;
}

/**
 * Generates an Excel-ready UTF-8 (with BOM) CSV of weekly and seasonal totals per Runner.
 * Individual Runs are never included, preserving Runner privacy per CONTEXT.md.
 */
export function buildTeamTotalsCsv(params: {
  teamName: string;
  seasonLabel: string;
  unit: DistanceUnit;
  weeks: Week[];
  rows: CsvRunnerRow[];
  anonymousWeeklyMetres?: Record<string, number>;
}): string {
  const unitLabel = params.unit === "mi" ? "mi" : "km";
  const header = [
    "Display name",
    `Season total (${unitLabel})`,
    "Active weeks",
    ...params.weeks.map((w) => `${w.isoLabel} (${unitLabel})`),
  ];

  const sortedRows = [...params.rows].sort((a, b) => {
    if (b.seasonMetres !== a.seasonMetres) return b.seasonMetres - a.seasonMetres;
    return a.displayName.localeCompare(b.displayName);
  });

  const lines: string[] = [header.map(escapeCsvCell).join(",")];
  const teamWeekTotals: Record<string, number> = {};
  let teamSeasonTotal = 0;

  for (const row of sortedRows) {
    teamSeasonTotal += row.seasonMetres;
    const weekCells = params.weeks.map((w) => {
      const m = row.weeklyMetres[w.monday] ?? 0;
      teamWeekTotals[w.monday] = (teamWeekTotals[w.monday] ?? 0) + m;
      return formatDistanceValue(m, params.unit);
    });
    const cells = [
      row.displayName,
      formatDistanceValue(row.seasonMetres, params.unit),
      String(row.activeWeeks),
      ...weekCells,
    ];
    lines.push(cells.map(escapeCsvCell).join(","));
  }

  // Include preserved anonymous distance from deleted accounts (closed weeks), if any.
  const anon = params.anonymousWeeklyMetres ?? {};
  const anonSeasonTotal = Object.values(anon).reduce((acc, m) => acc + m, 0);
  if (anonSeasonTotal > 0) {
    teamSeasonTotal += anonSeasonTotal;
    const anonActiveWeeks = params.weeks.filter((w) => (anon[w.monday] ?? 0) > 0).length;
    const weekCells = params.weeks.map((w) => {
      const m = anon[w.monday] ?? 0;
      teamWeekTotals[w.monday] = (teamWeekTotals[w.monday] ?? 0) + m;
      return formatDistanceValue(m, params.unit);
    });
    lines.push(
      ["Former members (anonymous)", formatDistanceValue(anonSeasonTotal, params.unit), String(anonActiveWeeks), ...weekCells]
        .map(escapeCsvCell)
        .join(","),
    );
  }

  const totalWeekCells = params.weeks.map((w) => formatDistanceValue(teamWeekTotals[w.monday] ?? 0, params.unit));
  lines.push(
    [`TOTAL - ${params.teamName} (${params.seasonLabel})`, formatDistanceValue(teamSeasonTotal, params.unit), "", ...totalWeekCells]
      .map(escapeCsvCell)
      .join(","),
  );

  // UTF-8 BOM ensures Excel detects UTF-8 (umlauts, accents) automatically.
  return "\uFEFF" + lines.join("\r\n") + "\r\n";
}
