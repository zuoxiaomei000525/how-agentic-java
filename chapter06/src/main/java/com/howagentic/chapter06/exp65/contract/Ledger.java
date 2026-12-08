package com.howagentic.chapter06.exp65.contract;

import java.util.List;

/**
 * 账本（对应 Python 版 build_ledger 的返回）：
 * orders 按 order_id 排序，conflicts 为冲突订单 ID 的排序列表。
 */
public record Ledger(List<Row> orders, List<String> conflicts) {
}
