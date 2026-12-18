# Worldrunner

A team running game and running-club distance aggregator: runners log or import real on-foot distance, moving their club along a virtual route around the world and up or down leagues each season, with Excel-ready CSV exports of weekly and seasonal totals. Domain terms are in [`CONTEXT.md`](CONTEXT.md), design decisions in [`docs/`](docs/), the Cloudflare Workers + D1 backend in [`backend/`](backend/), shared JSON API fixtures in [`contracts/`](contracts/), and the Android app in [`android/`](android/).

## Running the backend for your club (Cloudflare Workers + D1)

The backend supports large running clubs (default cap: 500 runners per Team), passwordless 6-digit email sign-in, idempotent Run sync, League Standings, Excel-compatible UTF-8 CSV exports (`/v1/teams/:id/export.csv`), and a built-in mobile web companion at `/` so iPhone runners and desktop Captains can sign in, log runs, and export CSVs without a separate iOS app.

```sh
cd backend
npm install
npx wrangler d1 create worldrunner        # paste the database_id into backend/wrangler.toml
npm run db:migrate:remote
npx wrangler secret put RESEND_API_KEY    # or set DEV_AUTH_ECHO="true" in wrangler.toml for local/dev testing
npm run deploy
```

Once deployed:
- **Android runners**: Open **Profile → Club sync**, enter your Worker URL (`https://worldrunner-api.<subdomain>.workers.dev`), sign in with your email code, then join the club using its **Invite code** in **Teams**. Tap **Import runs from Health Connect** on **Home**—or turn on **Automatic Health Connect import** in **Profile**—to sync runs from Garmin Connect, Strava, Wahoo, Samsung Health, Google Fit, Polar, COROS, etc.
- **iPhone & desktop runners**: Open your Worker URL in Safari/Chrome, sign in with the same email code, and join with the club's **Invite code**. Log runs manually, upload `.gpx` / `.tcx` files, or generate a personal **Apple Shortcut token** to auto-import Apple Health workouts (including Garmin, Strava, Wahoo, and Apple Watch runs) via the built-in iOS Shortcuts app.
- **Club totals export**: Open your Team in the Android app (or the web companion) and tap **Export CSV** to save an Excel-ready spreadsheet of every member's weekly and seasonal totals.

## Install the test app on Android

**[Download the latest Worldrunner test APK](https://github.com/abr3du/worldrunner/releases/latest/download/worldrunner-test-debug.apk)**

This debug build works right away in persistent local mode (runs, display name, units, and local teams are saved on the phone across restarts) and connects to a live Worldrunner Cloudflare Workers backend from **Profile → Club sync**. Standings also includes a snapshot of a real kmspiel league (see [ADR 0003](docs/adr/0003-kmspiel-standings-prototype.md)); the screen shows when the snapshot was taken. Android 8.0 or newer.

1. Open the link above on your phone and download the APK.
2. Tap the downloaded file. Android will say installing from this source is not allowed: tap **Settings**, turn on **Allow from this source** for the app you downloaded with (your browser or Files app), then go back and tap **Install**.
3. If Play Protect warns about an unknown app, tap **More details → Install anyway**. It warns because the test build is not from the Play Store.

To import runs instead of typing them, tap **Import runs from Health Connect** on Home. It reads running and walking sessions that Garmin Connect, Strava or similar apps share with Health Connect (for Garmin: Garmin Connect → More → Settings → Health Connect).

Newer test builds install over the old one. Every build is listed under [Releases](https://github.com/abr3du/worldrunner/releases), each with a `.sha256` checksum.

## Publishing a test build

Pushing to `main` with changes under `android/` runs [`.github/workflows/android-test-apk.yml`](.github/workflows/android-test-apk.yml): tests, lint, then a signed debug APK published as release `android-test-<versionCode>`. `versionCode` is the commit count, so each newer build updates the installed app. The workflow can also be started by hand from the Actions tab.

All test APKs are signed with one test key, held only in these repository secrets:

- `ANDROID_KEYSTORE_BASE64`: base64-encoded keystore
- `ANDROID_KEYSTORE_PASSWORD`
- `ANDROID_KEY_ALIAS`
- `ANDROID_KEY_PASSWORD`

Never commit the keystore, and keep a backup of it: an APK signed with a different key cannot update the installed app, so testers would have to uninstall first and lose their data.
