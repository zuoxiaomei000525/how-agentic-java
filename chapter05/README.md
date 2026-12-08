# 第 5 章 智能体记忆（Java / Spring AI 版）

> Python 版对应目录：`code/how-agentic/code/chapter05/`
> 正文：[[学习/课程/How-Agentic-从零开始设计智能体/05-智能体记忆]]

本章围绕个人助手 Feya 讲解记忆系统的写入、版本管理、检索与原文回查，并用 5-1 至 5-6
六个专题实验拆解记忆设计问题。Java 版保留全部**机制与实验结构**，把 Python 的
SQLite 存储换成内存实现、把 tiktoken 换成字符近似估算，模型调用统一走 Spring AI。

## 模块结构

```text
chapter05/src/main/java/com/howagentic/chapter05/
├── MemoryApplication.java        入口（Spring Boot ApplicationRunner）
├── feya/                         Feya 个人助手：Store（存储）/ TemporalMemory（时间记忆）/
│                                  Engine（整理与回答）/ ModelProvider（模型调用）/
│                                  FeyaDemo（离线演示）等
├── experiment/                   5-1~5-4 专题实验的算法与运行入口
│   ├── HistoryReading / HistoryReadingRunner   实验 5-1 历史读取
│   ├── TemporalExperiment                      实验 5-2 时间与版本
│   ├── RelationLinking / RelationRetrieval / RelationRunner   实验 5-3 关联读取
│   ├── SummaryGenerator / SummaryProtocol / ReadbackRunner    实验 5-4 摘要回读
│   └── MemoryOrganizer          实验 5-5 的 Java 侧接口占位（训练保留 Python）
├── common/                      JsonUtil / TokenEstimator / TextTerms 工具
└── model/                       记录类（Session / Message / Memory / TemporalEvent 等）
```

实验 5-5（记忆整理模型 LoRA 微调）与 5-6（自主设计记忆扩展）不提供 Java 实现，
原因见下文「保留 Python 的实验」。

## 环境要求

- JDK 17+、Maven 3.9+
- OpenAI 兼容模型服务（默认 DeepSeek）；不配置 API Key 也能运行全部离线演示

## 配置

环境变量（缺省见 `src/main/resources/application.yml`）：

| 变量 | 说明 | 缺省 |
| --- | --- | --- |
| `BOOK_BASE_URL` | 模型服务地址（OpenAI 兼容接口） | `https://api.deepseek.com/v1` |
| `BOOK_API_KEY` | 模型 API Key | 空（离线演示不需要） |
| `BOOK_MODEL` | 模型名 | `deepseek-chat` |
| `HOWAGENTIC_CH05_RUN_LLM` | 启动演示中是否调用模型（也可用 `--howagentic.chapter05.run-llm=true`） | `false` |
| `HOWAGENTIC_CH05_DATA_DIR` | 演示运行的数据目录（Feya 记忆库与运行记录；当前为内存实现，仅作约定） | `./runs/chapter05` |
| `FEYA_WRITER_URL` | 实验 5-5 本地整理模型服务地址（Python 微调实验保留原样，仅占位说明） | `http://127.0.0.1:18791/v1` |
| `FEYA_WRITER_TOKEN` | 5-5 本地整理模型服务 Token | 空 |

## 运行

在 `chapter05` 目录下：

```bash
mvn spring-boot:run                # 默认：离线演示（不调用模型，全部可离线跑通）
# 配置 BOOK_API_KEY 后追加模型调用环节（Feya 真实回答 + 记忆整理）：
mvn spring-boot:run -Dspring-boot.run.arguments=--howagentic.chapter05.run-llm=true
```

默认演示按顺序输出五个部分，对应各实验入口（均由 `MemoryApplication` 的
`ApplicationRunner` 聚合，无需 Web 服务器）：

| 输出顺序 | 实验 / 入口方法 | 说明 |
| --- | --- | --- |
| 1 | Feya 跨会话记忆（`FeyaDemo.run`） | 通用偏好保存、范围隔离、版本更新、未决事项、原文回查 |
| 2 | 实验 5-2（`TemporalExperiment.resolveDemo`） | 同一安排在不同「生效日 + 收到日」下的适用版本 |
| 3 | 实验 5-1（`HistoryReadingRunner.demo`） | 固定 6 题 × 3 种读取条件 × 2 次重复的证据覆盖诊断 |
| 4 | 实验 5-3（`RelationRunner.demo`） | content 检索 vs oracle 关联图的选择差异 |
| 5 | 实验 5-4（`ReadbackRunner.demo`） | 规划器请求构造 + 回读选择（命中行 + 同会话相邻行 + 预算控制） |

各 Runner 还提供真实模型调用路径（需配置 `BOOK_API_KEY`），可自行在代码中调用：
`HistoryReadingRunner.executeJobs`、`RelationRunner.executeLinks / executeAnswers`、
`ReadbackRunner.executeSummaries / executeQa`（对应 Python 版 run.py / qa.py 的模型阶段）。

## 内置样例数据

离线演示使用随代码提供的小型样例数据（`src/main/resources/data/`），与 Python 版同一
数据源（LoCoMo 公开数据集，固定 commit、校验 SHA-256）：

| 文件 | 用途 | 来源 |
| --- | --- | --- |
| `history_dev.json` | 实验 5-1（会话 conv-47 / conv-48，6 题） | Python 5-1 `prepare.py` 生成的 `dev.json`，原样复刻 |
| `relation_dev.json` | 实验 5-3（会话 conv-47，27 题：19 multi + 8 single） | Python 5-3 `dataset.py` 的 `extract()`，原样复刻 |
| `readback_demo.json` | 实验 5-4（合成会话 conv-01，仅离线演示用） | Java 版专用演示会话（笔记本电脑 + 编程话题） |

> 数据生成脚本逻辑与 Python 版一致（`SELECTED = {6: [45,32,120], 7: [19,21,115]}` 等），
> 如需重新生成，可在联网环境按 Python 原版 `prepare.py` / `dataset.py` 的逻辑执行。

## 对照正文阅读

1. **记忆的写入与版本**：`Store.writeMemory`（同一 key+scope 的版本链、superseded / historical
   状态）对照正文「记忆写入」与 `store.py._write`；`FeyaDemo` 第 2/3 步演示改口后的版本更新。
2. **时间与版本（5-2）**：`TemporalMemory.resolve` 用「生效日期 + 收到日期」双条件挑选适用
   版本（迟到与预告都能正确处理），对照正文「时间记忆」与 `temporal.py.resolve`。
3. **历史读取（5-1）**：`HistoryReading.select` 的 recent / full / retrieved 三种条件与词法
   打分公式（IDF + 长度归一化）逐行对应 `reading.py`。
4. **关联读取（5-3）**：`RelationRetrieval` 的图干预（deleted / rewired / oracle）、预算化检索
   队列（seed → neighbor → ranked_fill）对应 `retrieval.py`；Java 用 `Random` 序列与 Python
   不同，仅保持「度数不变」的语义一致。
5. **摘要回读（5-4）**：`SummaryProtocol.readback` 的「命中行 + 同会话相邻行 + 输入预算」
   选择逻辑对应 `protocol.py`；self_check 与 readback 共用同一提示、只差
   `original_records` 字段，保证对照公平。
6. **Feya 全流程**：`Engine.extract`（整理提示 + 字段/原文校验 + 候选暂存）与
   `Store.decide`（人工确认后写入）对照 `engine.py` / `app.py` 的记忆整理与确认界面。

## 保留 Python 的实验

- **实验 5-5（记忆整理模型微调）**：Python 版用 transformers / PyTorch 对
  Qwen3-4B 做 LoRA 监督微调，训练专职记忆整理模型。Java 生态没有等价的深度学习
  微调框架，故**保留 Python 原样、不做转换**（与顶层 README 第 8 / 9 章原则一致）。
  说明见 [`docs/5-5-memory-writer-python/`](docs/5-5-memory-writer-python/README.md)；
  Java 侧仅提供 `MemoryOrganizer` 接口占位（`ApiMemoryOrganizer` 用外部 LLM 演示同一职责）。
- **实验 5-6（为 Feya 增加一项记忆能力）**：Python 版本就是「设计 + 自主实现」实验，
  `5-6_profile_memory/` 只存放设计材料（用户画像参考、验收思路），没有可运行代码；
  Java 版同理不提供实现，学习时可直接基于本模块 `feya/` 的代码做扩展。
