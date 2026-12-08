package com.howagentic.chapter05.common;

/**
 * 近似 token 估算器。
 *
 * <p>Python 版使用 tiktoken 的 cl100k_base 编码做输入长度估算（5-1/5-3/5-4 的预算控制）。
 * Java 侧没有主流 tiktoken 等价库，这里用「字符数 ÷ 4」的线性近似替代，
 * 仅用于预算判断与诊断展示，不作为精确计费口径（README 与代码注释中均已说明）。
 * 估算值偏差不影响算法结构：仍是「同一份请求文本 → 一个数字」的预算比较。
 */
public final class TokenEstimator {

    private TokenEstimator() {
    }

    /** 估算一段文本的 token 数：按 CJK 字符一个算一个、其余按字符数 / 4 的混合近似。 */
    public static int estimate(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int cjk = 0;
        int other = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '\u4e00' && c <= '\u9fff') {
                cjk++;
            } else {
                other++;
            }
        }
        return cjk + (int) Math.ceil(other / 4.0);
    }

    /** 估算一段 JSON 文本的 token 数（对应 tiktoken 对 json.dumps(...) 结果的估算）。 */
    public static int estimateJson(Object value) {
        return estimate(JsonUtil.toJson(value));
    }
}
