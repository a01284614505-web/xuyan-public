"""Exercise the actual Room query strings against a synthetic v35 SQLite database."""
import json
from pathlib import Path
import re
import sqlite3

app = Path(__file__).resolve().parents[1] / "app"
schema = app / "schemas/me.rerere.rikkahub.data.db.AppDatabase/35.json"
dao = (app / "src/main/java/me/rerere/rikkahub/data/db/dao/MessageNodeDAO.kt").read_text()
db = sqlite3.connect(":memory:")
entity = next(e for e in json.loads(schema.read_text())["database"]["entities"]
              if e["tableName"] == "message_node")
db.execute(entity["createSql"].replace("${TABLE_NAME}", "message_node"))


def query(name):
    before = dao.split("suspend fun " + name + "(", 1)
    assert len(before) == 2, name
    annotation = before[0].rsplit("@Query(", 1)[1]
    return "".join(re.findall(r'"([^"]+)"', annotation))


big = "文" * 32767 + "🧭" + "a" * 2200000 + "尾"
rows = [(f"n{i:03}", "fixture", i // 2, big if i == 65 else "[]", i % 2)
        for i in range(130)]
db.executemany("INSERT INTO message_node VALUES (?,?,?,?,?)", reversed(rows))
db.execute("INSERT INTO message_node VALUES ('other','unrelated',0,'[]',0)")
recovered = []
for offset in (0, 64, 128, 130):
    args = dict(conversationId="fixture", limit=64, offset=offset)
    regular = db.execute(query("getNodesOfConversationPaged"), args).fetchall()
    headers = db.execute(query("nodeHeaders"), args).fetchall()
    assert [r[0] for r in regular] == [r[0] for r in headers]
    for node, index, selected, length in headers:
        parts = []
        for start in range(1, length + 1, 32768):
            part, = db.execute(query("messageSlice"), dict(id=node, start=start, size=32768)).fetchone()
            parts.append(part)
        recovered.append((node, "fixture", index, "".join(parts), selected))
assert recovered == rows
print("PASS message_node SQL: 130 nodes, tied indices, oversized Unicode row, isolated conversation")
