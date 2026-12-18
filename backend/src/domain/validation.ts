import { isValidIsoDate, isWeekOpenAt, weekContaining } from "./calendar.js";

export interface RunLimits {
  perRunMetres: number;
  perDayMetres: number;
}

export const DEFAULT_RUN_LIMITS: RunLimits = {
  perRunMetres: 100_000,
  perDayMetres: 150_000,
};

export type RunValidationResult =
  | { ok: true }
  | { ok: false; code: "INVALID_DATE"; message: string }
  | { ok: false; code: "NOT_POSITIVE"; message: string }
  | { ok: false; code: "IN_FUTURE"; message: string }
  | { ok: false; code: "WEEK_CLOSED"; message: string }
  | { ok: false; code: "OVER_RUN_LIMIT"; message: string; limitMetres: number }
  | { ok: false; code: "OVER_DAY_LIMIT"; message: string; limitMetres: number };

/**
 * Authoritative server-side Run validation.
 * Allows +1 day tolerance on "today" in UTC so runners east of UTC (e.g. UTC+14) can log their local date.
 */
export function validateRun(params: {
  metres: number;
  date: string;
  now: Date;
  sameDayOtherMetres: number;
  limits?: RunLimits;
}): RunValidationResult {
  const limits = params.limits ?? DEFAULT_RUN_LIMITS;
  if (!isValidIsoDate(params.date)) {
    return { ok: false, code: "INVALID_DATE", message: "Run date must be a valid YYYY-MM-DD date." };
  }
  if (!Number.isInteger(params.metres) || params.metres <= 0) {
    return { ok: false, code: "NOT_POSITIVE", message: "Distance must be a positive integer number of metres." };
  }
  // Max local date anywhere on Earth is UTC + 14 hours
  const maxLocalDate = new Date(params.now.getTime() + 14 * 3_600_000).toISOString().slice(0, 10);
  if (params.date > maxLocalDate) {
    return { ok: false, code: "IN_FUTURE", message: "Run date cannot be in the future." };
  }
  const week = weekContaining(params.date);
  if (!isWeekOpenAt(week, params.now)) {
    return { ok: false, code: "WEEK_CLOSED", message: "That Week is already closed." };
  }
  if (params.metres > limits.perRunMetres) {
    return {
      ok: false,
      code: "OVER_RUN_LIMIT",
      message: "Run exceeds the maximum distance for a single Run.",
      limitMetres: limits.perRunMetres,
    };
  }
  if (params.metres + params.sameDayOtherMetres > limits.perDayMetres) {
    return {
      ok: false,
      code: "OVER_DAY_LIMIT",
      message: "Combined Runs on this date exceed the daily Run limit.",
      limitMetres: limits.perDayMetres,
    };
  }
  return { ok: true };
}
