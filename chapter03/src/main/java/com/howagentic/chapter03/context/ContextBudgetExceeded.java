package com.howagentic.chapter03.context;

/**
 * 必选输入（当前轮次 + 已确认约束 + 系统提示）超出输入预算时抛出的错误。
 * 对应 Python 版 context.py 的 {@code ContextBudgetExceeded}：
 * 程序宁可明确停止，也不静默截断工具结果或编造回答。
 */
public class ContextBudgetExceeded extends RuntimeException {

    public ContextBudgetExceeded(String message) {
        super(message);
    }
}
