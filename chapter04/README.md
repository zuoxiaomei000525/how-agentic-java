# 第 4 章 知识与记忆（Java / Spring AI 版）

> Python 版对应目录：`code/how-agentic/code/chapter04/`
> 正文：[[学习/课程/How-Agentic-从零开始设计智能体/04-知识与记忆]]

本章在第 3 章旅行助手的基础上加入两件事：**本地资料检索**（RAG 的词项/向量/融合/重排
四种排序）与**跨会话偏好记忆**（用户确认后写入，新会话继续生效）。Java 版与 Python 版
保持同一套工具协议（`search_knowledge` / `read_source` / `read_memory` /
`propose_memory` / `read_plan` / `save_plan`）与同一条行动循环，核心类一一对应：

| Python 版文件 | Java 版类（`com.howagentic.chapter04.*`） | 说明 |
| --- | --- | --- |
| `knowledge.py` | `knowledge.KnowledgeService` | 文档读取、切分、BM25、回读、证据刷新 |
| `retrieval.py` / `fusion.py` | `knowledge.RetrievalRanker`、`RetrievalRankerFactory` | 四种排序模式 + RRF 融合 |
| `memory.py` | `memory.PreferenceMemory` | 跨会话偏好存储（confirm/current/版本/撤回） |
| `memory_review.py` | `memory.MemoryReview`、`MemoryTools` | 候选提出与用户逐项确认 |
| `context.py` | `context.TaskState`、`context.ContextWindow` | 约束状态与上下文预算（简化） |
| `harness.py` / `loop.py` | `agent.AgentLoop`、`agent.InputRefresher` | 手动行动循环 + 调用前输入刷新 |
| `plan_tools.py` | `tools.PlanTools` | 行程文件乐观锁读写 |
| `travel_tools.py` | `tools.TravelTools` | 读文件 + Tavily 网页搜索 |
| 实验脚本 `4-1/4-2/4-3` | `experiment.RetrievalExperiment` 等 | 三个实验与交互助手 |

## 环境要求

- JDK 17+、Maven 3.9+（依赖已缓存在 `/Users/wangwq/repository`，可离线编译）
- OpenAI 兼容模型服务（默认 DeepSeek），模型须支持 Chat Completions 原生工具调用
- 纯本地资料任务（实验 4-1）无需模型 API Key；实验 4-2/4-3 与助手模式需要

## 配置

环境变量（缺省见 `src/main/resources/application.yml`）：

| 变量 | 说明 | 缺省 |
| --- | --- | --- |
| `BOOK_BASE_URL` | 模型服务地址 | `https://api.deepseek.com/v1` |
| `BOOK_API_KEY` | 模型 API Key | 必填（4-2/4-3/assistant 模式） |
| `BOOK_MODEL` | 模型名 | `deepseek-chat` |
| `BOOK_EMBEDDING_MODEL` | 模型 embedding 服务名；配置后 dense 检索走真实接口，留空用内存近似 | 留空 |
| `TAVILY_API_KEY` | Tavily 搜索 Key（网页搜索用，可留空） | 留空 |
| `RETRIEVAL_MODE` | 默认检索模式 | `lexical` |
| `HOWAGENTIC_KNOWLEDGE_DIR` / `HOWAGENTIC_DOCUMENTS_DIR` | 资料目录 | `./src/main/resources/…` |
| `HOWAGENTIC_OUTPUT_DIR` | 输出目录 | `./runs` |
| `HOWAGENTIC_USER_ID` / `HOWAGENTIC_TRIP` | 记忆作用范围 | `reader` / `hangzhou` |

## 运行

在 `chapter04` 目录下：

```bash
# 实验 4-1：检索对比（无需模型 Key；--case tea/history/station/all，--modes 逗号分隔）
mvn spring-boot:run -Dspring-boot.run.arguments="--mode=retrieval --case=tea --modes=lexical,dense"
mvn spring-boot:run -Dspring-boot.run.arguments="--mode=retrieval --modes=lexical,dense,hybrid,rerank --query=想了解运河生活的地方"

# 实验 4-2：让回答有据可查（默认三题全跑；--question east_station/canal_history/missing_live_status）
mvn spring-boot:run -Dspring-boot.run.arguments="--mode=rag --question=east_station"

# 实验 4-3：记忆怎样影响下一次建议（交互；--replay 按 dialogue.json 回放，--once 只跑一轮）
mvn spring-boot:run -Dspring-boot.run.arguments="--mode=memory --replay"

# travel_assistant 交互 CLI（/walk /budget /return 命令 + /new /memory /quit）
mvn spring-boot:run -Dspring-boot.run.arguments="--mode=assistant"
```

每次运行输出到 `runs/<mode>-<时间戳>/`：`experience.html`（浏览器直接打开对照）、
`result.json` / `transcript.json` / `messages.json`（完整数据）、`knowledge/`（资料副本
与来源清单）、`answer.md`（各题回答）。

## 与 Python 版的差异（重要）

按转换规则做了简化，**不影响教学对照**，但细节不同：

1. **dense 向量检索**：Python 在本地 CPU 上运行 BGE 中文嵌入模型（`retrieval.py` 固定
   版本）。Java 版有两种路径：配置 `BOOK_EMBEDDING_MODEL` 时调用模型 `/embeddings`
   接口（Spring AI 的 `EmbeddingModel`）；未配置（如 DeepSeek 无 embeddings 接口）时
   自动退化为**内存近似向量**——把词项（中文相邻双字 + 英文单词）按稳定哈希映射到
   512 维桶并余弦相似度。因此 dense 模式无需下载模型权重，与 Python 版同为
   "语义召回"教学目的。
2. **rerank 重排**：Python 用 CrossEncoder 交叉编码器（`mmarco-mMiniLMv2-L12-H384-v1`）
   逐对打分。Java 版不引入外部模型依赖，改为对 RRF 融合候选池按「BM25 分 + 向量相似度
   归一化加权」综合分重排（`RetrievalRanker.rerank`），结果能体现"重排把相关片段提前，
   但无法补回不在候选集里的内容"这一教学点。
3. **偏好持久化**：Python 用 SQLite（`preferences.sqlite`），重启后可读取。
   Java 版按规则第 4 条用**进程内 Map**（`PreferenceMemory`）：同一进程内 `/new`
   清空对话后记忆仍生效，但**程序重启后偏好丢失**。README 阅读时请留意这一点。
4. **会话记忆**：Python 在宿主代码里维护 messages 列表；Java 版改用 Spring AI
   `ChatMemory`（`org.springframework.ai.chat.memory.MessageWindowChatMemory`，
   见 `memory.ConversationMemory`）管理会话历史，`/new` 对应 `clear()`。
5. **上下文预算**：Python 用 tiktoken（cl100k_base）精确估算 + 对超长工具结果做归档
   （`read_archive`）。Java 版以字符数近似 token（中文约 1 字符 ≈ 1 token），按"轮"
   为单位丢弃最早历史（`context.ContextWindow`），当前轮永不丢弃；未实现归档压缩。
6. **失败处理**：Python 版任一步骤出错即终止整个实验；Java 版记录该轮错误后继续后续
   步骤（如模型 Key 失效时仍能看到全部题目/轮次的错误记录），便于一次运行发现问题。
7. **循环选项类型**：第 1 章模板用泛型 `ToolCallingChatOptions`；本章
   `AgentLoop` 改用模型专属 `OpenAiChatOptions`，保证运行时与 OpenAI 工具调用协议
   完全匹配（泛型类型在 OpenAI 模型上会触发类型转换错误）。
8. **实验 4-1 无需 API**：Python 版 4-1 完全不碰模型服务；Java 版由 Spring 上下文
   统一管理模型客户端，启动时需要 `BOOK_API_KEY`（可用任意占位值），但检索本身
   不调用任何生成接口。

## 顺着代码阅读

1. **知识检索**：`KnowledgeService`（文档 → 片段 → BM25）→ `RetrievalRanker`
   （dense/hybrid/rerank 切换）→ `KnowledgeTools`（`search_knowledge` /
   `read_source` 两个工具）。`refreshEvidence` 在每次调用模型前移除已失效的工具证据。
2. **有据回答**：`GroundedAnswerExperiment` 让模型沿 `AgentLoop` 自主检索、回读、
   引用原文位置作答，`EvidenceCollector` 只统计实际工具结果用于对照。
3. **持久记忆**：`MemoryReview` 从本轮原话收集候选 → 用户逐项确认 →
   `PreferenceMemory.confirm` 追加版本记录 → `MemoryRefresher` 在每次调用模型前注入
   当前偏好状态；撤回（value 为 null）同样进入状态，旧结果不能继续充当有效偏好。
4. **行动循环**：`AgentLoop.run` 每轮先由 `InputRefresher` 刷新输入，再走
   「模型 → 工具 → 反馈 → 继续」，与第 1 章 `ManualAgentLoop` 同构。

示例资料为杭州、苏州维基导游条目的固定快照（来源与 CC BY-SA 4.0 许可见
`src/main/resources/knowledge/sources.json`），内容反映快照当时状态，不代表实时运营信息。
