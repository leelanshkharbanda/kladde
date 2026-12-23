import json
import re
import sqlite3
import unittest
from datetime import datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SCHEMA = ROOT / "app/schemas/com.kladde.app.database.KladdeDatabase/2.json"
DAO = ROOT / "app/src/main/java/com/kladde/app/mooddetail/MoodDao.kt"


class MoodSqlTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.execute("PRAGMA foreign_keys = ON")
        for entity in json.loads(SCHEMA.read_text())["database"]["entities"]:
            table = entity["tableName"]
            if table in {"entry", "draft", "media", "entry_media"}:
                self.db.execute(entity["createSql"].replace("${TABLE_NAME}", table))
                for index in entity.get("indices", []):
                    self.db.execute(index["createSql"].replace("${TABLE_NAME}", table))
        self.query = re.search(r'@Query\(\s*"""(.*?)"""', DAO.read_text(), re.S)[1]
        self.day = "2030-01-02"
        self.next_day = "2030-01-03"
        self.instant = int(datetime.fromisoformat("2030-01-02T18:29:00+00:00").timestamp() * 1000)

    def post(self, entry_id, minute, mood, *, day=None, instant=None, parent=None):
        self.db.execute(
            """INSERT INTO entry
               (id, body, occurred_ms, zone_id, offset_sec, local_day, minute, mood,
                parent_id, revision, created_ms, updated_ms)
               VALUES (?, ?, ?, 'Asia/Kolkata', 19800, ?, ?, ?, ?, 1, 0, 0)""",
            (entry_id, "text" if mood is None else "", instant or self.instant,
             day or self.day, minute, mood, parent),
        )

    def rows(self, start=None, end=None):
        return self.db.execute(
            self.query, {"startDay": start or self.day, "endDay": end or self.day}
        ).fetchall()

    def test_one_row_per_published_post_in_saved_order(self):
        self.post("b-root", 1439, 2)
        self.post("c-reply", 1439, 3, parent="b-root")
        self.post("a-unrated", 1439, None)
        self.post("outside", 1439, 1, day=self.next_day, instant=self.instant + 86_400_000)
        self.db.execute(
            """INSERT INTO draft (id, slot, payload_version, payload, revision, updated_ms)
               VALUES ('draft', 'new', 1, '{"mood":5,"moment":{"localDay":"2030-01-02"}}', 1, 0)"""
        )
        self.db.executemany(
            "INSERT INTO media (id, kind, mime, byte_count, created_ms) VALUES (?, 'image', 'image/png', 1, 0)",
            [("photo-1",), ("photo-2",)],
        )
        self.db.executemany("INSERT INTO entry_media VALUES ('b-root', ?, ?)", [(0, "photo-1"), (1, "photo-2")])

        self.assertEqual(self.rows(), [
            (self.day, "a-unrated", self.instant, 19800, 1439, None),
            (self.day, "b-root", self.instant, 19800, 1439, 2),
            (self.day, "c-reply", self.instant, 19800, 1439, 3),
        ])
        self.assertEqual([row[1] for row in self.rows(self.day, self.next_day)],
                         ["a-unrated", "b-root", "c-reply", "outside"])

    def test_time_edit_moves_the_saved_day_and_delete_removes_the_rating(self):
        self.post("travel", 1439, 4)
        self.assertEqual(self.rows(), [(self.day, "travel", self.instant, 19800, 1439, 4)])
        self.db.execute(
            """UPDATE entry SET local_day = ?, minute = 209, zone_id = 'Asia/Tokyo', offset_sec = 32400
               WHERE id = 'travel'""",
            (self.next_day,),
        )

        self.assertEqual(self.rows(), [])
        self.assertEqual(self.rows(self.next_day, self.next_day),
                         [(self.next_day, "travel", self.instant, 32400, 209, 4)])
        self.db.execute("DELETE FROM entry WHERE id = 'travel'")
        self.assertEqual(self.rows(self.day, self.next_day), [])


if __name__ == "__main__":
    unittest.main()
