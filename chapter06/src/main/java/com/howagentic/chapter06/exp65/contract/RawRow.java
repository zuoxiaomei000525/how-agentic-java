package com.howagentic.chapter06.exp65.contract;

/**
 * 原始输入行（对应 Python 版 normalize_order 接收的 dict）。
 * 字段与约定一致：order_id/version/amount/status，缺失字段为 null。
 * 候选文件只能读取这些字段，不能改写（Python 版通过入参校验保证输入不变，
 * Java record 天然不可变）。
 */
public record RawRow(String orderId, Object version, Object amount, Object status) {

    public static RawRow of(java.util.Map<String, Object> map) {
        return new RawRow(
                (String) map.get("order_id"),
                map.get("version"),
                map.get("amount"),
                map.get("status"));
    }
}
