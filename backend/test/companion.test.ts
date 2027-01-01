import vm from "node:vm";
import { afterEach, describe, expect, it } from "vitest";
import { renderWebCompanionHtml } from "../src/web/companion.js";

class FakeElement {
  innerHTML = "";
  textContent = "";
  value = "";
  className = "";
  style: Record<string, string> = {};
  dataset: Record<string, string> = {};
  classes = new Set<string>();
  classList = {
    add: (c: string) => this.classes.add(c),
    remove: (c: string) => this.classes.delete(c),
    toggle: (c: string, on: boolean) => (on ? this.classes.add(c) : this.classes.delete(c)),
  };
  querySelectorAll() {
    return [];
  }
}

/** Runs the companion's inline script against a minimal fake page. */
function loadCompanion(options: { token?: string; fetch?: () => Promise<unknown> } = {}) {
  const script = /<script>([\s\S]*)<\/script>/.exec(renderWebCompanionHtml())![1]!;
  const elements = new Map<string, FakeElement>();
  const stored = new Map<string, string>(options.token ? [["wr_token", options.token]] : []);
  const context = vm.createContext({
    document: {
      getElementById: (id: string) => {
        if (!elements.has(id)) elements.set(id, new FakeElement());
        return elements.get(id);
      },
    },
    localStorage: {
      getItem: (k: string) => stored.get(k) ?? null,
      setItem: (k: string, v: string) => stored.set(k, v),
      removeItem: (k: string) => stored.delete(k),
    },
    location: { origin: "https://club.test" },
    fetch: options.fetch ?? (() => Promise.reject(new Error("offline"))),
  });
  vm.runInContext(script, context);
  return { context, elements, stored, run: (code: string) => vm.runInContext(code, context) as unknown };
}

const settle = () => new Promise((resolve) => setTimeout(resolve, 10));

describe("web companion", () => {
  const originalTz = process.env.TZ;
  afterEach(() => {
    if (originalTz === undefined) delete process.env.TZ;
    else process.env.TZ = originalTz;
  });

  it("escapes names other people choose before putting them in the page", () => {
    const { run, elements } = loadCompanion();
    run(`
      const evil = "<img src=x onerror=alert(1)>' onclick='x";
      state.token = "t";
      state.runner = { displayName: "Me", unit: "km" };
      state.runs = [{ id: "r1", date: "2026-10-06", metres: 1000, recording: { sourceApp: evil } }];
      state.teams = [{
        team: { id: "t1", name: evil }, leagueName: "Tier 1", inviteCode: "ABCD-234567", memberCount: 1, maxMembers: 5,
        standing: { rank: 1, totalMetres: 0 },
        roster: [{ displayName: evil, isMe: false, weeklyMetres: 0, seasonMetres: 0 }],
      }];
      render();
    `);
    for (const id of ["runs-list", "teams-container"]) {
      const html = elements.get(id)!.innerHTML;
      expect(html).toContain("&lt;img");
      expect(html).not.toContain("<img");
      expect(html).not.toContain("' onclick='");
    }
  });

  it("dates runs by the Runner's local day, which decides their Week", () => {
    process.env.TZ = "Europe/Berlin";
    const { run } = loadCompanion();
    // 22:30 UTC on Sunday is 00:30 on Monday in Berlin: the next Week.
    expect(run(`localDay(new Date("2026-10-04T22:30:00Z"))`)).toBe("2026-10-05");
    run(`globalThis.DOMParser = class { parseFromString() { return { getElementsByTagName: (n) => n === "Time"
      ? [{ textContent: "2026-10-04T22:30:00Z" }, { textContent: "2026-10-04T23:00:00Z" }]
      : [{ textContent: "5000" }] }; } };`);
    expect(run(`parseWorkoutXml("a.tcx", "").date`)).toBe("2026-10-05");
  });

  it("stays signed in when the page loads offline, and signs out on 401", async () => {
    const offline = loadCompanion({ token: "t" });
    await settle();
    expect(offline.stored.get("wr_token")).toBe("t");

    const expired = loadCompanion({
      token: "t",
      fetch: () => Promise.resolve({ ok: false, status: 401, text: () => Promise.resolve("{}") }),
    });
    await settle();
    expect(expired.stored.has("wr_token")).toBe(false);
  });

  it("really hides the signed-in view, whose inline display would otherwise win", () => {
    expect(renderWebCompanionHtml()).toMatch(/\.hidden \{ display: none !important; \}/);
  });
});
