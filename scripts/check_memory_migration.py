"""Host SQLite smoke test. Does not exercise the Android Room open helper."""
import json
from pathlib import Path
import re
import sqlite3

root = Path(__file__).resolve().parents[1] / "app"
schemas = root / "schemas/me.rerere.rikkahub.data.db.AppDatabase"


def create(version):
    db = sqlite3.connect(":memory:")
    tables = json.loads((schemas / f"{version}.json").read_text())["database"]["entities"]
    for table in tables:
        for spec in [table, *table.get("indices", [])]:
            db.execute(spec["createSql"].replace("${TABLE_NAME}", table["tableName"]))
    return db


old = create(34)
expected = create(35)
old.execute("INSERT INTO memory_file VALUES ('wind','fixture','原文🧭',17)")
old.commit()
source = root / "src/main/java/me/rerere/rikkahub/data/db/migrations/Migration_34_35.kt"
steps = re.findall(r'db.execSQL\("([^"]+)"\)', source.read_text())
assert len(steps) == 3
old.execute("BEGIN")
old.execute(steps[0])
old.rollback()
assert len(old.execute("PRAGMA table_info(memory_file)").fetchall()) == 4
old.execute("BEGIN")
for sql in steps:
    old.execute(sql)
old.commit()
for (name,) in expected.execute("SELECT name FROM sqlite_master WHERE type='table'"):
    for pragma in ("table_info", "index_list", "foreign_key_list"):
        query = f"PRAGMA {pragma}(`{name}`)"
        assert old.execute(query).fetchall() == expected.execute(query).fetchall(), query
assert old.execute("SELECT * FROM memory_file").fetchone() == ("wind","fixture","原文🧭",17,"[]",0,0)
assert old.execute("PRAGMA integrity_check").fetchone() == ("ok",)
print("PASS SQLite", sqlite3.sqlite_version, "rollback, 34->35 schema, defaults and synthetic row")
