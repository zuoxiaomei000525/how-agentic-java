package com.howagentic.chapter05.experiment;

import java.util.List;
import java.util.Map;

import com.howagentic.chapter05.feya.Engine;
import com.howagentic.chapter05.model.Message;

/**
 * 实验 5-5「记忆整理」的 Java 侧接口占位。
 *
 * <p><b>背景</b>：Python 版 5-5_memory_writer 用 transformers / PyTorch 对
 * Qwen3-4B 做 LoRA 微调，训练专职记忆整理模型（数据构造、基线对照、训练与
 * 推理服务）。Java 生态没有主流深度学习微调框架，因此该实验在 Java 版中
 * <b>保留 Python 原样</b>（见 docs/5-5-memory-writer-python/），不做转换。
 *
 * <p><b>Java 侧占位</b>：这里定义「记忆整理」的功能接口，并提供调用外部 LLM
 * 做摘要式整理的简化实现（{@link ApiMemoryOrganizer}），演示同一职责如何在
 * Java 中落地——把「当前消息 + 已有记忆 + 近期原话」整理为带来源的候选。
 */
public interface MemoryOrganizer {

    /** 整理结果：proposals 为通过校验的候选（含暂存/确认状态），rejected 为被拒条目。 */
    record OrganizeResult(List<Map<String, Object>> proposals, List<Map<String, Object>> rejected) {
    }

    /**
     * 从一条用户消息提出记忆候选。
     *
     * @param runId     运行编号（记录调用）
     * @param source    用户原话消息
     * @param scope     当前事项范围
     * @param autoSave  是否跳过人工确认直接写入
     */
    OrganizeResult organize(String runId, Message source, String scope, boolean autoSave);

    /**
     * LLM 摘要式整理的简化实现：复用 Feya 的 Engine.extract 管线
     * （整理提示 + 字段/原文校验 + 候选暂存），对应 Python 版
     * memory_writer.py 的提示模板与 validate 校验。
     */
    final class ApiMemoryOrganizer implements MemoryOrganizer {
        private final Engine engine;

        public ApiMemoryOrganizer(Engine engine) {
            this.engine = engine;
        }

        @Override
        @SuppressWarnings("unchecked")
        public OrganizeResult organize(String runId, Message source, String scope, boolean autoSave) {
            Map<String, Object> result = engine.extract(runId, source, scope, autoSave);
            return new OrganizeResult((List<Map<String, Object>>) result.get("proposals"),
                    (List<Map<String, Object>>) result.get("rejected"));
        }
    }
}
