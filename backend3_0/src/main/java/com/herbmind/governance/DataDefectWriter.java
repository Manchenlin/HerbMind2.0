package com.herbmind.governance;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * {@code data_defect} 的唯一写者（docs/05 §5.7.2、§19.5）。
 * <p>M-10 的 R7（出处不全）调用本类；M-07／M-05 的组装与质检返工也走这里。
 * 同一单元已有"待返工"的同类缺陷时不重复插入，避免重复提问把返工队列刷满。
 */
@Service
public class DataDefectWriter {

    public static final String KIND_MISSING_SOURCE = "出处不全";

    private final JdbcTemplate jdbc;

    public DataDefectWriter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void recordMissingSource(String bookId, String unitId, String detail) {
        Integer pending = jdbc.queryForObject("SELECT count(*) FROM data_defect"
                        + " WHERE unit_id = ? AND kind = ? AND status = '待返工'",
                Integer.class, unitId, KIND_MISSING_SOURCE);
        if (pending != null && pending > 0) {
            return;
        }
        jdbc.update("INSERT INTO data_defect (id, kind, book_id, unit_id, detail)"
                        + " VALUES (?, ?, ?, ?, ?)",
                UUID.randomUUID().toString(), KIND_MISSING_SOURCE, bookId, unitId, detail);
    }
}
