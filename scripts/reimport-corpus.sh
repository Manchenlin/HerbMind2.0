#!/usr/bin/env bash
# ============================================================
# 清空并重新导入三本书（ETL 重跑后用）
#
# 前置：
#   - 后端 :8080 已启动（管理员 admin / admin123）
#   - 库里已有 3 条 book 记录（name = 伤寒论 / 温病学 / 金匮要略）
#   - database/etl/legacy_corpus/ 下已生成 底本_bk_*.txt
#
# 用法：bash scripts/reimport-corpus.sh [start|stop|status]
# ============================================================
set -u
export PATH="/c/Program Files/Docker/Docker/resources/bin:$PATH"

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
CORPUS="$ROOT/database/etl/legacy_corpus"
API="${API:-http://localhost:8080/api}"
PG_CONTAINER="${PG_CONTAINER:-herbmind-v2-pg}"
DB="${DB:-herbmind_v3}"
ADMIN="${ADMIN:-admin}"
ADMIN_PW="${ADMIN_PW:-admin123}"

AT=$(curl -s -m 15 -X POST "$API/admin/auth/login" -H "Content-Type: application/json" \
      -d "{\"account\":\"$ADMIN\",\"password\":\"$ADMIN_PW\"}" | sed -E 's/.*"token":"([^"]+)".*/\1/')
if [ -z "$AT" ] || [ "${AT:0:2}" != "ey" ]; then echo "❌ 管理员登录失败（后端起了吗？）"; exit 1; fi
echo "✔ 管理员已登录"

# 书名 → 底本文件
reimport_one() {
  local name="$1" file="$2"
  local bid
  bid=$(docker exec "$PG_CONTAINER" psql -U postgres -d "$DB" -tAc \
        "select id from book where name='$name' limit 1" 2>/dev/null | tr -d ' \r')
  if [ -z "$bid" ]; then echo "⚠ 库里没有《$name》，跳过"; return; fi
  if [ ! -f "$CORPUS/$file" ]; then echo "⚠ 缺少底本 $file，跳过"; return; fi

  echo "=== 《$name》清空 (book=$bid) ==="
  docker exec "$PG_CONTAINER" psql -U postgres -d "$DB" -q -c "
    DELETE FROM question_unit WHERE unit_id IN (SELECT id FROM content_unit WHERE book_id='$bid');
    DELETE FROM question WHERE id NOT IN (SELECT DISTINCT question_id FROM question_unit);
    DELETE FROM case_formula WHERE case_id IN (SELECT id FROM case_record WHERE unit_id IN (SELECT id FROM content_unit WHERE book_id='$bid'));
    DELETE FROM case_record WHERE unit_id IN (SELECT id FROM content_unit WHERE book_id='$bid');
    DELETE FROM mention WHERE unit_id IN (SELECT id FROM content_unit WHERE book_id='$bid');
    DELETE FROM norm_collision WHERE import_task_id IN (SELECT id FROM import_task WHERE book_id='$bid');
    DELETE FROM formula_herb WHERE formula_id IN (SELECT id FROM formula WHERE book_id='$bid');
    DELETE FROM formula WHERE book_id='$bid';
    DELETE FROM content_unit WHERE book_id='$bid';
    DELETE FROM chapter WHERE book_id='$bid';
    DELETE FROM import_task WHERE book_id='$bid';
    UPDATE book SET status='待导入' WHERE id='$bid';" >/dev/null 2>&1

  echo "=== 《$name》导入 $file ==="
  local R TID ST
  R=$(curl -s -m 300 -X POST "$API/admin/import-tasks" -H "Authorization: Bearer $AT" \
        -F "bookId=$bid" -F "file=@$CORPUS/$file")
  TID=$(echo "$R" | sed -E 's/.*"taskId":"([^"]+)".*/\1/')
  ST=$(echo "$R" | sed -E 's/.*"status":"([^"]+)".*/\1/')
  echo "  task=$TID status=$ST"

  if [ "$ST" = "失败" ]; then
    echo "  首次失败，重试…"
    curl -s -m 300 -X POST "$API/admin/import-tasks/$TID/retry" -H "Authorization: Bearer $AT" >/dev/null
  fi
  curl -s -m 20 -H "Authorization: Bearer $AT" "$API/admin/import-tasks/$TID/report" \
    | python -c "import json,sys
d=json.load(sys.stdin)['data']
print('  单元',d['totalUnits'],'入库',d['insertedUnits'],'性质%',d['naturePrefillRate'],'词表%',d['vocabMatchRate'])
print('  性质',d['natureCounts'])" 2>/dev/null || echo "  （报告解析失败）"
}

reimport_one "伤寒论"   "底本_bk_1.txt"
reimport_one "温病学"   "底本_bk_2.txt"
reimport_one "金匮要略" "底本_bk_3.txt"

echo "=== 汇总 ==="
docker exec "$PG_CONTAINER" psql -U postgres -d "$DB" -c "
select (select count(*) from book where status='已入库') 书,
       (select count(*) from chapter) 章节,
       (select count(*) from content_unit) 单元,
       (select count(*) from formula) 方剂,
       (select count(*) from formula_herb) 组成,
       (select count(*) from herb) 药味,
       (select count(*) from case_record) 医案;"
