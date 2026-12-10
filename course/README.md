---
标签: [学习, 课程, Agent, 智能体, Datawhale]
状态: 维护中
创建: 2026-12-08
维护: DeepSeek Harness
来源: https://github.com/datawhalechina/how-agentic
---

# How-Agentic：《从零开始设计智能体》

> Datawhale 开源教材，从基本概念到系统构建，从上下文组织到环境交互，理解并设计能够行动的智能体。
> 本页为课程主页，阅读路线见 [阅读指引](00-阅读指引.md)。

![How-Agentic 封面](assets/How-Agentic.png)

## 课程定位

- **上篇**围绕一个持续演进的**旅行助手**，从零掌握 Agent Loop、Harness 与工具接入、上下文管理、缓存复用、RAG 与记忆等核心机制——建议按顺序阅读。
- **下篇**聚焦**记忆、多智能体协作、自进化、Agentic RL、具身智能体、Agent Infra** 六大专题，各配完整主题项目与拆解实验——掌握上篇基础后可任选路线切入。
- 定位是**精炼、可操作的学习手册**，强烈建议配合 AI 工具边学边做。
- 🧑‍💻 **双语言代码**：原版 Python（`code/how-agentic/`）+ **Java/Spring AI 版**（`code/how-agentic-java/`，第 1-7、10 章已转换；第 8、9 章保留 Python）。Java 版说明见 [Java 版说明](Java版说明.md)。

## 课程结构

### 上篇：智能体基础（建议顺序阅读）

| 章节 | 核心内容 | Python 配套代码 | Java 版模块 |
| --- | --- | --- | --- |
| [前言](前言.md) | 课程动机与读者建议 | — | — |
| [第 1 章 认识智能体](01-认识智能体.md) | Agent Loop 三要素（模型/工具/反馈），从零实现旅行助手 | [旅行助手起步](code/how-agentic/code/chapter01/README.md) | `code/how-agentic-java/chapter01/` |
| [第 2 章 工具与执行](02-工具与执行.md) | Agent Harness 与容错恢复，本地工具、MCP、Skills 基建接入与按需加载 | [工具与插件](code/how-agentic/code/chapter02/README.md) | `code/how-agentic-java/chapter02/` |
| [第 3 章 理解上下文](03-理解上下文.md) | 多轮任务状态、输入预算与压缩回读，KV 与前缀缓存复用 | [上下文管理](code/how-agentic/code/chapter03/README.md) | `code/how-agentic-java/chapter03/` |
| [第 4 章 知识与记忆](04-知识与记忆.md) | RAG 混合检索重排、跨会话偏好 Memory，依据溯源与偏好更新 | [检索与记忆](code/how-agentic/code/chapter04/README.md) | `code/how-agentic-java/chapter04/` |

### 下篇：专题设计与实践（按兴趣任选）

| 章节 | 核心内容 | Python 主题项目 | Java 版模块 |
| --- | --- | --- | --- |
| [下篇导读](下篇导读.md) | 从设计智能体到研究智能体：阅读方法论 | — | — |
| [第 5 章 智能体记忆](05-智能体记忆.md) | 长期记忆 Personal Agent：时间版本管理、原文回读、小模型记忆整理微调 | [Feya 个人助手](code/how-agentic/code/chapter05/README.md) | `code/how-agentic-java/chapter05/`（5-5 微调保留 Python） |
| [第 6 章 多智能体协作](06-多智能体协作.md) | 编排分镜、制作、审阅与声音成员，自动创作剪辑短片 | [咕铛的厨房](code/how-agentic/code/chapter06/README.md) | `code/how-agentic-java/chapter06/` |
| [第 7 章 自进化智能体](07-自进化智能体.md) | 可交互智能体小镇：居民交互中沉淀经验并持续演化技能 | [灯火小镇](code/how-agentic/code/chapter07/README.md) | `code/how-agentic-java/chapter07/` |
| [第 8 章 Agentic RL](08-Agentic-RL.md) | 从计算器 GRPO 闭环到模拟退货环境，用交互轨迹训练决策策略 | [电商售后助手](code/how-agentic/code/chapter08/README.md) | ⛔ 保留 Python |
| [第 9 章 具身智能体](09-具身智能体.md) | VLA 驱动仿真双臂机器人：多视角感知、示范学习与闭环控制 | [机器人小食铺](code/how-agentic/code/chapter09/README.md) | ⛔ 保留 Python |
| [第 10 章 Agent Infra](10-Agent-Infra.md) | 浏览器可见的沙盒电脑：执行隔离、断点恢复、并发调度与预算控制 | [Agent 工作台](code/how-agentic/code/chapter10/README.md) | `code/how-agentic-java/chapter10/` |

## 镜像与同步

- **本地代码镜像**：`code/how-agentic/`（含 `code/` 配套代码与实验，运行代码请进入对应章节目录按 README 配置环境）
- **自建远端**：`git.wangwq.com.cn/wangwq/how-agentic`（公开）；上游 GitHub 保留为 `upstream`，同步命令：`git fetch upstream && git push origin main`
- **正文迁移说明**：本课程目录为中文正文镜像（2026-12-08，HEAD `bc9f55e`），图片链接已改为本地 `assets/`，代码链接指向本地代码镜像；英文版与 PDF 见原仓库。
- **来源页**：How-Agentic-Datawhale 来源页
