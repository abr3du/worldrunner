import type { RouteProgressDto } from "../types.js";

/**
 * Mirrors android/core/model/.../WorldRoute.kt so server-computed RouteProgress
 * always matches the Android map waypoints and circuit length.
 */
const EARTH_RADIUS_M = 6_371_008.8;

const WAYPOINTS: ReadonlyArray<{ name: string; lat: number; lon: number }> = [
  { name: "Lisbon", lat: 38.7223, lon: -9.1393 },
  { name: "Madrid", lat: 40.4168, lon: -3.7038 },
  { name: "Barcelona", lat: 41.3874, lon: 2.1686 },
  { name: "Marseille", lat: 43.2965, lon: 5.3698 },
  { name: "Milan", lat: 45.4642, lon: 9.19 },
  { name: "Vienna", lat: 48.2082, lon: 16.3738 },
  { name: "Budapest", lat: 47.4979, lon: 19.0402 },
  { name: "Belgrade", lat: 44.7866, lon: 20.4489 },
  { name: "Istanbul", lat: 41.0082, lon: 28.9784 },
  { name: "Tehran", lat: 35.6892, lon: 51.389 },
  { name: "Delhi", lat: 28.6139, lon: 77.209 },
  { name: "Kolkata", lat: 22.5726, lon: 88.3639 },
  { name: "Bangkok", lat: 13.7563, lon: 100.5018 },
  { name: "Hanoi", lat: 21.0278, lon: 105.8342 },
  { name: "Hong Kong", lat: 22.3193, lon: 114.1694 },
  { name: "Shanghai", lat: 31.2304, lon: 121.4737 },
  { name: "Seoul", lat: 37.5665, lon: 126.978 },
  { name: "Tokyo", lat: 35.6762, lon: 139.6503 },
  { name: "Honolulu", lat: 21.3099, lon: -157.8581 },
  { name: "San Francisco", lat: 37.7749, lon: -122.4194 },
  { name: "Denver", lat: 39.7392, lon: -104.9903 },
  { name: "Chicago", lat: 41.8781, lon: -87.6298 },
  { name: "New York", lat: 40.7128, lon: -74.006 },
  { name: "Ponta Delgada", lat: 37.7412, lon: -25.6756 },
];

function toRad(deg: number): number {
  return (deg * Math.PI) / 180;
}

function greatCircleMetres(a: { lat: number; lon: number }, b: { lat: number; lon: number }): number {
  const lat1 = toRad(a.lat);
  const lat2 = toRad(b.lat);
  const dLat = lat2 - lat1;
  const dLon = toRad(b.lon - a.lon);
  const h = Math.sin(dLat / 2) ** 2 + Math.cos(lat1) * Math.cos(lat2) * Math.sin(dLon / 2) ** 2;
  return Math.round(2 * EARTH_RADIUS_M * Math.asin(Math.sqrt(Math.min(1, Math.max(0, h)))));
}

const CUMULATIVE: number[] = (() => {
  const out = [0];
  let total = 0;
  for (let i = 0; i < WAYPOINTS.length; i++) {
    total += greatCircleMetres(WAYPOINTS[i]!, WAYPOINTS[(i + 1) % WAYPOINTS.length]!);
    out.push(total);
  }
  return out;
})();

export const WORLD_ROUTE_LENGTH_METRES = CUMULATIVE[CUMULATIVE.length - 1]!;

export function routeProgressFor(travelledMetres: number): RouteProgressDto {
  const safe = Math.max(0, Math.round(travelledMetres));
  const into = safe % WORLD_ROUTE_LENGTH_METRES;
  let leg = 0;
  for (let i = 0; i < WAYPOINTS.length; i++) {
    if (CUMULATIVE[i]! <= into) leg = i;
  }
  const next = WAYPOINTS[(leg + 1) % WAYPOINTS.length]!;
  return {
    travelledMetres: safe,
    routeLengthMetres: WORLD_ROUTE_LENGTH_METRES,
    nextPlace: next.name,
  };
}
