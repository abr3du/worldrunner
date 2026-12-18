import { describe, expect, it } from "vitest";
import { isWeekOpenAt, weekContaining, weeksInSeason } from "../src/domain/calendar.js";
import { WORLD_ROUTE_LENGTH_METRES, routeProgressFor } from "../src/domain/route.js";
import { validateRun } from "../src/domain/validation.js";

describe("calendar and route parity with :core:model", () => {
  it("computes ISO week, season, and Tuesday 23:59 UTC week close", () => {
    const week = weekContaining("2026-10-07");
    expect(week.monday).toBe("2026-10-05");
    expect(week.sunday).toBe("2026-10-11");
    expect(week.isoLabel).toBe("2026-W41");
    expect(week.season.key).toBe("2026-H2");
    expect(week.season.label).toBe("Autumn 2026");
    expect(week.closesAt).toBe("2026-10-13T23:59:00.000Z");

    expect(isWeekOpenAt(week, new Date("2026-10-13T23:59:00.000Z"))).toBe(true);
    expect(isWeekOpenAt(week, new Date("2026-10-13T23:59:01.000Z"))).toBe(false);
  });

  it("assigns boundary weeks by where Thursday falls", () => {
    // 2026-06-29 (Mon) -> Thursday is 2026-07-02 -> belongs to Autumn 2026 (H2)
    const boundary = weekContaining("2026-06-29");
    expect(boundary.season.key).toBe("2026-H2");
    expect(boundary.numberInSeason).toBe(1);
    const seasonWeeks = weeksInSeason(boundary.season, "2026-07-13");
    expect(seasonWeeks.map((w) => w.monday)).toEqual(["2026-06-29", "2026-07-06", "2026-07-13"]);
  });

  it("matches WorldRoute circuit length (~36,084 km)", () => {
    expect(Math.round(WORLD_ROUTE_LENGTH_METRES / 1000)).toBe(36_084);
    const start = routeProgressFor(0);
    expect(start.nextPlace).toBe("Madrid");
  });

  it("validates Run limits and closed Weeks", () => {
    const now = new Date("2026-10-07T12:00:00Z");
    expect(validateRun({ metres: 10_000, date: "2026-10-07", now, sameDayOtherMetres: 0 }).ok).toBe(true);
    expect(validateRun({ metres: 100_001, date: "2026-10-07", now, sameDayOtherMetres: 0 })).toMatchObject({
      ok: false,
      code: "OVER_RUN_LIMIT",
    });
    expect(validateRun({ metres: 60_000, date: "2026-10-07", now, sameDayOtherMetres: 100_000 })).toMatchObject({
      ok: false,
      code: "OVER_DAY_LIMIT",
    });
    expect(validateRun({ metres: 5_000, date: "2026-09-20", now, sameDayOtherMetres: 0 })).toMatchObject({
      ok: false,
      code: "WEEK_CLOSED",
    });
  });
});
