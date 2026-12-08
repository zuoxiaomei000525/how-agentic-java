# 第 2 章 工具与执行（Java / Spring AI 版）

> Python 版对应目录：`code/how-agentic/code/chapter02/`
> 正文：[[学习/课程/How-Agentic-从零开始设计智能体/02-工具与执行]]

本章围绕「工具登记表 + 行动循环」展开：先在既有循环中接入工具登记表（`ToolRegistry`），
让助手保存行程并回读核对；随后通过五个独立实验检验参数校验、版本冲突与未知结果恢复，
再接入地图服务（MCP）与行程检查 Skill，最后对比工具目录的全量提供与按需发现。

## 与 Python 版的结构对照

| Python 版文件 | Java 版类 | 说明 |
| --- | --- | --- |
| `registry.py` | `core/ToolRegistry`、`core/SchemaValidator`、`core/RegistryToolCallback` | 工具登记、Schema 校验、统一执行（预算/可见性/事件） |
| `plan_tools.py` | `tools/PlanTools` | 行程文件读写：SHA-256 版本 + 原子替换 + 进程内锁 |
| `travel_tools.py` | `tools/TravelTools` | 资料读取 `read_document` 与网页搜索 `search_web`（Tavily） |
| `plugins/maps.py` | `tools/MapTools` | 地图四工具（**本地模拟**，见「遗留说明」） |
| `plugins/skill.py` | `plugin/SkillPlugin` | 按需加载 `travel-plan` 指南 |
| `plugins/discovery.py` | `plugin/DiscoveryPlugin` | `discover_tools` + 可见集合 |
| `loop.py` | `agent/AgentLoop` | 显式「模型 → 工具 → 反馈 → 继续」循环（对照第 1 章 ManualAgentLoop） |
| `harness.py` | `agent/Harness` | 组装登记表、系统提示词与插件；写 messages.json |
| `experience_report.py` | `report/ExperienceReport` | experience.html 报告生成 |
| `run.py` / `config.toml` | `Chapter02Application`（mode=base）+ `core/AgentConfig` | 基础版旅行助手与预算配置 |
| 2-1 / 2-2 实验 | `experiment/ValidationExperiment`、`experiment/RecoveryExperiment` | 参数校验与结果恢复（无需模型） |
| `route_experiment.py` | `experiment/RouteExperiment` | 实验 2-3 / 2-4 / 2-5 的对照组运行 |

## 环境要求

- JDK 17+、Maven 3.9+
- 前两项实验（validation / recovery）无需模型密钥；其余模式需要 OpenAI 兼容模型服务

## 配置

环境变量（缺省见 `src/main/resources/application.yml`）：

| 变量 | 说明 | 缺省 |
| --- | --- | --- |
| `BOOK_BASE_URL` | 模型服务地址 | `https://api.deepseek.com/v1` |
| `BOOK_API_KEY` | 模型 API Key | 必填（模型类模式） |
| `BOOK_MODEL` | 模型名 | `deepseek-chat` |
| `TAVILY_API_KEY` | Tavily 搜索 Key（base 模式可选） | 空 |
| `HOWAGENTIC_MAX_CALLS` | 模型调用预算 | `10` |
| `HOWAGENTIC_MAX_TOOLS` | 工具调用预算 | `16` |
| `HOWAGENTIC_MAX_SEARCHES` | 搜索次数预算 | `4` |
| `HOWAGENTIC_OUTPUT_DIR` | 输出根目录 | `./runs` |

## 运行

在 `chapter02` 目录下，用 `--howagentic.chapter02.mode=<模式>` 选择运行方式：

```bash
# 基础版旅行助手（默认模式；可选 --howagentic.chapter02.maps / --skill / --discovery / --mcp）
mvn spring-boot:run -Dspring-boot.run.arguments=--howagentic.chapter02.mode=base

# 实验 2-1：参数检查与版本冲突（无需模型，直接断言 + 生成报告）
mvn spring-boot:run -Dspring-boot.run.arguments=--howagentic.chapter02.mode=validation

# 实验 2-2：未知结果与回读恢复（无需模型）
mvn spring-boot:run -Dspring-boot.run.arguments=--howagentic.chapter02.mode=recovery

# 实验 2-3：通过 MCP 查询真实路线（本地模拟地图服务，需模型）
mvn spring-boot:run -Dspring-boot.run.arguments=--howagentic.chapter02.mode=route

# 实验 2-4：用 Skill 检查步行行程（对照组，需模型）
mvn spring-boot:run -Dspring-boot.run.arguments=--howagentic.chapter02.mode=skill

# 实验 2-5：全量与按需加载工具定义（对照组，需模型）
mvn spring-boot:run -Dspring-boot.run.arguments=--howagentic.chapter02.mode=discovery

# 只连接地图服务并查一个地点（不调用模型）
mvn spring-boot:run -Dspring-boot.run.arguments=--howagentic.chapter02.mode=check
```

输出写入 `runs/<模式>-<时间戳>/`：`itinerary.md`（实际落盘的行程）、`answer.md`（最终回答）、
`messages.json`（完整交互记录）、`experience.html`（对照报告页）、`result.json`（实验数据）。
基础版每次运行创建独立子目录；两份输入资料 `documents/A.md` 与 `documents/B.md` 随代码提供。

## 对照正文阅读

1. **2.2 至 2.3**：先看 `core/ToolRegistry` 的 `execute`，找到预算检查、参数校验与事件记录
   的位置；再沿 `Harness.assemble` 看工具如何登记进循环。
2. **实验 2-1（2.3.3）**：`ValidationExperiment` 依次演示「数值正文被 Schema 拒绝」、
   「过期版本被 version_conflict 拒绝」、「重新读取合并后保存成功」。注意版本一致
   只代表修改依据未过期，不保证写入内容满足业务要求。
3. **实验 2-2（2.3.5）**：`RecoveryExperiment` 真实写入后人为丢弃一次返回结果，
   对比「原参数重试（版本冲突）」与「read_plan 回读」。接口报错 ≠ 文件未写入。
4. **实验 2-3（2.4.4）**：`RouteExperiment`（mode=route）+ `MapTools` 查询地点与两段
   步行路线；样例两段距离（1,831 米 / 828 米）与 Python 版记录一致。
5. **实验 2-4（2.5.3）**：mode=skill 对照「无 Skill / 有 Skill」两组；区分「加载」
   （load_skill 读到指南）与「采用」（实际是否核对三公里上限并重查路线）。
6. **实验 2-5（2.6.2）**：mode=discovery 对照「全部工具定义 / 按需发现」；
   `DiscoveryPlugin` 动态维护可见集合，未加载的工具不能执行。

## 遗留说明（与 Python 版的行为差异）

1. **MCP 实验简化**：Python 版经高德地图官方 MCP 服务（streamable HTTP）拉取工具清单，
   Java 版以本地模拟服务（`MapTools`）实现同名同字段的工具
   （`maps_text_search` / `maps_geo` / `maps_search_detail` / `maps_direction_walking`），
   无需密钥、离线可复现；若要真实数据，可对照 Python 版接入 `https://mcp.amap.com/mcp`。
2. **本地资料 MCP 服务**：Python 版 `plugins/mcp_bridge.py` + `documents_server.py`
   以 stdio MCP 子进程提供 `read_document`；Java 版直接登记本地实现
   （同一工具、同一 Schema，行为等价），`--mcp` 开关被接受但不改变行为。
3. **usage / requests 明细**：Python 版额外写入 `requests.jsonl` 与 `usage.jsonl`；
   Java 版只写 `messages.json`（对话与工具交互记录），未记录逐轮 token 用量。
4. **experience.html**：Java 版正文以等宽文本呈现（Python 版用 markdown 渲染表格），
   交互记录同样可展开查看；内容等价、排版略简。
5. **异步模型客户端**：Python 版自带 Chat Completions HTTP 客户端与重试/错误提示；
   Java 版直接使用 Spring AI 的 OpenAI ChatModel，HTTP 层错误由框架抛出。
6. **跨进程并发**：与 Python 版一致，进程内锁只保护同一进程内的版本核对与文件替换，
   不提供跨进程写入的事务保证（多进程场景需数据库条件更新或文件锁）。
