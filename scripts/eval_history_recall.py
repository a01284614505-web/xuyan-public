#!/usr/bin/env python3
"""Offline synthetic recall smoke benchmark; not an embedding quality test.

The semantic proxy learns adjacent-token associations from a separate synthetic
corpus. This tiny, curated benchmark is intentionally not representative of
production Chinese conversations. No network, user data, or dependencies.
"""
import json
import math
import re
from collections import Counter, defaultdict

# Deliberately separate from evaluation transcripts and query wording.
TRAIN = (
    "记录 翻找 检索 定位 查阅 旧事",
    "检索 搜寻 搜索 翻阅 查找 历史",
    "生病 照料 喂药 照顾 看护 病人",
    "照料 护理 关照 守护 养病 病房",
    "取消 延后 推迟 改期 延期 日期",
    "提前 顺延 延期 挪后 调整 行程",
    "秘密 隐瞒 保密 藏起 瞒着 不说",
    "公开 披露 泄露 暴露 告知 坦白",
    "礼物 赠品 送礼 心意 回礼 赠送",
    "归还 退回 返还 退还 借用 交还",
    "分别 告别 道别 离开 启程 临别",
    "雨天 淋雨 雨伞 遮雨 雨衣 暴雨",
    "电影 影院 影片 观影 片场 银幕",
    "钥匙 门锁 开门 挂锁 锁孔 钥孔",
)
DOCS = (
    ("m01", "用户 翻找 记录 很 麻烦"),
    ("m02", "助手 病人 需要 病房 护理"),
    ("m03", "用户 行程 改期 日期 再议"),
    ("m04", "助手 没有 披露 秘密"),
    ("m05", "用户 收到 一份 回礼"),
    ("m06", "助手 借用 的 书 已 退回"),
    ("m07", "用户 临别 没有 留下 字条"),
    ("m08", "助手 暴雨 记得 带 雨衣"),
    ("m09", "用户 今夜 去 影院 观影"),
    ("m10", "助手 门锁 坏了 需要 换"),
    ("m11", "用户 今天 去 店里 买 盐"),
    ("m12", "助手 收到 来信 正在 写 回答"),
)
# Evaluation queries and labels are never passed to the fitted proxy.
CASES = (
    ("以前 那次 搜寻 费劲", "m01"),
    ("是谁 守护 正在 养病 的 人", "m02"),
    ("后来 怎么 把 行程 挪后", "m03"),
    ("有没有 披露 秘密", "m04"),
    ("我 曾经 收下 何种 心意", "m05"),
    ("哪次 把 借来 的 东西 返还", "m06"),
    ("他 道别 时 没做 什么", "m07"),
    ("恶劣 天气 有什么 遮雨 的 提醒", "m08"),
    ("何时 想 看 影片", "m09"),
    ("之前 为什么 换 门锁", "m10"),
    ("宇宙飞船 在 哪里 降落", None),
    ("哪天 存款 开始 计息", None),
)


def tokens(text):
    # Fixtures are explicitly pre-tokenized to isolate retrieval behavior.
    return re.findall(r"[\w]+", text)


def cosine(a, b):
    norm = math.hypot(*a.values()) * math.hypot(*b.values())
    return sum(v * b.get(k, 0) for k, v in a.items()) / norm if norm else 0.0


def learn():
    counts = defaultdict(Counter)
    for line in TRAIN:
        words = tokens(line)
        for token in words:
            counts[token].update(other for other in words if other != token)
    return counts


def expand(text, associations):
    v = Counter(tokens(text))
    result = dict(v)
    for word, count in v.items():
        for neighbor, affinity in associations.get(word, {}).items():
            result[neighbor] = result.get(neighbor, 0) + count * (0.3 if affinity == 1 else 0.45)
    return result


def top(scores):
    return [key for key, score in sorted(scores.items(), key=lambda x: (-x[1], x[0])) if score > 0][:5]


def evaluate():
    associations = learn()
    lexical = {key: Counter(tokens(body)) for key, body in DOCS}
    proxy = {key: expand(body, associations) for key, body in DOCS}
    rows = []
    for query, expected in CASES:
        lq = Counter(tokens(query))
        sq = expand(query, associations)
        l = {key: cosine(lq, v) for key, v in lexical.items()}
        s = {key: cosine(sq, v) for key, v in proxy.items()}
        h = {key: 0.5 * (l[key] + s[key]) for key in proxy}
        rows.append({"query": query, "expected": expected, "lexical": top(l),
                     "semantic_proxy": top(s), "hybrid_proxy": top(h)})
    metrics = {}
    for mode in ("lexical", "semantic_proxy", "hybrid_proxy"):
        positives = [row for row in rows if row["expected"] is not None]
        negatives = [row for row in rows if row["expected"] is None]
        metrics[mode] = {
            "hit_at_5": sum(row["expected"] in row[mode] for row in positives),
            "positive_count": len(positives),
            "mrr_at_5": round(sum(
                1 / (row[mode].index(row["expected"]) + 1)
                for row in positives if row["expected"] in row[mode]) / len(positives), 4),
            "empty_on_no_match": sum(not row[mode] for row in negatives),
            "negative_count": len(negatives),
        }
    return {"metrics": metrics, "queries": rows, "production_quality_evidence": False}


if __name__ == "__main__":
    report = evaluate()
    assert all(len(row[mode]) <= 5 for row in report["queries"]
               for mode in report["metrics"])
    assert report == evaluate(), "experiment must be deterministic"
    print(json.dumps(report, ensure_ascii=False, indent=2))
