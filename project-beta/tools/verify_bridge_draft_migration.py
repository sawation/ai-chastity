#!/usr/bin/env python3
"""Check the real migration SQL against generated Room schemas in disposable SQLite."""
import re
import sqlite3
from pathlib import Path
from tempfile import TemporaryDirectory

root = Path(__file__).resolve().parents[1]
java = root / "app/src/main/java/com/roulete/chastity"
source = (java / "BetalockerDatabase.kt").read_text()
generated = (root / "app/build/generated/ksp/debug/kotlin/com/roulete/chastity/BetalockerDatabase_Impl.kt").read_text()
create_section = generated.split("override fun createAllTables(", 1)[1].split("override fun dropAllTables(", 1)[0]
current_sql = [stmt for stmt in re.findall(r'connection.execSQL\("([^"\n]+)"\)', create_section)
               if "room_master_table" not in stmt]
new_columns = ("bridgeCategory", "bridgeDetails", "bridgeSchedule", "bridgeDueAt", "sandboxDevice", "deliveredAt")
v11_sql = [re.sub(r", `(" + "|".join(new_columns) + r")` (?:TEXT|INTEGER)", "", stmt) for stmt in current_sql]
v10_sql = [stmt for stmt in v11_sql if "bridge_draft_receipts" not in stmt]


def migration(name, start, end):
    body = source.split(f"{name} = object : Migration({start}, {end})", 1)[1]
    body = body.split("\n        }", 1)[0]
    matches = re.findall(r'db.execSQL\((?:"""(.*?)"""\.trimIndent\(\)|"([^"\n]+)")\)', body, re.S)
    return [(multiline or single).strip() for multiline, single in matches]


drafts_sql = migration("addBridgeDraftReceipts", 10, 11)
sandbox_sql = migration("addSandboxTaskDrafts", 11, 12)
assert len(drafts_sql) == 2 and len(sandbox_sql) == 6
draft_source = (java / "bridge/BridgeTaskDraft.kt").read_text()
snapshot_delete = re.search(r'ClearLegacyMissionsSql = "([^"]+)"', draft_source).group(1)

fixtures = {
    "app_meta": {"id": "state", "betaTokens": 77, "lockedUntilMillis": 123456},
    "missions": {"id": "fixture-existing-task", "title": "旧普通任务", "validationStatus": "Draft"},
    "history_entries": {"id": "fixture-history"},
    "token_transactions": {"id": "fixture-balance-row"},
    "chat_messages": {"sequence": 1, "messageId": "fixture-chat", "role": "user"},
    "chat_memory": {"id": 1, "important": "fixture-memory"},
    "expression_feedback": {"messageId": "fixture-chat"},
}


def table_info(db, table):
    return db.execute(f"PRAGMA table_info({table})").fetchall()


def seed(db, table, values):
    columns = table_info(db, table)
    names = [entry[1] for entry in columns]
    payload = [values.get(name, 0 if sql_type in ("INTEGER", "REAL") else "fixture")
               for _, name, sql_type, _, _, _ in columns]
    query_columns = ",".join(f"`{name}`" for name in names)
    marks = ",".join("?" for _ in names)
    db.execute(f"INSERT INTO {table} ({query_columns}) VALUES ({marks})", payload)


def shape(db, table):
    indices = db.execute(f"PRAGMA index_list({table})").fetchall()
    return table_info(db, table), sorted((name, unique, origin) for _, name, unique, origin, _ in indices)


with sqlite3.connect(":memory:") as reference:
    for stmt in current_sql:
        reference.execute(stmt)
    expected_shape = {table: shape(reference, table) for table in [*fixtures, "bridge_draft_receipts"]}

for version, original_sql in [(10, v10_sql), (11, v11_sql)]:
    with TemporaryDirectory(prefix="bridge-draft-compat-") as scratch:
        path = Path(scratch) / "fixture.sqlite"
        with sqlite3.connect(path) as db:
            for stmt in original_sql:
                db.execute(stmt)
            db.execute(f"PRAGMA user_version={version}")
            for table, values in fixtures.items():
                seed(db, table, values)
            if version == 11:
                db.execute("INSERT INTO missions VALUES('bridge-draft-local','旧本机草稿',0,0,NULL,'Draft',NULL,NULL,'Custom')")
                db.execute("INSERT INTO bridge_draft_receipts VALUES('old','key-old','旧本机草稿','bridge-draft-local','start','end',1)")
            preserved = {table: db.execute(f"SELECT * FROM {table}").fetchall() for table in fixtures}

        with sqlite3.connect(path) as db:
            assert db.execute("PRAGMA user_version").fetchone()[0] == version
            with db:
                for stmt in ([*drafts_sql, *sandbox_sql] if version == 10 else sandbox_sql):
                    db.execute(stmt)
                db.execute("PRAGMA user_version=12")
            assert {table: shape(db, table) for table in expected_shape} == expected_shape
            for table, old_rows in preserved.items():
                columns = 9 if table == "missions" else len(old_rows[0])
                new_rows = db.execute(f"SELECT * FROM {table}").fetchall()
                assert [row[:columns] for row in new_rows] == old_rows, table
            if version == 11:
                assert db.execute("SELECT sandboxDevice,deliveredAt FROM bridge_draft_receipts").fetchall() == [(None, None)]

            with db:
                db.execute("INSERT INTO missions VALUES('bridge-draft-remote','日语叙述练习',0,0,NULL,'Draft',NULL,NULL,'Custom','study','读第一章','once',NULL)")
                db.execute("INSERT INTO bridge_draft_receipts VALUES('remote','key','日语叙述练习','bridge-draft-remote','start','end',2,'device',NULL)")
            with db:
                db.execute(snapshot_delete)
                seed(db, "missions", fixtures["missions"])

        with sqlite3.connect(path) as db:
            assert db.execute("PRAGMA user_version").fetchone()[0] == 12
            assert db.execute("SELECT title,bridgeDetails,bridgeSchedule FROM missions WHERE id='bridge-draft-remote'").fetchone() == (
                "日语叙述练习", "读第一章", "once")
            assert db.execute("SELECT taskId,sandboxDevice,deliveredAt FROM bridge_draft_receipts WHERE operationId='remote'").fetchone() == (
                "bridge-draft-remote", "device", None)
            for table in fixtures.keys() - {"missions"}:
                assert db.execute(f"SELECT * FROM {table}").fetchall() == preserved[table]
        print(f"Room v{version}→v12 migration matches generated schema and preserves legacy data, draft and pending receipt.")
