---
status: accepted
---

# Support large running clubs, CSV exports, and a web companion

Worldrunner's primary audience is real running clubs (often 100+ Runners) that want to unify on-foot distance across phones and watches, see their club move along the virtual Route, and export aggregated totals for club newsletters, spreadsheets, or external reporting.

## Decisions

1. **Large club Teams:** The default Team size cap is raised from 10 to 500 (still server-configurable per Team) so an entire running club can belong to one Team instead of splitting into arbitrary 10-person squads.
2. **CSV export of totals:** Any member (and especially the Captain) can export their Team's current Season totals as an Excel-compatible UTF-8 CSV containing each Runner's Display name, Season total, active Week count, and per-Week totals, plus a Team total row. Only aggregated Weekly and Season totals are exported — individual Runs remain private to their owner.
3. **Web companion on the same Worker:** Because running clubs include both Android and iPhone Runners, the Cloudflare Worker serves a lightweight mobile-first web companion alongside the `/v1/*` JSON API. iPhone Runners and desktop Captains can sign in with an email code, join by Invite code, log Runs, view Standings, and download the club CSV without waiting for a native iOS app.
4. **Source app visibility on Imported runs:** When Health Connect provides the recording app's package name (`dataOrigin`), the Android app maps common running apps (Garmin Connect, Strava, Wahoo, Samsung Health, Google Fit, Polar, Coros, Suunto, Nike Run Club, Adidas Running) to a readable source label shown on the Runner's own Run list.

## Consequences

- `TeamDetail` includes each teammate's Season total alongside their current Weekly total, and exposes the Team's `inviteCode` and `isCaptain` flag to members.
- The CSV export uses UTF-8 with BOM and RFC 4180 quoting so Excel opens international Display names cleanly, and neutralizes spreadsheet formula prefixes (`=`, `+`, `-`, `@`).
- Android remains the primary native client with Health Connect import; iOS users get immediate day-one access through the web companion using the exact same backend and Accounts.
