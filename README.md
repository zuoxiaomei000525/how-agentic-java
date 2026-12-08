# How-Agentic Java 版：《从零开始设计智能体》

> Datawhale 开源教材 [How-Agentic](https://github.com/datawhalechina/how-agentic) 的 **Java / Spring AI** 迁移版。
> 教材中文正文（wiki 迁移版）见 `wiki/学习/课程/How-Agentic-从零开始设计智能体/`，阅读路线见该目录 `00-阅读指引.md`。
> Python 原版代码镜像：`/Users/wangwq/ai-workspace/code/how-agentic/`（GitHub 上游 + 自建 Gitea 镜像）。

## 为什么有 Java 版

原课程基于 Python，直接调用 OpenAI 兼容接口（DeepSeek）+ Tavily 等外部服务。
本仓库在保留课程全部**机制与实验结构**的前提下，把代码转换为 Java 实现，框架选用 **Spring AI**（Spring Boot 4.1.1 + Spring AI 2.0.0 + Java 17）——与该工作区研发交付平台的技术栈（Java 17 / Spring Boot / Spring AI MCP）一致。

## 模块结构（Maven 多模块）

| 模块 | 章节 | 转换状态 |
| --- | --- | --- |
| `chapter01` | 第 1 章 认识智能体（Agent Loop / 旅行助手） | ✅ 已转换 |
| `chapter02` | 第 2 章 工具与执行（Harness / 校验 / 恢复 / MCP / Skill） | 🚧 转换中 |
| `chapter03` | 第 3 章 理解上下文（Token 预算 / 压缩回读 / KV 与前缀缓存） | 🚧 转换中 |
| `chapter04` | 第 4 章 知识与记忆（RAG / 溯源 / 会话记忆） | 🚧 转换中 |
| `chapter05` | 第 5 章 智能体记忆（时间/关系/画像记忆，Feya 助手） | ✅ 已转换（实验 5-5 微调保留 Python） |
| `chapter06` | 第 6 章 多智能体协作（咕铛的厨房） | 🚧 转换中 |
| `chapter07` | 第 7 章 自进化智能体（灯火小镇） | 🚧 转换中 |
| `chapter08` | 第 8 章 Agentic RL | ⛔ 保留 Python（见下） |
| `chapter09` | 第 9 章 具身智能体 | ⛔ 保留 Python（见下） |
| `chapter10` | 第 10 章 Agent Infra（沙盒 / 调度 / 预算） | 🚧 转换中 |

## 转换原则

1. **机制忠实**：每个实验的算法与数据结构按 Python 版忠实转换；与 LLM 交互统一走 Spring AI（`ChatClient` 自动工具循环，或 `ChatModel` + `ToolCallingChatOptions` 手动循环展示机制）。
2. **依赖最小化**：仅 `spring-boot-starter` + `spring-ai-starter-model-openai`；RAG/记忆/存储一律内存实现；网络调用用 JDK `HttpClient` + Jackson；不启动 Web 服务器。
3. **配置一致**：模型服务沿用 `BOOK_BASE_URL` / `BOOK_API_KEY` / `BOOK_MODEL` 环境变量（默认 DeepSeek），搜索沿用 `TAVILY_API_KEY`，与 Python 版 `.env` 对齐。
4. **中文注释**：全中文，风格与第 1 章模板一致，便于对照正文学习。

## 第 8 / 9 章保留 Python 的原因

- **第 8 章 Agentic RL**：核心是 GRPO / GiGPO 的强化学习训练（PyTorch/trl 生态，约 295 个 py 文件、150 个依赖深度学习），Java 生态没有等价的训练框架，强行转换无法等价实现。
- **第 9 章具身智能体**：VLA 驱动仿真双臂机器人（多视角感知、示范学习、闭环控制），依赖 Python 深度学习与仿真生态，同理无法等价转换。

这两章的 Python 原版完整保留在 `code/how-agentic/code/chapter08|09`（镜像仓库），Java 版侧提供 README 说明与学习指引，不强行转换。

## 构建与运行

```bash
# 全量编译（在仓库根目录）
mvn -q -DskipTests compile

# 单章运行（进入章节模块目录）
cd chapter01 && mvn spring-boot:run
```

每个模块的 `README.md` 有环境变量表、运行命令与对照正文的阅读指引。

## 环境要求

- JDK 17+、Maven 3.9+
- OpenAI 兼容模型服务（默认 DeepSeek，`BOOK_API_KEY`）
- Tavily 搜索（`TAVILY_API_KEY`，部分章节需要）

## 仓库信息

- 本地：`/Users/wangwq/ai-workspace/code/how-agentic-java/`
- 远端：`https://git.wangwq.com.cn/wangwq/how-agentic-java.git`（自建 Gitea）
- 维护：DeepSeek Harness（2026-12-08 建立）
