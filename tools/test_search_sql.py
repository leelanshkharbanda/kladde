"""Run captured K23 Kotlin statements against the exported v4 Room schema."""

import base64
import json
import re
import sqlite3
import sys
from pathlib import Path


def decode(encoded):
    return base64.b64decode(encoded).decode("utf-8")


root = Path(__file__).resolve().parents[1]
schema = root / "app/schemas/com.kladde.app.database.KladdeDatabase/4.json"
source_path = root / "app/src/main/java/com/kladde/app/search/SearchDocumentSql.kt"


def parse_sql(source):
    document_sql = {}
    for name, _, value in re.findall(r'const val (\w+) = ("""|")(.*?)\2', source, re.S):
        document_sql[name] = re.sub(r"\$(\w+)", lambda match: document_sql[match[1]], value)
    return document_sql


def main():
    document_sql = parse_sql(source_path.read_text())
    db = sqlite3.connect(":memory:")
    try:
        db.execute("PRAGMA foreign_keys = ON")
        for table in json.loads(schema.read_text())["database"]["entities"]:
            db.execute(table["createSql"].replace("${TABLE_NAME}", table["tableName"]))
            for idx in table.get("indices", []):
                db.execute(idx["createSql"].replace("${TABLE_NAME}", table["tableName"]))

        def insert(table, **columns):
            db.execute(
                f"INSERT INTO {table} ({','.join(columns)}) VALUES ({','.join('?' for _ in columns)})",
                list(columns.values()),
            )

        def entry(id, day, instant, text, rating, *, bookmark=None, parent=None, minute=300, offset=19800):
            insert("entry", id=id, body=text, local_day=day, occurred_ms=instant, offset_sec=offset,
                   zone_id="Asia/Kolkata", minute=minute, mood=rating, bookmarked_ms=bookmark,
                   parent_id=parent, revision=1, created_ms=1, updated_ms=1)

        def index(id, content):
            row = db.execute("INSERT INTO search_map (entry_id) VALUES (?)", (id,)).lastrowid
            insert("entry_fts", rowid=row, content=content)

        def lookup(name):
            sql, args, _, _ = statements[name]
            return db.execute(sql, args).fetchall()

        def benchmark_excerpts(base):
            import statistics
            import subprocess
            import time
            from uuid import UUID

            path = "app/src/main/java/com/kladde/app/search/SearchDocumentSql.kt"
            previous = subprocess.check_output(["git", "show", f"{base}:{path}"], text=True)
            queries = [parse_sql(previous)["EXCERPT_ROWS"], document_sql["EXCERPT_ROWS"]]
            ids = [str(UUID(int=i + 1)) for i in range(10000)]
            for i, key in enumerate(ids):
                body = "🚆 station" + (" tea" if i % 10 == 0 else "") + (" café" if i % 500 == 0 else "")
                entry(key, f"2026-05-{1 + i % 28:02}", i, body, None)
                index(key, body)
            db.commit()
            print("SQLite", sqlite3.sqlite_version)
            for term, visible in [('"stat*"', ids[::1200][:8]), ('"stat*"', ids[-32:]),
                                  ('"tea*"', ids[::500]), ('"café*"', ids[::500]), ('"missing*"', ids[:8])]:
                args = [term, *visible]
                sql = [q.replace("%IDS%", ",".join("?" for _ in visible)) for q in queries]
                expected = db.execute(sql[0], args).fetchall()
                assert {r[0] for r in expected} == (set() if term == '"missing*"' else set(visible))
                assert db.execute(sql[1], args).fetchall() == expected
                timings = [[], []]
                for pair in range(10):
                    for side in (pair % 2, 1 - pair % 2):
                        start = time.perf_counter_ns()
                        for _ in range(20):
                            rows = db.execute(sql[side], args).fetchall()
                        timings[side].append(round((time.perf_counter_ns() - start) / 20000, 1))
                        assert rows == expected
                for samples in timings:
                    print(term, len(visible), "µs", samples, "median", statistics.median(samples))

        if sys.argv[1:2] == ["--benchmark"]:
            benchmark_excerpts(sys.argv[2])
            return

        statements = {}
        for line in sys.stdin:
            name, count, error, query, *values = line.rstrip("\n").split("\t")
            args = [decode(token[2:]) if token.startswith("s:") else int(token[2:]) for token in values]
            statements[name] = (decode(query), args, int(count), error)

        assert lookup("all") == [(None, None, None, None, None, None, 0)]
        assert lookup("station") == [(None, None, None, None, None, None, 0)]

        day = "2027-01-02"
        yesterday = "2027-01-01"
        entry("a", day, 20, "repos first", 4, bookmark=21)
        entry("b", day, 20, "repos second", 5, parent="a", minute=1120)
        entry("c", yesterday, 99, "हिंदी third", 2, bookmark=100, minute=719)
        entry("d", day, 1, "OR NEAR", None)
        entry("e", day, 10, "last", None)
        for id, handle in [("ana", "ana-new"), ("ana-other", "ana-other")]:
            insert("person", id=id, handle=handle, handle_key=handle, display_name="Ana", created_ms=1, updated_ms=1)
        for id in ("tea", "walk"):
            insert("tag", id=id, name=id.title(), name_key=id, created_ms=1, updated_ms=1)
        for id, person, position in [("a", "ana", 0), ("a", "ana", 8), ("b", "ana-other", 0), ("c", "ana", 0)]:
            insert("mention", entry_id=id, person_id=person, start_u16=position, end_u16=position + 4)
        for id, tag, pos in [("a", "tea", 0), ("a", "walk", 1), ("b", "tea", 0), ("c", "tea", 0)]:
            insert("entry_tag", entry_id=id, tag_id=tag, position=pos, picked=1)
        for id, kind in [("pic", "image"), ("pic2", "image"), ("clip", "audio"), ("clip2", "audio"), ("clip3", "audio")]:
            insert("media", id=id, kind=kind, mime=f"{kind}/synthetic", byte_count=10, created_ms=1)
        for entry_id, pos, media_id in [("a", 0, "pic"), ("a", 1, "pic2"), ("c", 0, "clip"), ("d", 0, "clip2"), ("c", 1, "clip3")]:
            insert("entry_media", entry_id=entry_id, position=pos, media_id=media_id)
        insert("transcript", media_id="clip", state="complete", text="station", updated_ms=1)
        insert("transcript", media_id="clip2", state="cancelled", text="cancelledtranscriptonly", updated_ms=1)
        insert("transcript", media_id="clip3", state="complete", text="🚆 metro station", updated_ms=1)
        insert("person_note", id="note", person_id="ana", body="noteprivacyonly", created_ms=1, updated_ms=1)
        insert("draft", id="draft", slot="new", payload_version=1, payload=b"draftprivacyonly", revision=1, updated_ms=1)
        for id in "abcde":
            index(id, db.execute(document_sql["INDEX_DOCUMENT"], (id,)).fetchone()[0])
        assert db.execute(document_sql["INDEX_DOCUMENT"], ("a",)).fetchone()[0] == "repos first\nana-new\nAna\nTea\nWalk"
        assert db.execute(document_sql["INDEX_DOCUMENT"], ("c",)).fetchone()[0] == "हिंदी third\nana-new\nAna\nTea\nstation\n🚆 metro station"

        expected = {
            "all": ("baedc", 0, "ok"),
            "blank": ("baedc", 0, "ok"),
            "anaTeaDay": ("a", 3, "ok"),
            "overlap": ("ac", 2, "ok"),
            "sameName": ("b", 1, "ok"),
            "allFacets": ("a", 7, "ok"),
            "audio": ("dc", 1, "ok"),
            "images": ("a", 1, "ok"),
            "attachments": ("adc", 1, "ok"),
            "literal": ("d", 1, "ok"),
            "prefix": ("c", 1, "ok"),
            "station": ("c", 1, "ok"),
            "person": ("ac", 1, "ok"),
            "unicode": ("c", 1, "ok"),
            "unknown": ("", 1, "ok"),
            "punctuation": ("", 0, "NO_SEARCHABLE_TEXT"),
            "privateNote": ("", 1, "ok"),
            "draft": ("", 1, "ok"),
            "cancelledTranscript": ("", 1, "ok"),
            "unsafeIdentifier": ("", 1, "ok"),
            "emptyInterval": ("c", 1, "ok"),
            "queryTooLarge": ("", 0, "TEXT_TOO_LONG"),
            "manySelections": ("", 0, "TOO_MANY_SELECTIONS"),
        }
        assert statements.keys() == expected.keys()
        for name, (ids, count, error) in expected.items():
            sql, args, reported_count, reported_error = statements[name]
            rows = lookup(name)
            assert count == reported_count and error == reported_error, (name, reported_count, reported_error)
            assert ids == "".join(row[0] for row in rows if row[0]), (name, rows)
            assert all(row[6] == 1 for row in rows), (name, rows)
            assert sql.count("?") == len(args), (name, args)
            assert all(value not in sql for value in args if isinstance(value, str) and " " in value), name
        assert "o'reilly" not in statements["unsafeIdentifier"][0]
        assert lookup("allFacets") == [("a", day, 20, 19800, 300, 4, 1)]
        assert lookup("overlap")[1] == ("c", yesterday, 99, 19800, 719, 2, 1)

        def sources(text, ids):
            sql = document_sql["EXCERPT_ROWS"].replace("%IDS%", ",".join("?" for _ in ids))
            return db.execute(sql, [text, *ids]).fetchall()

        rows = sources('"stat*"', ["c", "a"])
        assert {row[0] for row in rows} == {"c"}
        assert [row[:4] for row in rows[-2:]] == [("c", 3, "clip", "station"), ("c", 3, "clip3", "🚆 metro station")]
        assert [row[5] is None for row in rows] == [False, True, True, True, True, True]
        # Check both plans with many indexed rows outside the visible viewport and requested saved day.
        db.execute("SAVEPOINT representative_search_plan")
        noise = [f"plan-fixture-{i:04}" for i in range(512)]
        for i, synthetic_id in enumerate(noise):
            label = "second station" if i % 16 == 0 else "unrelated picnic"
            entry(synthetic_id, f"2026-05-{1 + i % 28:02}", i, label, None)
            index(synthetic_id, label)
        viewport = ["c", "a"] + [value for i, value in enumerate(noise) if i % 16][:30]
        assert len(viewport) == 32 and {row[0] for row in sources('"stat*"', viewport)} == {"c"}
        assert {row[0] for row in sources('"stat*"', [noise[0]])} == {noise[0]}
        fts_sql = document_sql["EXCERPT_ROWS"].replace("%IDS%", ",".join("?" for _ in viewport))
        fts_plan = [r[3] for r in db.execute("EXPLAIN QUERY PLAN " + fts_sql, ['"stat*"', *viewport])]
        fts_step = next(i for i, line in enumerate(fts_plan) if "SCAN entry_fts VIRTUAL TABLE" in line)
        map_step = next(i for i, line in enumerate(fts_plan) if "SEARCH s USING INTEGER PRIMARY KEY (rowid=?)" in line)
        assert fts_step < map_step, fts_plan
        sql, args, _, _ = statements["emptyInterval"]
        date_plan = [r[3] for r in db.execute("EXPLAIN QUERY PLAN " + sql, args)]
        assert any("SEARCH e USING INDEX index_entry_local_day_occurred_ms_id" in line for line in date_plan), date_plan
        assert not any("TEMP B-TREE FOR ORDER BY" in line for line in date_plan), date_plan
        assert [r[0] for r in lookup("emptyInterval")] == ["c"]
        print(f"K23 viewport ({len(viewport)} IDs, {len(noise)} extra rows): {fts_plan[fts_step]} before {fts_plan[map_step]}")
        print("K23 date-only plan:", "; ".join(date_plan))
        db.execute("ROLLBACK TO representative_search_plan")
        db.execute("RELEASE representative_search_plan")
        byte_offset = int(rows[0][5].split()[2])
        assert byte_offset == sum(row[4] + 1 for row in rows[:-2])
        assert int(rows[0][5].split()[3]) == len("station")
        assert int(rows[0][5].split()[6]) == byte_offset + len("station\n🚆 metro ".encode())
        assert [row[3] for row in sources('"ana*"', ["a"]) if row[1] == 1] == ["ana-new", "Ana"]
        assert not sources('"noteprivacyonly*"', ["a", "c"])
        assert not sources('"draftprivacyonly*"', ["a", "c"])
        assert not sources('"cancelledtranscriptonly*"', ["d"])
        assert not sources('"station*"', ["a"])
        db.execute("UPDATE transcript SET state = 'cancelled' WHERE media_id = ?", ("clip",))
        assert not sources('"station*"', ["c"]), "An obsolete index must not label a recording"
        db.execute("UPDATE transcript SET state = 'cancelled' WHERE media_id = ?", ("clip3",))
        db.execute("DELETE FROM entry_fts WHERE rowid = (SELECT rowid FROM search_map WHERE entry_id = ?)", ("c",))
        db.execute("DELETE FROM search_map WHERE entry_id = ?", ("c",))
        index("c", db.execute(document_sql["INDEX_DOCUMENT"], ("c",)).fetchone()[0])
        assert lookup("station") == []
        db.execute("DELETE FROM entry WHERE id = ?", ("a",))
        assert [row[0] for row in lookup("all")] == list("bedc")
        assert db.execute("SELECT parent_id FROM entry WHERE id = 'b'").fetchone() == (None,)

        print(f"K23 SQLite {sqlite3.sqlite_version}: {len(expected)} captured Kotlin statements, canonical indexed sources, and real FTS byte ranges passed")
    finally:
        db.close()


if __name__ == "__main__":
    main()
