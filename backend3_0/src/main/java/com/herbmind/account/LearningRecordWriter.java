package com.herbmind.account;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

/**
 * 学习记录的写入口（M-12，docs/05 §11.5、§11.11、§12.3）。
 * <p>{@code attempt} 与 {@code review_item} 的唯一写者是 M-12；M-09 判分时调用本类，
 * 同事务写入作答并按间隔规则推进复习档位，不直接写这两张表。
 * <ul>
 *   <li>答错才进复习：首次答错建条目（档位 0），已有条目回退一档、下限 0。</li>
 *   <li>答对只推进已有条目（+1、封顶 5）；没有条目说明这题从未答错，不新建。</li>
 *   <li>{@code due_at = 现在 + 该档天数}；改配置不影响历史条目已写入的档位。</li>
 * </ul>
 */
@Component
public class LearningRecordWriter {

    private final JdbcTemplate jdbc;
    private final ReviewScheduleProperties schedule;

    public LearningRecordWriter(JdbcTemplate jdbc, ReviewScheduleProperties schedule) {
        this.jdbc = jdbc;
        this.schedule = schedule;
    }

    /** 复习条目变化；{@code hasItem=false} 表示本次作答没有产生或推进复习条目。 */
    public record ReviewChange(boolean hasItem, Integer intervalIndex, Integer intervalDays,
                               OffsetDateTime dueAt) {
        public static ReviewChange none() {
            return new ReviewChange(false, null, null, null);
        }
    }

    /**
     * 写一条作答并更新复习排期，二者在同一事务内完成。
     *
     * @param objectType 复习对象类型，M-09 传 {@code content_unit}
     * @param objectId   复习对象标识，即题目首个依据单元
     */
    @Transactional
    public ReviewChange record(String userId, String questionId, String answer, boolean correct,
                               String objectType, String objectId) {
        jdbc.update("INSERT INTO attempt (id, user_id, question_id, answer, is_correct)"
                        + " VALUES (?, ?, ?, ?, ?)",
                UUID.randomUUID().toString(), userId, questionId, answer, correct);

        return correct ? advance(userId, objectType, objectId) : demote(userId, objectType, objectId);
    }

    private ReviewChange advance(String userId, String objectType, String objectId) {
        Optional<ReviewRow> existing = findItem(userId, objectType, objectId, true);
        if (existing.isEmpty()) {
            return ReviewChange.none();
        }
        int index = Math.min(existing.get().intervalIndex() + 1, schedule.maxIndex());
        return apply(existing.get().id(), index);
    }

    private ReviewChange demote(String userId, String objectType, String objectId) {
        // 首次答错并发提交时，两条事务都会走到“无行”分支；用 upsert 让第二条约到唯一键上，
        // 而不是抛 500。已有条目同样在冲突分支回退一档。
        OffsetDateTime now = OffsetDateTime.now();
        Integer index = jdbc.queryForObject(
                "INSERT INTO review_item (id, user_id, object_type, object_id,"
                        + " interval_index, due_at, updated_at) VALUES (?, ?, ?, ?, 0, ?, ?)"
                        + " ON CONFLICT (user_id, object_type, object_id) DO UPDATE"
                        + " SET interval_index = GREATEST(review_item.interval_index - 1, 0),"
                        + " updated_at = now()"
                        + " RETURNING interval_index",
                Integer.class,
                UUID.randomUUID().toString(), userId, objectType, objectId,
                now.plusDays(schedule.daysAt(0)), now);
        int actualIndex = index == null ? 0 : index;
        OffsetDateTime dueAt = OffsetDateTime.now().plusDays(schedule.daysAt(actualIndex));
        jdbc.update("UPDATE review_item SET due_at = ?"
                        + " WHERE user_id = ? AND object_type = ? AND object_id = ?",
                dueAt, userId, objectType, objectId);
        return new ReviewChange(true, actualIndex, schedule.daysAt(actualIndex), dueAt);
    }

    private ReviewChange apply(String id, int index) {
        OffsetDateTime dueAt = OffsetDateTime.now().plusDays(schedule.daysAt(index));
        jdbc.update("UPDATE review_item SET interval_index = ?, due_at = ?, updated_at = ?"
                + " WHERE id = ?", index, dueAt, OffsetDateTime.now(), id);
        return new ReviewChange(true, index, schedule.daysAt(index), dueAt);
    }

    private Optional<ReviewRow> findItem(String userId, String objectType, String objectId,
                                         boolean forUpdate) {
        String sql = "SELECT id, interval_index, due_at FROM review_item"
                + " WHERE user_id = ? AND object_type = ? AND object_id = ?"
                + (forUpdate ? " FOR UPDATE" : "");
        return jdbc.query(sql, (rs, i) -> new ReviewRow(rs.getString("id"),
                        rs.getInt("interval_index"),
                        rs.getObject("due_at", OffsetDateTime.class)),
                userId, objectType, objectId).stream().findFirst();
    }

    private record ReviewRow(String id, int intervalIndex, OffsetDateTime dueAt) {
    }
}
