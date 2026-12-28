import { readdirSync, readFileSync } from "node:fs";
import { resolve } from "node:path";
import { DatabaseSync, type SQLInputValue } from "node:sqlite";
import type { D1Database, D1PreparedStatement, D1Result } from "../src/db/d1.js";

/**
 * Real SQLite-backed D1Database adapter using Node 24's built-in node:sqlite.
 * Runs every SQL file in migrations/ in order for realistic backend tests.
 */
export class SqliteD1Database implements D1Database {
  private readonly db: DatabaseSync;

  constructor() {
    this.db = new DatabaseSync(":memory:");
    const migrationsDir = resolve(import.meta.dirname, "../migrations");
    const files = readdirSync(migrationsDir)
      .filter((f) => f.endsWith(".sql"))
      .sort();
    for (const file of files) {
      const sql = readFileSync(resolve(migrationsDir, file), "utf-8");
      this.db.exec(sql);
    }
  }

  prepare(query: string): D1PreparedStatement {
    return new SqliteD1Statement(this.db, query, []);
  }

  async batch<T = unknown>(statements: D1PreparedStatement[]): Promise<D1Result<T>[]> {
    // Like D1, a batch is one transaction.
    this.db.exec("BEGIN");
    try {
      const out: D1Result<T>[] = [];
      for (const stmt of statements) {
        out.push(await stmt.all<T>());
      }
      this.db.exec("COMMIT");
      return out;
    } catch (e) {
      this.db.exec("ROLLBACK");
      throw e;
    }
  }

  async exec(query: string): Promise<void> {
    this.db.exec(query);
  }

  close(): void {
    this.db.close();
  }
}

class SqliteD1Statement implements D1PreparedStatement {
  constructor(
    private readonly db: DatabaseSync,
    private readonly query: string,
    private readonly values: SQLInputValue[],
  ) {}

  bind(...values: unknown[]): D1PreparedStatement {
    return new SqliteD1Statement(
      this.db,
      this.query,
      values.map((v) => (v === undefined ? null : (v as SQLInputValue))),
    );
  }

  async first<T = Record<string, unknown>>(colName?: string): Promise<T | null> {
    const stmt = this.db.prepare(this.query);
    const row = stmt.get(...this.values) as Record<string, unknown> | undefined;
    if (!row) return null;
    if (colName) return (row[colName] as T) ?? null;
    return row as T;
  }

  async run(): Promise<D1Result> {
    const stmt = this.db.prepare(this.query);
    stmt.run(...this.values);
    return { results: [], success: true };
  }

  async all<T = Record<string, unknown>>(): Promise<D1Result<T>> {
    const stmt = this.db.prepare(this.query);
    const rows = stmt.all(...this.values) as T[];
    return { results: rows, success: true };
  }
}
