---
标签: [学习, 课程, Agent, Java, SpringAI]
状态: 维护中
创建: 2026-12-08
维护: DeepSeek Harness
---

# How-Agentic Java 版说明

> 《从零开始设计智能体》的 **Java / Spring AI** 迁移版说明。原课程基于 Python，本页说明 Java 版的位置、范围与用法。
> 课程主页：[How-Agentic 课程主页](README.md) · 阅读路线：[阅读指引](00-阅读指引.md)

## 项目信息

| 项 | 值 |
| --- | --- |
| 本地代码 | `code/how-agentic-java/` |
| 远端仓库 | `https://git.wangwq.com.cn/wangwq/how-agentic-java.git`（私有） |
| 技术栈 | Java 17 / Spring Boot 4.1.1 / Spring AI 2.0.0 / Maven 多模块 |
| Python 原版 | `code/how-agentic/`（镜像仓库） |

## 转换范围

| 模块 | 对应章节 | 状态 |
| --- | --- | --- |
| `chapter01` | 第 1 章 认识智能体（Agent Loop / 旅行助手） | ✅ 已转换 |
| `chapter02` | 第 2 章 工具与执行（Harness / 校验 / 恢复 / MCP / Skill） | ✅ 已转换 |
| `chapter03` | 第 3 章 理解上下文（Token 预算 / 压缩回读 / KV 与前缀缓存） | ✅ 已转换 |
| `chapter04` | 第 4 章 知识与记忆（RAG / 溯源 / 会话记忆） | ✅ 已转换 |
| `chapter05` | 第 5 章 智能体记忆（时间/关系/画像记忆，Feya 助手） | ✅ 已转换（5-5 微调保留 Python） |
| `chapter06` | 第 6 章 多智能体协作（咕铛的厨房） | ✅ 已转换 |
| `chapter07` | 第 7 章 自进化智能体（灯火小镇） | ✅ 已转换 |
| — | 第 8 章 Agentic RL | ⛔ 保留 Python |
| — | 第 9 章 具身智能体 | ⛔ 保留 Python |
| `chapter10` | 第 10 章 Agent Infra（沙盒 / 调度 / 预算） | ✅ 已转换 |

> 2026-12-08：8 个模块全部完成，`mvn -DskipTests compile` 全量 reactor 编译通过（197 个 Java 文件、约 2.6 万行），已推送 Gitea `wangwq/how-agentic-java`（私有）。

## 转换原则

1. **机制忠实**：每个实验的算法与数据结构按 Python 版忠实转换；与 LLM 交互统一走 Spring AI（`ChatClient` 自动工具循环，或 `ChatModel` + `ToolCallingChatOptions` 手动循环展示机制）。
2. **依赖最小化**：仅 `spring-boot-starter` + `spring-ai-starter-model-openai`；RAG/记忆/存储一律内存实现；网络调用用 JDK `HttpClient` + Jackson；不启动 Web 服务器。
3. **配置一致**：模型服务沿用 `BOOK_BASE_URL` / `BOOK_API_KEY` / `BOOK_MODEL` 环境变量（默认 DeepSeek），搜索沿用 `TAVILY_API_KEY`，与 Python 版 `.env` 对齐。
4. **中文注释**：风格与第 1 章模板一致，便于对照正文学习。

## 为什么第 8 / 9 章保留 Python

- **第 8 章 Agentic RL**：核心是 GRPO / GiGPO 强化学习训练（PyTorch/trl 生态），Java 生态没有等价训练框架。
- **第 9 章具身智能体**：VLA 驱动仿真双臂机器人，依赖 Python 深度学习与仿真生态。

两章 Python 原版完整保留在 `code/how-agentic/code/chapter08|09`。

## 运行方法

```bash
# 全量编译（仓库根目录）
mvn -q -DskipTests compile

# 单章运行（进入章节模块目录）
cd chapter01 && mvn spring-boot:run
```

每个模块的 `README.md` 有环境变量表、运行命令与对照正文的阅读指引。

## 与 Python 版阅读差异

- 正文教材（wiki 各章）的代码块已同步为 **Java 实现**（2026-12-08 转换完成；第 8/9 章与第 5 章微调实验保留 Python 原样并注明）；原理性讲解文字保持通用；**逐节对照关系已写入各模块 README**，Python 原版路径在文中保留作对照。
- Java 版用 Spring AI 框架封装了「工具循环 / Harness」等机制；第 1 章提供 `ManualAgentLoop` 手动循环实现，便于观察正文描述的循环轨迹。
