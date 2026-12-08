package com.howagentic.chapter06.exp65.contract;

/**
 * 规范化后的事件（对应 Python 版 normalize_order 的返回）：
 * 只含 order_id / version / amount_cents / status，金额为整数分。
 */
public record Row(String orderId, int version, long amountCents, String status) {
}
