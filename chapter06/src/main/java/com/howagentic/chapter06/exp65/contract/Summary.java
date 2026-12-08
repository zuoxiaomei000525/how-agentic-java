package com.howagentic.chapter06.exp65.contract;

/**
 * 汇总结果（对应 Python 版 summarize 的返回）：六个整数字段，
 * paid_cents / refund_cents 为分，net_cents 允许为负。
 */
public record Summary(int paidOrders, int refundedOrders, long paidCents,
                      long refundCents, long netCents, int conflictOrders) {
}
