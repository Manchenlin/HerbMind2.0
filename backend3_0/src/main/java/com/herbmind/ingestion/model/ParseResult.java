package com.herbmind.ingestion.model;

import java.util.List;

/**
 * 解析结果（docs/05 IP-01／IP-02）。
 *
 * @param blocks          段落流，标题与正文按原顺序排列
 * @param fragmentCount   碎片段数：目录行、纯页码、孤立标点，不入库
 * @param dedupCount      去重段数（IP-02）
 * @param directoryTitles 目录块里登记的篇／节标题，供质检核对"目录所列是否都建了树"
 */
public record ParseResult(List<Block> blocks, int fragmentCount, int dedupCount, List<String> directoryTitles) {
}
