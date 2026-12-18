import type { D1Database } from "./db/d1.js";

export type DistanceUnit = "km" | "mi";
export type Zone = "Promotion" | "Safe" | "Relegation";
export type SyncStatus = "Pending" | "Confirmed" | "NeedsAttention";

export interface Env {
  DB: D1Database;
  TEAM_SIZE_CAP?: string;
  MAX_MEMBERSHIPS_PER_SEASON?: string;
  DEV_AUTH_ECHO?: string;
  RESEND_API_KEY?: string;
  EMAIL_FROM?: string;
}

export interface RunnerDto {
  id: string;
  displayName: string;
  unit: DistanceUnit;
  email: string;
}

export interface RunRecordingDto {
  id: string;
  start: string;
  end: string;
  sourceApp?: string | null;
}

export interface RunDto {
  id: string;
  idempotencyKey: string;
  date: string;
  weekMonday: string;
  metres: number;
  status: SyncStatus;
  recording?: RunRecordingDto | null;
}

export interface TeamDto {
  id: string;
  name: string;
  isMine: boolean;
}

export interface StandingDto {
  rank: number;
  team: TeamDto;
  totalMetres: number;
  activeRunners: number;
  zone: Zone;
}

export interface TeammateTotalDto {
  displayName: string;
  weeklyMetres: number;
  seasonMetres: number;
  isMe: boolean;
}

export interface TeamDetailDto {
  team: TeamDto;
  leagueName: string;
  standing: StandingDto;
  inviteCode: string;
  isCaptain: boolean;
  memberCount: number;
  maxMembers: number;
  roster: TeammateTotalDto[];
}

export interface RouteProgressDto {
  travelledMetres: number;
  routeLengthMetres: number;
  nextPlace: string;
}

export interface LeagueDto {
  id: string;
  name: string;
  tier: number;
  standings: StandingDto[];
}

export interface LeagueViewDto {
  league: LeagueDto;
  routeProgress: RouteProgressDto;
}

export interface ApiErrorBody {
  error: {
    code: string;
    message: string;
    limitMetres?: number;
  };
}
