#!/usr/bin/env bash
# ============================================================
# 从旧库 herbmind 导出转换所需的三张表 + Neo4j 方剂组成
#   输出到本目录（*.csv 已被 .gitignore 忽略，属中间产物）
#
# 前置：旧库容器 herbmind-v2-pg 在跑，Neo4j 在跑（可选，用于补全组成）
# 用法：bash export_legacy.sh
# ============================================================
set -u
export PATH="/c/Program Files/Docker/Docker/resources/bin:$PATH"
cd "$(dirname "$0")"

PG="docker exec herbmind-v2-pg psql -U postgres -d herbmind --csv -c"

echo "== 导 formula / formula_herb / content_unit / book_node / book =="
$PG "select id,name,syndrome_text,efficacy,source_text from formula" > formula.csv
$PG "select formula_id,herb_name,dose,seq from formula_herb order by formula_id,seq" > formula_herb.csv
$PG "select id,book_id,ref_type,ref_id,title,content from content_unit" > content_unit.csv
$PG "select id,book_id,parent_id,node_type,title,seq from book_node order by book_id,seq" > book_node.csv
$PG "select id,title,author,dynasty from book" > book.csv
wc -l *.csv

echo "== 导 Neo4j COMPOSED_OF（旧库 formula_herb 缺的组成靠它补）=="
curl -s -m 30 -u neo4j:herbmind123 -H "Content-Type: application/json" \
  -X POST http://localhost:7474/db/neo4j/tx/commit \
  -d '{"statements":[{"statement":"MATCH (f:Formula)-[r:COMPOSED_OF]->(h:Herb) RETURN f.name AS formula, h.name AS herb"}]}' \
  -o neo4j_comp.json

python - <<'PY'
import csv, json
d = json.load(open("neo4j_comp.json", encoding="utf-8"))
rows = [r["row"] for r in d["results"][0]["data"]]
with open("neo4j_comp.csv", "w", encoding="utf-8", newline="") as f:
    w = csv.writer(f)
    w.writerow(["formula", "herb"])
    w.writerows(rows)
print(f"Neo4j 关系 {len(rows)} 条，方名 {len({r[0] for r in rows})}，药名 {len({r[1] for r in rows})}")
PY

echo "== 完成，接着跑 python build_corpus.py =="
