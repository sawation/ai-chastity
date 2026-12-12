// Test-only D1 shape backed by real, disposable SQLite. Never used by the Worker.
import { DatabaseSync } from "node:sqlite";
import { readFileSync } from "node:fs";

const migrations = [
    "task-drafts.sql", "task-draft-revisions.sql", "software-rewards.sql", "software-points.sql",
    "software-timer.sql", "software-tasks.sql", "software-state-reads.sql", "software-task-refinements.sql", "software-task-batch.sql",
];

export function createFixtureDatabase({ beforeUpgrade } = {}) {
    const sqlite = new DatabaseSync(":memory:");
    for (const [index, migration] of migrations.entries()) {
        const sql = readFileSync(new URL("migrations/" + migration, import.meta.url), "utf8");
        for (const statement of sql.split("-- statement-breakpoint")) sqlite.exec(statement);
        if (index === 0) beforeUpgrade?.(sqlite);
    }
    const db = {
        prepare(query) {
            return { bind(...args) {
                return {
                    first: async () => sqlite.prepare(query).get(...args),
                    run: () => {
                        const stmt = sqlite.prepare(query);
                        if (query.trim().startsWith("SELECT")) return { results: stmt.all(...args) };
                        stmt.run(...args);
                        return { results: [] };
                    },
                };
            } };
        },
        async batch(statements) {
            sqlite.exec("BEGIN");
            try {
                const results = statements.map((stmt) => stmt.run());
                sqlite.exec("COMMIT");
                return results;
            } catch (e) {
                sqlite.exec("ROLLBACK");
                throw e;
            }
        },
    };
    return { sqlite, db };
}
