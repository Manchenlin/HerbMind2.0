package com.herbmind.security;

import com.herbmind.common.api.BizException;
import com.herbmind.common.api.ErrorCode;
import com.herbmind.common.api.PageResult;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 审计查询（M-13，docs/05 §10.3、§14.4）。
 * <p>只读、只对管理员开放（{@code /api/admin/**} 前缀拦截），不写审计——查询本身不是被审动作。
 * <p>筛选口径：操作人、动作、对象类型、对象标识、时间区间，全部可选；多个条件同时成立才命中。
 * <p>分页与全站一致：{@code page} 从 1 起，{@code size} 默认 20、上限 100，越界返 {@code 1002}。
 */
@Service
public class AuditLogService {

    private static final int MAX_SIZE = PageResult.MAX_SIZE;

    private final AuditLogRepository repo;

    public AuditLogService(AuditLogRepository repo) {
        this.repo = repo;
    }

    public PageResult<Map<String, Object>> query(String actorId, String action, String targetType,
                                                 String targetId, String from, String to,
                                                 int page, int size) {
        if (page < 1 || size < 1 || size > MAX_SIZE) {
            throw new BizException(ErrorCode.PAGE_OUT_OF_RANGE,
                    "分页参数越界：page 从 1 起，size 在 1～" + MAX_SIZE + " 之间");
        }
        OffsetDateTime fromAt = parseTime(from, "from");
        OffsetDateTime toAt = parseTime(to, "to");
        if (fromAt != null && toAt != null && fromAt.isAfter(toAt)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "时间区间的起点不能晚于终点");
        }

        AuditLogRepository.Filter filter = new AuditLogRepository.Filter(
                trimToNull(actorId), trimToNull(action), trimToNull(targetType),
                trimToNull(targetId), fromAt, toAt);
        long total = repo.count(filter);
        long offsetLong = (long) (page - 1) * size;
        if (offsetLong >= total) {
            return PageResult.of(List.of(), total, page, size);
        }
        List<Map<String, Object>> list = repo.find(filter, size, (int) offsetLong).stream()
                .map(this::view)
                .toList();
        return PageResult.of(list, total, page, size);
    }

    private Map<String, Object> view(AuditLogRepository.AuditRow row) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("logId", row.id());
        data.put("actorId", row.actorId());
        data.put("actorAccount", row.actorAccount());
        data.put("action", row.action());
        data.put("targetType", row.targetType());
        data.put("targetId", row.targetId());
        data.put("resultSummary", row.resultSummary());
        data.put("detail", row.detail());
        data.put("createdAt", row.createdAt());
        return data;
    }

    /** 时间参数只接受带时区的 ISO-8601（如 {@code 2026-12-01T00:00:00+08:00}），格式错误返 1001。 */
    private OffsetDateTime parseTime(String value, String name) {
        String text = trimToNull(value);
        if (text == null) {
            return null;
        }
        try {
            return OffsetDateTime.parse(text);
        } catch (DateTimeParseException e) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "时间参数 " + name + " 须为带时区的 ISO-8601，如 2026-12-01T00:00:00+08:00");
        }
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String text = value.trim();
        return text.isEmpty() ? null : text;
    }
}
