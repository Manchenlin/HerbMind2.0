# 旧库整理稿 → 新后端底本（legacy_corpus）

`backend3_0` 只接受「底本 txt → 七项门禁 → 入库」，不接受直接 INSERT 结构化内容。
而旧库 `herbmind`（8 微服务那套）的 535 条整理稿是另一套 schema，无法直接迁移。

本目录把旧库整理稿重排成新后端能吃的底本，并生成受控词表。

## 产物

| 文件 | 说明 | 是否入库仓库 |
|---|---|---|
| `底本_bk_1.txt` | 伤寒论：46 方 + 医案，含真实条号 | ✅ |
| `底本_bk_2.txt` | 温病学：80 方 | ✅ |
| `底本_bk_3.txt` | 金匮要略：119 方 | ✅ |
| `vocab.csv` | 受控词表：245 方剂 + 272 味药 | ✅（同时覆盖到 `backend3_0/src/main/resources/vocab/vocab.csv`） |
| `*.csv`（formula / content_unit / …） | 旧库导出中间文件 | ❌ 体积大，按下面步骤重新导出 |

> 交付版 `backend3_0/src/main/resources/vocab/vocab.csv` 原本**只有表头**，注释写「首版词表以用户首次导入的底本抽取结果为准」。
> 没有词表 → 方名一个都识别不出来 → 什么都抽不到。本目录的 `vocab.csv` 填上了这个死循环。

## 重跑步骤

```bash
# 1) 从旧库导出中间 CSV（需 herbmind-v2-pg 容器、Neo4j 在跑）
bash export_legacy.sh

# 2) 生成底本 + 词表
python build_corpus.py

# 3) 把词表装进后端并重新打包
cp vocab.csv ../../../backend3_0/src/main/resources/vocab/vocab.csv
cd ../../../backend3_0 && mvn -DskipTests package

# 4) 清空并重新导入三本书（需后端已启动）
bash ../../../scripts/reimport-corpus.sh
```

## 底本格式约定（与 `backend3_0` 解析器对应）

| 写法 | 解析结果 |
|---|---|
| `第一章 xxx` / `第一节 xxx` / `一、xxx` | 由 `chapter/heading_rules.csv` 建章节树 |
| 行尾 `(35)` 或行首 `第3条` | 抽条号，`judgeCriteria` 用它判「判据完整」 |
| 行首 `组成：` | 组成块，并入上一单元；只从「典籍原文」单元抽药味 |
| `【提要】【讨论】…` | `nature/prefill_rules.csv` 判为「教学论述」 |

旧库两种条文印法分别处理：
- A 式（伤寒论）`经典条文：1.正文(1) 2.…(3)` → 输出 `正文(1)`
- B 式（温病学/金匮）`经典条文：[原文]《…第3条》 "…" [提要]…` → 输出 `第3条 正文` 或 `[原文]正文`

## 导入后的数据量（2026-12-03 实测）

3 书（+1 本测试小样）· 567 章节节点 · 2108 个内容单元 · 521 方剂 · 711 条组成 · 272 味药 · 241 医案 · 107 条判据完整
