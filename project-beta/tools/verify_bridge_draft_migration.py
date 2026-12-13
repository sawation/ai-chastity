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
def without_columns(statements, *columns):
    declaration = r", `(" + "|".join(columns) + r")` (?:TEXT|INTEGER)(?: NOT NULL DEFAULT 0)?"
    return [re.sub(declaration, "", stmt) for stmt in statements]


v19_sql = [s for s in current_sql if "bridge_access" not in s]
v18_sql = without_columns(v19_sql, "bridgeAcceptance")
v17_sql = without_columns(v18_sql, "bridgeTimerStartedAtMillis", "stateReportJson", "stateReportType", "balanceBefore", "balanceAfter", "softwareEntryReason")
v16_sql = without_columns(v17_sql, "taskReportJson", "taskReportSharesText")
v15_sql = without_columns(v16_sql, "bridgeTimerRevision", "bridgeTimerOwned", "bridgeTimerPositiveSeconds",
                           "timerVersion", "timerBeforeEndMillis", "timerAfterEndMillis",
                           "timerBeforeRemainingSeconds", "timerAfterRemainingSeconds")
v14_sql = without_columns(v15_sql, "bridgeBalanceRevision", "balanceVersion")
v14_sql = [re.sub(r", `pointsDelta` INTEGER", "", stmt) if "CREATE TABLE IF NOT EXISTS `bridge_draft_receipts`" in stmt else stmt
           for stmt in v14_sql]
v13_sql = without_columns(
    [stmt for stmt in v14_sql if "index_bridge_draft_receipts_completionClaim" not in stmt],
    "bridgeSettlementEpoch", "completionClaim", "earnedPoints",
)
v12_sql = without_columns(v13_sql, "bridgeRevision", "bridgeArchived", "requestDigest", "outcome", "reason", "taskRevision")
# Avoid removing other tables' independently named columns.
v12_sql = [v12 if "CREATE TABLE IF NOT EXISTS `missions`" in original or "CREATE TABLE IF NOT EXISTS `bridge_draft_receipts`" in original
           else original for original, v12 in zip(v13_sql, v12_sql)]
v11_sql = without_columns(v12_sql, "bridgeCategory", "bridgeDetails", "bridgeSchedule", "bridgeDueAt", "sandboxDevice", "deliveredAt")
v10_sql = [stmt for stmt in v11_sql if "bridge_draft_receipts" not in stmt]


def migration(name, start, end):
    body = source.split(f"{name} = object : Migration({start}, {end})", 1)[1]
    body = body.split("\n        }", 1)[0]
    matches = re.findall(r'db.execSQL\((?:"""(.*?)"""\.trimIndent\(\)|"([^"\n]+)")\)', body, re.S)
    return [(multiline or single).strip() for multiline, single in matches]


drafts_sql = migration("addBridgeDraftReceipts", 10, 11)
sandbox_sql = migration("addSandboxTaskDrafts", 11, 12)
revision_sql = migration("reviseSandboxTaskDrafts", 12, 13)
settlement_sql = migration("addSoftwareSettlements", 13, 14)
points_sql = migration("addSoftwarePointAdjustments", 14, 15)
timer_sql = migration("addSoftwareTimer", 15, 16)
task_report_sql = migration("addSoftwareTaskReports", 16, 17)
state_report_sql = migration("addSoftwareStateReports", 17, 18)
acceptance_sql = migration("addTaskAcceptance", 18, 19)
access_sql = migration("addBridgeAccess", 19, 20)
assert len(access_sql) == 1
assert len(acceptance_sql) == 1
assert len(drafts_sql) == 2 and len(sandbox_sql) == 6 and len(revision_sql) == 6 and len(settlement_sql) == 4 and len(points_sql) == 3 and len(timer_sql) == 8 and len(task_report_sql) == 2 and len(state_report_sql) == 6
revision_query = re.search(r'@Query\("""\s*(UPDATE missions SET title=.*?)"""\)\s*fun reviseSandboxDraft', source, re.S).group(1)
draft_source = (java / "bridge/BridgeTaskDraft.kt").read_text()
completion_query = re.search(r'@Query\("""\s*(UPDATE missions SET completed=1,.*?)"""\)\s*fun completeSoftwareMission', source, re.S).group(1)
balance_query = re.search(r'@Query\("""\s*(UPDATE app_meta SET betaTokens=:next.*?)"""\)\s*fun settleSoftwareMission', source, re.S).group(1)
timer_query = re.search(r'@Query\("""\s*(UPDATE app_meta SET lockedUntilMillis=:newEnd.*?)"""\)\s*fun writeSoftwareTimer', source, re.S).group(1)
ledger_query = re.search(r'@Query\("""\s*(SELECT receipt\.\* FROM bridge_draft_receipts.*?)"""\)\s*fun getSoftwarePointReceipts', source, re.S).group(1)
ledger_retention_query = re.search(r'@Query\("""\s*(DELETE FROM token_transactions\s+WHERE.*?)"""\)\s*fun clearUnretainedTokenTransactions', source, re.S).group(1)
snapshot_delete = re.search(r'ClearLegacyMissionsSql = "([^"]+)"', draft_source).group(1)

fixtures = {
    "app_meta": {"id": "state", "betaTokens": 77, "lockedUntilMillis": 123456, "strictMode": 0, "proofCheckJson": None},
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
    expected_shape = {table: shape(reference, table) for table in [*fixtures, "bridge_draft_receipts", "bridge_access"]}

for version, original_sql in [(10, v10_sql), (11, v11_sql), (12, v12_sql), (13, v13_sql), (14, v14_sql), (15, v15_sql), (16, v16_sql), (17, v17_sql), (18, v18_sql), (19, v19_sql)]:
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
            if version == 12:
                db.execute("INSERT INTO missions VALUES('bridge-draft-before','旧沙盒任务',0,0,NULL,'Draft',NULL,NULL,'Custom','study','复习','once',NULL)")
                db.execute("INSERT INTO bridge_draft_receipts VALUES('old-remote','legacy-key','旧沙盒任务','bridge-draft-before','start','end',2,'device',NULL)")
            # Representative pre-upgrade rows. Older schemas without a schedule retain the original daily semantics.
            for identity, origin, title, done, schedule in [
                ("native-template", "Template", "锻炼或拉伸", 0, None),
                ("native-daily", "Daily", "日语听写", 0, "daily"),
                ("native-once", "Custom", "N1 备考", 1, "once"),
                ("native-private", "Ai", "阅读记录", 0, "daily"),
            ]:
                seed(db, "missions", dict(id=identity, missionSource=origin, title=title, completed=done, rewardTokens=7,
                      difficulty="Medium", validationStatus="Validated", rewardClaimedDay="2026-01-01" if done else None,
                      validationReason="fixture-review", bridgeCategory=None, bridgeSchedule=schedule,
                      bridgeDetails=None, bridgeDueAt=None, bridgeAcceptance=None, bridgeRevision=3))
            preserved = {table: db.execute(f"SELECT * FROM {table}").fetchall() for table in fixtures}

        with sqlite3.connect(path) as db:
            assert db.execute("PRAGMA user_version").fetchone()[0] == version
            with db:
                migrations = ([*drafts_sql] if version == 10 else []) + ([*sandbox_sql] if version < 12 else []) + (
                    revision_sql if version < 13 else []) + (settlement_sql if version < 14 else []) + (points_sql if version < 15 else []) + (timer_sql if version < 16 else []) + (task_report_sql if version < 17 else []) + (state_report_sql if version < 18 else []) + (acceptance_sql if version < 19 else []) + access_sql
                for stmt in migrations:
                    db.execute(stmt)
                db.execute("PRAGMA user_version=20")
            assert {table: shape(db, table) for table in expected_shape} == expected_shape
            for table, old_rows in preserved.items():
                columns = len(old_rows[0])
                new_rows = db.execute(f"SELECT * FROM {table}").fetchall()
                assert [row[:columns] for row in new_rows] == old_rows, table
            assert db.execute("SELECT count(*) FROM bridge_access").fetchone() == (0,)
            tasks_sql = re.search(r'@Query\("([^"]+)"\)\s*fun getOriginalCustomMissions', source).group(1)
            read_rows = {row[0]: row for row in db.execute(tasks_sql)}
            assert all(k in read_rows for k in ("native-template","native-daily","native-once"))
            assert "native-private" not in read_rows
            assert read_rows["native-once"][2:8] == (7, 1, "2026-01-01", "Validated", "Medium", "fixture-review")
            if version >= 12:
                assert read_rows["native-once"][11] == "once"
                assert read_rows["native-daily"][11] == "daily"
            with db:
                db.execute("""INSERT INTO bridge_access VALUES
                    ('grant:local:TasksRead','local','TasksRead','Auto',1,9223372036854775807,0,'test-nonce','')""")
            if version == 11:
                assert db.execute("SELECT sandboxDevice,deliveredAt FROM bridge_draft_receipts").fetchall() == [(None, None)]

            if version == 12:
                assert db.execute("SELECT bridgeRevision,bridgeArchived FROM missions WHERE id='bridge-draft-before'").fetchone() == (0, 0)
                assert db.execute("SELECT requestDigest,outcome FROM bridge_draft_receipts WHERE operationId='old-remote'").fetchone() == (None, None)
            with db:
                db.execute("INSERT INTO missions VALUES('bridge-draft-remote','日语叙述练习',0,0,NULL,'Draft',NULL,NULL,'Custom','study','读第一章','once',NULL,0,0,NULL)")
                db.execute("""INSERT INTO bridge_draft_receipts
                    (operationId,idempotencyKey,title,taskId,issuedAt,expiresAt,recordedAt,sandboxDevice)
                    VALUES ('remote','key','日语叙述练习','bridge-draft-remote','start','end',2,'device')""")
                fields = dict(title="日语叙述练习", category="study", details="读第二章", schedule="once", due=None,
                              archived=0, revision=0, id="fixture-existing-task")
                assert db.execute(revision_query, fields).rowcount == 0
                fields["id"] = "bridge-draft-remote"
                assert db.execute(revision_query, fields).rowcount == 1
                assert db.execute(revision_query, fields).rowcount == 0
                fields.update(revision=1, archived=1)
                assert db.execute(revision_query, fields).rowcount == 1
                fields.update(revision=2, archived=0)
                assert db.execute(revision_query, fields).rowcount == 0
            with db:
                db.execute(snapshot_delete)
                seed(db, "missions", fixtures["missions"])

        with sqlite3.connect(path) as db:
            assert db.execute("PRAGMA user_version").fetchone()[0] == 20
            assert db.execute("SELECT mode,nonce FROM bridge_access").fetchone() == ("Auto", "test-nonce")
            assert db.execute("SELECT title,bridgeDetails,bridgeSchedule,bridgeRevision,bridgeArchived FROM missions WHERE id='bridge-draft-remote'").fetchone() == (
                "日语叙述练习", "读第二章", "once", 2, 1)
            assert db.execute("SELECT taskId,sandboxDevice,deliveredAt FROM bridge_draft_receipts WHERE operationId='remote'").fetchone() == (
                "bridge-draft-remote", "device", None)
            for table in fixtures.keys() - {"missions"}:
                old_rows = preserved[table]
                assert [row[:len(old_rows[0])] for row in db.execute(f"SELECT * FROM {table}")] == old_rows
            # Settlement uses an original validated mission and the existing balance/ledger tables.
            with db:
                db.execute("""INSERT INTO missions (id,title,rewardTokens,completed,validationStatus,difficulty,missionSource)
                    VALUES ('synthetic-study','阅读日语课文',5,0,'Validated','Easy','Custom')""")
            def write_existing_ledger():
                db.execute("""INSERT INTO history_entries
                    (id,title,detail,minutesDelta,kind,rarity,timestampMillis,pointsDelta)
                    VALUES ('software-op','任务完成','阅读日语课文 得到 5 Beta 点。',0,'task',NULL,0,5)""")
                db.execute("""INSERT INTO token_transactions (id,label,delta,source,timestampMillis)
                    VALUES ('software-op','任务完成',5,'task',0)""")

            fields = dict(id="synthetic-study", title="阅读日语课文", day="2026-01-01", reward=5, difficulty="Easy", taskRevision=0)
            balance_fields = dict(previous=77, next=82, epoch=0, balanceRevision=0)
            before = db.execute("SELECT betaTokens,lockedUntilMillis,bridgeSettlementEpoch FROM app_meta").fetchone()
            try:
                with db:
                    assert db.execute(completion_query, fields).rowcount == 1
                    assert db.execute(balance_query, balance_fields).rowcount == 1
                    write_existing_ledger()
                    # Force the outbox to fail on the existing operation ID.
                    db.execute("INSERT INTO bridge_draft_receipts SELECT * FROM bridge_draft_receipts WHERE operationId='remote'")
                raise AssertionError("outbox accepted a repeated id")
            except sqlite3.IntegrityError:
                pass
            assert db.execute("SELECT completed FROM missions WHERE id='synthetic-study'").fetchone() == (0,)
            assert db.execute("SELECT betaTokens,lockedUntilMillis,bridgeSettlementEpoch FROM app_meta").fetchone() == before
            assert db.execute("SELECT 1 FROM token_transactions WHERE id='software-op'").fetchone() is None
            assert db.execute("SELECT 1 FROM history_entries WHERE id='software-op'").fetchone() is None
            with db:
                db.execute("UPDATE app_meta SET proofCheckJson='synthetic-active'")
                assert db.execute(balance_query, balance_fields).rowcount == 0
                db.execute("UPDATE app_meta SET proofCheckJson=NULL")
                assert db.execute(completion_query, fields).rowcount == 1
                assert db.execute(balance_query, balance_fields).rowcount == 1
                write_existing_ledger()
                db.execute("""INSERT INTO bridge_draft_receipts
                    (operationId,idempotencyKey,title,taskId,issuedAt,expiresAt,recordedAt,completionClaim,earnedPoints)
                    VALUES ('software-op','software-key','','synthetic-study','start','end',2,'synthetic-study-day',5)""")
                assert db.execute(completion_query, fields).rowcount == 0
                assert db.execute(balance_query, balance_fields).rowcount == 0
            assert db.execute("SELECT betaTokens,lockedUntilMillis,bridgeSettlementEpoch,bridgeBalanceRevision FROM app_meta").fetchone() == (
                82, 123456, 1, 1)
            direct = dict(previous=82, next=79, epoch=1, balanceRevision=1)
            with db:
                assert db.execute(balance_query, {**direct, "balanceRevision": 0}).rowcount == 0
                assert db.execute(balance_query, direct).rowcount == 1
                db.execute("""INSERT INTO bridge_draft_receipts
                    (operationId,idempotencyKey,title,taskId,issuedAt,expiresAt,recordedAt,pointsDelta,balanceVersion)
                    VALUES ('points-op','points-key','','','start','end',3,-3,2)""")
                db.execute("""INSERT INTO history_entries
                    (id,title,detail,minutesDelta,kind,rarity,timestampMillis,pointsDelta)
                    VALUES ('points-op','Bridge 积分调整','合成记录更正',0,'bridge_points',NULL,0,-3)""")
                db.execute("""INSERT INTO token_transactions (id,label,delta,source,timestampMillis)
                    VALUES ('points-op','Bridge 积分调整 · 合成记录更正',-3,'bridge_points',0)""")
            assert db.execute("SELECT betaTokens,lockedUntilMillis,bridgeSettlementEpoch,bridgeBalanceRevision FROM app_meta").fetchone() == (
                79, 123456, 2, 2)
        with sqlite3.connect(path) as db:
            assert db.execute("SELECT delta FROM token_transactions WHERE id='software-op'").fetchall() == [(5,)]
            assert db.execute("SELECT pointsDelta FROM history_entries WHERE id='software-op'").fetchall() == [(5,)]
            assert db.execute("SELECT earnedPoints FROM bridge_draft_receipts WHERE operationId='software-op'").fetchall() == [(5,)]
            assert db.execute("SELECT pointsDelta,balanceVersion FROM bridge_draft_receipts WHERE operationId='points-op'").fetchall() == [(-3, 2)]
            assert db.execute("SELECT delta FROM token_transactions WHERE id='points-op'").fetchall() == [(-3,)]
            db.execute("UPDATE app_meta SET proofCheckJson='synthetic-proof'")
            db.commit()
            timer_inputs = dict(oldEnd=123456, newEnd=120000, revision=0, epoch=2, owned=0, usedSeconds=0, started=None)
            try:
                with db:
                    assert db.execute(timer_query, timer_inputs).rowcount == 1
                    db.execute("INSERT INTO bridge_draft_receipts SELECT * FROM bridge_draft_receipts WHERE operationId='remote'")
                raise AssertionError("timer outbox accepted a repeated id")
            except sqlite3.IntegrityError:
                pass
            assert db.execute("SELECT lockedUntilMillis,bridgeTimerRevision,proofCheckJson FROM app_meta").fetchone() == (
                123456, 0, "synthetic-proof")
            with db:
                assert db.execute(timer_query, {**timer_inputs, "oldEnd": 120000}).rowcount == 0
                assert db.execute(timer_query, timer_inputs).rowcount == 1
                db.execute("""INSERT INTO bridge_draft_receipts
                    (operationId,idempotencyKey,title,taskId,issuedAt,expiresAt,recordedAt,
                    timerVersion,timerBeforeEndMillis,timerAfterEndMillis,timerBeforeRemainingSeconds,timerAfterRemainingSeconds)
                    VALUES ('timer-op','timer-key','','','start','end',4,1,123456,120000,4,0)""")
        with sqlite3.connect(path) as db:
            assert db.execute("SELECT lockedUntilMillis, bridgeTimerRevision, bridgeTimerOwned, betaTokens, proofCheckJson FROM app_meta").fetchone() == (
                120000, 1, 1, 79, "synthetic-proof")
            assert db.execute("SELECT timerAfterRemainingSeconds FROM bridge_draft_receipts WHERE operationId='timer-op'").fetchall() == [(0,)]
            assert db.execute("SELECT taskReportSharesText FROM bridge_draft_receipts WHERE operationId='timer-op'").fetchone() == (0,)
            with db:
                db.execute("""INSERT INTO bridge_draft_receipts
                    (operationId,idempotencyKey,title,taskId,issuedAt,expiresAt,recordedAt,taskReportJson,taskReportSharesText)
                    VALUES ('ordinary-report','ordinary-key','','','start','end',5,'{"entries":[],"truncated":false}',1)""")
        with sqlite3.connect(path) as db:
            assert db.execute("SELECT taskReportSharesText FROM bridge_draft_receipts WHERE operationId='ordinary-report'").fetchone() == (1,)
            assert db.execute("SELECT stateReportType FROM bridge_draft_receipts WHERE operationId='ordinary-report'").fetchone() == (None,)
            with db:
                for i in range(16):
                    op = f"synthetic-ledger-{i:02d}"
                    device = "other-device" if i == 15 else "fixture-device"
                    db.execute("""INSERT INTO bridge_draft_receipts
                        (operationId,idempotencyKey,title,taskId,issuedAt,expiresAt,recordedAt,sandboxDevice,pointsDelta)
                        VALUES (?,?, '', '', 'start', 'end', 20, ?, 1)""", (op, op, device))
                    db.execute("""INSERT INTO token_transactions
                        (id,label,delta,source,timestampMillis) VALUES (?, 'Synthetic', 1, 'bridge_points', 20)""", (op,))
            def ledger_page(cursor):
                return [row[0] for row in db.execute(ledger_query, dict(device="fixture-device", cursor=cursor))]
            first = ledger_page(None)
            assert len(first) == 13 and first[0] == "synthetic-ledger-00"
            assert ledger_page(first[11]) == ["synthetic-ledger-12", "synthetic-ledger-13", "synthetic-ledger-14"]
            assert ledger_page("synthetic-ledger-15") == []
            with db:
                db.execute(ledger_retention_query)
            assert ledger_page(None) == first
            assert db.execute("SELECT 1 FROM token_transactions WHERE id='fixture-balance-row'").fetchone() is None
        print(f"Room v{version}→v20 preserved old data; task, points and timer transactions roll back and reopen with unchanged proof data.")

# Build 16 and 17 use Room 20. Exercise the DAO SQL on the same data before and after reopening.
def access_sql(method):
    return re.search(r'@Query\("([^"]+)"\)\s+fun ' + method + r'\(', source)[1]


with TemporaryDirectory() as directory:
    path = Path(directory) / "upgrade.db"
    db = sqlite3.connect(path)
    with db:
        for stmt in current_sql:
            db.execute(stmt)
        for key, pair, value in [("grant:a:TasksRead", "a", ""), ("call:one", "a", "Waiting"),
                                 ("inbox:one", "a", "{}"), ("inbox:two", "b", "{}")]:
            db.execute("INSERT INTO bridge_access VALUES(?,?,'TasksRead','Ask',1,9000,0,'n',?)",
                       (key, pair, value))
    db.close()
    db = sqlite3.connect(path)
    assert [row[0] for row in db.execute(access_sql("businessInbox"), {"pair": "a"})] == ["inbox:one"]
    with db:
        db.execute(access_sql("revokeBusiness"), {"pair": "a"})
        assert db.execute(access_sql("businessRow"), {"id": "grant:a:TasksRead"}).fetchone() is None
        # The app scrubs the body and parks the ID so a revoked claim cannot head-block new work.
        db.execute("UPDATE bridge_access SET result='' WHERE id='inbox:one'")
        assert db.execute(access_sql("removeInbox"), {"id": "call:one"}).rowcount == 0
        assert db.execute(access_sql("removeInbox"), {"id": "inbox:one"}).rowcount == 1
        assert db.execute(access_sql("businessRow"), {"id": "inbox:two"}).fetchone()
    db.close()
print("Room 20 reopen, pairing isolation, revoke and inbox deletion SQL passed.")

# Build 17 -> 18 keeps Room 20. No automatic relabeling, rewrites or permission reset.
with TemporaryDirectory() as directory:
    path = Path(directory) / "build17.sqlite"
    with sqlite3.connect(path) as db:
        for stmt in current_sql:
            db.execute(stmt)
        db.execute("PRAGMA user_version=20")
        for identity, source_name, title, category, schedule, done in [
            ("daily_hygiene", "Daily", "洗澡并清洁干净", None, None, 0),
            ("template-life", "Template", "晚上复盘", None, None, 1),
            ("one-time", "Custom", "整理书桌", "exercise", "once", 0),
            ("hidden", "Ai", "复习单词", None, "daily", 0),
        ]:
            seed(db, "missions", dict(id=identity, title=title, missionSource=source_name, rewardTokens=7,
                completed=done, validationStatus="Validated", difficulty="Medium", bridgeCategory=category,
                rewardClaimedDay="2026-01-01" if done else None, validationReason=None, bridgeDetails=None,
                bridgeSchedule=schedule, bridgeDueAt=None, bridgeAcceptance=None, bridgeRevision=6, bridgeArchived=0))
        db.execute("INSERT INTO bridge_access VALUES('grant:local:TasksRead','local','TasksRead','Auto',1,9223372036854775807,0,'fixture','')")
        db.execute("INSERT INTO bridge_access VALUES('inbox:fixture','local','TasksRead','Ask',1,9000,0,'n','{}')")
        saved = db.execute("SELECT * FROM missions ORDER BY id").fetchall()
        grants = db.execute("SELECT * FROM bridge_access ORDER BY id").fetchall()
    db.close()
    with sqlite3.connect(path) as db:
        assert db.execute("PRAGMA user_version").fetchone()[0] == 20
        assert db.execute("SELECT * FROM missions ORDER BY id").fetchall() == saved
        assert db.execute("SELECT * FROM bridge_access ORDER BY id").fetchall() == grants
        assert {row[0] for row in db.execute(tasks_sql)} == {"daily_hygiene", "template-life", "one-time"}
        assert db.execute("UPDATE missions SET bridgeCategory='life' WHERE id='one-time'").rowcount == 1
        assert db.execute("SELECT title,completed,validationStatus,difficulty,rewardTokens,bridgeSchedule FROM missions WHERE id='one-time'").fetchone() == (
            "整理书桌", 0, "Validated", "Medium", 7, "once")
    db.close()
print("Build 17 Room 20 synthetic daily, template, once, grant and pending records reopen without destructive migration.")

# v18 -> v19 leaves Room v20 unchanged. Exercise the exact ledger proof query,
# not a balance comparison. Use a disposable v18-shaped pending batch + child.
award_sql = re.search(r'@Query\("""(SELECT EXISTS\(SELECT 1 FROM bridge_draft_receipts r JOIN token_transactions.*?)"""\)\s+fun verifiedBridgeAward', source, re.S)[1]
with TemporaryDirectory() as directory:
    path = Path(directory) / "v18-outbox.db"
    with sqlite3.connect(path) as db:
        for stmt in current_sql:
            db.execute(stmt)
        db.execute("PRAGMA user_version=20")
        db.execute("INSERT INTO bridge_access VALUES('grant:local:Complete','local','Complete','Auto',1,9223372036854775807,0,'fixture','')")
        db.execute("INSERT INTO bridge_access VALUES('call:queued','local','Complete','Auto',2,9223372036854775807,0,'fixture','Waiting')")
        db.execute("""INSERT INTO bridge_draft_receipts
            (operationId,idempotencyKey,title,taskId,issuedAt,expiresAt,recordedAt,sandboxDevice,deliveredAt,
             completionClaim,earnedPoints,outcome)
            VALUES ('child','k1','','old-daily','start','end',100,'local',100,'cycle',5,'applied'),
                   ('parent','k2','','','start','end',100,'local',NULL,NULL,NULL,'applied')""")
        db.execute("INSERT INTO token_transactions VALUES ('child','fixture',5,'task',100)")
    db.close()
    with sqlite3.connect(path) as db:
        def matches(id="child", device="local", points=5):
            return db.execute(award_sql,dict(id=id,device=device,points=points)).fetchone()[0] == 1
        assert matches() and not matches("parent") and not matches(device="another") and not matches(points=7)
        assert db.execute(access_sql("businessRow"), dict(id="grant:local:Complete")).fetchone()[3] == "Auto"
        assert db.execute(access_sql("businessRow"), dict(id="call:queued")).fetchone()[-1] == "Waiting"
        for change in ["timestampMillis=99", "source='other'", "delta=7", "id='unrelated'"]:
            db.execute("SAVEPOINT fixture")
            db.execute(f"UPDATE token_transactions SET {change}")
            assert not matches()
            db.execute("ROLLBACK TO fixture")
            db.execute("RELEASE fixture")
        assert matches()
        db.execute("DELETE FROM token_transactions")
        assert not matches()
    db.close()
print("Build 18 -> 19 verified pending grant, prior decision and exact reward evidence after reopening Room 20.")
