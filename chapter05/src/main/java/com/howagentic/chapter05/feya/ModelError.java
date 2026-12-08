package com.howagentic.chapter05.feya;

/**
 * 模型调用异常，对应 engine.py 的 ModelError。
 * 语义：调用被拒绝或回复不完整，且「不自动重试」——保留记录后向用户说明。
 */
public class ModelError extends RuntimeException {

    public ModelError(String message) {
        super(message);
    }

    public ModelError(String message, Throwable cause) {
        super(message, cause);
    }
}
