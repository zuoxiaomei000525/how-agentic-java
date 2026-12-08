package com.howagentic.chapter05.model;

import java.util.List;

/**
 * 上下文快照，对应 engine.py Engine.snapshot() 的返回：
 * {scope, history, memories, temporal_query, temporal_resolution, sha256}。
 *
 * <p>sha256 是对 {history, memories, temporal_query} 的规范化 JSON 摘要，
 * 用于在回答结果中锚定「本次回答基于哪份输入」。
 */
public record Snapshot(
        String scope,
        List<Message> history,
        List<MemoryView> memories,
        TemporalQuery temporalQuery,
        List<Resolution> temporalResolution,
        String sha256) {
}
