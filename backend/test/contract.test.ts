import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { describe, expect, it } from "vitest";
import type { ApiErrorBody, LeagueViewDto, RunDto, RunnerDto, TeamDetailDto } from "../src/types.js";

/**
 * Contract test verifying the shared JSON fixtures in contracts/v1-fixtures.json
 * match the TypeScript API DTO shapes. The Android client tests the exact same file.
 */
describe("shared v1 JSON API contract", () => {
  const fixtures = JSON.parse(
    readFileSync(resolve(import.meta.dirname, "../../contracts/v1-fixtures.json"), "utf-8"),
  ) as {
    meResponse: { runner: RunnerDto; serverTime: string; currentWeek: { monday: string; closesAt: string } };
    runsResponse: { runs: RunDto[] };
    teamsResponse: { teams: TeamDetailDto[] };
    leagueViewResponse: LeagueViewDto;
    errorResponse: ApiErrorBody;
  };

  it("parses runner, runs, teams, league view, and error fixtures", () => {
    expect(fixtures.meResponse.runner.unit).toBe("km");
    expect(fixtures.runsResponse.runs[0]?.metres).toBe(10_500);
    expect(fixtures.runsResponse.runs[0]?.recording?.sourceApp).toBe("Garmin Connect");
    expect(fixtures.teamsResponse.teams[0]?.maxMembers).toBe(500);
    expect(fixtures.teamsResponse.teams[0]?.inviteCode).toBe("LGAL-7K3M2P");
    expect(fixtures.leagueViewResponse.routeProgress.nextPlace).toBe("Madrid");
    expect(fixtures.errorResponse.error.code).toBe("OVER_RUN_LIMIT");
  });
});
