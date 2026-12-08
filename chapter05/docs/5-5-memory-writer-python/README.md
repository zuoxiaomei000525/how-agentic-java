# 实验 5-5：记忆整理模型微调（保留 Python 原版）

## 为什么 Java 版不转换本实验

Python 版 `5-5_memory_writer` 是深度学习实验：用 transformers / PyTorch 对
Qwen3-4B-Instruct-2507 做 **LoRA 监督微调**（约 3,303 万附加参数），训练专职的
「记忆整理」模型，并在 Feya 中对比训练前后的写入与后续回答。它依赖独立的
Linux GPU 环境、专属依赖清单（transformers / peft / datasets 等）与训练数据管线。

Java 生态没有等价的深度学习微调框架，强行转换既无法复现训练，也无法等价验证
LoRA 效果。因此本实验在 Java 版中**保留 Python 原样**，不做转换，与顶层
`how-agentic-java/README.md` 第 8 / 9 章「保留 Python」的处理原则一致。

## 学习路径

1. 完整实验（数据构造、基线对照、LoRA 训练、Feya 接入）请直接在 Python 原版中运行：
   - 原版目录：`/Users/wangwq/ai-workspace/code/how-agentic/code/chapter05/5-5_memory_writer/`
   - 从 [README.md](../../../../how-agentic/code/chapter05/5-5_memory_writer/README.md) 开始，
     按 [ENVIRONMENT.md](../../../../how-agentic/code/chapter05/5-5_memory_writer/ENVIRONMENT.md)
     准备独立环境与 GPU。
2. Java 侧的职责对应关系：`com.howagentic.chapter05.feya.Engine.extract`（整理提示 +
   字段/原文校验 + 候选暂存）对应 Python `memory_writer.py` 的提示模板与 `validate` 校验；
   `com.howagentic.chapter05.experiment.MemoryOrganizer` 接口（含 `ApiMemoryOrganizer`
   简化实现）演示同一职责在 Java 中的落地——用外部 LLM 做摘要式整理，而不是训练本地模型。

## 说明

- Java 版不提供训练代码，也不提供已训练适配器；若想对比「训练前后」的差异，
  请运行 Python 版训练并按其 [RESULTS.md](../../../../how-agentic/code/chapter05/5-5_memory_writer/RESULTS.md) 观察。
- `application.yml` 中的 `FEYA_WRITER_URL` / `FEYA_WRITER_TOKEN` 仅作占位说明，
  指向 Python 版本地整理模型服务地址（`serve.py`，默认 `http://127.0.0.1:18791/v1`）。
