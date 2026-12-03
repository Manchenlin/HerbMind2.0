# -*- coding: utf-8 -*-
"""导入链四项指标的测量脚本（零依赖，仅标准库）。

用途：为 `docs/02` §7.9.3 的四个待补数据提供可复算输出。
  M1 切分可用率       —— 抽样段能否作独立内容单元（需人工判定，脚本给候选）
  M2 段落性质预标     —— 覆盖率与准确率（准确率需人工判定，脚本给样本表）
  M3 出处字段覆盖率   —— 书名／篇名／条号三项的全量统计
  M4 每千字人工耗时   —— 本脚本不产出，只记录外壳（须人来计时）

本脚本不做语义判断，只做规则计算与抽样，人工判定结果写回 CSV 的
`human_nature`、`human_label_ok`、`human_unit_ok` 三列后，用 --score 复算。

用法：
    python metrics_eval.py sample <corpus.jsonl> <输出目录>
    python metrics_eval.py score  <输出目录>/sample100_review.csv
"""

from __future__ import annotations

import csv
import json
import re
import sys
from pathlib import Path

# ---------- 规则（与 docs/02 §7.9.2、§7.9.4、docs/05 §5.8 同口径）----------

RE_H1 = re.compile(r"^第[一二三四五六七八九十百]+章")
RE_H2 = re.compile(r"^第[一二三四五六七八九十百]+节")
RE_H3 = re.compile(r"^[一二三四五六七八九十]+、")
RE_H4 = re.compile(r"^[（(][一二三四五六七八九十]+[）)]")
RE_TAG_FULL = re.compile(r"^【[^】]{1,10}】")
RE_TAG_HALF = re.compile(r"^\[[^\[\]]{1,6}\]")
RE_CASE = re.compile(r"(初诊|二诊|三诊|复诊)|处方[：:]|g（克）|克[）)]")
RE_ARTICLE = re.compile(r"[（(]\s*\d+\s*[）)]\s*[。．.]?$")
RE_PAGE_ONLY = re.compile(r"^[\s\d\.\-—－]+$")
RE_TOC_DOTS = re.compile(r"[…\.]{6,}|·{6,}")

CJK = re.compile(r"[\u4e00-\u9fff]")


def norm_key(text: str) -> str:
    """去重键：抹掉空白，避免同一段因排版空格被当成两段。"""
    return re.sub(r"\s+", "", text)


def load_units(path: Path) -> list[dict]:
    """读 corpus.jsonl，只保留正文段落与非空表格段落。

    返回带清洗标记的单位列表；清洗规则与 §7.9.2 的实测一致：
    去空、去纯页码、去目录引导点、去完全重复、去不足 6 字碎片。
    """
    rows: list[dict] = []
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line.strip():
            continue
        r = json.loads(line)
        text = (r.get("text") or "").strip()
        if not text:
            continue
        rows.append({"seq": r["seq"], "kind": r["kind"], "text": text})

    body_empty_dropped = 0
    seen: dict[str, int] = {}
    out: list[dict] = []
    for r in rows:
        text = r["text"]
        if r["kind"] == "p":
            body_empty_dropped += 1 if not text else 0
        key = norm_key(text)
        dup = key in seen
        seen.setdefault(key, r["seq"])
        flags = []
        if dup:
            flags.append("dup")
        if RE_PAGE_ONLY.match(text):
            flags.append("page")
        if RE_TOC_DOTS.search(text) and len(text) < 200:
            flags.append("toc")
        if len(key) < 6:
            flags.append("frag")
        r["flags"] = flags
        out.append(r)
    return out


def prelabel(text: str, improved: bool) -> str:
    """规则预标。improved=True 为本轮补的半角标记与引号直引两条规则。"""
    if RE_H1.match(text) or RE_H2.match(text) or RE_H3.match(text) or RE_H4.match(text):
        return "结构标题"
    if RE_TAG_FULL.match(text) or (improved and RE_TAG_HALF.match(text) and CJK.search(text)):
        return "分节标签"
    if RE_CASE.search(text) and len(text) <= 400:
        return "医案"
    if RE_ARTICLE.search(text) and len(text) <= 400:
        return "典籍原文"
    if improved and text.startswith("“") and text.endswith("”") and len(text) >= 12:
        return "典籍原文"
    if improved and text.startswith("[" ) and "原文" in text[:6]:
        return "典籍原文"
    return "未标注"


def build_tree(units: list[dict]) -> dict:
    """按出现顺序建章节树，统计篇名／条号可解析情况。

    这里刻意保留“页眉重复章名”的原样，不按文本去重：目的就是量出这条
    规则会带来多少重复建树，而不是把问题藏掉。
    """
    cur_ch = cur_sec = None
    ch_seen: list[str] = []
    sec_seen: list[str] = []
    with_ch = with_sec = 0
    art_total = art_with_no = 0
    for u in units:
        t = u["text"]
        if RE_H1.match(t) and len(t) <= 60:
            cur_ch, cur_sec = t, None
            ch_seen.append(t)
        elif RE_H2.match(t) and len(t) <= 60:
            cur_sec = t
            sec_seen.append(t)
        u["chapter"] = cur_ch
        u["section"] = cur_sec
        if cur_ch:
            with_ch += 1
        if cur_sec:
            with_sec += 1
        if u["label"] == "典籍原文":
            art_total += 1
            if RE_ARTICLE.search(t):
                art_with_no += 1
    return {
        "章标题出现次数": len(ch_seen),
        "章标题去重后": len(dict.fromkeys(ch_seen)),
        "节标题出现次数": len(sec_seen),
        "节标题去重后": len(dict.fromkeys(sec_seen)),
        "有章路径": with_ch,
        "有节路径": with_sec,
        "art_total": art_total,
        "art_with_no": art_with_no,
        "章名样本": list(dict.fromkeys(ch_seen))[:10],
    }


def cmd_sample(corpus: Path, outdir: Path) -> None:
    units = load_units(corpus)
    clean = [u for u in units if not u["flags"]]
    for u in units:
        u["label"] = prelabel(u["text"], improved=True)
    clean = [u for u in units if not u["flags"]]
    for u in clean:
        u["label_old"] = prelabel(u["text"], improved=False)

    total = len(units)
    stats = {
        "读入段数": total,
        "清洗后段数": len(clean),
        "重复段": sum(1 for u in units if "dup" in u["flags"]),
        "纯页码段": sum(1 for u in units if "page" in u["flags"]),
        "目录段": sum(1 for u in units if "toc" in u["flags"]),
        "碎片段": sum(1 for u in units if "frag" in u["flags"]),
        "总字数": sum(len(u["text"]) for u in clean),
    }
    for key in ("未标注", "结构标题", "分节标签", "医案", "典籍原文"):
        stats[f"预标·{key}"] = sum(1 for u in clean if u["label"] == key)
        stats[f"旧规则·{key}"] = sum(1 for u in clean if u["label_old"] == key)

    tree = build_tree(clean)

    # 出处字段：书名由导入书目确定，非抽取结果；篇名与条号按上文统计
    n = len(clean)
    out_stats = {
        "书名覆盖率": "100%（导入时由书目记录写入，不依赖抽取）",
        "篇名覆盖率": f"{tree['有章路径'] / n:.1%}（有章路径）／"
        f"{tree['有节路径'] / n:.1%}（有节路径）",
        "条号覆盖率（仅原文类）": (
            f"{tree['art_with_no']}/{tree['art_total']}"
            f" = {tree['art_with_no'] / tree['art_total']:.1%}"
            if tree["art_total"]
            else "原文类为 0，无法计算"
        ),
    }

    outdir.mkdir(parents=True, exist_ok=True)
    (outdir / "metrics.json").write_text(
        json.dumps({"清洗统计": stats, "章节树": tree, "出处字段": out_stats},
                   ensure_ascii=False, indent=2),
        encoding="utf-8", newline="\n",
    )

    # 分层系统抽样：按 seq 顺序等距抽 100 段，覆盖全书，不刻意挑已预标段
    k = max(1, n // 100)
    picked = clean[::k][:100]
    review = outdir / "sample100_review.csv"
    with review.open("w", encoding="utf-8-sig", newline="") as f:
        w = csv.writer(f)
        w.writerow(["no", "seq", "chapter", "label", "text", "human_nature",
                    "human_label_ok", "human_unit_ok", "note"])
        for i, u in enumerate(picked, 1):
            w.writerow([i, u["seq"], (u.get("chapter") or "")[:20], u["label"],
                        u["text"][:160], "", "", "", ""])

    print(json.dumps({"清洗统计": stats, "章节树": tree, "出处字段": out_stats},
                     ensure_ascii=False, indent=2))
    print(f"\n抽样 {len(picked)} 段 -> {review}")
    print("请填写 human_nature（原文／医案／论述／标题／标签／非正文）、"
          "human_label_ok（y/n/?）、human_unit_ok（y/n/merge）后执行 score 子命令")


def cmd_score(csv_path: Path) -> None:
    rows = list(csv.DictReader(csv_path.open(encoding="utf-8-sig")))
    labeled = [r for r in rows if r["label"] != "未标注"]
    ok = [r for r in labeled if r["human_label_ok"] == "y"]
    bad = [r for r in labeled if r["human_label_ok"] == "n"]
    unsure = [r for r in labeled if r["human_label_ok"] not in ("y", "n")]
    unit_ok = [r for r in rows if r["human_unit_ok"] == "y"]
    unit_bad = [r for r in rows if r["human_unit_ok"] == "n"]
    print(f"样本 {len(rows)} 段")
    print(f"  有预标 {len(labeled)} 段，覆盖率 {len(labeled) / len(rows):.1%}")
    print(f"  预标正确 {len(ok)}，错误 {len(bad)}，无法判定 {len(unsure)}"
          f"，准确率 {len(ok) / len(labeled):.1%}" if labeled else "  无预标段")
    print(f"  可作独立单元 {len(unit_ok)} 段（{len(unit_ok) / len(rows):.1%}），"
          f"不可 {len(unit_bad)} 段")
    miss = [r for r in rows if r["label"] == "未标注"]
    from collections import Counter
    print("  未标注段的人工性质分布：" + str(Counter(r["human_nature"] for r in miss)))
    print("  错判明细：" + ("无" if not bad else "、".join(f"#{r['no']}" for r in bad)))


def main() -> None:
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    if sys.argv[1] == "sample" and len(sys.argv) == 4:
        cmd_sample(Path(sys.argv[2]), Path(sys.argv[3]))
    elif sys.argv[1] == "score" and len(sys.argv) == 3:
        cmd_score(Path(sys.argv[2]))
    else:
        raise SystemExit(__doc__)


if __name__ == "__main__":
    main()
