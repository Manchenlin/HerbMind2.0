package com.herbmind.account;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 复习间隔配置（FR-409、docs/06 §7.2）。
 * <p>六档对应 {@code review_item.interval_index} 0～5，默认 1／2／4／7／15／30 天。
 * 改配置只影响新写入的到期时间，历史记录按写入时的档位解释。
 */
@Component
@ConfigurationProperties(prefix = "review")
public class ReviewScheduleProperties {

    private List<Integer> intervalsDays = List.of(1, 2, 4, 7, 15, 30);

    public List<Integer> getIntervalsDays() {
        return intervalsDays;
    }

    public void setIntervalsDays(List<Integer> intervalsDays) {
        this.intervalsDays = intervalsDays;
    }

    /** 最高档位，也是"封顶 30 天"的落点；配置为空时退回 0。 */
    public int maxIndex() {
        return intervalsDays.isEmpty() ? 0 : intervalsDays.size() - 1;
    }

    public int daysAt(int index) {
        int bounded = Math.max(0, Math.min(index, maxIndex()));
        return intervalsDays.get(bounded);
    }
}
