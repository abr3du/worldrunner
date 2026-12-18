import type { StandingDto, Zone } from "../types.js";

export interface TeamStandingInput {
  id: string;
  name: string;
  isMine: boolean;
  totalMetres: number;
  activeRunners: number;
  createdAt: string;
}

const PROMOTED = 2;
const RELEGATED = 2;

/**
 * Ranks Teams within a League per CONTEXT.md:
 * 1) Higher total distance
 * 2) More Runners with a nonzero total in the Season
 * 3) Older Team (earlier createdAt)
 */
export function rankLeagueTeams(
  teams: TeamStandingInput[],
  tier: number,
  lowestTier: number,
): StandingDto[] {
  const sorted = [...teams].sort((a, b) => {
    if (b.totalMetres !== a.totalMetres) return b.totalMetres - a.totalMetres;
    if (b.activeRunners !== a.activeRunners) return b.activeRunners - a.activeRunners;
    return a.createdAt.localeCompare(b.createdAt);
  });

  return sorted.map((t, index) => {
    const rank = index + 1;
    let zone: Zone = "Safe";
    if (sorted.length >= 4) {
      if (tier > 1 && rank <= PROMOTED) zone = "Promotion";
      else if (tier < lowestTier && rank > sorted.length - RELEGATED) zone = "Relegation";
    }
    return {
      rank,
      team: { id: t.id, name: t.name, isMine: t.isMine },
      totalMetres: t.totalMetres,
      activeRunners: t.activeRunners,
      zone,
    };
  });
}
