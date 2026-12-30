package com.herbmind.ingestion;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.herbmind.common.api.BizException;
import com.herbmind.common.api.ErrorCode;
import com.herbmind.common.api.PageResult;
import com.herbmind.catalog.ApplicationFileStore;
import com.herbmind.governance.ConflictWriter;
import com.herbmind.ingestion.model.Block;
import com.herbmind.ingestion.model.ChapterNode;
import com.herbmind.ingestion.model.CollisionGroup;
import com.herbmind.ingestion.model.FormulaDraft;
import com.herbmind.ingestion.model.HerbToken;
import com.herbmind.ingestion.model.ImportDraft;
import com.herbmind.ingestion.model.UnitDraft;
import com.herbmind.ingestion.parse.DocxTextExtractor;
import com.herbmind.ingestion.parse.MdTextParser;
import com.herbmind.ingestion.parse.SourceFormat;
import com.herbmind.ingestion.parse.TextParser;
import com.herbmind.ingestion.split.ChapterTreeBuilder;
import com.herbmind.ingestion.verify.MdParityChecker;
import com.herbmind.ingestion.vocab.VocabService;
import com.herbmind.norm.NormService;
import com.herbmind.security.AuditLogWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;

/**
 * M-05 导入的编排与写库（docs/05 §19.2）。
 * <p>失败分两类，必须分开处理：
 * <ul>
 *   <li><b>阻断</b>：质检缺项。整批回滚，任务置失败并指向环节，不留在半成品（NFR-20）。</li>
 *   <li><b>只标记</b>：词表匹配率低于 95%。照常入库，只在报告里标"不通过"（FR-118）。</li>
 * </ul>
 * 幂等键是"书目标识＋文件哈希"：同一份文件重复提交返回首个任务，不重复写库（NFR-05）。
 */
@Service
public class ImportService {

    private static final Logger log = LoggerFactory.getLogger(ImportService.class);

    /** 底本来源（FR-837）：写进任务，报告与列表都按它展示。 */
    public static final String SOURCE_MANUAL = "手工上传";
    public static final String SOURCE_APPLICATION = "申请";

    /** 任务状态的合法取值（列表筛选用），与 docs/05 §10.3 的任务状态机一致。 */
    private static final java.util.Set<String> TASK_STATUSES = java.util.Set.of(
            "排队", "解析中", "切分中", "标注中", "质检中", "已完成", "失败", "已取消");

    private final ImportRepository repo;
    private final ImportPipeline pipeline;
    private final VocabService vocab;
    private final NormService norm;
    private final ConflictWriter conflicts;
    private final AuditLogWriter audit;
    private final TransactionTemplate tx;
    private final TaskExecutor executor;
    private final Path uploadDir;
    /** 申请原文的读取口（FR-822）：md 校验要拿申请携带的 docx 抽文本对照。只读，不写申请表。 */
    private final ApplicationFileStore applicationFiles;
    private final ObjectMapper json;

    public ImportService(ImportRepository repo, ImportPipeline pipeline, VocabService vocab,
                         NormService norm, ConflictWriter conflicts, AuditLogWriter audit,
                         PlatformTransactionManager txManager,
                         @Qualifier("importExecutor") TaskExecutor executor,
                         ApplicationFileStore applicationFiles, ObjectMapper json,
                         @Value("${herbmind.import.upload-dir:./target/imports}") String uploadDir) {
        this.repo = repo;
        this.pipeline = pipeline;
        this.vocab = vocab;
        this.norm = norm;
        this.conflicts = conflicts;
        this.audit = audit;
        this.tx = new TransactionTemplate(txManager);
        this.executor = executor;
        this.applicationFiles = applicationFiles;
        this.json = json;
        this.uploadDir = Paths.get(uploadDir).toAbsolutePath();
    }

    public record ImportResult(String taskId, String status, boolean idempotent, String source,
                               Boolean sameAsApplication) {
    }

    /** 管理端手工上传底本（FR-111）；{@code applicationId} 可空，填了只用于与申请原文对照（FR-841 ②）。 */
    public ImportResult submit(String bookId, MultipartFile file, String actorId) {
        return submit(bookId, file, actorId, null);
    }

    public ImportResult submit(String bookId, MultipartFile file, String actorId, String applicationId) {
        if (bookId == null || bookId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "缺少书目标识");
        }
        if (file == null || file.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "底本文件为空");
        }
        checkFormat(file.getOriginalFilename());
        String linked = blankToNull(applicationId);
        if (linked != null && !repo.applicationExists(linked)) {
            throw new BizException(ErrorCode.NOT_FOUND, "关联的申请不存在");
        }
        return create(bookId, bytesOf(file), file.getOriginalFilename(), SOURCE_MANUAL, linked, actorId);
    }

    /**
     * 直接用申请携带的书籍原文发起导入（FR-836／FR-841）：不经过第二次上传，也不复制到导入临时目录之外的别处。
     * <p>字节由调用方（M-04）从申请文件读出后传入——导入侧不反向依赖申请表的写者。
     */
    public ImportResult submitFromApplication(String bookId, String applicationId, String fileName,
                                              byte[] bytes, String actorId) {
        if (bookId == null || bookId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "缺少书目标识");
        }
        if (applicationId == null || applicationId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "缺少申请标识");
        }
        if (bytes == null || bytes.length == 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "申请携带的书籍原文为空");
        }
        return create(bookId, bytes, fileName, SOURCE_APPLICATION, applicationId, actorId);
    }

    /** 建任务前的公共门槛：幂等 → 同书一次 → 同一份底本只绑一本书（BR-A3～A5）。 */
    private ImportResult create(String bookId, byte[] bytes, String fileName, String source,
                                String applicationId, String actorId) {
        ImportRepository.BookRow book = repo.findBook(bookId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "书目不存在"));

        String sha = sha256(bytes);
        String key = idempotencyKey(bookId, bytes);
        var existing = repo.findByIdempotencyKey(key);
        if (existing.isPresent()) {
            ImportRepository.TaskRow row = existing.get();
            return new ImportResult(row.id(), row.status(), true, row.source(),
                    sameAsApplication(row.fileSha256(), applicationId));
        }
        // 同一本书只允许一次完整导入；重导必须先走显式清理，避免章节/单元重复。
        if ("已入库".equals(book.status()) || repo.countUnits(bookId) > 0) {
            throw new BizException(ErrorCode.ILLEGAL_STATE,
                    "该书已入库，不能重复导入；如需更换底本请新建书目后再导入");
        }
        var active = repo.findActiveTask(bookId);
        if (active.isPresent()) {
            throw new BizException(ErrorCode.ILLEGAL_STATE, "该书已有导入任务在队列中，请等待其结束");
        }
        if (repo.shaUsedByFinishedOtherBook(sha, bookId)) {
            throw new BizException(ErrorCode.ILLEGAL_STATE,
                    "该文件已在其它书目导入过，同一份底本只能导入一本书");
        }

        String taskId = UUID.randomUUID().toString();
        repo.insertTask(taskId, bookId, key, actorId, source, applicationId, fileName, sha,
                SourceFormat.ofFileName(fileName).label());
        saveFile(taskId, bytes);
        dispatch(taskId);
        return new ImportResult(taskId, "排队", false, source, sameAsApplication(sha, applicationId));
    }

    public ImportRepository.TaskRow task(String taskId) {
        return repo.findTask(taskId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "导入任务不存在"));
    }

    /** 整批重试：失败或已取消的任务可重试；先清半成品，再用同一份底本重跑（docs/05 §10.3）。 */
    public ImportResult retry(String taskId, String actorId) {
        return retry(taskId, actorId, false);
    }

    /**
     * 重试，并可选地"知悉风险仍导入"（FR-822）。
     * <p>原文一致性校验不通过时任务会失败并留下差异；管理员看完差异确认可以入库，就用
     * {@code acceptMdDiff=true} 重跑——只置确认标记，不动底本、不改校验结果，动作本身写审计。
     */
    public ImportResult retry(String taskId, String actorId, boolean acceptMdDiff) {
        ImportRepository.TaskRow task = task(taskId);
        if (!"失败".equals(task.status()) && !"已取消".equals(task.status())) {
            throw new BizException(ErrorCode.ILLEGAL_STATE, "只有失败或已取消的导入任务可以重试");
        }
        Path file = uploadPath(taskId);
        if (!Files.exists(file)) {
            throw new BizException(ErrorCode.ILLEGAL_STATE, "底本文件已清理，无法原地重试，请重新上传");
        }
        if (acceptMdDiff) {
            repo.acknowledgeMdDiff(taskId);
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("bookId", task.bookId());
            detail.put("mdVerified", task.mdVerified());
            audit.record(actorId == null ? "system" : actorId, "IMPORT_ACCEPT_MD_DIFF",
                    "import_task", taskId, "知悉原文差异仍导入", detail);
        }
        conflicts.deleteByBook(task.bookId());
        repo.deleteBookContent(task.bookId());
        repo.resetTask(taskId);
        repo.bumpAttempt(taskId);
        dispatch(taskId);
        return new ImportResult(taskId, "排队", false, task.source(),
                sameAsApplication(task.fileSha256(), task.applicationId()));
    }

    /**
     * 软取消（FR-855）：排队任务立即取消；执行中只置标记，由执行线程在安全点退出。
     * <p>并发读与置标记之间可能被执行线程抢先完成，此时返回"已完成"，调用方按提示处理。
     */
    public String cancel(String taskId, String actorId) {
        ImportRepository.TaskRow task = task(taskId);
        if (!"排队".equals(task.status()) && !task.status().endsWith("中")) {
            throw new BizException(ErrorCode.ILLEGAL_STATE, "任务已结束，不能取消");
        }
        repo.requestCancel(taskId);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("from", task.status());
        audit.record(actorId == null ? "system" : actorId, "IMPORT_CANCEL", "import_task", taskId,
                "请求取消", detail);
        if ("排队".equals(task.status())) {
            cleanup(task);
            repo.markCancelled(taskId);
            return "已取消";
        }
        return "取消中";
    }

    /** 重启后把"排队"任务重新投递（FR-856）。 */
    public void requeue(String taskId) {
        dispatch(taskId);
    }

    /** 投递到执行线程池；队列满时不静默丢弃，任务落"失败（队列已满）"。 */
    private void dispatch(String taskId) {        try {
            executor.execute(() -> execute(taskId));
        } catch (RejectedExecutionException e) {
            log.warn("导入任务投递被拒绝 taskId={}", taskId, e);
            repo.failTask(taskId, "排队", "队列已满");
        }
    }

    /**
     * 执行一个已落库的任务（FR-851）：先条件领取，领不到说明已被其它线程执行或已不在排队态。
     * <p>解析与标注都在事务外，只有写库在事务内——这样进度对别的连接可见，事务也短。
     */
    public void execute(String taskId) {
        ImportRepository.TaskRow task = repo.findTask(taskId).orElse(null);
        if (task == null || !repo.claim(taskId)) {
            return;
        }
        ImportRepository.BookRow book = repo.findBook(task.bookId()).orElse(null);
        if (book == null) {
            repo.failTask(taskId, "解析", "书目缺失");
            return;
        }
        Path file = uploadPath(taskId);
        if (!Files.exists(file)) {
            repo.failTask(taskId, "解析", "底本文件已清理");
            return;
        }
        execute(task, book.name(), readFile(file));
    }

    private void execute(ImportRepository.TaskRow task, String bookName, byte[] bytes) {
        String taskId = task.id();
        String bookId = task.bookId();
        String actorId = task.createdBy();
        String auditAction = task.attemptCount() > 0 ? "IMPORT_RETRY" : "IMPORT_CREATE";
        SourceFormat format = SourceFormat.ofStored(task.sourceFormat());
        String[] stage = {"解析"};
        try {
            if (repo.cancelRequested(taskId)) {
                cleanupAndCancel(repo.findTask(taskId).orElseThrow());
                return;
            }
            DocxTextExtractor.Extracted extracted = extract(bytes);
            ImportPipeline.Progress progress = new ImportPipeline.Progress() {
                @Override
                public void on(String s, int done, int total) {
                    stage[0] = s.endsWith("中") ? s.substring(0, s.length() - 1) : s;
                    repo.progress(taskId, s, done, total);
                }

                @Override
                public boolean cancelled() {
                    return repo.cancelRequested(taskId);
                }
            };
            ImportDraft draft = pipeline.run(bookName, extracted.text(), format, s -> { }, progress);
            List<String> missing = new ArrayList<>(draft.qcMissing);
            // 原文一致性校验（FR-822）：与书名／篇名／目录／出处并列的一项质检门禁。
            String mdGate = verifyMd(task, format, bookName, extracted.text());
            if (mdGate != null && !task.mdAcknowledged()) {
                throw new MdParityFailure(mdGate);
            }
            if (!missing.isEmpty()) {
                throw new QualityGateFailure(missing);
            }
            // 写库前最后一次取消检查：保证"取消"不会留下半本书。
            if (repo.cancelRequested(taskId)) {
                cleanupAndCancel(repo.findTask(taskId).orElseThrow());
                return;
            }
            tx.executeWithoutResult(status -> {
                persist(taskId, bookId, draft, extracted.tableCount());
                Map<String, Object> detail = new LinkedHashMap<>();
                detail.put("bookId", bookId);
                detail.put("bookName", bookName);
                audit.record(actorId == null ? "system" : actorId, auditAction, "import_task", taskId,
                        "成功", detail);
            });
            deleteFile(taskId);
        } catch (ImportCancelledException e) {
            cleanupAndCancel(repo.findTask(taskId).orElseThrow());
        } catch (MdParityFailure e) {
            repo.failTask(taskId, "质检", "原文校验");
        } catch (QualityGateFailure e) {
            repo.failTask(taskId, "质检", "质检缺项");
        } catch (BizException e) {
            repo.failTask(taskId, stage[0], "业务校验");
        } catch (RuntimeException e) {
            log.error("导入失败 taskId={} stage={}", taskId, stage[0], e);
            repo.failTask(taskId, stage[0], "系统错误");
        }
    }

    /** 取消后的清理：删已写内容、保留底本文件（便于重试）、状态置"已取消"。 */
    private void cleanupAndCancel(ImportRepository.TaskRow task) {
        cleanup(task);
        repo.markCancelled(task.id());
    }

    private void cleanup(ImportRepository.TaskRow task) {
        conflicts.deleteByBook(task.bookId());
        repo.deleteBookContent(task.bookId());
    }

    /** 重启恢复（FR-856）：进程重启后不存在仍在执行的线程，执行中任务一律收敛为失败（进程中断）。 */
    public void recover(ImportRepository.TaskRow task) {
        ImportRepository.TaskRow current = repo.findTask(task.id()).orElse(null);
        if (current == null || !current.status().endsWith("中")) {
            return;
        }
        if (current.cancelRequested()) {
            cleanupAndCancel(current);
            return;
        }
        cleanup(current);
        repo.failTask(current.id(), current.stage() == null ? "执行" : current.stage(), "进程中断");
    }

    /** 超时（FR-857）：超过上限仍在执行中的任务，标记取消并收敛为失败。 */
    public void timeout(ImportRepository.TaskRow task) {
        repo.requestCancel(task.id());
        repo.failTask(task.id(), task.stage() == null ? "执行" : task.stage(), "超时");
    }

    /** 任务列表（v0.49）：管理端「任务详情」页的列表数据源，按创建时间倒序；查询本身不写审计。 */
    public PageResult<Map<String, Object>> listTasks(String status, String bookId, int page, int size) {
        if (page < 1 || size < 1 || size > PageResult.MAX_SIZE) {
            throw new BizException(ErrorCode.PAGE_OUT_OF_RANGE, "分页参数越界：page 从 1 起，size 在 1～100 之间");
        }
        String selected = status == null || status.isBlank() ? null : status.strip();
        if (selected != null && !TASK_STATUSES.contains(selected)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "任务状态不合法：" + selected);
        }
        String book = bookId == null || bookId.isBlank() ? null : bookId.strip();
        long total = repo.countTasks(selected, book);
        int offset = (page - 1) * size;
        if (offset >= total) {
            return PageResult.empty(page, size);
        }
        List<Map<String, Object>> list = new ArrayList<>();
        for (ImportRepository.TaskListRow row : repo.findTasks(selected, book, size, offset)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("taskId", row.id());
            item.put("bookId", row.bookId());
            item.put("bookName", row.bookName());
            item.put("status", row.status());
            item.put("stage", row.stage());
            item.put("errorKind", row.errorKind());
            item.put("source", row.source());
            item.put("applicationId", row.applicationId());
            item.put("fileName", row.fileName());
            item.put("progressDone", row.progressDone());
            item.put("progressTotal", row.progressTotal());
            item.put("attemptCount", row.attemptCount());
            item.put("createdAt", row.createdAt());
            item.put("startedAt", row.startedAt());
            item.put("finishedAt", row.finishedAt());
            list.add(item);
        }
        return PageResult.of(list, total, page, size);
    }

    /** 导入报告：库内计数 + 存储的六项门禁计数，口径见 FR-118 与 docs/08 §6.3。 */
    public Map<String, Object> report(String taskId) {
        ImportRepository.TaskRow task = task(taskId);
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("taskId", task.id());
        report.put("bookId", task.bookId());
        report.put("status", task.status());
        report.put("stage", task.stage());
        report.put("errorKind", task.errorKind());
        // 底本来源与可追溯字段（FR-837、FR-841 ⑤）：任取一个任务都能反查到申请、哈希与原名。
        report.put("source", task.source());
        report.put("applicationId", task.applicationId());
        report.put("fileName", task.fileName());
        report.put("fileSha256", task.fileSha256());
        report.put("sameAsApplication", sameAsApplication(task.fileSha256(), task.applicationId()));
        // 底本格式与原文一致性校验（FR-821、FR-822）：mdVerified 为 null 表示不适用（非 md 或无从比较）。
        report.put("sourceFormat", task.sourceFormat());
        report.put("mdVerified", task.mdVerified());
        report.put("mdAcknowledged", task.mdAcknowledged());
        report.put("mdDiff", mdDiff(task.mdDiff()));
        report.put("totalUnits", task.totalUnits());
        report.put("dedupCount", task.dedupCount());
        report.put("fragmentCount", task.fragmentCount());
        report.put("tableCount", task.tableCount());
        report.put("naturePrefillRate", task.naturePrefillRate());
        report.put("vocabMatchRate", task.vocabMatchRate());
        report.put("collisionGroups", repo.countCollisions(taskId));
        report.put("collisionPendingCount", task.collisionPendingCount());
        report.put("suspendedUnits", repo.countCollisions(taskId) * 2);
        report.put("insertedUnits", repo.countUnits(task.bookId()));
        report.put("natureCounts", repo.natureCounts(task.bookId()));
        report.put("unmatchedFormulas", unmatchedFormulas(task.bookId()));
        report.put("formulaUnmatchedCount", unmatchedFormulas(task.bookId()).size());
        // 药味维度口径（FR-814）：报告与校对队列第 4 类用同一份查询，三方对账才对得上。
        List<ImportRepository.HerbCount> herbCounts = repo.herbCounts(task.bookId());
        int herbTotal = herbCounts.stream().mapToInt(ImportRepository.HerbCount::count).sum();
        int herbMatched = herbCounts.stream().filter(h -> vocab.herbRegistered(h.normName()))
                .mapToInt(ImportRepository.HerbCount::count).sum();
        report.put("herbMatchRate", herbTotal == 0 ? null
                : BigDecimal.valueOf(herbMatched * 100.0 / herbTotal).setScale(1, RoundingMode.HALF_UP));
        report.put("herbUnmatchedCount", herbCounts.stream()
                .filter(h -> !vocab.herbRegistered(h.normName()) && !vocab.isStopped(h.normName()))
                .toList().size());
        report.put("vocabRevision", repo.vocabRevision(taskId));
        report.put("currentVocabRevision", vocab.currentRevision());
        String structureWarning = structureWarning(task.bookId());
        report.put("structureWarning", structureWarning);
        report.put("gates", gates(task, structureWarning));
        return report;
    }

    /**
     * 结构告警：不阻断，但必须让"整本只建出卷首"这种静默错构在报告里可见。
     * <p>只有"一个一级章且名为卷首、却有下级章"才告警：正常的单章书不会误报，
     * 章级标题没被识别的书一定会命中。
     */
    private String structureWarning(String bookId) {
        List<String> roots = repo.rootChapterNames(bookId);
        int children = repo.countChaptersAboveLevel(bookId, 1);
        if (roots.size() == 1 && ChapterTreeBuilder.VOLUME_HEAD.equals(roots.get(0)) && children > 0) {
            return "整本书只有一个一级章「卷首」，其下有 " + children
                    + " 个下级章：疑似章级标题未被识别，请核对标题规则表";
        }
        return null;
    }

    private Map<String, String> gates(ImportRepository.TaskRow task, String structureWarning) {
        Map<String, String> gates = new LinkedHashMap<>();
        gates.put("切分", task.totalUnits() > 0 ? "通过" : "不通过");
        gates.put("原文", mdGateLabel(task));
        gates.put("结构", structureWarning == null ? "通过" : "有告警（不阻断）");
        gates.put("性质", task.naturePrefillRate() == null ? "未计算"
                : task.naturePrefillRate().doubleValue() + "% 已预填，其余待人工确认");
        gates.put("实体", task.vocabMatchRate() == null ? "未计算（词表为空）"
                : (task.vocabMatchRate().doubleValue() < 95.0 ? "不通过（仅标记，不阻断）" : "通过"));
        gates.put("出处", "已完成".equals(task.status()) ? "通过" : "未通过");
        gates.put("碰撞", task.collisionPendingCount() > 0 ? "有挂起，未确认不入库" : "无");
        gates.put("质检", "已完成".equals(task.status()) ? "通过" : "失败");
        return gates;
    }

    /** 「原文」这一项的口径（FR-822）：不适用／未校验／通过／有差异，四种说法不能混。 */
    private String mdGateLabel(ImportRepository.TaskRow task) {
        if (!SourceFormat.ofStored(task.sourceFormat()).hasExplicitHeadings()) {
            return "不适用（非 md 底本）";
        }
        if (task.mdVerified() == null) {
            return "未校验（未关联申请原文）";
        }
        if (task.mdVerified()) {
            return "通过（与申请原文一致）";
        }
        return task.mdAcknowledged() ? "有差异，已确认仍导入" : "不通过（有差异，未确认）";
    }

    /** jsonb 原样读回：报告把它当对象返回，前端可直接展开差异段。 */
    private Object mdDiff(String diffJson) {
        if (diffJson == null || diffJson.isBlank()) {
            return null;
        }
        try {
            return json.readTree(diffJson);
        } catch (JsonProcessingException e) {
            log.warn("原文差异解析失败", e);
            return null;
        }
    }

    private List<String> unmatchedFormulas(String bookId) {
        List<String> unmatched = new ArrayList<>();
        for (String normName : repo.formulaNorms(bookId)) {
            if (!vocab.inVocab(normName)) {
                unmatched.add(normName);
            }
        }
        return unmatched;
    }

    private void persist(String taskId, String bookId, ImportDraft draft, int tableCount) {
        Map<ChapterNode, String> chapterIds = new IdentityHashMap<>();
        for (ChapterNode root : draft.roots) {
            saveChapter(root, null, bookId, chapterIds);
        }

        Map<UnitDraft, String> unitIds = new IdentityHashMap<>();
        for (UnitDraft unit : draft.insertedUnits()) {
            String id = UUID.randomUUID().toString();
            repo.insertUnit(id, bookId, chapterIds.get(unit.chapter), unit.seq, unit.displayText,
                    unit.normText, norm.version(), unit.nature, unit.clauseNo,
                    unit.quotedFromBook, unit.quotedFromChapter, unit.quotedFromClause,
                    unit.criteriaComplete, unit.criteriaMissingNote);
            unitIds.put(unit, id);
        }

        Map<String, String> herbIds = new HashMap<>();
        for (VocabService.Entry herb : vocab.herbs()) {
            herbIds.put(herb.normName(), repo.upsertHerb(herb.normName(), herb.normName()));
        }

        Map<String, String> formulaIds = new LinkedHashMap<>();
        for (FormulaDraft formula : draft.formulas) {
            String id = UUID.randomUUID().toString();
            repo.insertFormula(id, bookId, formula.name(), formula.normName());
            formulaIds.put(formula.normName(), id);
        }

        Map<String, List<UnitDraft>> compositions = new LinkedHashMap<>();
        for (UnitDraft unit : draft.insertedUnits()) {
            // 医案处方不计入方剂组成（D-078），只从典籍原文取组成。
            if ("典籍原文".equals(unit.nature) && unit.primaryNorm != null && !unit.herbs.isEmpty()) {
                compositions.computeIfAbsent(unit.primaryNorm, k -> new ArrayList<>()).add(unit);
            }
            for (String formulaNorm : unit.formulaNorms) {
                repo.insertMention(UUID.randomUUID().toString(), unitIds.get(unit),
                        formulaIds.get(formulaNorm), formulaNorm.equals(unit.primaryNorm));
            }
        }

        for (Map.Entry<String, List<UnitDraft>> entry : compositions.entrySet()) {
            String formulaId = formulaIds.get(entry.getKey());
            UnitDraft first = entry.getValue().get(0);
            int seq = 1;
            for (HerbToken token : first.herbs) {
                String herbId = herbIds.computeIfAbsent(token.norm(), k -> repo.upsertHerb(k, k));
                repo.insertFormulaHerb(UUID.randomUUID().toString(), formulaId, herbId,
                        token.dosageText(), seq++);
            }
            Map<String, String> variants = new LinkedHashMap<>();
            for (UnitDraft unit : entry.getValue()) {
                variants.putIfAbsent(compositionKey(unit), unit.ref());
            }
            if (variants.size() > 1) {
                conflicts.record("formula", formulaId, "组成",
                        variants.keySet().toArray(new String[0]),
                        variants.values().toArray(new String[0]));
            }
        }

        // 医案落库：每个医案单元一行 case_record，并把单元提及的方写入 case_formula（FR-308、FR-309）。
        for (UnitDraft unit : draft.insertedUnits()) {
            if (!"医案".equals(unit.nature)) {
                continue;
            }
            String caseId = UUID.randomUUID().toString();
            repo.insertCaseRecord(caseId, unitIds.get(unit));
            for (String formulaNorm : unit.formulaNorms) {
                String formulaId = formulaIds.get(formulaNorm);
                if (formulaId != null) {
                    repo.insertCaseFormula(UUID.randomUUID().toString(), caseId, formulaId);
                }
            }
        }

        for (CollisionGroup group : draft.collisions) {
            // 挂起单元的载荷一并落库（FR-817）：底本临时文件导入成功后即删，没有载荷就只能改状态、无法补写入库。
            repo.insertCollision(UUID.randomUUID().toString(), taskId,
                    group.displayA().displayText, group.displayB().displayText,
                    payloadOf(group.displayA(), chapterIds), payloadOf(group.displayB(), chapterIds));
        }

        repo.finishTask(taskId, draft, tableCount);
        // 记下本次用的词表修订号（FR-815）：任务 → 修订号 → 词表条目，一条链可反查。
        repo.recordVocabRevision(taskId, vocab.currentRevision());
        repo.updateBookStatus(bookId, "已入库");
    }

    /** 碰撞挂起单元的完整载荷：处置时按它把单元原样插回 {@code content_unit}（FR-817）。 */
    private Map<String, Object> payloadOf(UnitDraft unit, Map<ChapterNode, String> chapterIds) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("chapterId", chapterIds.get(unit.chapter));
        payload.put("seq", unit.seq);
        payload.put("displayText", unit.displayText);
        payload.put("normText", unit.normText);
        payload.put("normVersion", norm.version());
        payload.put("nature", unit.nature);
        payload.put("clauseNo", unit.clauseNo);
        payload.put("quotedFromBook", unit.quotedFromBook);
        payload.put("quotedFromChapter", unit.quotedFromChapter);
        payload.put("quotedFromClause", unit.quotedFromClause);
        payload.put("criteriaComplete", unit.criteriaComplete);
        payload.put("criteriaMissingNote", unit.criteriaMissingNote);
        payload.put("formulaNorms", unit.formulaNorms);
        payload.put("primaryNorm", unit.primaryNorm);
        return payload;
    }

    private void saveChapter(ChapterNode node, String parentId, String bookId, Map<ChapterNode, String> ids) {
        String id = UUID.randomUUID().toString();
        repo.insertChapter(id, bookId, parentId, node.name(), node.level(), node.seq());
        ids.put(node, id);
        for (ChapterNode child : node.children()) {
            saveChapter(child, id, bookId, ids);
        }
    }

    private String compositionKey(UnitDraft unit) {
        return unit.herbs.stream()
                .map(token -> token.norm() + (token.dosageText() == null ? "" : token.dosageText()))
                .reduce((a, b) -> a + " " + b)
                .orElse("");
    }

    private DocxTextExtractor.Extracted extract(byte[] bytes) {
        if (DocxTextExtractor.looksLikeDocx(bytes)) {
            try {
                return DocxTextExtractor.extract(bytes);
            } catch (RuntimeException e) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "DOCX 解析失败，请确认文件未加密且为 Word 文档");
            }
        }
        return new DocxTextExtractor.Extracted(new String(bytes, StandardCharsets.UTF_8), 0);
    }

    /**
     * 原文一致性校验（FR-822）：md 底本 ↔ 申请携带的 docx，只比汉字序列。
     * <p>比较用的是"解析后的块文本"而不是原始文件：目录行、页码、点线这些两边写法注定不同的东西
     * 在解析阶段已经剥掉，剩下的差异才是真差异。结果落库，报告里可展开，也供"知悉风险仍导入"判定。
     *
     * @return 阻断原因；{@code null} 表示一致，或无从比较（不适用）
     */
    private String verifyMd(ImportRepository.TaskRow task, SourceFormat format, String bookName, String mdText) {
        if (!format.hasExplicitHeadings()) {
            return null; // docx／txt 是底本本身，不经过转换，不适用
        }
        if (task.applicationId() == null) {
            return null; // 手工上传且未关联申请：没有对照基准，md_verified 留 NULL
        }
        Optional<String> path = repo.applicationFilePath(task.applicationId());
        if (path.isEmpty() || path.get().isBlank()) {
            return null; // 历史申请未携带原文
        }
        String reference;
        try {
            reference = textOf(applicationFiles.read(path.get()));
        } catch (BizException e) {
            log.warn("原文一致性校验跳过：申请原文不可读 taskId={}", task.id(), e);
            return null;
        }
        MdParityChecker.Result result = MdParityChecker.check(
                blockText(new MdTextParser().parse(bookName, mdText).blocks()),
                blockText(new TextParser().parse(bookName, reference).blocks()));
        repo.recordMdVerification(task.id(), result.verified(), diffJson(result));
        if (result.verified()) {
            return null;
        }
        MdParityChecker.Hunk first = result.hunks().isEmpty() ? null : result.hunks().get(0);
        return "原文一致性校验未通过：与申请原文有 " + result.hunks().size() + " 处差异"
                + (first == null ? "" : "（第 " + first.at() + " 个汉字起）")
                + (result.truncated() ? "，仅列出前 " + MdParityChecker.MAX_HUNKS + " 处" : "")
                + "；如确认差异不影响入库，可在导入报告里「知悉风险仍导入」";
    }

    private String textOf(byte[] bytes) {
        return DocxTextExtractor.looksLikeDocx(bytes)
                ? DocxTextExtractor.extract(bytes).text()
                : new String(bytes, StandardCharsets.UTF_8);
    }

    private String blockText(List<Block> blocks) {
        StringBuilder text = new StringBuilder();
        for (Block block : blocks) {
            if (!text.isEmpty()) {
                text.append('\n');
            }
            text.append(block.text());
        }
        return text.toString();
    }

    private String diffJson(MdParityChecker.Result result) {
        Map<String, Object> diff = new LinkedHashMap<>();
        diff.put("verified", result.verified());
        diff.put("mdChars", result.mdChars());
        diff.put("sourceChars", result.sourceChars());
        diff.put("truncated", result.truncated());
        diff.put("hunks", result.hunks());
        try {
            return json.writeValueAsString(diff);
        } catch (JsonProcessingException e) {
            log.warn("原文差异序列化失败", e);
            return null;
        }
    }

    /** 底本格式白名单：md 是主线（FR-821），docx／txt 保留但标题层级只能靠正则猜。 */
    private void checkFormat(String filename) {
        String name = filename == null ? "" : filename.toLowerCase();
        if (name.endsWith(".md") || name.endsWith(".markdown")
                || name.endsWith(".txt") || name.endsWith(".docx")) {
            return;
        }
        throw new BizException(ErrorCode.PARAM_INVALID, "只接受 md、docx 或 txt 格式的底本");
    }

    private byte[] bytesOf(MultipartFile file) {
        try {
            return file.getBytes();
        } catch (IOException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "底本文件读取失败");
        }
    }

    /** 幂等键沿用既有算法（{@code sha256(bookId + 文件字节)}），换算法会让老任务对不上号（BR-A5）。 */
    private String idempotencyKey(String bookId, byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(bookId.getBytes(StandardCharsets.UTF_8));
            byte[] digest = md.digest(bytes);
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    private String sha256(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(bytes);
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /**
     * 本次底本是否与申请原文一致（FR-841 ③⑤）。
     * <p>返回 {@code null} 表示无从比较：没关联申请，或申请本身没带原文（历史申请）。
     */
    private Boolean sameAsApplication(String fileSha256, String applicationId) {
        if (applicationId == null || fileSha256 == null) {
            return null;
        }
        return repo.applicationFileSha256(applicationId)
                .map(applicationSha -> applicationSha.equals(fileSha256))
                .orElse(null);
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private void saveFile(String taskId, byte[] bytes) {
        try {
            Files.createDirectories(uploadDir);
            Files.write(uploadPath(taskId), bytes);
        } catch (IOException e) {
            throw new UncheckedIOException("保存底本文件失败", e);
        }
    }

    private byte[] readFile(Path path) {
        try {
            return Files.readAllBytes(path);
        } catch (IOException e) {
            throw new UncheckedIOException("读取底本文件失败", e);
        }
    }

    private void deleteFile(String taskId) {
        try {
            Files.deleteIfExists(uploadPath(taskId));
        } catch (IOException e) {
            log.warn("底本临时文件删除失败 taskId={}", taskId, e);
        }
    }

    private Path uploadPath(String taskId) {
        // 统一存二进制原文件：txt 与 docx 共用，重试时按内容识别，不依赖扩展名。
        return uploadDir.resolve(taskId + ".bin");
    }

    private static final class QualityGateFailure extends RuntimeException {
        private final List<String> items;

        private QualityGateFailure(List<String> items) {
            super(String.join("；", items));
            this.items = items;
        }
    }

    /** 原文一致性校验不通过（FR-822）：与"质检缺项"分开记，管理员一眼能看出该返工还是该确认放行。 */
    private static final class MdParityFailure extends RuntimeException {
        private MdParityFailure(String message) {
            super(message);
        }
    }
}
