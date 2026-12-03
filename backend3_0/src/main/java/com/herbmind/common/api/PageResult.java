package com.herbmind.common.api;

import java.util.List;

/**
 * 分页结果（docs/05 §10.1）：{@code size} 上限 100，正文单元页上限 40。
 */
public record PageResult<T>(List<T> list, long total, int page, int size) {

    public static final int MAX_SIZE = 100;

    public static <T> PageResult<T> of(List<T> list, long total, int page, int size) {
        return new PageResult<>(list, total, page, size);
    }

    public static <T> PageResult<T> empty(int page, int size) {
        return new PageResult<>(List.of(), 0L, page, size);
    }
}
