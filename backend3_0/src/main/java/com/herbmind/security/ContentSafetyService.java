package com.herbmind.security;

import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * M-13 内容安全检测入口（FR-901～FR-903）。
 * <p>首版未接入平台内容安全接口：{@link #detect} 一律判为"待检"，待检内容对管理员不可见（FR-902），
 * 但不阻断学习者继续使用其他功能。接入真实接口时只改 {@link #detect}，调用点不动。
 * <p>结果为"拦截"时由本类统一写两条处置记录：{@code safety_check}（场景／结果／匿名串，无正文）
 * 与 {@code audit_log}（动作 {@code CONTENT_SAFETY_BLOCK}，结果摘要为"拦截"，无正文，FR-903）。
 * 调用方只负责把"拦截"翻译成 {@code 3003} 并拒绝落行。
 */
@Service
public class ContentSafetyService {

    public static final String PASS = "通过";
    public static final String PENDING = "待检";
    public static final String BLOCK = "拦截";
    public static final String SCENE_BOOK_APPLICATION = "书目申请";
    public static final String SCENE_GAP = "缺口上报";
    public static final String ACTION_BLOCK = "CONTENT_SAFETY_BLOCK";

    private final SafetyCheckWriter safetyChecks;
    private final AuditLogWriter audit;

    public ContentSafetyService(SafetyCheckWriter safetyChecks, AuditLogWriter audit) {
        this.safetyChecks = safetyChecks;
        this.audit = audit;
    }

    public record Verdict(String result, String note) {
    }

    /**
     * @param scene   场景（书目申请／缺口上报），决定调用哪套检测策略
     * @param text    待检文本；只用于检测，不落库
     * @param actorId 提交人；拦截审计的操作人取令牌主体
     */
    public Verdict check(String scene, String text, String actorId) {
        Verdict verdict = detect(scene, text);
        if (BLOCK.equals(verdict.result())) {
            safetyChecks.record(scene, BLOCK);
            audit.record(actorId, ACTION_BLOCK, targetTypeOf(scene), null, BLOCK,
                    Map.of("scene", scene));
        }
        return verdict;
    }

    /**
     * 检测策略。首版固定返回"待检"：没有平台接口就不假装检测过（D-083）。
     * <p>接入时覆写本方法即可，勿在调用方另写拦截逻辑。
     */
    protected Verdict detect(String scene, String text) {
        return new Verdict(PENDING, "内容安全接口未接入，暂存待检");
    }

    private String targetTypeOf(String scene) {
        return switch (scene) {
            case SCENE_BOOK_APPLICATION -> "book_application";
            case SCENE_GAP -> "gap";
            default -> "content_submission";
        };
    }
}
