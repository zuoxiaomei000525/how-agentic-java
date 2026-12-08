# 第 1 章 认识智能体（Java / Spring AI 版）

> Python 版对应目录：`code/how-agentic/code/chapter01/`
> 正文：[[学习/课程/How-Agentic-从零开始设计智能体/01-认识智能体]]

本章围绕旅行规划案例，讲解模型调用、工具执行与结果反馈如何组成完整的行动循环（Agent Loop）。
Java 版提供两个实现：

| 实现 | 类 | 说明 |
| --- | --- | --- |
| 手动 Agent Loop（默认） | `ManualAgentLoop` | 显式写出「模型 → 工具 → 反馈 → 继续」循环，对照正文 1.3.3 轨迹分析 |
| ChatClient 自动循环 | `TravelAgentService` | Spring AI 框架自动完成工具循环，与 Python 版最终行为等价 |

工具 `TravelTools` 对应 Python 版 `read_document` / `search_web`（Tavily），含路径越界防护与查询长度限制。

## 环境要求

- JDK 17+、Maven 3.9+
- OpenAI 兼容模型服务（默认 DeepSeek）与 Tavily 搜索服务的 API Key

## 配置

环境变量（缺省见 `src/main/resources/application.yml`）：

| 变量 | 说明 | 缺省 |
| --- | --- | --- |
| `BOOK_BASE_URL` | 模型服务地址 | `https://api.deepseek.com/v1` |
| `BOOK_API_KEY` | 模型 API Key | 必填 |
| `BOOK_MODEL` | 模型名 | `deepseek-chat` |
| `TAVILY_API_KEY` | Tavily 搜索 Key | 必填 |

## 运行

在 `chapter01` 目录下：

```bash
mvn spring-boot:run                    # 手动 Agent Loop（默认）
mvn spring-boot:run -Dspring-boot.run.arguments=--howagentic.chapter01.mode=auto   # ChatClient 自动循环
```

输出写入 `runs/<时间戳>/`：`answer.md`（最终行程）+ `summary.json`。
两份输入资料 `documents/A.md`（旅行偏好）与 `documents/B.md`（行程约束）随代码提供。

## 对照正文阅读

1. **第 1.3.2 节**：对照 `TravelTools` 中 `@Tool` 方法，区分工具说明、模型请求与程序实际执行。
2. **第 1.3.3 节**：阅读 `ManualAgentLoop.run`，找到模型回复与工具结果依次追加到 `messages` 的位置。
3. **第 1.3.4 节**：观察 `runs/` 输出目录中的 `answer.md`，理解前一步结果如何进入下一轮判断。
