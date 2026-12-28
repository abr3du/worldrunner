/**
 * Lightweight, self-contained mobile-first web companion served by the same Cloudflare Worker.
 * Lets iPhone runners and desktop Captains sign in, join a Team with an Invite code,
 * log Runs, inspect Standings, and download the club's Excel-ready CSV totals export.
 */
export function renderWebCompanionHtml(): string {
  return `<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>Worldrunner — Club Companion</title>
  <style>
    :root {
      --bg: #f6f7f4;
      --card: #ffffff;
      --ink: #17211c;
      --muted: #52615a;
      --accent: #1b6b4b;
      --accent-soft: #e5f3ec;
      --border: #dde3df;
      --danger: #b42318;
    }
    * { box-sizing: border-box; }
    body {
      margin: 0;
      font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
      background: var(--bg);
      color: var(--ink);
      line-height: 1.45;
    }
    header {
      background: var(--accent);
      color: #fff;
      padding: 16px 20px;
      display: flex;
      justify-content: space-between;
      align-items: center;
    }
    header h1 { margin: 0; font-size: 1.15rem; }
    header button {
      background: rgba(255,255,255,0.18);
      color: #fff;
      border: 1px solid rgba(255,255,255,0.35);
      border-radius: 8px;
      padding: 6px 12px;
      cursor: pointer;
    }
    main { max-width: 760px; margin: 0 auto; padding: 16px; display: grid; gap: 16px; }
    .card {
      background: var(--card);
      border: 1px solid var(--border);
      border-radius: 14px;
      padding: 16px;
    }
    h2 { margin: 0 0 12px; font-size: 1.05rem; }
    h3 { margin: 16px 0 8px; font-size: 0.95rem; color: var(--muted); }
    label { display: block; font-size: 0.85rem; color: var(--muted); margin-bottom: 4px; }
    input, select {
      width: 100%;
      padding: 10px 12px;
      border: 1px solid var(--border);
      border-radius: 10px;
      font-size: 1rem;
      margin-bottom: 10px;
    }
    .row { display: flex; gap: 10px; flex-wrap: wrap; align-items: center; }
    .row > * { flex: 1; min-width: 140px; }
    button.primary {
      background: var(--accent);
      color: #fff;
      border: none;
      border-radius: 10px;
      padding: 10px 16px;
      font-size: 0.95rem;
      font-weight: 600;
      cursor: pointer;
    }
    button.secondary {
      background: var(--accent-soft);
      color: var(--accent);
      border: 1px solid #c3e2d3;
      border-radius: 10px;
      padding: 9px 14px;
      font-size: 0.9rem;
      font-weight: 600;
      cursor: pointer;
    }
    button.danger {
      background: transparent;
      color: var(--danger);
      border: 1px solid #f2c6c2;
      border-radius: 8px;
      padding: 5px 10px;
      cursor: pointer;
    }
    table { width: 100%; border-collapse: collapse; font-size: 0.92rem; }
    th, td { text-align: left; padding: 8px 6px; border-bottom: 1px solid var(--border); }
    th { color: var(--muted); font-weight: 600; }
    .num { text-align: right; font-variant-numeric: tabular-nums; }
    .pill {
      display: inline-block;
      background: var(--accent-soft);
      color: var(--accent);
      padding: 3px 9px;
      border-radius: 999px;
      font-size: 0.8rem;
      font-weight: 600;
    }
    .muted { color: var(--muted); font-size: 0.88rem; }
    .status { padding: 10px 12px; border-radius: 10px; background: var(--accent-soft); color: var(--accent); display: none; }
    .status.error { background: #fdecec; color: var(--danger); }
    .hidden { display: none !important; }
  </style>
</head>
<body>
  <header>
    <h1>Worldrunner</h1>
    <div id="header-user" class="hidden">
      <span id="runner-name" style="margin-right:10px;font-size:0.9rem;"></span>
      <button id="btn-sign-out" type="button">Sign out</button>
    </div>
  </header>
  <main>
    <div id="status-banner" class="status" role="status" aria-live="polite"></div>

    <section id="auth-card" class="card">
      <h2>Sign in to your running club</h2>
      <p class="muted">Works on iPhone, Android, and desktop. Enter your email to get a 6-digit code.</p>
      <div id="auth-step-1">
        <label for="email">Email</label>
        <input id="email" type="email" placeholder="runner@club.org" autocomplete="email" />
        <label for="display-name">Display name (for new Accounts)</label>
        <input id="display-name" type="text" placeholder="Alex" />
        <button id="btn-send-code" class="primary" type="button">Send sign-in code</button>
      </div>
      <div id="auth-step-2" class="hidden">
        <label for="code">6-digit code</label>
        <input id="code" type="text" inputmode="numeric" maxlength="6" placeholder="123456" />
        <div class="row">
          <button id="btn-verify" class="primary" type="button">Sign in</button>
          <button id="btn-back-email" class="secondary" type="button">Back</button>
        </div>
      </div>
    </section>

    <div id="app-view" class="hidden" style="display:grid;gap:16px;">
      <section class="card">
        <div class="row" style="justify-content:space-between;align-items:baseline;">
          <div>
            <h2 id="week-heading" style="margin-bottom:4px;">This Week</h2>
            <div id="week-total" style="font-size:1.8rem;font-weight:700;">0.00 km</div>
            <div id="week-close-info" class="muted"></div>
          </div>
          <div style="flex:0;">
            <select id="unit-select" aria-label="Distance unit" style="width:auto;margin:0;">
              <option value="km">km</option>
              <option value="mi">mi</option>
            </select>
          </div>
        </div>
        <h3>Log a Run</h3>
        <div class="row">
          <div>
            <label for="run-distance">Distance (<span id="run-unit-label">km</span>)</label>
            <input id="run-distance" type="number" step="0.01" min="0.01" placeholder="10.0" />
          </div>
          <div>
            <label for="run-date">Date</label>
            <input id="run-date" type="date" />
          </div>
        </div>
        <button id="btn-log-run" class="primary" type="button">Log run</button>
        <h3>Your Runs this Week</h3>
        <div id="runs-list" class="muted">No Runs logged yet.</div>
      </section>

      <section class="card">
        <h2>iPhone &amp; Watch Import</h2>
        <p class="muted">Import runs automatically from Apple Health (Garmin, Strava, Wahoo, Apple Watch) using Apple Shortcuts, or upload <code>.gpx</code> / <code>.tcx</code> workout files.</p>

        <h3>1. Upload GPX / TCX files</h3>
        <div class="row">
          <input id="gpx-files" type="file" accept=".gpx,.tcx,application/gpx+xml,application/xml" multiple style="margin:0;" />
          <button id="btn-import-files" class="secondary" type="button" style="flex:0;">Import files</button>
        </div>

        <h3>2. Apple Health Shortcut (iPhone auto-sync)</h3>
        <div id="shortcut-token-status" class="muted" style="margin-bottom:8px;">Checking Shortcut token…</div>
        <div class="row" style="margin-bottom:8px;">
          <button id="btn-gen-token" class="secondary" type="button">Generate Shortcut token</button>
          <button id="btn-revoke-token" class="danger hidden" type="button" style="flex:0;">Revoke token</button>
        </div>
        <div id="shortcut-token-box" class="hidden" style="background:#f1f5f2;padding:10px;border-radius:10px;font-family:monospace;font-size:0.82rem;word-break:break-all;margin-bottom:8px;"></div>
        <details>
          <summary style="cursor:pointer;font-weight:600;color:var(--accent);">How to set up Apple Health auto-sync in 1 minute</summary>
          <ol class="muted" style="padding-left:20px;margin:8px 0;">
            <li>Open the built-in <strong>Shortcuts</strong> app on iPhone and tap <strong>+</strong>.</li>
            <li>Add <strong>Find Health Samples</strong>: Type = <em>Walking + Running Distance</em> (or Workout), Start Date is in the last <em>7 days</em>.</li>
            <li>Add <strong>Get Contents of URL</strong>:
              <div>URL: <code id="shortcut-endpoint"></code></div>
              <div>Method: <code>POST</code> · Header: <code>Authorization: Bearer YOUR_TOKEN</code></div>
              <div>JSON body: <code>{"date":"[Start Date YYYY-MM-DD]","km":[Distance],"start":"[Start ISO]","end":"[End ISO]","sourceApp":"Apple Health"}</code></div>
            </li>
            <li>Optional: In <strong>Shortcuts → Automation</strong>, trigger this shortcut automatically <em>When Workout Ends</em> or daily at 21:00. Duplicate/overlapping runs are skipped automatically.</li>
          </ol>
        </details>
      </section>

      <section class="card">
        <h2>Your Teams</h2>
        <div id="teams-container" class="muted">You have not joined a Team yet.</div>
        <h3>Join a Team by Invite code</h3>
        <div class="row">
          <input id="join-code" type="text" placeholder="ALBA-7K3M2P" style="margin:0;" />
          <button id="btn-join-team" class="secondary" type="button" style="flex:0;">Join Team</button>
        </div>
        <h3>Create a new Team</h3>
        <div class="row">
          <input id="create-team-name" type="text" placeholder="Club name (up to 500 Runners)" style="margin:0;" />
          <button id="btn-create-team" class="secondary" type="button" style="flex:0;">Create Team</button>
        </div>
      </section>
    </div>
  </main>
  <script>
    const state = {
      token: localStorage.getItem("wr_token") || "",
      runner: null,
      week: null,
      runs: [],
      teams: [],
    };
    const $ = (id) => document.getElementById(id);

    function showStatus(msg, isError = false) {
      const el = $("status-banner");
      el.textContent = msg;
      el.className = isError ? "status error" : "status";
      el.style.display = msg ? "block" : "none";
    }

    /** Names come from other people, so escape them before building HTML. */
    function esc(value) {
      return String(value).replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c]);
    }

    /** The YYYY-MM-DD day in the Runner's own timezone, which decides a Run's Week. */
    function localDay(date) {
      const pad = (n) => String(n).padStart(2, "0");
      return date.getFullYear() + "-" + pad(date.getMonth() + 1) + "-" + pad(date.getDate());
    }

    /** Local day of a workout file's timestamp, falling back to its written date. */
    function workoutDay(timestamp) {
      const date = new Date(timestamp);
      return Number.isNaN(date.getTime()) ? timestamp.slice(0, 10) : localDay(date);
    }

    function fmtDistance(metres, unit) {
      const val = unit === "mi" ? metres / 1609.344 : metres / 1000;
      return val.toFixed(2) + " " + unit;
    }

    async function api(path, opts = {}) {
      const headers = Object.assign({ "Content-Type": "application/json" }, opts.headers || {});
      if (state.token) headers["Authorization"] = "Bearer " + state.token;
      const res = await fetch(path, Object.assign({}, opts, { headers }));
      const text = await res.text();
      let data = null;
      try { data = text ? JSON.parse(text) : null; } catch {}
      if (!res.ok) {
        const msg = (data && data.error && data.error.message) || ("Request failed (" + res.status + ")");
        throw Object.assign(new Error(msg), { status: res.status });
      }
      return data;
    }

    function render() {
      const signedIn = Boolean(state.token && state.runner);
      $("auth-card").classList.toggle("hidden", signedIn);
      $("app-view").classList.toggle("hidden", !signedIn);
      $("header-user").classList.toggle("hidden", !signedIn);
      if (!signedIn) return;

      const unit = state.runner.unit || "km";
      $("runner-name").textContent = state.runner.displayName;
      $("unit-select").value = unit;
      $("run-unit-label").textContent = unit;
      if (state.week) {
        $("week-heading").textContent = state.week.seasonLabel + " · Week " + state.week.numberInSeason;
        $("week-close-info").textContent = "Week closes " + new Date(state.week.closesAt).toLocaleString();
      }
      const totalMetres = state.runs.reduce((s, r) => s + r.metres, 0);
      $("week-total").textContent = fmtDistance(totalMetres, unit);

      const runsEl = $("runs-list");
      if (!state.runs.length) {
        runsEl.innerHTML = "<p class='muted'>No Runs logged this Week.</p>";
      } else {
        runsEl.innerHTML = "<table><thead><tr><th>Date</th><th>Source</th><th class='num'>Distance</th><th></th></tr></thead><tbody>" +
          state.runs.map((r) => {
            const src = (r.recording && r.recording.sourceApp) ? r.recording.sourceApp : "Manual";
            return "<tr><td>" + r.date + "</td><td>" + esc(src) + "</td><td class='num'>" + fmtDistance(r.metres, unit) +
              "</td><td class='num'><button class='danger' data-del='" + r.id + "'>Delete</button></td></tr>";
          }).join("") + "</tbody></table>";
        runsEl.querySelectorAll("[data-del]").forEach((btn) => {
          btn.onclick = async () => {
            try {
              await api("/v1/runs/" + encodeURIComponent(btn.dataset.del), { method: "DELETE" });
              showStatus("Run deleted.");
              await refreshAll();
            } catch (e) { showStatus(e.message, true); }
          };
        });
      }

      const teamsEl = $("teams-container");
      if (!state.teams.length) {
        teamsEl.innerHTML = "<p class='muted'>You have not joined a Team this Season.</p>";
      } else {
        teamsEl.innerHTML = state.teams.map((t) => {
          const rows = t.roster.map((m) =>
            "<tr><td>" + esc(m.displayName) + (m.isMe ? " (you)" : "") + "</td><td class='num'>" +
            fmtDistance(m.weeklyMetres, unit) + "</td><td class='num'>" + fmtDistance(m.seasonMetres, unit) + "</td></tr>"
          ).join("");
          return "<div style='border:1px solid var(--border);border-radius:12px;padding:12px;margin-bottom:12px;'>" +
            "<div class='row' style='justify-content:space-between;align-items:center;'>" +
            "<div><strong>" + esc(t.team.name) + "</strong> <span class='pill'>#" + t.standing.rank + " · " + esc(t.leagueName) + "</span>" +
            "<div class='muted'>Season total: " + fmtDistance(t.standing.totalMetres, unit) + " · " + t.memberCount + "/" + t.maxMembers + " Runners · Invite code: <strong>" + esc(t.inviteCode) + "</strong></div></div>" +
            "<button class='secondary' style='flex:0;' data-csv='" + t.team.id + "' data-name='" + esc(t.team.name) + "'>Export CSV</button>" +
            "</div>" +
            "<table style='margin-top:10px;'><thead><tr><th>Runner</th><th class='num'>This Week</th><th class='num'>Season</th></tr></thead><tbody>" +
            rows + "</tbody></table></div>";
        }).join("");

        teamsEl.querySelectorAll("[data-csv]").forEach((btn) => {
          btn.onclick = async () => {
            try {
              const res = await fetch("/v1/teams/" + encodeURIComponent(btn.dataset.csv) + "/export.csv?unit=" + encodeURIComponent(unit), {
                headers: { Authorization: "Bearer " + state.token },
              });
              if (!res.ok) throw new Error("Export failed (" + res.status + ")");
              const blob = await res.blob();
              const url = URL.createObjectURL(blob);
              const a = document.createElement("a");
              a.href = url;
              a.download = btn.dataset.name.toLowerCase().replace(/[^a-z0-9]+/g, "-") + "-totals.csv";
              a.click();
              URL.revokeObjectURL(url);
              showStatus("CSV downloaded.");
            } catch (e) { showStatus(e.message, true); }
          };
        });
      }
    }

    async function refreshAll() {
      const me = await api("/v1/me");
      state.runner = me.runner;
      state.week = me.currentWeek;
      const [runsRes, teamsRes, tokenRes] = await Promise.all([
        api("/v1/runs?week=" + encodeURIComponent(me.currentWeek.monday)),
        api("/v1/teams"),
        api("/v1/me/import-token"),
      ]);
      state.runs = runsRes.runs;
      state.teams = teamsRes.teams;
      $("shortcut-endpoint").textContent = location.origin + "/v1/imports/runs";
      $("shortcut-token-status").textContent = tokenRes.hasToken
        ? ("Active Shortcut token" + (tokenRes.lastUsedAt ? " · Last used " + new Date(tokenRes.lastUsedAt).toLocaleString() : " · Not used yet"))
        : "No Shortcut token yet. Generate one below to connect Apple Shortcuts.";
      $("btn-revoke-token").classList.toggle("hidden", !tokenRes.hasToken);
      render();
    }

    function haversineMetres(lat1, lon1, lat2, lon2) {
      const toRad = (d) => (d * Math.PI) / 180;
      const dLat = toRad(lat2 - lat1);
      const dLon = toRad(lon2 - lon1);
      const a = Math.sin(dLat / 2) ** 2 + Math.cos(toRad(lat1)) * Math.cos(toRad(lat2)) * Math.sin(dLon / 2) ** 2;
      return 2 * 6371008.8 * Math.asin(Math.sqrt(Math.min(1, Math.max(0, a))));
    }

    function parseWorkoutXml(filename, xmlText) {
      const doc = new DOMParser().parseFromString(xmlText, "application/xml");
      const lower = filename.toLowerCase();
      if (lower.endsWith(".tcx")) {
        const distNodes = Array.from(doc.getElementsByTagName("DistanceMeters"));
        const total = distNodes.length ? Math.max(...distNodes.map((n) => parseFloat(n.textContent || "0") || 0)) : 0;
        const times = Array.from(doc.getElementsByTagName("Time")).map((n) => (n.textContent || "").trim()).filter(Boolean);
        const start = times[0] || new Date().toISOString();
        const end = times[times.length - 1] || start;
        return { date: workoutDay(start), metres: Math.round(total), start, end, sourceApp: "TCX Import" };
      }
      const pts = Array.from(doc.getElementsByTagName("trkpt"));
      let metres = 0;
      let prev = null;
      let start = null;
      let end = null;
      for (const pt of pts) {
        const lat = parseFloat(pt.getAttribute("lat") || "");
        const lon = parseFloat(pt.getAttribute("lon") || "");
        const t = pt.getElementsByTagName("time")[0]?.textContent?.trim() || null;
        if (t) {
          if (!start) start = t;
          end = t;
        }
        if (Number.isFinite(lat) && Number.isFinite(lon)) {
          if (prev) metres += haversineMetres(prev[0], prev[1], lat, lon);
          prev = [lat, lon];
        }
      }
      const isoStart = start || new Date().toISOString();
      return { date: workoutDay(isoStart), metres: Math.round(metres), start: isoStart, end: end || isoStart, sourceApp: "GPX Import" };
    }

    $("btn-gen-token").onclick = async () => {
      try {
        const res = await api("/v1/me/import-token", { method: "POST" });
        const box = $("shortcut-token-box");
        box.textContent = "Copy now (shown once): " + res.token;
        box.classList.remove("hidden");
        showStatus("Apple Shortcut token generated.");
        await refreshAll();
      } catch (e) { showStatus(e.message, true); }
    };

    $("btn-revoke-token").onclick = async () => {
      try {
        await api("/v1/me/import-token", { method: "DELETE" });
        $("shortcut-token-box").classList.add("hidden");
        showStatus("Shortcut token revoked.");
        await refreshAll();
      } catch (e) { showStatus(e.message, true); }
    };

    $("btn-import-files").onclick = async () => {
      try {
        const files = Array.from($("gpx-files").files || []);
        if (!files.length) throw new Error("Choose one or more .gpx or .tcx files first.");
        const runs = [];
        for (const f of files) {
          const text = await f.text();
          runs.push(parseWorkoutXml(f.name, text));
        }
        const res = await api("/v1/imports/runs", { method: "POST", body: JSON.stringify({ runs }) });
        $("gpx-files").value = "";
        showStatus("Imported " + res.imported + " run(s), skipped " + res.skippedDuplicates + " duplicate(s), rejected " + res.rejected + ".");
        await refreshAll();
      } catch (e) { showStatus(e.message, true); }
    };

    $("run-date").value = localDay(new Date());

    $("btn-send-code").onclick = async () => {
      try {
        showStatus("");
        const email = $("email").value.trim();
        const displayName = $("display-name").value.trim();
        const res = await api("/v1/auth/magic-link", {
          method: "POST",
          body: JSON.stringify({ email, displayName: displayName || undefined }),
        });
        $("auth-step-1").classList.add("hidden");
        $("auth-step-2").classList.remove("hidden");
        if (res.devCode) {
          $("code").value = res.devCode;
          showStatus("Dev mode sign-in code: " + res.devCode);
        } else {
          showStatus("Check your email for the 6-digit code.");
        }
      } catch (e) { showStatus(e.message, true); }
    };

    $("btn-back-email").onclick = () => {
      $("auth-step-2").classList.add("hidden");
      $("auth-step-1").classList.remove("hidden");
    };

    $("btn-verify").onclick = async () => {
      try {
        const res = await api("/v1/auth/verify", {
          method: "POST",
          body: JSON.stringify({ email: $("email").value.trim(), code: $("code").value.trim() }),
        });
        state.token = res.accessToken;
        localStorage.setItem("wr_token", state.token);
        showStatus("Signed in.");
        await refreshAll();
      } catch (e) { showStatus(e.message, true); }
    };

    $("btn-sign-out").onclick = async () => {
      try { await api("/v1/auth/sign-out", { method: "POST" }); } catch {}
      state.token = "";
      state.runner = null;
      localStorage.removeItem("wr_token");
      $("shortcut-token-box").textContent = "";
      $("shortcut-token-box").classList.add("hidden");
      render();
    };

    $("unit-select").onchange = async (ev) => {
      try {
        await api("/v1/me", { method: "PATCH", body: JSON.stringify({ unit: ev.target.value }) });
        await refreshAll();
      } catch (e) { showStatus(e.message, true); }
    };

    $("btn-log-run").onclick = async () => {
      try {
        const val = parseFloat($("run-distance").value);
        if (!val || val <= 0) throw new Error("Enter a distance greater than zero.");
        const unit = state.runner.unit || "km";
        const metres = Math.round(unit === "mi" ? val * 1609.344 : val * 1000);
        const key = (crypto.randomUUID && crypto.randomUUID()) || String(Date.now());
        await api("/v1/runs/" + encodeURIComponent(key), {
          method: "PUT",
          body: JSON.stringify({ date: $("run-date").value, metres }),
        });
        $("run-distance").value = "";
        showStatus("Run confirmed.");
        await refreshAll();
      } catch (e) { showStatus(e.message, true); }
    };

    $("btn-join-team").onclick = async () => {
      try {
        await api("/v1/teams/join", {
          method: "POST",
          body: JSON.stringify({ inviteCode: $("join-code").value.trim() }),
        });
        $("join-code").value = "";
        showStatus("Joined Team.");
        await refreshAll();
      } catch (e) { showStatus(e.message, true); }
    };

    $("btn-create-team").onclick = async () => {
      try {
        await api("/v1/teams", {
          method: "POST",
          body: JSON.stringify({ name: $("create-team-name").value.trim() }),
        });
        $("create-team-name").value = "";
        showStatus("Team created.");
        await refreshAll();
      } catch (e) { showStatus(e.message, true); }
    };

    if (state.token) {
      refreshAll().catch((e) => {
        // Only an expired session signs out; keep it when offline or the server is down.
        if (e.status === 401) {
          state.token = "";
          localStorage.removeItem("wr_token");
        } else {
          showStatus(e.message, true);
        }
        render();
      });
    } else {
      render();
    }
  </script>
</body>
</html>`;
}
