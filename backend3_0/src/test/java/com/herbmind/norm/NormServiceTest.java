package com.herbmind.norm;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T-03 归一验收集（对应 {@code track/exp/norm/test_normalize.py}）。
 * <p>只测负例不够：关掉全部转换，负例也会全过，所以正例与顺序用例必须同时在。
 */
class NormServiceTest {

    private final NormService norm = new NormService();

    /** 形似但非等价：归一后必须不相等。 */
    private static final List<String[]> MUST_NOT_MERGE = List.of(
            new String[]{"乾薑", "乾隆"},
            new String[]{"白朮", "白木"},
            new String[]{"已", "己"},
            new String[]{"己", "巳"},
            new String[]{"桂枝汤", "桂枝"},
            new String[]{"桂枝汤", "桂枝加桂汤"},
            new String[]{"桂枝汤", "桂枝芍药知母汤"},
            new String[]{"桂枝汤", "桂枝汤方"},
            new String[]{"小柴胡汤", "柴胡桂枝汤"},
            new String[]{"麻黄汤", "麻黄附子细辛汤"},
            new String[]{"四逆汤", "四逆散"},
            new String[]{"白虎汤", "白虎加人参汤"},
            new String[]{"大承气汤", "小承气汤"},
            new String[]{"小承气汤", "调胃承气汤"},
            new String[]{"茯苓", "茯神"},
            new String[]{"川芎", "川穹"},
            new String[]{"桂枝", "桂技"},
            new String[]{"附子", "付子"},
            new String[]{"太阳中风", "太阳伤寒"},
            new String[]{"少阳病", "少阴病"},
            new String[]{"生地黄", "熟地黄"},
            new String[]{"甘草", "炙甘草"},
            new String[]{"人参", "党参"},
            new String[]{"半夏", "法夏"},
            new String[]{"黄连", "黄柏"},
            new String[]{"大枣", "大棗核"});

    /** 同词异写：归一后必须相等。 */
    private static final List<String[]> MUST_MERGE = List.of(
            new String[]{"桂枝湯", "桂枝汤"},
            new String[]{"白朮", "白术"},
            new String[]{"麻黃", "麻黄"},
            new String[]{"人參", "人参"},
            new String[]{"當歸", "当归"},
            new String[]{"黃連", "黄连"},
            new String[]{"生薑", "生姜"},
            new String[]{"黃耆", "黄芪"},
            new String[]{"黄耆", "黄芪"},
            new String[]{"脈浮", "脉浮"},
            new String[]{"太陽中風", "太阳中风"},
            new String[]{"溫病條辨", "温病条辨"},
            new String[]{"傷寒論", "伤寒论"},
            new String[]{"乾薑", "干姜"},
            new String[]{"桂枝汤。", "桂枝汤"},
            new String[]{"桂枝 汤", "桂枝汤"},
            new String[]{"（桂枝汤）", "桂枝汤"},
            new String[]{"ＡＢＣ", "abc"},
            new String[]{"桂枝汤\u200b", "桂枝汤"},
            new String[]{"小柴胡湯", "小柴胡汤"});

    @Test
    @DisplayName("形似非等价不得合并")
    void mustNotMerge() {
        for (String[] pair : MUST_NOT_MERGE) {
            assertNotEquals(norm.normalize(pair[0]), norm.normalize(pair[1]),
                    pair[0] + " 与 " + pair[1] + " 被归一合并了");
        }
    }

    @Test
    @DisplayName("同词异写必须合并")
    void mustMerge() {
        for (String[] pair : MUST_MERGE) {
            assertEquals(norm.normalize(pair[0]), norm.normalize(pair[1]),
                    pair[0] + " -> " + norm.normalize(pair[0]) + " 与 "
                            + pair[1] + " -> " + norm.normalize(pair[1]) + " 归一后不等");
        }
    }

    @Test
    @DisplayName("词组白名单早于字级繁简")
    void orderSensitive() {
        assertEquals("乾隆", norm.normalize("乾隆"));
        assertEquals("乾隆年", norm.normalize("乾隆年"));
        assertEquals("著作", norm.normalize("著作"));
        assertEquals("显著", norm.normalize("显著"));
        assertEquals("干姜", norm.normalize("乾薑"));
    }

    @Test
    @DisplayName("幂等：对归一值再跑一次不变")
    void idempotent() {
        for (List<String[]> group : List.of(MUST_MERGE, MUST_NOT_MERGE)) {
            for (String[] pair : group) {
                String once = norm.normalize(pair[0]);
                assertEquals(once, norm.normalize(once), pair[0] + " 不幂等");
            }
        }
    }

    @Test
    @DisplayName("规则版本为 zh-norm-1.0")
    void version() {
        assertTrue("zh-norm-1.0".equals(norm.version()), "实际版本：" + norm.version());
    }
}
