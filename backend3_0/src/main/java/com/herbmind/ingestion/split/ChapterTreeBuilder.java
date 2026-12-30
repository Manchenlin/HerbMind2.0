package com.herbmind.ingestion.split;

import com.herbmind.ingestion.model.Block;
import com.herbmind.ingestion.model.ChapterNode;
import com.herbmind.ingestion.model.UnitDraft;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * IP-03 切分建树（docs/05 §19.2）。
 * <p>三条硬规则：
 * <ol>
 *   <li>首个章级标题之前的内容挂自动生成的一级章「卷首」，不并入首章（D-073）；
 *       {@code content_unit.chapter_id} 非空，散段无处安放，并入首章又会让篇内序号从非正文段起编。</li>
 *   <li>标题层级由 {@code chapter/heading_rules.csv} 声明：1＝章／篇，2＝节，3＝"一、"式小节，"（一）"为第 4 级；
 *       md 底本则由 {@code #} 的个数直接给出。建树用栈，允许跳级（有章无节时，"一、"直接挂到章下）。</li>
 *   <li>重复出现的祖先标题（页眉／页脚）不移动当前位置。真实底本每页重复"第二章…"，
 *       若按普通标题处理，会把当前位置重置回章根，后续段落全挂到章而不是节。</li>
 * </ol>
 */
public class ChapterTreeBuilder {

    public static final String VOLUME_HEAD = "卷首";

    public List<ChapterNode> build(List<Block> blocks) {
        List<ChapterNode> roots = new ArrayList<>();
        Deque<ChapterNode> stack = new ArrayDeque<>();

        for (Block block : blocks) {
            switch (block.type()) {
                case HEADING -> {
                    int level = block.level();
                    if (isAncestorHeading(stack, block.text(), level)) {
                        continue;
                    }
                    while (!stack.isEmpty() && stack.peek().level() >= level) {
                        stack.pop();
                    }
                    ChapterNode parent = stack.peek();
                    if (parent == null && level > 1) {
                        parent = currentChapter(roots, stack);
                    }
                    List<ChapterNode> siblings = parent == null ? roots : parent.children();
                    ChapterNode node = findSibling(siblings, block.text(), level);
                    if (node == null) {
                        node = new ChapterNode(block.text(), level, parent);
                        siblings.add(node);
                    }
                    stack.push(node);
                }
                case PARAGRAPH -> {
                    ChapterNode current = currentChapter(roots, stack);
                    current.units().add(new UnitDraft(current, current.units().size() + 1, block.text()));
                }
                case COMPOSITION -> {
                    ChapterNode current = currentChapter(roots, stack);
                    if (!current.units().isEmpty()) {
                        current.units().get(current.units().size() - 1).appendComposition(block.text());
                    } else {
                        current.units().add(new UnitDraft(current, 1, block.text()));
                    }
                }
            }
        }
        assignSeq(roots);
        return roots;
    }

    private ChapterNode currentChapter(List<ChapterNode> roots, Deque<ChapterNode> stack) {
        if (stack.isEmpty()) {
            ChapterNode volume = findSibling(roots, VOLUME_HEAD, 1);
            if (volume == null) {
                volume = new ChapterNode(VOLUME_HEAD, 1, null);
                roots.add(0, volume);
            }
            stack.push(volume);
        }
        return stack.peek();
    }

    /** 栈中已有同层同名节点：不是新节点，而是页眉／页脚的重复，保持当前位置不动。 */
    private boolean isAncestorHeading(Deque<ChapterNode> stack, String name, int level) {
        for (ChapterNode node : stack) {
            if (node.level() == level && node.name().equals(name)) {
                return true;
            }
        }
        return false;
    }

    private ChapterNode findSibling(List<ChapterNode> siblings, String name, int level) {
        return siblings.stream()
                .filter(n -> n.level() == level && n.name().equals(name))
                .findFirst()
                .orElse(null);
    }

    private void assignSeq(List<ChapterNode> nodes) {
        int seq = 1;
        for (ChapterNode node : nodes) {
            node.seq(seq++);
            assignSeq(node.children());
        }
    }

    /** 先序展开：章自身的段落在其子节之前，与阅读顺序一致。 */
    public void flatten(List<ChapterNode> roots, List<ChapterNode> out) {
        for (ChapterNode root : roots) {
            out.add(root);
            flatten(root.children(), out);
        }
    }
}
