package com.howagentic.chapter05.feya;

import java.util.Map;

import com.howagentic.chapter05.model.Message;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/**
 * 原文回查工具 read_source，对应 engine.py 中随请求下发的函数定义。
 *
 * <p>每次 {@link Engine#respond} 开始前会通过 {@link #setAllowed} 锁定
 * 「当前可读范围」的用户消息表（与 Python 的 allowed 字典一致）；
 * 模型调用该工具时按 source_id 回查原话，超出范围的编号返回错误体。
 *
 * <p>工具以 {@link Tool} / {@link ToolParam} 声明，Spring AI 的
 * {@code ToolCallbacks.from()} 会把它转成可执行、可生成 JSON schema 的
 * {@code ToolCallback}，与第 1 章的 ManualAgentLoop 用法一致。
 */
@Component
public class ReadSourceTool {

    private Map<String, Message> allowed = Map.of();

    /** 锁定本次回答可读取的来源（对应 Python 的 allowed）。 */
    public void setAllowed(Map<String, Message> allowed) {
        this.allowed = allowed == null ? Map.of() : allowed;
    }

    @Tool(name = "read_source", description = "读取当前范围内的一条历史原话，核实细节或措辞。")
    public Object readSource(@ToolParam(description = "当前范围内的一条历史原话的编号") String source_id) {
        Message source = allowed.get(source_id);
        if (source == null) {
            return Map.of("error", "来源不在当前可读范围内");
        }
        return source;
    }
}
