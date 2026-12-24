"""Run from the repository root. Pass a base revision for paired SQL timings."""
import json
import re
import sqlite3
import statistics
import subprocess
import sys
import time
from datetime import date, timedelta
from pathlib import Path
from uuid import UUID

SOURCE = Path("app/src/main/java/com/kladde/app/export/ExportProjectionSql.kt")
SCHEMA = Path("app/schemas/com.kladde.app.database.KladdeDatabase/4.json")


def statement(source):
    size = re.search(r"const val PAGE_SIZE = (\d+)", source)[1]
    sql = re.search(r'val ENTRIES\s*=\s*"""(.*?)"""', source, re.S)[1]
    return sql.replace("$PAGE_SIZE", size)


def fixture():
    db = sqlite3.connect(":memory:")
    for entity in json.loads(SCHEMA.read_text())["database"]["entities"]:
        table = entity["tableName"]
        if table in {"entry", "entry_place"}:
            for obj in [entity, *entity.get("indices", [])]:
                db.execute(obj["createSql"].replace("${TABLE_NAME}", table))
    # Ties cross the page boundary. Include an out-of-range and an in-range parent.
    start = date(2019, 1, 1)
    rows = []
    for i in range(10000):
        day = (start + timedelta(days=i // 4)).isoformat()
        instant = ((start - date(1970, 1, 1)).days + i // 4) * 86400000
        if 4 <= i < 64:
            day = "2019-01-02"
            instant = 1546387200000
        parent = rows[i - 2][0] if i in (4, 7) else None
        rows.append((str(UUID(int=i + 1)), day, instant, parent))
    db.executemany("""INSERT INTO entry
        (id,local_day,occurred_ms,parent_id,body,zone_id,offset_sec,minute,revision,created_ms,updated_ms)
        VALUES (?,?,?,?,'☕ station','UTC',0,0,1,0,0)""", rows)
    return db


def pages(db, sql, first, last):
    cursor = ("", -(2**63), "")
    result = []
    while True:
        page = db.execute(sql, (first, last, *cursor)).fetchall()
        if not page:
            return result
        result.extend(page)
        key, day, instant = page[-1][:3]
        assert (day, instant, key) > cursor
        cursor = (day, instant, key)


def test_entry_pages():
    db = fixture()
    sql = statement(SOURCE.read_text())
    for first, last in [("2019-01-02", "2019-01-02"), ("2019-01-02", "2026-10-21"),
                        ("2018-01-01", "2018-01-01")]:
        expected = db.execute("""SELECT id FROM entry WHERE local_day BETWEEN ? AND ?
            ORDER BY local_day, occurred_ms, id""", (first, last)).fetchall()
        rows = pages(db, sql, first, last)
        assert [(row[0],) for row in rows] == expected
        if rows:
            assert rows[0][6:8] == (None, None)
            assert rows[3][6:8] == (rows[1][0], first)
    db.close()


if __name__ == "__main__":
    test_entry_pages()
    print("SQLite", sqlite3.sqlite_version, "entry pages passed")
    if len(sys.argv) == 2:
        base = subprocess.check_output(["git", "show", f"{sys.argv[1]}:{SOURCE}"], text=True)
        db = fixture()
        queries = [statement(base), statement(SOURCE.read_text())]
        dates = ("2019-01-01", "2026-10-21")
        expected = pages(db, queries[0], *dates)
        assert len(expected) == 10000 and pages(db, queries[1], *dates) == expected
        samples = [[], []]
        for pair in range(10):
            for side in (pair % 2, 1 - pair % 2):
                start = time.perf_counter()
                rows = pages(db, queries[side], *dates)
                samples[side].append(round((time.perf_counter() - start) * 1000, 3))
                assert rows == expected
        for values in samples:
            print("ms", values, "median", statistics.median(values))
