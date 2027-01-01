# 接口契约（生成物）

> **本文件由脚本生成，自动区不要手改。** 生成器：`project_plan/10_api_contract/gen_contract.py`；
> 重新生成：`python project_plan/10_api_contract/gen_contract.py`。
> 每个端点下的**手写区**（`HAND:BEGIN 方法 路径` 与 `HAND:END` 两条注释之间）会被原样保留，可以放心编辑。

<!-- SOURCE_HASH: f615dd7eb2a1f2cf -->

## 事实源与权威边界

| 内容 | 权威在哪 | 冲突时改哪边 |
|---|---|---|
| 有哪些端点、如何分组、端点职责 | `thinkForProject/docs/05` §10.3（本文件共投影 75 个方法） | 改 `docs/05`，然后重跑本脚本 |
| 每条需求由哪些端点覆盖 | `thinkForProject/track/02_需求到端点.csv` | 改边表 |
| 请求／响应字段、错误码细节 | **本文件的手写区** | 改本文件；`docs/05` 只定义 §10.4 的 3 个关键接口 |
| 端点必须满足的规则类约束 | 边表 `coverage=rule` 的行 | 改边表 |

本文件**不是**第二份端点表：自动区的内容全部来自上面两个文件，没有新增事实。
曾经存在的 `project_plan/09_API契约清单.md` 之所以作废，是因为它手写维护、与设计文档各自演进；
本文件用生成 + 手写分区来避免同一个问题。

## 全局约束（不属于单个端点）

| 编号 | 约束 | 说明 |
|---|---|---|
| FR-507 | 密钥只在服务端配置，无接口暴露 | 见 `docs/03` §5 |
| FR-607 | 无自动合并逻辑，代码审查项 | 见 `docs/03` §5 |
| FR-704 | 数据表不含患者信息字段，建模约束 | 见 `docs/03` §5 |
| FR-801 | 全部 /api/admin/** 前缀统一角色拦截 | 见 `docs/03` §5 |
| FR-809 | 药味三层识别是识别规则（精确/别名/剥离炮制前缀），无独立端点；由导入链保证（v1.8 补，D-100） | 见 `docs/03` §5 |
| FR-816 | 种子与在线确认写同一份 vocab_item，靠 source 列区分（v1.8 补） | 见 `docs/03` §5 |

全局约束由代码审查或横切测试保证，不挂在单个端点上。`FR-801`（`/api/admin/**` 统一角色拦截）
虽也是全局约束，但作用于整棵前缀树，验收用越权用例矩阵覆盖。

## 鉴权与会话（UC-15、UC-16）

### `POST /api/app/auth/login`

`grantType=password` 时以账号口令换令牌（首版唯一方式）；`grantType` 预留给后续登录提供方，不新增端点

- **覆盖需求**：`FR-701`

<!-- HAND:BEGIN POST /api/app/auth/login -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `grantType` | string | 否 | 省略按 `password`；其他值返 `1001`（首版只做账号口令） |
| `account` | string | 是 | 登录标识，落 `app_user.openid` |
| `password` | string | 是 | 明文只在传输层出现，服务端只存 bcrypt |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `token` | string | JWT（HS256），放在 `Authorization: Bearer <token>` |
| `tokenType` | string | 固定 `Bearer` |
| `expiresAt` | string | ISO-8601，默认 120 分钟后 |
| `user.userId` | string | `app_user.id` |
| `user.account` | string | 登录标识 |
| `user.role` | string | `学习者`／`管理员` |

失败：凭证错误 HTTP 401 + `code=2001`，账号不存在与口令错误提示相同；锁定 `code=3005`（HTTP 200）。
<!-- HAND:END -->

### `POST /api/app/auth/register`

学习者账号自注册：账号＋口令，成功即签发令牌（v0.43，D-092）

- **覆盖需求**：`FR-701`

<!-- HAND:BEGIN POST /api/app/auth/register -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `account` | string | 是 | 3～30 个字符，区分大小写；落 `app_user.openid`，全局唯一 |
| `password` | string | 是 | 6～64 位明文，只存 bcrypt |

#### 响应 `data`

与 `POST /api/app/auth/login` 完全一致：`{token, tokenType, expiresAt, user:{userId, account, role}}`，`role` 固定 `学习者`；注册成功即可直接使用 `token`，无需再登录。

失败：账号或口令长度不合规、账号已存在均返 HTTP 200 + `code=1001`（HTTP 状态与业务码的映射见统一约定）。
<!-- HAND:END -->

### `POST /api/app/auth/bind`

把小程序端身份并入已有 PC 账号：PC 端显示 6 位绑定码，小程序端提交绑定码

- **覆盖需求**：`FR-701`

<!-- HAND:BEGIN POST /api/app/auth/bind -->
#### 说明

本轮不实现（FR-701 只验 PC 账号口令登录）。原因：首版没有小程序 `openid` 登录，也没有绑定码存储，绑定码的生成与核销没有落点；端点保留在契约中，等小程序补充端落地时再补请求／响应字段。
<!-- HAND:END -->

### `GET /api/app/auth/me`

当前用户、角色、已绑定端

- **覆盖需求**：`FR-701`

<!-- HAND:BEGIN GET /api/app/auth/me -->
#### 请求

无参数；身份取自令牌。

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `userId` | string | `app_user.id` |
| `account` | string | 登录标识 |
| `role` | string | `学习者`／`管理员` |

"已绑定端"随 M-12 的绑定关系落地后再补，本版不返回占位值。未登录 401 + `2001`。
<!-- HAND:END -->

### `POST /api/admin/auth/login`

管理员账号密码登录

- **覆盖需求**：`FR-808`

<!-- HAND:BEGIN POST /api/admin/auth/login -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `account` | string | 是 | 管理员登录名（`app_user.openid`） |
| `password` | string | 是 | 明文只用于校验 bcrypt |

#### 响应 `data`

与 `POST /api/app/auth/login` 相同：`{token, tokenType, expiresAt, user:{userId, account, role}}`，其中 `role` 必为 `管理员`。

失败：口令错误 HTTP 401 + `2001`（不区分账号是否存在）；连续失败 5 次锁定，返 `3005`，锁定期间正确口令也拒绝。成功与失败都写 `audit_log`。
<!-- HAND:END -->

### `POST /api/admin/auth/logout`

令牌加入吊销清单

- **覆盖需求**：`FR-808`

<!-- HAND:BEGIN POST /api/admin/auth/logout -->
#### 请求

无参数；身份取自令牌。

#### 响应 `data`

无（`data` 为 `null`）。副作用：把令牌 `jti` 写入 `revoked_token`，同一令牌此后立即 401；并写一条"管理员登出"审计。
<!-- HAND:END -->

### `GET /api/admin/audit-logs`

审计查询（操作人、对象、动作、时间区间）

- **覆盖需求**：`FR-120`、`FR-806`、`FR-903`、`FR-815`

<!-- HAND:BEGIN GET /api/admin/audit-logs -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `actorId` | string | 否 | 操作人标识，精确匹配 |
| `action` | string | 否 | 动作，精确匹配；未知值返回空列表，不报错 |
| `targetType` | string | 否 | 对象类型，精确匹配 |
| `targetId` | string | 否 | 对象标识，精确匹配 |
| `from` | string | 否 | 起始时间，含端点；带时区的 ISO-8601，如 `2026-12-01T00:00:00+08:00`（URL 中 `+` 编码为 `%2B`） |
| `to` | string | 否 | 结束时间，含端点；格式同 `from` |
| `page` | int | 否 | 页码，默认 1，从 1 起 |
| `size` | int | 否 | 每页条数，默认 20，上限 100 |

#### 响应 `data`

`PageResult`：`{list, total, page, size}`，按 `createdAt` 倒序、同刻按 `logId` 倒序。

| 字段 | 类型 | 说明 |
|---|---|---|
| `logId` | string | 审计记录标识 |
| `actorId` | string\|null | 操作人；系统任务为空 |
| `actorAccount` | string\|null | 操作人登录名（左连接 `app_user.openid`，账号已删则为空） |
| `action` | string | 动作，如 `管理员登录`、`IMPORT_CREATE`、`GAP_STATUS_CHANGE` |
| `targetType` | string | 对象类型 |
| `targetId` | string\|null | 对象标识 |
| `resultSummary` | string\|null | 结果摘要，不含正文与密钥 |
| `detail` | object\|null | 结构化补充，返回 JSON 对象而非字符串 |
| `createdAt` | string | 记录时间，ISO-8601 带时区 |

错误：分页越界 `1002`；时间格式非法或 `from` 晚于 `to` 返 `1001`；学习者 `403`＋`2002`；匿名 `401`＋`2001`。
<!-- HAND:END -->

## 书目与申请（UC-01、UC-02）

### `POST /api/app/book-applications`

学习者提交书目申请：`multipart`，五字段（目录取消必填，v0.54）+ **必填** `file`（书籍原文，仅 `.docx`、≤20MB）；旧 JSON 提交保留一个版本周期（v0.47）

- **覆盖需求**：`FR-101`、`FR-106`、`FR-901`
- **约束 FR-902**：检测不可用时写待检态 + 定时补偿；状态字段承载

<!-- HAND:BEGIN POST /api/app/book-applications -->
#### 请求（`multipart/form-data`）

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `title` | string | 是 | 书名，≤200 |
| `author` | string | 是 | 作者，≤100 |
| `dynasty` | string | 否 | 朝代，≤50 |
| `edition` | string | 是 | 版本，≤200 |
| `catalog` | string | 否 | 目录。v0.54 起不再要求填写（原书目录随原文提交），传了仍原样保存（D-104） |
| `purpose` | string | 是 | 用途说明 |
| `file` | file | 是 | 书籍原文，仅 `.docx`（Word 2007 及以上），≤20MB |

旧 `application/json` 入口（不带 `file`）保留一个版本周期，字段同上。

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `applicationId` | string | 申请标识 |
| `title`／`author`／`dynasty`／`edition`／`catalog`／`purpose` | string | 原样回显 |
| `status` | string | `待审` |
| `rejectReason` | string\|null | 驳回理由 |
| `checkStatus` | string | `待检`／`通过`／`拦截` |
| `submittedAt`／`reviewedAt` | string\|null | 提交与审核时间 |
| `fileName`／`fileSize`／`fileSha256`／`fileUploadedAt` | — | 书籍原文四要素；历史申请为 `null` |

错误：`1001` 必填缺失、未选文件、非 `.docx`、超 20MB、容器或加密校验不过；`3003` 内容被拦截。
<!-- HAND:END -->

### `GET /api/app/book-applications/mine`

我的申请与状态（含底本文件名、大小与上传时间）

- **覆盖需求**：`FR-102`、`FR-106`

<!-- HAND:BEGIN GET /api/app/book-applications/mine -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
<!-- HAND:END -->

### `GET /api/app/book-applications/{id}/file`

申请人下载本人的书籍原文；仅本人（越权 `2002`），无文件 `3001`（v0.47）

- **覆盖需求**：`FR-102`

<!-- HAND:BEGIN GET /api/app/book-applications/{id}/file -->
#### 请求

无请求体。成功时**不走 JSON 外壳**，直接返回二进制流（`Content-Type` 为 docx、`Content-Disposition: attachment` 带 UTF-8 原名）。

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| —（二进制流） | file | 书籍原文正文 |

错误：`2002` 非本人申请；`3001` 申请不存在、未携带文件或文件已丢失；`2001` 未登录。
<!-- HAND:END -->

### `GET /api/admin/book-applications?status=&includePending=`

申请队列；`includePending` 默认 `false`，`true` 时连"待检"一起给出（v0.47）

- **覆盖需求**：`FR-802`

<!-- HAND:BEGIN GET /api/admin/book-applications?status=&includePending= -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `status` | string | 否 | `待审`／`通过`／`驳回`，省略为全部；非法值 `1001` |
| `includePending` | boolean | 否 | 默认 `false`（只给检测通过的记录，兼容口径）；`true` 时连 `checkStatus=待检` 一起返回 |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `list` | array | 申请项，字段同提交响应的 `data`，另含 `applicantId` |
<!-- HAND:END -->

### `GET /api/admin/book-applications/{id}/file`

管理员下载申请携带的书籍原文（v0.47）

- **覆盖需求**：`FR-802`

<!-- HAND:BEGIN GET /api/admin/book-applications/{id}/file -->
#### 请求

无请求体。成功时直接返回二进制流（docx + `Content-Disposition` 原名），与学习端下载同形。

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| —（二进制流） | file | 申请携带的书籍原文 |

错误：`3001` 申请不存在、未携带文件或文件已丢失；`2002` 非管理员。
<!-- HAND:END -->

### `POST /api/admin/book-applications/{id}/approve`

通过并生成书目；`importNow` 通过后立即导入，`manualConfirm` 人工核验（v0.47）

- **覆盖需求**：`FR-104`、`FR-105`、`FR-802`

<!-- HAND:BEGIN POST /api/admin/book-applications/{id}/approve -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `importNow` | boolean（query） | 否 | 默认 `false`；`true` 时通过后立即用申请原文发起导入 |
| `manualConfirm` | boolean（query） | 否 | 默认 `false`；`checkStatus=待检` 时必须 `true`，否则 `3005` |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `applicationId` | string | 申请标识 |
| `status` | string | `通过` |
| `bookId`／`bookStatus` | string | 新建书目与状态（`待导入`） |
| `importTaskId`／`importStatus` | string | 仅 `importNow=true` 且导入已受理时返回 |
| `importError` | string | 仅导入未能发起时返回；审核与建书仍生效 |

错误：`3001` 申请不存在；`3005` 不是待审、`importNow` 但无原文、`manualConfirm` 未勾选而待检；`1001` 缺书名/作者/版本/目录。审计：`书目申请通过`，勾选时另写 `CONTENT_SAFETY_MANUAL_CONFIRM`。
<!-- HAND:END -->

### `POST /api/admin/book-applications/{id}/reject`

驳回，`reason` 必填；`manualConfirm` 同通过（v0.47）

- **覆盖需求**：`FR-104`、`FR-802`

<!-- HAND:BEGIN POST /api/admin/book-applications/{id}/reject -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `reason` | string（body） | 是 | 驳回理由，空白返 `1001` |
| `manualConfirm` | boolean（query） | 否 | 口径同通过：待检时必须 `true` |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `applicationId`／`status`／`rejectReason` | string | `status` 为 `驳回` |

错误：`3001`；`3005` 不是待审、或待检未勾选；`1001` 理由为空。审计：`书目申请驳回`。
<!-- HAND:END -->

### `POST /api/admin/book-applications/{id}/import`

已通过申请的补做导入：`multipart`，`file` 可空——空＝用申请原文，带文件＝用自己的文件（v0.47）

- **覆盖需求**：`FR-111`

<!-- HAND:BEGIN POST /api/admin/book-applications/{id}/import -->
#### 请求（`multipart/form-data`）

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `file` | file | 否 | 不传＝用申请原文（`source=申请`）；传了＝用自己的文件（`source=手工上传`，`.docx`／`.txt`、≤50MB），申请原文不删不改 |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `applicationId`／`bookId`／`taskId` | string | 标识 |
| `status` | string | 任务初始状态 `排队` |
| `idempotent` | boolean | 命中幂等键时返回原任务 |
| `source` | string | `申请`／`手工上传` |
| `sameAsApplication` | boolean\|null | 与申请原文是否同一份；无申请原文或哈希时为 `null` |

错误：`3001` 申请不存在；`3005` 申请非通过、未建书、书已导入过或已有活动任务、哈希已绑别的书、未传文件而申请无原文；`1001` 上传文件不合规。
<!-- HAND:END -->

### `GET /api/admin/books?status=`

书目列表

- **覆盖需求**：`FR-104`、`FR-820`

<!-- HAND:BEGIN GET /api/admin/books?status= -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
<!-- HAND:END -->

### `DELETE /api/admin/books/{id}`

删除书目及其内容：章节、原文单元、方剂与组成、生成过的题目、导入任务，以及指向这些对象的收藏与笔记一并清掉；词表与审计保留；有未收尾任务返 `3005`（v0.51，`FR-820`）

- **覆盖需求**：`FR-820`

<!-- HAND:BEGIN DELETE /api/admin/books/{id} -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
<!-- HAND:END -->

## 导入与校对（UC-03、UC-04）

### `POST /api/admin/import-tasks`

`multipart`：底本文件 + `bookId`（v0.54 起可空；空则用 `title／author／dynasty／edition` 现场建一本 `待导入` 书目，响应带 `bookId` 与 `bookCreated`）；校验并落盘后立即返回 `status=排队`（v0.46，D-096）。`applicationId` 可选，填了只用于与申请原文对照，`source` 仍为手工上传（v0.47）

- **覆盖需求**：`FR-103`、`FR-111`、`FR-213`、`FR-112`、`FR-113`、`FR-114`、`FR-115`、`FR-116`、`FR-117`、`FR-122`、`FR-821`、`FR-803`、`FR-810`

<!-- HAND:BEGIN POST /api/admin/import-tasks -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `bookId` | string | 否 | 已存在的书目（`待导入`）。v0.54 起可空：空则用下面四项元数据现场建书（D-104） |
| `title` | string | 否 | 书名，`bookId` 为空时必填；≤200 |
| `author` | string | 否 | 作者，`bookId` 为空时必填；≤100 |
| `dynasty` | string | 否 | 朝代，可空；≤50 |
| `edition` | string | 否 | 版本，`bookId` 为空时必填；≤200 |
| `file` | file | 是 | `.docx` 或 `.md`；单文件 ≤50MB，整请求 ≤60MB |
| `applicationId` | string | 否 | 只用于与申请原文对照；填了 `source` 仍为 `手工上传`，仅回填关联 |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `taskId` | string | 任务号，进任务详情页轮询用 |
| `status` | string | 新建任务恒为 `排队`；命中幂等键时返回该任务的当前状态 |
| `idempotent` | boolean | `true` 表示同书同一份文件已提交过，未新建任务 |
| `source` | string | `申请`／`手工上传` |
| `sameAsApplication` | boolean\|null | 与申请原文是否同一份；未传 `applicationId` 时为 `null` |
| `bookId` | string | 本次导入的目标书目；现场建书时为新建的 `bookId` |
| `bookCreated` | boolean | `true` 表示这次按元数据新建了书目（v0.54，D-104） |
<!-- HAND:END -->

### `GET /api/admin/import-tasks?status=&bookId=&page=&size=`

任务列表，按创建时间倒序；`status`／`bookId` 可空不筛，`bookName` 左连 `book` 取（v0.49）

- **覆盖需求**：`FR-803`

<!-- HAND:BEGIN GET /api/admin/import-tasks?status=&bookId=&page=&size= -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `status` | string | 否 | `排队`／`解析中`／`切分中`／`标注中`／`质检中`／`已完成`／`失败`／`已取消`；空＝全部，其它值 `1001` |
| `bookId` | string | 否 | 只看某本书的任务 |
| `page` | int | 否 | 默认 1；小于 1 返 `1002` |
| `size` | int | 否 | 默认 20、上限 100；小于 1 或大于 100 返 `1002` |

#### 响应 `data`

分页外壳 `{list,total,page,size}`；排序 `createdAt DESC, taskId DESC`；页码越界返回空 `list` 与真实 `total`。

| 字段 | 类型 | 说明 |
|---|---|---|
| `taskId` | string | 任务号 |
| `bookId` | string | 书目 id |
| `bookName` | string\|null | 书名；书目已删为 `null` |
| `status` | string | 任务状态（八值之一） |
| `stage` | string\|null | 当前环节；失败时为失败环节 |
| `errorKind` | string\|null | 失败类别 |
| `source` | string | `申请`／`手工上传` |
| `applicationId` | string\|null | 来源申请 |
| `fileName` | string\|null | 原文件名 |
| `progressDone`／`progressTotal` | int | 进度计数；`progressTotal=0` 按不确定态渲染 |
| `attemptCount` | int | 重试次数 |
| `createdAt`／`startedAt`／`finishedAt` | string\|null | 带时区 ISO-8601 |
<!-- HAND:END -->

### `GET /api/admin/import-tasks/{id}`

状态、环节、进度计数、心跳、取消标记、重试次数、底本来源（`source`／`applicationId`／`fileName`／`fileSha256`）（v0.47）

- **覆盖需求**：`FR-803`

<!-- HAND:BEGIN GET /api/admin/import-tasks/{id} -->
#### 请求

无参数。

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `taskId` | string | 任务号 |
| `bookId` | string | 书目标识 |
| `status` | string | `排队／解析中／切分中／标注中／质检中／已完成／失败／已取消` |
| `stage` | string\|null | 最后环节 |
| `errorKind` | string\|null | `质检缺项／业务校验／系统错误／进程中断／超时／队列已满` |
| `source` | string | 底本来源：`申请`／`手工上传` |
| `applicationId` | string\|null | 关联申请；`source=申请` 时必有 |
| `fileName`／`fileSha256` | string\|null | 本次导入所用底本的原名与哈希 |
| `totalUnits` | int | 解析出的单元总数 |
| `dedupCount` | int | 去重数 |
| `fragmentCount` | int | 碎片清洗数 |
| `naturePrefillRate` | number\|null | 性质预填覆盖率，0～100 |
| `vocabMatchRate` | number\|null | 词表匹配率，0～100 |
| `collisionPendingCount` | int | 未确认的碰撞组数 |
| `progressDone` | int | 当前阶段已处理段数 |
| `progressTotal` | int | 当前阶段待处理段数；0 表示尚未开始或无法预估 |
| `heartbeatAt` | string\|null | 最近一次心跳（带时区） |
| `cancelRequested` | boolean | 是否已请求取消 |
| `attemptCount` | int | 已重试次数，首次执行为 0 |
| `createdAt`／`startedAt`／`finishedAt` | string\|null | 时间 |
<!-- HAND:END -->

### `POST /api/admin/import-tasks/{id}/cancel`

软取消：排队任务直接置"已取消"，执行中置取消标记（v0.46，D-096）

- **覆盖需求**：`FR-803`

<!-- HAND:BEGIN POST /api/admin/import-tasks/{id}/cancel -->
#### 请求

无请求体。

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `taskId` | string | 任务号 |
| `status` | string | `已取消`（排队任务立即取消）／`取消中`（执行中已置标记，待管道退出） |
<!-- HAND:END -->

### `POST /api/admin/import-tasks/{id}/retry`

整批重试（失败或已取消可用；先清理半成品，再异步重跑）

- **覆盖需求**：`FR-822`、`FR-803`

<!-- HAND:BEGIN POST /api/admin/import-tasks/{id}/retry -->
#### 请求

无请求体。仅 `失败` 与 `已取消` 可重试。

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `taskId` | string | 任务号（重试沿用同一任务行） |
| `status` | string | 恒为 `排队`，随后用 `GET /{id}` 轮询 |
<!-- HAND:END -->

### `GET /api/admin/import-tasks/{id}/report`

导入报告（FR-118 的各项计数与门禁结论），含底本来源与 `sameAsApplication`（v0.47）

- **覆盖需求**：`FR-112`、`FR-113`、`FR-114`、`FR-117`、`FR-118`、`FR-122`、`FR-821`、`FR-822`、`FR-810`、`FR-814`、`FR-815`

<!-- HAND:BEGIN GET /api/admin/import-tasks/{id}/report -->
#### 请求

无参数。

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `taskId` | string | 任务号 |
| `bookId` | string | 书目标识 |
| `status` | string | `排队／解析中／切分中／标注中／质检中／已完成／失败／已取消` |
| `stage` | string\|null | 失败时保留最后环节 |
| `errorKind` | string\|null | 失败定位：`质检缺项／业务校验／系统错误／进程中断／超时／队列已满` |
| `totalUnits` | int | 解析出的单元总数（含被挂起与未入库） |
| `dedupCount` | int | 去重数（FR-112） |
| `fragmentCount` | int | 碎片清洗数（FR-113） |
| `tableCount` | int | 真表格整表转单元的数量（FR-114、FR-118）；txt 底本恒为 0，伪表格不计 |
| `naturePrefillRate` | number\|null | 性质预填覆盖率，0～100 |
| `vocabMatchRate` | number\|null | 词表匹配率，0～100；低于 95 只标记不阻断 |
| `collisionGroups` | int | 碰撞组数（DR-12） |
| `collisionPendingCount` | int | 未确认的碰撞组数 |
| `suspendedUnits` | int | 因碰撞挂起、未入库的单元数（碰撞组数 × 2） |
| `insertedUnits` | int | 实际入库单元数 |
| `natureCounts` | object | 各性质取值的单元数，键为性质名 |
| `unmatchedFormulas` | string[] | 未命中词表的方名 |
| `structureWarning` | string\|null | 整本只建出「卷首」时的结构告警，不阻断 |
| `gates` | object | 七项门禁结论：`切分／结构／性质／实体／出处／碰撞／质检` |
<!-- HAND:END -->

### `GET /api/admin/import-tasks/{id}/review-items?type=&page=`

待校对项（性质未确认、实体未匹配、药味未匹配、碰撞挂起，v0.50 起四类）

- **覆盖需求**：`FR-116`、`FR-119`、`FR-804`、`FR-811`、`FR-817`

<!-- HAND:BEGIN GET /api/admin/import-tasks/{id}/review-items?type=&page= -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
<!-- HAND:END -->

### `POST /api/admin/import-tasks/{id}/collisions/{collisionId}/resolve`

碰撞处置：确认合并／保留两条／判为噪声，处置后挂起单元按载荷补写入库（v0.50，`FR-817`）

- **覆盖需求**：`FR-817`

<!-- HAND:BEGIN POST /api/admin/import-tasks/{id}/collisions/{collisionId}/resolve -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
<!-- HAND:END -->

### `POST /api/admin/import-tasks/{id}/sampling`

创建抽样复核任务：`ratio`（≥10%）、`minCount`（≥100）、按章分层（`FR-121`）

- **覆盖需求**：`FR-121`、`FR-804`

<!-- HAND:BEGIN POST /api/admin/import-tasks/{id}/sampling -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
<!-- HAND:END -->

### `GET /api/admin/import-tasks/{id}/sampling`

抽样结果：样本数、错误数、错误率、可导出（`FR-121`、`FR-804`）

- **覆盖需求**：`FR-121`、`FR-804`

<!-- HAND:BEGIN GET /api/admin/import-tasks/{id}/sampling -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
<!-- HAND:END -->

### `PATCH /api/admin/units/{id}`

修正单元（性质、所属章节、篇内序号），写修正留痕

- **覆盖需求**：`FR-115`、`FR-116`、`FR-119`、`FR-120`、`FR-804`

<!-- HAND:BEGIN PATCH /api/admin/units/{id} -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
<!-- HAND:END -->

### `GET /api/admin/vocab-items?kind=&status=&q=&page=&size=`

词表条目列表（含别名与停用），`q` 按名字搜（原字与归一值都比），随列表返回当前 `vocabRevision`（v0.55，`FR-812`）

- **覆盖需求**：`FR-812`

<!-- HAND:BEGIN GET /api/admin/vocab-items?kind=&status=&q=&page=&size= -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
<!-- HAND:END -->

### `POST /api/admin/vocab-items/confirm`

确认新实体：`{type,name,normName?,aliases[]}`，同一归一值唯一（`BR-W1`），重复返 3004

- **覆盖需求**：`FR-812`

<!-- HAND:BEGIN POST /api/admin/vocab-items/confirm -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
<!-- HAND:END -->

### `POST /api/admin/vocab-aliases`

登记别名：`{type,alias,canonical}`，只建立指向、不新增实体（`BR-W2`）

- **覆盖需求**：`FR-812`

<!-- HAND:BEGIN POST /api/admin/vocab-aliases -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
<!-- HAND:END -->

### `POST /api/admin/vocab-items/reject`

标为噪声：`{type,name,reason?}`，写停用，种子合并不复活（v0.50）

- **覆盖需求**：`FR-812`

<!-- HAND:BEGIN POST /api/admin/vocab-items/reject -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
<!-- HAND:END -->

### `GET /api/admin/vocab-pending?type=&page=&size=`

词表待处理清单：跨全库未入表的药味与方名、全库未确认的碰撞，另返三类 `counts`（v0.55，`FR-812`）

- **覆盖需求**：`FR-812`

<!-- HAND:BEGIN GET /api/admin/vocab-pending?type=&page=&size= -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `type` | string | 否 | `herb`／`formula`／`collision`，或中文「药味未匹配」「方名未确认／实体未匹配」「碰撞挂起」；省略即三类合并（药味→方名→碰撞） |
| `page` | int | 否 | 从 1 起，默认 1 |
| `size` | int | 否 | 1～100，默认 20 |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `list` | object[] | 待处理项，见下 |
| `total` | number | 与 `type` 过滤后的总条数一致 |
| `page` / `size` | number | 回显分页参数 |
| `counts` | object | `{herb,formula,collision}` 三类各自条数（页签角标用），与 `type` 无关 |

`list` 元素：

| 字段 | 类型 | 说明 |
|---|---|---|
| `type` | string | `herb`／`formula`／`collision` |
| `label` | string | 中文标签 |
| `name` | string \| null | 可拿去确认／登记别名／标为噪声的名字；碰撞为 `null` |
| `ref` | string | 展示串：药味带出现次数，碰撞是两个显示值 |
| `excerpt` | string | 出处示例（方名＋剂量）或原文摘录（以名字为中心截取） |
| `bookName` | string \| null | 出处书名 |
| `chapterName` | string \| null | 出处章名 |
| `clauseNo` | string \| null | 出处条号 |
| `reason` | string | 为什么进清单 |
| `targetId` | string | 药味 id／方剂 id／碰撞 id |
| `occurrences` | number | 药味＝被引用次数，方名＝出现在几本书，碰撞＝1 |
| `bookCount` | number | 涉及书目数 |
| `taskId` | string \| null | 碰撞挂着的那次导入任务（跳转用） |
| `bookId` | string \| null | 出处书目 id |

错误：`1001` 类型不认识；`1002` 分页越界。
<!-- HAND:END -->

### `GET /api/admin/vocab-revisions?action=&page=&size=`

词表变更流水：修订号、动作、对象、操作人、明细，按修订号倒序（v0.55，`FR-815`）

- **覆盖需求**：`FR-815`

<!-- HAND:BEGIN GET /api/admin/vocab-revisions?action=&page=&size= -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `action` | string | 否 | `确认新实体`／`登记别名`／`标为噪声`／`种子合并`；省略不筛 |
| `page` | int | 否 | 从 1 起，默认 1 |
| `size` | int | 否 | 1～100，默认 20 |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `list` | object[] | 变更流水，按 `revision` 倒序 |
| `total` | number | 符合条件的条数 |
| `page` / `size` | number | 回显分页参数 |
| `vocabRevision` | number | 当前修订号 |

`list` 元素：

| 字段 | 类型 | 说明 |
|---|---|---|
| `revision` | number | 修订号（即主键，单调递增、只增不改） |
| `action` | string | 动作 |
| `target` | string \| null | 形如 `herb:黄芪` |
| `actorId` | string \| null | 操作人 id，系统写入为 `system` |
| `actorAccount` | string \| null | 左连 `app_user.openid`，取不到为 `null` |
| `detail` | object \| null | 该次变更的明细（数量、名称、原因等） |
| `createdAt` | string | 带时区的 ISO-8601 |

错误：`1002` 分页越界。页码越界返空 `list` 与真实 `total`。
<!-- HAND:END -->

### `POST /api/admin/questions/import`

题目导入：`multipart`（`file` 为 md + `bookId` + 可重复的 `types`），同步解析、逐题校验后**直接入库**；不建 `question_unit`，书目写在 `question.book_id`；坏题跳过逐条给原因、重复按内容指纹跳过、缺题型显式回报（v0.58，`FR-824`）

- **覆盖需求**：`FR-824`

<!-- HAND:BEGIN POST /api/admin/questions/import -->
#### 请求

`multipart/form-data`：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `file` | 文件 | 是 | md 题目文件，UTF-8（含 BOM 自动剥除）；结构为 `# 选择题／# 组成匹配／# 类方比较` 分节，节内 `## 第 N 题`，题内 `- 题干:`／`- 选项A:…`／`- 答案:`；末尾可带 `# 本次未产出的题型` |
| `bookId` | string | 是 | 题目所属书目，只接受 `status='已入库'`；未入库返 3005，不存在返 3001 |
| `types` | string（可重复） | 否 | 要导入的题型，取值 `选择题`／`组成匹配`／`类方比较`；省略＝三种全导，非法值返 1001 |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `bookId` | string | 实际入库书目 |
| `bookTitle` | string | 书目名（回显用） |
| `requestedTypes` | string[] | 本次实际处理的题型（去重后） |
| `byType` | object | 题型 → 本次新增题目数 |
| `success` | int | 入库题数 |
| `skipped` | int | 按内容指纹判定为重复而跳过的题数 |
| `failed` | array | `{type,index,reason}`：题干空、选项 2～8 之外、选项重复、答案不在选项里，逐条给原因，不入库 |
| `missingTypes` | array | `{type,reason}`：所选题型在文件里没有题目；原因优先取文件末尾声明，未写则为「文件中未出现该题型的题目」 |
<!-- HAND:END -->

### `GET /api/admin/questions?bookId=&type=&status=&q=&page=&size=`

题目管理列表：按书目、题型、状态（`有效`／`已下架`）与题干关键词筛，按创建时间倒序；书目取 `COALESCE(question.book_id, 依据单元所属书)`，生成题也能按书名查到；每行带作答数与「是否有依据单元」（v0.59，`FR-825`）

- **覆盖需求**：`FR-825`

<!-- HAND:BEGIN GET /api/admin/questions?bookId=&type=&status=&q=&page=&size= -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `bookId` | string | 否 | 按书目筛；生成题按依据单元所属书参与筛选 |
| `type` | string | 否 | `选择题`／`组成匹配`／`类方比较`，非法值 `1001` |
| `status` | string | 否 | `有效`／`已下架`，省略＝全部 |
| `q` | string | 否 | 题干关键词，子串匹配 |
| `page` | int | 否 | 从 1 开始，默认 1 |
| `size` | int | 否 | 默认 20，上限 100 |

#### 响应 `data`

`{list,total,page,size}`，元素：

| 字段 | 类型 | 说明 |
|---|---|---|
| `questionId` | string | 题目标识 |
| `type` | string | 三种题型之一 |
| `stem` | string | 题干 |
| `options` | array | `[{id,text}]`，2～8 项 |
| `answerKey` | string | 正确选项 id |
| `bookId`／`bookName` | string\|null | 书目：导入题取 `question.book_id`，生成题回退到依据单元所属书 |
| `origin` | string | `生成`（有依据单元）／`题库`（导入或后台新增） |
| `attemptCount` | int | 作答条数；>0 时改题与物理删除都会被拒 |
| `status` | string | `有效`／`已下架` |
| `editable` | boolean | 后端算好的"能不能改"：`origin=题库 且 attemptCount=0` |
| `createdAt` | string | 带时区的 ISO-8601 |

错误：`1001` 题型或状态取值非法；`1002` 分页越界。页码越界返空 `list` 与真实 `total`。
<!-- HAND:END -->

### `POST /api/admin/questions`

后台新增题库题：题型、书目、题干、2～8 个选项、答案；校验与题目导入同一套（`QuestionPayload`），书目必须 `已入库`；`sha256(import-v1|题型|书目|题干|选项|答案)` 命重返 3004（v0.59，`FR-825`）

- **覆盖需求**：`FR-825`

<!-- HAND:BEGIN POST /api/admin/questions -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `type` | string | 是 | `选择题`／`组成匹配`／`类方比较`，非法值 `1001` |
| `bookId` | string | 是 | 只接受 `status='已入库'` 的书；不存在 `3001`，未入库 `3005` |
| `stem` | string | 是 | 题干非空 |
| `options` | array | 是 | `[{id,text}]`，2～8 个、选项内容不重复，标号自动转大写 |
| `answerKey` | string | 是 | 必须是已给选项的 id |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `questionId` | string | 新题标识；其余字段回列表取 |

错误：`1001` 题型非法／书目为空／题干空／选项数量或答案不合规（原因逐条可读，如「选项至少 2 个」）；`3001` 书目不存在；`3005` 书目未入库；`3004` 与已有题内容指纹相同。
<!-- HAND:END -->

### `PATCH /api/admin/questions/{id}`

改题：只有**无依据单元且无作答记录**的题可改，改后重算指纹；有 `question_unit`（生成题，题面由正文装配）返 3005、有作答记录返 3005、与别的题撞指纹返 3004（v0.59，`FR-825`）

- **覆盖需求**：`FR-825`

<!-- HAND:BEGIN PATCH /api/admin/questions/{id} -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `type` | string | 否 | 不给则用原值 |
| `bookId` | string | 否 | 不给则用原值（原值为空时必给，否则 `1001`） |
| `stem` | string | 是 | 改题必须整份给出题干与选项、答案（不做局部字段合并） |
| `options` | array | 是 | `[{id,text}]`，2～8 个 |
| `answerKey` | string | 是 | 必须是已给选项的 id |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `questionId` | string | 题目标识 |
| `fingerprint` | string | 改后重算的内容指纹（与列表的 `editable` 无直接关系，仅供排查重复） |

错误：`3001` 题目不存在；`3005` 该题有依据单元（生成题）或已有作答记录，不允许改题面；`1001` 入参不合规；`3004` 改完与别的题重复。
<!-- HAND:END -->

### `POST /api/admin/questions/{id}/invalidate`

下架：写 `question.invalidated_at`，此后不出题、不进复习到期与错题本，判分返 3005；历史作答保留（v0.59，`FR-825`）

- **覆盖需求**：`FR-825`

<!-- HAND:BEGIN POST /api/admin/questions/{id}/invalidate -->
#### 请求

无请求体。

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `questionId` | string | 题目标识 |
| `status` | string | 固定 `已下架` |

副作用：此后该题不出题、不进复习到期与错题本；已存在的复习条目保留但不再计入到期数；判分返 `3005`。错误：`3001` 题目不存在。
<!-- HAND:END -->

### `POST /api/admin/questions/{id}/restore`

恢复上架：清 `invalidated_at`，语义与下架相反（v0.59，`FR-825`）

- **覆盖需求**：`FR-825`

<!-- HAND:BEGIN POST /api/admin/questions/{id}/restore -->
#### 请求

无请求体。

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `questionId` | string | 题目标识 |
| `status` | string | 固定 `有效` |

错误：`3001` 题目不存在。
<!-- HAND:END -->

### `DELETE /api/admin/questions/{id}`

删除题目，两级：无作答 → 物理删（先清 `review_item(object_type='question')` 再删 `question_unit` 与 `question`），回 `action='已删除'`；有作答 → 自动改为下架，回 `action='已下架'` 与 `reason`（`attempt` 外键是 `ON DELETE RESTRICT`，历史不能抹）（v0.59，`FR-825`）

- **覆盖需求**：`FR-825`

<!-- HAND:BEGIN DELETE /api/admin/questions/{id} -->
#### 请求

无请求体。

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `questionId` | string | 题目标识 |
| `action` | string | `已删除`（无作答，物理删）／`已下架`（有作答，自动降级） |
| `reason` | string\|null | `已下架` 时给"该题已有 N 条作答记录，已改为下架（历史记录保留）"；`已删除` 时为 `null` |

错误：`3001` 题目不存在。前端按 `action` 区分提示，不要把降级说成"删除成功"。
<!-- HAND:END -->

## 阅读（UC-05）

### `GET /api/app/books`

已入库书目

- **覆盖需求**：`FR-202`

<!-- HAND:BEGIN GET /api/app/books -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
<!-- HAND:END -->

### `GET /api/app/books/{id}/chapters`

章节树（多层）

- **覆盖需求**：`FR-115`、`FR-202`、`FR-210`

<!-- HAND:BEGIN GET /api/app/books/{id}/chapters -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
<!-- HAND:END -->

### `GET /api/app/chapters/{id}/units?page=&size=`

单元分页（默认 40）

- **覆盖需求**：`FR-201`

<!-- HAND:BEGIN GET /api/app/chapters/{id}/units?page=&size= -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
<!-- HAND:END -->

### `GET /api/app/books/{bookId}/chapters/{chapterId}/units`

按章全文：本章与全部下级章，先序不分页（v0.52）

- **覆盖需求**：`FR-210`

<!-- HAND:BEGIN GET /api/app/books/{bookId}/chapters/{chapterId}/units -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
<!-- HAND:END -->

### `GET /api/app/units/{id}`

单元详情（含出处块）

- **覆盖需求**：`FR-117`、`FR-204`、`FR-209`、`FR-412`
- **约束 FR-206**：显示值直出不做转换；用逐字比对用例验证

<!-- HAND:BEGIN GET /api/app/units/{id} -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
<!-- HAND:END -->

### `GET /api/app/progress`

读回／记录最后阅读位置（归 M-12，唯一写者是 `reading_progress`）

- **覆盖需求**：`FR-203`、`FR-211`、`FR-702`

<!-- HAND:BEGIN GET /api/app/progress -->
#### 请求

无参数（令牌即用户）。

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `bookId` | string | 最后阅读的书 `book.id` |
| `chapterId` | string | 最后阅读的章 `chapter.id` |
| `unitId` | string | 最后阅读的单元 `content_unit.id` |
| `updatedAt` | string | ISO-8601 上次写入时刻 |

从未阅读过返回 `data=null`（不是 `3001`：还没读是正常状态）；所属书已不在 `已入库` 或单元已删同样为 `null`。与 `PUT` 同一资源同一路径。
<!-- HAND:END -->

### `PUT /api/app/progress`

读回／记录最后阅读位置（归 M-12，唯一写者是 `reading_progress`）

- **覆盖需求**：`FR-203`、`FR-211`、`FR-702`

<!-- HAND:BEGIN PUT /api/app/progress -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `bookId` | string | 是 | 目标书 `book.id` |
| `chapterId` | string | 是 | 目标章 `chapter.id`，必须属于该书 |
| `unitId` | string | 是 | 最后阅读单元 `content_unit.id`，必须属于该书该章 |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `bookId` | string | 回显 |
| `chapterId` | string | 回显 |
| `unitId` | string | 回显 |
| `updatedAt` | string | ISO-8601 写入时刻 |

每用户一行，重复提交覆盖；单元不存在 `3001`，书／章不匹配 `1001`，书未入库 `3005`，缺参 `1001`。
<!-- HAND:END -->

### `GET /api/app/progress/books`

各书上次位置，按最近更新排序（v0.53，FR-211）

- **覆盖需求**：`FR-211`

<!-- HAND:BEGIN GET /api/app/progress/books -->
#### 请求

无参数、无请求体；用户取自令牌主体。

#### 响应 `data`

`data` 为数组，按 `updatedAt` 倒序；无记录为空数组（不是 `null`），只含 `book.status='已入库'` 的书。

| 字段 | 类型 | 说明 |
|---|---|---|
| `bookId` | string | 书目标识，同时用于拼阅读页路径 |
| `bookName` | string | 书名，续读条标题直接可用 |
| `chapterId` | string | 上次停留的章，作为阅读页 `chapterId` 参数 |
| `chapterName` | string | 章名（如"卷首"），续读条小字 |
| `clauseNo` | string\|null | 上次停留段的条号，可拼"第 N 条"；无条号为 `null` |
| `unitId` | string | 上次停留的段，作为阅读页 `unitId` 参数 |
| `updatedAt` | string | 最后阅读时间（ISO-8601） |

错误：未登录 `401` + `2001`；不返 `3001`（"还没读"是正常状态）。首条即"最近读的那一本"，主页与书库首屏共用这一条。
<!-- HAND:END -->

## 检索（UC-06～UC-09、UC-17）

### `GET /api/app/search?q=&scope=&bookId=`

三类对象统一检索

- **覆盖需求**：`FR-209`、`FR-304`、`FR-308`、`FR-310`
- **约束 FR-307**：匹配用归一值、展示用原字；实现约束见 05 §11.3

<!-- HAND:BEGIN GET /api/app/search?q=&scope=&bookId= -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `q` | string | 是 | 检索词，按 M-06 归一后匹配；空白或归一后为空返 `1001` |
| `scope` | string | 否 | `all／units／formulas／cases`，默认 `all`；非法值返 `1001` |
| `bookId` | string | 否 | 限定单本已入库书；书不存在 `3001`、未入库 `3005` |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `query` | string | 原样检索词（展示用，不含归一值） |
| `scope` | string | 本次生效的 scope |
| `groups.units[]` | array | `{unitId, displayText, sourceNature, source}`；`其他（非正文）` 与性质未确认的单元不出现 |
| `groups.formulas[]` | array | `{formulaId, name, source}`；方名或别名归一值等值命中 |
| `groups.cases[]` | array | `{caseId, unitId, displayText, source}`；只列性质为 `医案` 的单元 |
| `truncated` | object | `{units, formulas, cases}` 布尔；每类上限 20 条，超出为 `true` |
| `source` | object | `{bookTitle, chapterTitle, clauseNo, quotedFrom}`；缺书名／篇名／片段的单条不返回 |
<!-- HAND:END -->

### `GET /api/app/formulas?name=`

按方名查（同名列多书时返回分组）

- **覆盖需求**：`FR-301`、`FR-304`
- **约束 FR-307**：匹配用归一值、展示用原字；实现约束见 05 §11.3

<!-- HAND:BEGIN GET /api/app/formulas?name= -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `name` | string | 是 | 方名，可与 `herb` 二选一；两者同缺或同给返 `1001` |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `query` | string | 原样方名 |
| `groups[]` | array | `{bookId, bookTitle, items:[{formulaId, name, source}]}`；同名列多书分组、不合并 |
| `truncated` | boolean | 命中超过 50 条时为 `true` |
<!-- HAND:END -->

### `GET /api/app/formulas?herb=`

按药味反查

- **覆盖需求**：`FR-304`、`FR-305`

<!-- HAND:BEGIN GET /api/app/formulas?herb= -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `herb` | string | 是 | 药味标准名或异名；可与 `name` 二选一 |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `query` | string | 原样药味 |
| `herb` | object | `{herbId, name}`；词表未命中时为 `null` |
| `groups[]` | array | `{bookId, bookTitle, items:[{formulaId, name, source}]}` |
| `truncated` | boolean | 命中超过 50 条时为 `true` |
<!-- HAND:END -->

### `GET /api/app/formulas/{id}`

方剂详情（组成 + 出处条文）

- **覆盖需求**：`FR-205`、`FR-302`、`FR-303`、`FR-304`

<!-- HAND:BEGIN GET /api/app/formulas/{id} -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `id` | path string | 是 | 方剂标识；不存在 `3001`、未入库 `3005` |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `formulaId`／`name`／`bookId`／`bookTitle` | string | 本方与所属书目 |
| `composition[]` | array | `{herbId, name, dosageText}`；按 `seq`，用量只给原文表述 |
| `citations[]` | array | `{unitId, displayText, source}`；只取 `is_primary` 且为 `典籍原文` 的记载 |
| `otherBooks[]` | array | `{formulaId, name, bookId, bookTitle, composition, citations}`；他书并列，不合并、不取标准组成 |
<!-- HAND:END -->

### `POST /api/app/formulas/compare`

类方比较，`ids` 2～4 个

- **覆盖需求**：`FR-303`、`FR-306`

<!-- HAND:BEGIN POST /api/app/formulas/compare -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `ids` | string[] | 是 | 2～4 个方剂标识且不得重复；否则 `1001`；任一方不存在 `3001`、未入库 `3005` |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `formulas[]` | array | `{formulaId, name, bookId, bookTitle, source}`；按请求顺序 |
| `rows[]` | array | `{herbId, name, shared, cells:[{formulaId, present, dosageText}]}`；行序按首个方剂的组成顺序 |
| `shared` | boolean | 所有选中方剂都含该味药时为 `true`（共同项），否则为差异项 |
<!-- HAND:END -->

### `GET /api/app/cases/{id}`

医案详情（所用方 + 原文）

- **覆盖需求**：`FR-304`、`FR-309`

<!-- HAND:BEGIN GET /api/app/cases/{id} -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `id` | path string | 是 | 医案标识；不存在 `3001`、所属书未入库 `3005` |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `caseId`／`unitId` | string | 医案与承载正文的单元 |
| `displayText` | string | 原样正文（BR-03） |
| `sourceNature` | string | 应为 `医案` |
| `source` | object | 出处块 `{bookTitle, chapterTitle, clauseNo, quotedFrom}` |
| `formulas[]` | array | `{formulaId, name, citations}`；只给所用方与相关条文，无结论／建议字段（FR-309） |
<!-- HAND:END -->

### `GET /api/app/cases?formulaId=`

某方的相关医案

- **覆盖需求**：`FR-304`、`FR-308`

<!-- HAND:BEGIN GET /api/app/cases?formulaId= -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `formulaId` | string | 是 | 缺失返 `1001`；方不存在 `3001`、未入库 `3005` |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `formula` | object | `{formulaId, name}` |
| `cases[]` | array | `{caseId, unitId, displayText, sourceNature, source, formulas:[{formulaId, name}]}` |
| `truncated` | boolean | 命中超过 50 条时为 `true` |
<!-- HAND:END -->

## 练习与复习（UC-10、UC-11）

### `POST /api/app/exercises`

出题：范围 + 题型 + 数量（≤20）

- **覆盖需求**：`FR-209`、`FR-401`、`FR-402`、`FR-826`
- **约束 FR-403**：题目由结构化规则生成，同范围可复现
- **约束 FR-404**：唯一正解判定在生成阶段
- **约束 FR-406**：判据不全的实体不进题池

<!-- HAND:BEGIN POST /api/app/exercises -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `type` | string | 是 | `选择题／组成匹配／类方比较`，须在 `question_type` 中启用；缺失或停用返 `1001` |
| `bookId` | string | 否 | 范围：书；书不存在 `3001`、未入库 `3005` |
| `chapterId` | string | 否 | 范围：章（含子章）；与 `formulaId` 互斥，同给返 `1001` |
| `formulaId` | string | 否 | 范围：方；方不存在 `3001`、未入库 `3005` |
| `size` | integer | 否 | 题量，默认 10，取值 1～20；越界返 `1001` |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `type` | string | 本次题型 |
| `count` | integer | 实际生成或复用的题数 |
| `questions[]` | array | `{questionId, type, stem, options:[{id, text}]}`；**不含 `answerKey`** |
| `questions[].options` | array | 2～4 个选项，`id` 为 `A～D`；正确项位置由指纹决定 |
<!-- HAND:END -->

### `POST /api/app/exercises/{id}/answer`

作答，返回正误、正解、依据原文、复习条目变化

- **覆盖需求**：`FR-209`、`FR-405`、`FR-407`、`FR-409`

<!-- HAND:BEGIN POST /api/app/exercises/{id}/answer -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `optionId` | string | 是 | 该题 `options` 中的选项 id；缺失或不在此题返 `1001` |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `questionId` | string | 题目标识；不存在返 `3001` |
| `correct` | boolean | 选项 id 是否等于 `answer_key`，无部分分 |
| `selectedOptionId` | string | 用户所选选项 id |
| `correctOptionId` | string | 正解选项 id |
| `correctText` | string | 正解文本 |
| `evidence[]` | array | `{unitId, displayText, source}`；出处块 `{bookTitle, chapterTitle, clauseNo, quotedFrom}` |
| `review` | object/null | `null` 表示本次没有产生或推进复习条目；否则 `{objectType, objectId, intervalIndex, intervalDays, dueAt}` |
<!-- HAND:END -->

### `GET /api/app/reviews/due?limit=`

今日到期条目（返回题目，不带答案）

- **覆盖需求**：`FR-409`

<!-- HAND:BEGIN GET /api/app/reviews/due?limit= -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `limit` | integer | 否 | 默认 20，取值 1～50；越界返 `1001` |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `list[]` | array | `{reviewItemId, objectType, objectId, intervalIndex, intervalDays, dueAt, source, question}`；按 `dueAt` 升序，取 `dueAt ≤ 现在` |
| `list[].question` | object/null | `{questionId, type, stem, options:[{id, text}]}`；**不带 `answerKey`**；无有效题目时为 `null` |
| `count` | integer | 本次返回条数；到期为空时 `list` 为空数组、`code=0`，不返 `3002` |
<!-- HAND:END -->

### `GET /api/app/reviews/summary`

今日待复习数量、连续学习天数

- **覆盖需求**：`FR-410`

<!-- HAND:BEGIN GET /api/app/reviews/summary -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| — | — | — | 无请求参数，用户取自令牌主体 |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `dueCount` | integer | `dueAt ≤ 现在` 的复习条目数 |
| `streakDays` | integer | 东八区有作答的日期，从今天（今天无作答则从昨天）向前连续计数 |
<!-- HAND:END -->

## 提问与缺口（UC-12、UC-13）

### `POST /api/app/ask`

提问，返回回答或拒答（`status` 三值）

- **覆盖需求**：`FR-501`、`FR-502`、`FR-503`、`FR-601`
- **约束 FR-504**：缺出处不得输出，响应组装校验
- **约束 FR-506**：输出过滤与提示词约束

<!-- HAND:BEGIN POST /api/app/ask -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `question` | string | 是 | 问题原文；归一后不能为空，否则 `1001` |
| `anchor` | object | 否 | 上下文锚 `{unitId?, bookId?}`；单元不存在 `3001`、书未入库 `3005`、两者不一致 `1001` |
| `anchor.unitId` | string | 否 | 当前阅读／检索的单元标识，作为首条依据 |
| `anchor.bookId` | string | 否 | 限定检索书目 |
| `clientRequestId` | string | 否 | 幂等键，≤64 字符；省略时服务端生成，用于缺口 10 分钟去重 |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `status` | string | `answered`／`degraded`／`refused`，三值互斥（表 5-1） |
| `answer` | object\|null | `answered` 时 `{segments:[{text,citations:[{unitId,bookTitle,chapterTitle,clauseNo}]}]}`；其余为 `null` |
| `sources` | array | `[{unitId,displayText,source}]`；`refused` 为空数组，其余至少 1 条；`source` 同阅读／检索的出处块 |
| `notice` | string\|null | `degraded`：`仅提供原文与出处`（R3）或 `本次未提供解释`（R5）；`refused`：含"换用更具体的篇名或方名"的提示；`answered` 为 `null` |
| `gapId` | string\|null | R1／R2／R4 拒答的缺口号；R7 全部剔除时与 `answered`／`degraded` 均为 `null` |
<!-- HAND:END -->

### `POST /api/app/gaps`

用户手动上报缺口，入队前经内容安全检测

- **覆盖需求**：`FR-602`、`FR-901`
- **约束 FR-902**：检测不可用时写待检态 + 定时补偿；状态字段承载

<!-- HAND:BEGIN POST /api/app/gaps -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `questionText` | string | 是 | 问题原文；空白 `1001` |
| `bookId` | string | 否 | 涉及书目；不存在 `3001` |
| `clientRequestId` | string | 否 | 幂等键，≤64 字符；10 分钟内相同返回原缺口行 |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `gapId` | string | 缺口标识 |
| `status` | string | 固定 `待处理`，待 `PATCH /api/admin/gaps/{id}` 推进 |
| `checkStatus` | string | `待检`／`通过`；当前检测未接入，一律 `待检`，管理员队列不可见（FR-902） |
| `queuedAt` | string | 入队时间（ISO 8601） |
<!-- HAND:END -->

## 治理（UC-14）

### `GET /api/admin/gaps?status=&overdue=`

缺口队列，`overdue=true` 筛超 7 天

- **覆盖需求**：`FR-503`、`FR-601`、`FR-603`、`FR-805`

<!-- HAND:BEGIN GET /api/admin/gaps?status=&overdue= -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `status` | string | 否 | `待处理`／`已补`／`不可补`；其他取值 `1001` |
| `overdue` | string | 否 | `true` 只返回「待处理且入队超过 7 个自然日」；`false` 或省略不筛；其他取值 `1001` |

#### 响应 `data`

数组，按 `queuedAt` 升序；只含 `checkStatus='通过'` 的记录（待检不可见）。

| 字段 | 类型 | 说明 |
|---|---|---|
| `gapId` | string | 缺口标识 |
| `questionText` | string | 问题原文 |
| `bookId` | string\|null | 涉及书目 |
| `bookTitle` | string\|null | 书名；`bookId` 为空时也为空 |
| `checkStatus` | string | 固定 `通过` |
| `status` | string | `待处理`／`已补`／`不可补` |
| `queuedAt` | string | 入队时间（ISO 8601） |
| `handler` | string\|null | 处理人标识 |
| `handledAt` | string\|null | 处理时间 |
| `handleResult` | string\|null | 处理结果／理由 |
| `overdue` | boolean | 是否「待处理且超过 7 个自然日」 |
<!-- HAND:END -->

### `GET /api/admin/conflicts?status=&overdue=`

冲突队列，`overdue=true` 筛超 7 天（`FR-606` 与缺口队列同一口径）

- **覆盖需求**：`FR-604`、`FR-605`、`FR-606`、`FR-805`

<!-- HAND:BEGIN GET /api/admin/conflicts?status=&overdue= -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `status` | string | 否 | `已检出`／`已确认差异`／`已修正`／`已驳回`；其他取值 `1001` |
| `overdue` | string | 否 | `true` 只返回「已检出且检出超过 7 个自然日」；`false` 或省略不筛；其他取值 `1001` |

#### 响应 `data`

数组，按 `createdAt` 升序。`values` 与 `sources` 等长且一一对应；**没有「胜出值」字段**（BR-07、FR-607）。

| 字段 | 类型 | 说明 |
|---|---|---|
| `conflictId` | string | 冲突标识 |
| `entityType` | string | `formula`／`herb`／`content_unit` |
| `entityId` | string | 实体标识 |
| `entityName` | string\|null | 方名或药名；`content_unit` 为 `null` |
| `field` | string | 冲突字段名 |
| `values` | array | 各来源的取值，原样并列 |
| `sources` | array | 各取值来源，与 `values` 一一对应 |
| `status` | string | `已检出`／`已确认差异`／`已修正`／`已驳回` |
| `createdAt` | string | 检出时间（ISO 8601） |
| `handler` | string\|null | 处理人标识 |
| `handledAt` | string\|null | 处理时间 |
| `handleResult` | string\|null | 处理结果／理由 |
| `overdue` | boolean | 是否「已检出且超过 7 个自然日」 |
<!-- HAND:END -->

### `PATCH /api/admin/gaps/{id}`

处理结果 + 理由；不可补时理由必填

- **覆盖需求**：`FR-603`、`FR-805`

<!-- HAND:BEGIN PATCH /api/admin/gaps/{id} -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `status` | string | 是 | 只接受 `已补`／`不可补`；含 `待处理` 在内的其他值 `1001` |
| `result` | string | 是 | 处理结果；`不可补` 时即理由，空白 `1001` |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `gapId` | string | 缺口标识 |
| `status` | string | 推进后的状态 |
| `handler` | string | 处理人；取令牌主体 |
| `handledAt` | string | 处理时间 |
| `handleResult` | string | 处理结果／理由 |

错误：缺口不存在或未过检测 `3001`；已非 `待处理` `3005`。
<!-- HAND:END -->

### `PATCH /api/admin/conflicts/{id}`

处理结果 + 理由

- **覆盖需求**：`FR-605`、`FR-606`、`FR-805`

<!-- HAND:BEGIN PATCH /api/admin/conflicts/{id} -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `status` | string | 是 | 只接受 `已确认差异`／`已修正`／`已驳回`；其他值 `1001` |
| `result` | string | 是 | 处理结果／理由，空白 `1001` |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `conflictId` | string | 冲突标识 |
| `status` | string | 推进后的状态 |
| `handler` | string | 处理人；取令牌主体 |
| `handledAt` | string | 处理时间 |
| `handleResult` | string | 处理结果／理由 |

错误：冲突不存在 `3001`；已非 `已检出` `3005`。只推进状态，不合并取值；正文修正走 `PATCH /api/admin/units/{id}`。
<!-- HAND:END -->

## 学习记录（FR-703～FR-705）

### `GET /api/app/favorites`

收藏列表／新增（`targetType` + `targetId`）

- **覆盖需求**：`FR-702`、`FR-703`

<!-- HAND:BEGIN GET /api/app/favorites -->
#### 请求

无查询参数。

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `[]` | array | 本人收藏，按 `createdAt` 倒序；无收藏为空数组 |
| `[].id` | string | 收藏行标识 |
| `[].targetType` | string | `content_unit`／`formula`／`case_record` |
| `[].targetId` | string | 目标对象标识 |
| `[].createdAt` | string | ISO-8601 |
<!-- HAND:END -->

### `POST /api/app/favorites`

收藏列表／新增（`targetType` + `targetId`）

- **覆盖需求**：`FR-703`

<!-- HAND:BEGIN POST /api/app/favorites -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `targetType` | string | 是 | 三选一：`content_unit`／`formula`／`case_record` |
| `targetId` | string | 是 | 目标对象标识，必须存在 |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | string | 收藏行标识；重复收藏返回原行 |
| `targetType` | string | 回显 |
| `targetId` | string | 回显 |
| `createdAt` | string | ISO-8601 |

类型越界 `1001`，目标不存在 `3001`；同一（用户、类型、对象）重复提交幂等返原行。
<!-- HAND:END -->

### `DELETE /api/app/favorites/{id}`

取消收藏

- **覆盖需求**：`FR-703`

<!-- HAND:BEGIN DELETE /api/app/favorites/{id} -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `id` | string | 是 | 路径参数，收藏行标识 |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | string | 被删除的收藏行标识 |
| `deleted` | boolean | 固定 `true` |

不存在或属于他人一律 `3001`，不区分"不存在"与"无权"。
<!-- HAND:END -->

### `GET /api/app/notes`

笔记列表／新增（绑定对象）

- **覆盖需求**：`FR-702`、`FR-703`

<!-- HAND:BEGIN GET /api/app/notes -->
#### 请求

无查询参数。

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `[]` | array | 本人笔记，按 `updatedAt` 倒序；无笔记为空数组 |
| `[].id` | string | 笔记标识 |
| `[].targetType` | string | `content_unit`／`formula`／`case_record` |
| `[].targetId` | string | 目标对象标识 |
| `[].text` | string | 笔记正文 |
| `[].createdAt` | string | ISO-8601 |
| `[].updatedAt` | string | ISO-8601 |
<!-- HAND:END -->

### `POST /api/app/notes`

笔记列表／新增（绑定对象）

- **覆盖需求**：`FR-703`

<!-- HAND:BEGIN POST /api/app/notes -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `targetType` | string | 是 | 三选一：`content_unit`／`formula`／`case_record` |
| `targetId` | string | 是 | 目标对象标识，必须存在 |
| `text` | string | 是 | 笔记正文，非空白 |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | string | 笔记标识 |
| `targetType` | string | 回显 |
| `targetId` | string | 回显 |
| `text` | string | 回显 |
| `createdAt` | string | ISO-8601 |
| `updatedAt` | string | ISO-8601 |

类型越界或正文空白 `1001`，目标不存在 `3001`。
<!-- HAND:END -->

### `PATCH /api/app/notes/{id}`

修改／删除笔记

- **覆盖需求**：`FR-703`

<!-- HAND:BEGIN PATCH /api/app/notes/{id} -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `id` | string | 是 | 路径参数，笔记标识 |
| `text` | string | 是 | 新正文，非空白 |

#### 响应 `data`

同 `POST /api/app/notes` 的响应对象。

不存在或属于他人 `3001`，正文空白 `1001`。
<!-- HAND:END -->

### `DELETE /api/app/notes/{id}`

修改／删除笔记

- **覆盖需求**：`FR-703`

<!-- HAND:BEGIN DELETE /api/app/notes/{id} -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `id` | string | 是 | 路径参数，笔记标识 |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | string | 被删除的笔记标识 |
| `deleted` | boolean | 固定 `true` |

不存在或属于他人 `3001`。
<!-- HAND:END -->

### `GET /api/app/wrong-answers?page=`

错题簿

- **覆盖需求**：`FR-408`、`FR-412`、`FR-702`

<!-- HAND:BEGIN GET /api/app/wrong-answers?page= -->
#### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `page` | integer | 否 | 默认 1，`page<1` 返 `1002`；`size` 固定 20 |

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `list[]` | array | `{questionId, type, stem, wrongCount, lastWrongAt, unitId, displayText, source}`；按题目去重、最近答错时间倒序 |
| `total` | integer | 去重后的错题数 |
| `page` | integer | 当前页码 |
| `size` | integer | 固定 20 |
| `list[].source` | object | `{bookTitle, chapterTitle, clauseNo, quotedFrom}`；对应原文出处 |
<!-- HAND:END -->

### `DELETE /api/app/me/learning-records`

删除本人全部学习记录（进度、收藏、笔记、作答、复习五类行）；账号保留（`FR-705`、DR-07、DR-13）

- **覆盖需求**：`FR-705`

<!-- HAND:BEGIN DELETE /api/app/me/learning-records -->
#### 请求

无请求体。

#### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `deleted` | object | 各表删除行数 |
| `deleted.reviewItems` | number | `review_item` 删除行数 |
| `deleted.attempts` | number | `attempt` 删除行数 |
| `deleted.favorites` | number | `favorite` 删除行数 |
| `deleted.notes` | number | `note` 删除行数 |
| `deleted.progress` | number | `reading_progress` 删除行数 |

同一事务删除本人五类行，账号保留；未登录 401＋`2001`。
<!-- HAND:END -->

## 变更记录

| 日期 | 变更 |
|---|---|
| 2027-01-01 | 随 `docs/05` v0.59 重生成：新增题目管理六个端点——`GET /api/admin/questions`（按书目、题型、状态、关键词筛，书目取 `COALESCE(question.book_id, 依据单元所属书)`）、`POST /api/admin/questions`、`PATCH /api/admin/questions/{id}`、`POST /api/admin/questions/{id}/invalidate`、`POST /api/admin/questions/{id}/restore`、`DELETE /api/admin/questions/{id}`；`POST /api/app/exercises` 的口径改为「按书目先用题库题补位、排除已进复习队列的题」。方法数 69→75（`FR-825`、`FR-826`）。 |
| 2027-01-01 | 随 `docs/05` v0.55 重生成：新增 `GET /api/admin/vocab-pending`（跨全库待处理清单，另返 `counts`）与 `GET /api/admin/vocab-revisions`（变更流水，按修订号倒序）；`GET /api/admin/vocab-items` 补 `q` 按名搜索。方法数 66→68。 |
| 2026-12-31 | 随 `docs/05` v0.54 重生成：`POST /api/admin/import-tasks` 的 `bookId` 改可空并新增 `title／author／dynasty／edition` 四项元数据（缺书时现场建「待导入」书目，响应加 `bookId`、`bookCreated`）；`POST /api/app/book-applications` 的 `catalog` 改非必填。方法数不变（66）。 |
| 2026-12-31 | 随 `docs/05` v0.53 重生成：新增 `GET /api/app/progress/books`（各书上次位置，按最近更新排序，`FR-211`）；`GET／PUT /api/app/progress` 语义收为「最近更新的一本」，路径与字段不变。方法数 65→66。 |
| 2026-12-30 | 随 `docs/05` v0.47 重生成：申请提交改 `multipart` 并补 `file`，新增申请原文下载两处与 `POST /api/admin/book-applications/{id}/import`；`approve`／`reject` 补 `manualConfirm`、`approve` 补 `importNow`；`import-tasks` 补 `applicationId` 与来源字段。方法数 54→57。 |
| 2026-11-26 | 首次生成。骨架来自 `docs/05` v0.10 §10.3 与边表（82 条需求），手写字段区留空待补。 |
