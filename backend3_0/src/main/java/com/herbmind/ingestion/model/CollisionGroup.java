package com.herbmind.ingestion.model;

import java.util.List;

/** 碰撞组：显示值不同、归一值相同，差异无法由规则表逐字解释（DR-12）。 */
public record CollisionGroup(List<UnitDraft> units) {

    public UnitDraft displayA() {
        return units.get(0);
    }

    public UnitDraft displayB() {
        return units.get(1);
    }
}
