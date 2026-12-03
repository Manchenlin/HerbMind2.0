# -*- coding: utf-8 -*-
"""
把旧库 herbmind 的整理稿（方剂单元 + 医案单元）重建为新后端可导入的「底本 txt」与「受控词表 csv」。

旧稿两种条文印法：
  A（伤寒论）：经典条文：1.太阳之为病…(1) 2.…(3)          → 输出「正文(1)」行尾括号条号
  B（温病学/金匮）：经典条文：[原文]《温病条辨·上焦篇·第3条》 "…" [提要]… [讨论]…
                                                   → 输出「第3条 正文」或不带条号的 [原文] 正文

新后端（backend3_0）的解析约定：
  第X章 / 第X节 / 一、    → chapter/heading_rules.csv 建树
  行首「组成：」          → 组成块，并入上一单元，只从「典籍原文」单元抽药味
  行尾 (35) / 行首 第3条  → 条号，judgeCriteria 用它判「判据完整」
  【提要】【讨论】…       → nature/prefill_rules.csv 判为教学论述
"""
import csv
import os
import re

BASE = os.path.dirname(os.path.abspath(__file__))
CN = "〇一二三四五六七八九十"


def cn_num(n: int) -> str:
    if n <= 9:
        return CN[n]
    if n == 10:
        return "十"
    if n < 20:
        return "十" + CN[n - 10]
    t, u = divmod(n, 10)
    return CN[t] + "十" + (CN[u] if u else "")


def load(name):
    with open(os.path.join(BASE, name), encoding="utf-8") as f:
        return list(csv.DictReader(f))


# ---------------- 药名清洗与词表 ----------------
BAD = re.compile(
    r"以水|加|减|见|方见|等分|各|一法|一方|上药|钱|两|分|枚|斤|升|服|煎|汤|散|丸|饮|"
    r"去皮|去心|去核|浸|炒|研|碎|后入|先下|熬|烧|磨|汁|咀|為|为|之|其|及|或|如|"
    r"共|取|煮|用|入|同|吞|忌|勿|太过|以蜜|内蜜"
)
PUNCT = re.compile(r"[。，,、；;：:！？“”‘’（）()\[\]【】《》〈〉…—·\d\s]")


def clean_herb(raw: str) -> str:
    s = re.sub(r"[（(\[【][^）)\]】]*[）)\]】]?", "", raw or "")
    return PUNCT.sub("", s).strip()


def ok_herb(s: str) -> bool:
    return 2 <= len(s) <= 4 and not BAD.search(s)


def herb_names():
    names = set()
    for r in load("formula_herb.csv"):
        c = clean_herb(r["herb_name"])
        if ok_herb(c):
            names.add(c)
    for r in load("neo4j_comp.csv"):
        c = clean_herb(r["herb"])
        if ok_herb(c):
            names.add(c)
    return names


def build_vocab(herbs):
    formulas = load("formula.csv")
    lines = ["类别,显示形态,归一形态,是否入词表"]
    for f in formulas:
        name = (f["name"] or "").strip()
        if name:
            lines.append(f"方剂,{name},{name},是")
    for h in sorted(herbs):
        lines.append(f"药味,{h},{h},是")
    out = os.path.join(BASE, "vocab.csv")
    with open(out, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(lines) + "\n")
    print(f"词表：{len(formulas)} 方剂 + {len(herbs)} 药味 → {out}")


def build_composition(herbs):
    """按方名聚合组成：旧库 formula_herb 优先，Neo4j 补缺。"""
    fid2name = {f["id"]: f["name"] for f in load("formula.csv")}
    comp = {}

    def push(fname, herb):
        if not fname or herb not in herbs:
            return
        lst = comp.setdefault(fname, [])
        if herb not in lst:
            lst.append(herb)

    for r in load("formula_herb.csv"):
        push(fid2name.get(r["formula_id"]), clean_herb(r["herb_name"]))
    for r in load("neo4j_comp.csv"):
        push(r["formula"], clean_herb(r["herb"]))
    return comp


# ---------------- 条文与论述 ----------------
NUM_CLAUSE = re.compile(r"(\d{1,4})\.\s*(.+?)\((\d{1,4})\)", re.S)
TAG_SPLIT = re.compile(r"\[(原文|方|药|提要|讨论|证治归纳|问题解答|注意事项)\]")
CITE = re.compile(r"《[^》]*》")
QUOTE = re.compile(r"[\"“”]")


def chunk(text: str, size: int = 500):
    text = re.sub(r"[ \t]+", " ", text).strip()
    return [text[i:i + size] for i in range(0, len(text), size) if len(text[i:i + size].strip()) >= 8]


def clauses_a(content: str):
    """A 式：1.正文(1) → [(条号, 正文)]"""
    i = content.find("经典条文")
    if i < 0:
        return []
    tail = content[i:][len("经典条文"):].lstrip("：:")
    j = tail.find("按语")
    if j > 0:
        tail = tail[:j]
    out = []
    for m in NUM_CLAUSE.finditer(tail):
        text = re.sub(r"\s+", "", m.group(2))
        if len(text) >= 4:
            out.append((m.group(3), text))
    return out


def clauses_b(content: str):
    """B 式：[原文]… → ([(条号|None, 正文)], [论述段])"""
    i = content.find("经典条文")
    if i < 0:
        return [], []
    body = content[i:][len("经典条文"):]
    parts = TAG_SPLIT.split(body)
    clauses, discs = [], []
    if parts[0].strip():
        discs += ["按语：" + x for x in chunk(parts[0])]
    idx = 1
    while idx < len(parts):
        tag = parts[idx]
        text = parts[idx + 1] if idx + 1 < len(parts) else ""
        if tag in ("原文", "方", "药"):
            head = text[:100]
            m = re.search(r"第\s*([0-9〇零一二三四五六七八九十百]+)\s*条", CITE.sub("", head))
            if not m:
                m = re.search(r"第\s*([0-9〇零一二三四五六七八九十百]+)\s*条", CITE.sub("", text))
            no = m.group(1) if m else None
            clean = QUOTE.sub("", CITE.sub("", text))
            clean = re.sub(r"[（(]\s*[）)]", "", clean)
            clean = re.sub(r"[（(]\s*[·・][^）)]*[）)]", "", clean)
            clean = clean.strip()
            for piece in chunk(clean):
                clauses.append((no, piece))
        else:
            for piece in chunk(text):
                discs.append(f"【{tag}】{piece}")
        idx += 2
    return clauses, discs


def discourse_a(content: str):
    k = content.find("按语：")
    if k < 0:
        return []
    body = content[k + 3:]
    parts = re.split(r"【(提要|讨论|证治归纳|问题解答|注意事项|按)】", body)
    segs = []
    if parts[0].strip():
        segs += ["按语：" + x for x in chunk(parts[0])]
    for i in range(1, len(parts) - 1, 2):
        segs += [f"【{parts[i]}】{x}" for x in chunk(parts[i + 1])]
    return segs


def composition_of(content: str):
    for line in content.splitlines():
        s = line.strip()
        if s.startswith("组成：") or s.startswith("组成:"):
            body = re.split(r"[：:]", s, 1)[-1]
            if "未找到" in body or "未载" in body:
                return []
            return [x.strip() for x in re.split(r"[、，,；;\s]+", body) if x.strip()]
    return []


# ---------------- 主流程 ----------------
def main():
    herbs = herb_names()
    build_vocab(herbs)
    comp_by_name = build_composition(herbs)

    books = load("book.csv")
    units = load("content_unit.csv")
    nodes = load("book_node.csv")
    formulas = {f["id"]: f["name"] for f in load("formula.csv")}

    chap = {}
    for n in nodes:
        if n["node_type"] == "chapter" and n["book_id"] not in chap:
            chap[n["book_id"]] = n["title"]

    stat = []
    for bk in books:
        bid = bk["id"]
        head = chap.get(bid) or f"{bk['title']}方证案例研究"
        fu = [u for u in units if u["book_id"] == bid and u["ref_type"] == "formula"]
        cu = [u for u in units if u["book_id"] == bid and u["ref_type"] == "case"]

        out = [bk["title"], "", head, ""]
        sec = 0

        for g in range(0, len(fu), 20):
            grp = fu[g:g + 20]
            sec += 1
            first = formulas.get(grp[0]["ref_id"], "方证")
            out += [f"第{cn_num(sec)}节 方证辑要·{first}", ""]
            for i, u in enumerate(grp, start=1):
                fname = formulas.get(u["ref_id"]) or (u["title"] or "").strip()
                if not fname:
                    continue
                content = u["content"] or ""
                ca = clauses_a(content)
                if ca:
                    clauses, discs = ca, discourse_a(content)
                else:
                    clauses, discs = clauses_b(content)
                if not clauses:
                    continue

                out.append(f"{cn_num(i)}、{fname}")
                comp = composition_of(content) or comp_by_name.get(fname) or []
                wrote = False
                for no, text in clauses:
                    out.append(f"{text}({no})" if no else f"[原文]{text}")
                    if not wrote and fname in text and comp:
                        out.append("组成：" + " ".join(comp))
                        wrote = True
                if not wrote and comp:
                    out.append("组成：" + " ".join(comp))
                out += discs[:6]
                out.append("")

        if cu:
            sec += 1
            out += [f"第{cn_num(sec)}节 医案选", ""]
            sub = 0
            for i, u in enumerate(cu, start=1):
                if (i - 1) % 20 == 0:
                    sub += 1
                    if sub > 1:
                        sec += 1
                        out += [f"第{cn_num(sec)}节 医案选（{sub}）", ""]
                # 旧库 content_unit.title 存的是书名，不能当标题用；
                # 取正文首行的「医案：XXX」做小节名，退化为方名或序号。
                lines0 = [x.strip() for x in (u["content"] or "").splitlines() if x.strip()]
                title = ""
                for x in lines0:
                    if x.startswith("医案："):
                        title = x[3:].strip()
                        break
                if not title or title == (u["title"] or ""):
                    title = f"医案{(i - 1) % 20 + 1}"
                out.append(f"{cn_num((i - 1) % 20 + 1)}、{title}")
                first = True
                for x in (u["content"] or "").splitlines():
                    x = x.strip()
                    if not x or x.startswith("医案："):
                        continue
                    x = re.sub(r"^案例[：:]\s*", "", x)
                    if first and not re.match(r"^(案|案例|病案|医案)\s*[〇零一二三四五六七八九十百0-9]+\s*[：:]", x):
                        x = f"案{cn_num((i - 1) % 20 + 1)}：" + x
                        first = False
                    else:
                        first = False
                    out.append(x[:500])
                out.append("")

        path = os.path.join(BASE, f"底本_{bid}.txt")
        with open(path, "w", encoding="utf-8", newline="\n") as f:
            f.write("\n".join(out))
        stat.append((bid, bk["title"], len(fu), len(cu), len(out),
                     sum(1 for x in out if x.startswith("组成："))))

    print("\n生成底本：")
    for bid, title, nf, nc, nlines, ncomp in stat:
        print(f"  {bid} {title}: 方 {nf} / 医案 {nc} / 行 {nlines} / 组成 {ncomp}")


if __name__ == "__main__":
    main()
