package com.herbmind.ingestion.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 章节树节点（docs/05 IP-03）。
 * <p>多级：1＝章／篇，2＝节，3＝"一、"式小节；允许跳级。{@code seq} 同级从 1 起连续（DI-19）。
 * 单元挂在它所处的章节点上，{@code content_unit.seq} 即在该节点内的篇内序号。
 */
public final class ChapterNode {

    private final String name;
    private final int level;
    private final ChapterNode parent;
    private final List<ChapterNode> children = new ArrayList<>();
    private final List<UnitDraft> units = new ArrayList<>();

    private int seq;
    private String id;

    public ChapterNode(String name, int level, ChapterNode parent) {
        this.name = name;
        this.level = level;
        this.parent = parent;
    }

    public String name() {
        return name;
    }

    public int level() {
        return level;
    }

    public ChapterNode parent() {
        return parent;
    }

    public List<ChapterNode> children() {
        return children;
    }

    public List<UnitDraft> units() {
        return units;
    }

    public int seq() {
        return seq;
    }

    public void seq(int seq) {
        this.seq = seq;
    }

    public String id() {
        return id;
    }

    public void id(String id) {
        this.id = id;
    }

    /** 树的路径，如 {@code 第二篇 各论/第一节 例方举要}；用于冲突清单的来源标注。 */
    public String path() {
        return parent == null ? name : parent.path() + "/" + name;
    }

    /** 最近的、有名字的一级祖先名，即"篇名"；卷首自己就是一级章。 */
    public String volumeName() {
        ChapterNode node = this;
        while (node.parent != null) {
            node = node.parent;
        }
        return node.name;
    }
}
