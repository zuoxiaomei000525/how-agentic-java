package com.howagentic.chapter05.model;

import java.util.List;

/**
 * 时间记忆查询结果，对应 temporal.py memories() 返回的二元组
 * {@code (records, results)}：records 是可直接进入模型输入的记忆视图列表，
 * results 是每个安排标识的解析明细。
 */
public record TemporalQueryResult(
        List<MemoryView> records,
        List<Resolution> resolutions) {
}
