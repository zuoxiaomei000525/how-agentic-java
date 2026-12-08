package com.howagentic.chapter05.model;

import java.util.List;

/**
 * 回答结果，对应 engine.py Engine.respond() 的返回：
 * {text, mode, memories, reads, recent_message_ids, snapshot}。
 */
public record AnswerResult(
        String text,
        String mode,
        List<MemoryView> memories,
        List<Message> reads,
        List<String> recentMessageIds,
        String snapshot) {
}
