"""Compare the pinned originals and paged media records on Room v4. Pass a base ref to time both."""
import json
import random
import re
import sqlite3
import statistics
import subprocess
import sys
import time
from pathlib import Path
from uuid import UUID

SOURCE = Path("app/src/main/java/com/kladde/app/backup/RoomBackupSnapshot.kt")
SCHEMA = Path("app/schemas/com.kladde.app.database.KladdeDatabase/4.json")


def queries(source):
    def constant(name):
        return re.search(rf'const val {name}\s*=\s*"""(.*?)"""', source, re.S)[1]

    refs = constant("BACKUP_REFERENCED_IDS")
    pins = constant("OWNED_ORIGINALS").replace("$BACKUP_REFERENCED_IDS", refs)
    def page(kind, table):
        match = re.search(
            rf'BackupCollection\.{kind}\s+to\s+BackupRecordPlan\(\s*"{table}",\s*"([^"]+)",\s*(?://[^\n]*\n\s*)*("[^"]*"(?:\s*\+\s*"[^"]*")*)',
            source,
            re.S,
        )
        fields, predicate_expr = match.group(1), match.group(2)
        parts = [field.split(":") for field in fields.split()]
        columns = ",".join(field[2] if len(field) == 3 else field[0] for field in parts)
        predicate = "".join(re.findall(r'"([^"]*)"', predicate_expr)).replace("$BACKUP_REFERENCED_IDS", refs)
        return f"SELECT rowid,{columns} FROM {table} WHERE rowid > ? {predicate} ORDER BY rowid LIMIT 256"

    return pins, page("Media", "media"), page("Transcript", "transcript")


def fixture(size):
    db = sqlite3.connect(":memory:")
    db.execute("PRAGMA foreign_keys=ON")
    for table in json.loads(SCHEMA.read_text())["database"]["entities"]:
        for item in [table, *table.get("indices", [])]:
            db.execute(item["createSql"].replace("${TABLE_NAME}", table["tableName"]))
    rng = random.Random(734)
    ids = [str(UUID(int=rng.getrandbits(128))) for _ in range(size)]
    db.executemany("""INSERT INTO media(id,kind,mime,byte_count,created_ms,purpose)
                   VALUES (?,'image','image/jpeg',?,0,?)""",
                   ((key, i + 1, "avatar" if i < 2 else "attachment") for i, key in enumerate(ids)))
    db.execute("INSERT INTO profile VALUES(1,'owner',?,0,0)", (ids[0],))
    db.execute("INSERT INTO person VALUES('p','ana','ana',NULL,?,0,0)", (ids[1],))
    db.execute("INSERT INTO draft(id,slot,payload_version,payload,revision,updated_ms) VALUES('d','new',1,'{}',1,0)")
    db.executemany("INSERT INTO draft_media VALUES('d',?,?)", enumerate(ids[2:4]))
    # One draft-only file, one also published, and one orphan at the end.
    published = ids[3:-1]
    db.executemany("""INSERT INTO entry(id,body,occurred_ms,zone_id,offset_sec,local_day,minute,
                    revision,created_ms,updated_ms) VALUES (?,'',0,'UTC',0,'1970-01-01',0,1,0,0)""",
                   ((str(i),) for i in range(len(published))))
    db.executemany("INSERT INTO entry_media VALUES (?,0,?)", enumerate(published))
    # Include unpublished audio, cancelled transcripts and whitespace-only results.
    for i in range(2, size, 3):
        db.execute("UPDATE media SET kind='audio',mime='audio/wav' WHERE id=?", (ids[i],))
        db.execute("""INSERT INTO transcript(media_id,state,text,updated_ms) VALUES(?,?,?,0)""",
                   (ids[i], "cancelled" if i == 5 else "complete", " " if i == 8 else "station"))
    db.commit()
    return db, ids


def snapshot(db, sql):
    pins, media, transcripts = sql
    return db.execute(pins).fetchall(), pages(db, media), pages(db, transcripts, "complete")


def pages(db, page, *args):
    rows = []
    after = -(2**63)
    while True:
        batch = db.execute(page, (after, *args)).fetchall()
        if not batch:
            return rows
        assert batch[-1][0] > after
        after = batch[-1][0]
        rows.extend(batch)


def check(size, base=None):
    db, ids = fixture(size)
    head = queries(SOURCE.read_text())
    pins, rows, texts = snapshot(db, head)
    assert pins == sorted((key, i + 1) for i, key in enumerate(ids[:-1]))
    assert [row[1] for row in rows] == ids[:-1]
    assert [row[1] for row in texts] == ids[11:-1:3]
    if base:
        before = queries(subprocess.check_output(["git", "show", f"{base}:{SOURCE}"], text=True))
        assert snapshot(db, before) == (pins, rows, texts)
        samples = [[], []]
        for pair in range(10):
            for side in (pair % 2, 1 - pair % 2):
                start = time.perf_counter_ns()
                result = snapshot(db, (before, head)[side])
                samples[side].append(round((time.perf_counter_ns() - start) / 1e6, 3))
                assert result == (pins, rows, texts)
        for values in samples:
            print(size, "ms", values, "median", statistics.median(values))
    db.close()


if __name__ == "__main__":
    print("SQLite", sqlite3.sqlite_version)
    for count in (100, 1000, 10000):
        check(count, sys.argv[1] if len(sys.argv) == 2 else None)
