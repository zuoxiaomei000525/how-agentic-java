# 第 7 章 自进化智能体（Java / Spring AI 版）

> Python 版对应目录：`code/how-agentic/code/chapter07/`
> 正文：`wiki/学习/课程/How-Agentic-从零开始设计智能体/`
> 转换模板：本仓库 `chapter01/`（第 1 章 Java 版）

本章的主题是**自进化智能体**：走进「灯火小镇」，小灯（管理员）为居民筹办灯会，
把一次任务的经验沉淀成技能、把反复核对的规则写成程序（核对组件）、
再针对图书馆新用途确认并版本化技能——每一步都留下事件账本，供后续任务复用与核查。

Java 版忠实转换了 Python 版的机制：**小镇对象模型（场地/任务/事件/居民）+ 经验沉淀
（采集→提炼→技能库）+ 程序演化（生成→两级检查→实际调用）+ 候选归档
（用途确认→版本更新→采用与回退）**。与 LLM 的交互使用 Spring AI 的
`ChatModel` / `ChatClient`，工具使用 `@Tool` + `@ToolParam` 定义。

## 环境要求

- JDK 17+、Maven 3.9+
- OpenAI 兼容模型服务（默认 DeepSeek）
- 实验 7-2 / 引擎模式还需要 JDK 自带编译器（`javax.tools`），
  因为生成的核对组件是**运行时编译**的 Java 源码

## 配置

环境变量（缺省见 `src/main/resources/application.yml`，与 Python 版 `LLM_*` 对应）：

| 变量 | 说明 | 缺省 | Python 版对应 |
| --- | --- | --- | --- |
| `BOOK_BASE_URL` | 模型服务地址 | `https://api.deepseek.com/v1` | `LLM_BASE_URL` |
| `BOOK_API_KEY` | 模型 API Key | 必填 | `LLM_API_KEY` |
| `BOOK_MODEL` | 模型名 | `deepseek-chat` | `LLM_MODEL_ID` |
| `HOWAGENTIC_WORKSPACE` | 实验工作目录根 | `./results` | `--workspace` 参数 |
| `HOWAGENTIC_RUNS_DIR` | 旅程存档目录 | `./runs` | `town/runs/` |
| `HOWAGENTIC_SOURCE_DIR` | 操作快照冻结的源码目录 | `./src/main/java` | `town/*.py` |
| `HOWAGENTIC_CALL_CAP` | 单工作目录请求预算 | `60` | `lab_core.CAP` |

> `HOWAGENTIC_RUNS_DIR` 可直接指向 Python 版的 `town/runs/`，
> 从而用 `--journey=<编号>` 复用已完成的旅程（7-1 collect / 7-3 prepare）。

## 运行

在 `chapter07` 目录下执行（`--lab=help` 可查看全部命令）：

```bash
# 离线演示（不需要模型）
mvn spring-boot:run -Dspring-boot.run.arguments="--lab=demo"
mvn spring-boot:run -Dspring-boot.run.arguments="--lab=7-1 --command=review"

# 四幕游戏 CLI（需要模型；新建旅程，--choice 在第四幕确认用途）
mvn spring-boot:run -Dspring-boot.run.arguments="--lab=journey --choice=quiet"

# 实验 7-1：经历 → 技能 → 新任务
mvn spring-boot:run -Dspring-boot.run.arguments="--lab=7-1 --command=collect --workspace=results/my-skill"
mvn spring-boot:run -Dspring-boot.run.arguments="--lab=7-1 --command=distill --workspace=results/my-skill --evidence=results/my-skill/operations/<操作>/evidence.json"
mvn spring-boot:run -Dspring-boot.run.arguments="--lab=7-1 --command=compare --workspace=results/my-skill --candidate=<技能.md>"

# 实验 7-2：候选程序 → 检查反馈 → 修订 → 实际调用
mvn spring-boot:run -Dspring-boot.run.arguments="--lab=7-2 --command=generate --workspace=results/my-program"
mvn spring-boot:run -Dspring-boot.run.arguments="--lab=7-2 --command=check --workspace=results/my-program --source=<checker.java>"
mvn spring-boot:run -Dspring-boot.run.arguments="--lab=7-2 --command=use --workspace=results/my-program --gate=results/my-program/operations/<操作>/gate.json --require-check"

# 实验 7-3：确认用途 → 候选更新 → 新旧用途检查 → 采用与回退
mvn spring-boot:run -Dspring-boot.run.arguments="--lab=7-3 --command=prepare --workspace=results/my-archive --skill=src/main/resources/data/skill-v1-sample.md --choice=quiet"
mvn spring-boot:run -Dspring-boot.run.arguments="--lab=7-3 --command=propose --workspace=results/my-archive"
mvn spring-boot:run -Dspring-boot.run.arguments="--lab=7-3 --command=compare --workspace=results/my-archive --candidate=results/my-archive/drafts/<操作>/candidate.md"
mvn spring-boot:run -Dspring-boot.run.arguments="--lab=7-3 --command=adopt --workspace=results/my-archive --report=results/my-archive/operations/<操作>/comparison.json"
mvn spring-boot:run -Dspring-boot.run.arguments="--lab=7-3 --command=switch --workspace=results/my-archive --version=baseline"
mvn spring-boot:run -Dspring-boot.run.arguments="--lab=7-3 --command=show --workspace=results/my-archive"
mvn spring-boot:run -Dspring-boot.run.arguments="--lab=7-3 --command=use --workspace=results/my-archive --place=library"
```

每个命令都在 `results/<工作目录>/operations/<时间戳>-<随机>-<命令>/` 留下不可变证据：
`task.json` / `events.json` / `messages.json` / `result.json` / `usage.json` / `source/`（源码快照），
可编辑的工作副本写到工作目录根或 `drafts/`。`calls/` 是整目录共用的请求账本，
`usage.json` 只记单次增量，两者不可重复相加。

## 对照 Python 版阅读

| Java 类 | Python 版 | 职责 |
| --- | --- | --- |
| `town/World` | `town/world.py` | 场地/任务/规则，`checkPlan`/`samplePlan`/`checkerCases`（验收不看模型） |
| `town/Journey` | `town/engine.py` | 四幕游戏：事件账本、技能形成/版本化、组件启用、交付门槛、推进与回退 |
| `town/JourneyIo` | `town/journey_io.py` | 读取已有旅程 state.json |
| `town/Agent` / `town/Event` | engine.py 里的角色与事件行 | 居民（小灯/团团/阿栗/墨墨）与事件模型 |
| `town/SkillLibrary` | engine.py form_skill / version_skill 校验、lab_core.skill_from_journey | 技能形成校验、Markdown 生成、v1/v2 组装、旅程技能导入 |
| `town/ExperienceLibrary` | lab_core.py collect / distill | 采集经历 → 提炼技能（含来源编号检查） |
| `town/CandidateArchive` | `7-3_candidate_archive/run.py` | versions/confirmed/active 归档、采用与回退 |
| `lab/LabCore` | `town/lab_core.py` | Operation 工作目录、execute 工具循环、compare 配对比较、new_task |
| `lab/SkillEvolutionLab` | `7-1_skill_evolution/run.py` | 实验 7-1 命令 |
| `lab/ProgramEvolutionLab` | `7-2_program_evolution/run.py` | 实验 7-2 命令（generate/check/use） |
| `lab/CandidateArchiveLab` | `7-3_candidate_archive/run.py` | 实验 7-3 命令（prepare/propose/compare/adopt/switch/show/use） |
| `component/CheckerRunner` | `town/component.py` | 生成程序的校验、**运行时编译**、执行（超时 4s）与评分 |
| `llm/LlmClient` | `town/llm.py` | 模型客户端：预算、calls 账本、service.json 冻结、JSON 对象提取 |
| `tools/TownTools` + `ToolExecutor` 两实现 | engine.py TOOLS + lab_core.execute 分派 | `@Tool` 定义 + 实验/旅程两套工具语义 |
| `TownApplication` | `town/app.py` + 各 run.py 的 CLI | 入口：参数分发、demo、四幕游戏 CLI 模式 |

## 主要机制与 Python 版的差异（遗留说明）

1. **核对组件从 Python 换成 Java**：Python 版让模型生成受限 Python 并子进程执行；
   Java 版让模型生成受限 Java（单一 `GeneratedChecker.check(plan, task)` 方法），
   用词法黑名单校验（禁 import 非 `java.util`、反射、进程、线程、对象构造等），
   `javax.tools` 运行时编译后在**本进程**执行并设 4 秒超时。
   这是教学级限制而非真正沙箱，与 Python 版「NOT a general Python sandbox」声明一致。
2. **工具循环是显式的**：与第 1 章 `ManualAgentLoop` 一致，用底层 `ChatModel`
   手动执行「模型 → 工具 → 回传 → 继续」，以便精确控制轮次上限、口头应答提示
   和逐条事件记录；`ChatClient` 用于 JSON 对象提取等不需要循环控制的场景。
3. **并行工具调用**：`OpenAiChatOptions.parallelToolCalls(false)` 对齐 Python 版的
   `parallel_tool_calls=False`。
4. **`diff.txt` 为简化行级 diff**：Python 用 `difflib.unified_diff`，Java 用 LCS 的
   `+/-` 行标记，仅供阅读对照。
5. **无 Web 界面**：按转换约束不引入 `spring-boot-starter-web`，`town/app.py` 的网页
   体验以 `--lab=journey`（CLI 四幕游戏）+ `--lab=demo`（离线漫游）替代；
   `town/static/` 前端代码未迁移。
6. **token 用量尽力而为**：`reported_tokens` 依赖服务端在响应元数据里报告用量，
   服务未报告时计入 `unknown_usage`。
7. **源码快照范围**：Python 冻结 `town/*.py` 与 `7-*/run.py`，Java 冻结本模块
   `src/main/java` 全树（`HOWAGENTIC_SOURCE_DIR` 可调整）。

## 目录速查

```
src/main/java/com/howagentic/chapter07/
├── TownApplication.java      入口（参数分发 + demo + 四幕 CLI）
├── TownConfig.java           章节配置
├── town/                     小镇对象模型与引擎
├── lab/                      三个独立实验 + LabCore + 参数助手
├── llm/                      JsonUtil + LlmClient（预算/账本/JSON 提取）
├── component/                CheckerRunner（生成程序校验/编译/执行/评分）
└── tools/                    @Tool 工具集合与两套执行器
src/main/resources/
├── application.yml
└── data/                     square_excerpt.json（7-1 review 数据）+ skill-v1-sample.md（示例技能）
```
