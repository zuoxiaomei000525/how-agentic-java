# 第 10 章 Agent Infra（Java / Spring AI 版）

> Python 版对应目录：`code/how-agentic/code/chapter10/`
> 正文：`wiki/学习/课程/How-Agentic-从零开始设计智能体/10-Agent-Infra`

本章围绕智能体运行基础设施的四个机制：**执行隔离（沙盒）→ 断点恢复（持久化）→ 并发调度（线程池+任务队列）→ 预算控制（调用/时间/Token 计数）**，并用一个主题项目「智能体工作台」把四条机制串进同一条执行链路。Java 版忠实转换了 Python 版 `workbench/` 的底层组件与四个实验，全部机制可编译可运行。

## 机制与实现对照

| Python 版 | Java 版 | 机制说明 |
| --- | --- | --- |
| `workbench/store.py`（SQLite+WAL） | `infra/Store.java` | 任务/事件/操作账本/分阶段耗时，Jackson 序列化到磁盘，原子落盘 + 单写锁模拟 SQLite 事务 |
| `workbench/budget.py` | `infra/Budget.java` | 请求次数上限 + 绝对截止时间；发起模型请求前原子预占额度，失败/未知不退还 |
| `workbench/agent.py`（Model/Harness） | `infra/ModelClient.java` + `infra/Harness.java` | 工具调用循环；结果按「任务:轮次:调用ID」落盘、恢复时复用 |
| `workbench/runtime.py`（Docker 沙盒） | `infra/SandboxRuntime.java` | 每任务独立工作目录 + ProcessBuilder 隔离子进程，模拟沙盒边界（越界/符号链接防护、35 秒命令超时） |
| `workbench/controller.py` | `infra/Controller.java` | 有界调度器：线程池执行位置 + 400ms 巡检 + 暂停/继续/取消/核对 |
| `workbench/tasks.py` / `settlement.py` / `materials.py` | `tasks/` 包 | 任务素材、交付检查（结算复算 / 网页载入 / 预约程序七项测试）与材料校验 |
| `workbench/lab.py` | `lab/Lab.java` | 四个实验共享：数据目录、执行观察、`result.json` + `report.html`、并发对照 |
| `workbench/server.py` + `web/` | `workbench/WorkbenchServer.java` + `src/main/resources/web/` | 本机工作台 HTTP 服务（JDK `com.sun.net.httpserver`，不引入 Web 框架） |
| `workbench/client.py` | `workbench/WorkbenchClient.java` | 本地 SDK：提交/查询/操作任务 |

## 环境要求

- JDK 17+、Maven 3.9+（与第 1 章一致）
- OpenAI 兼容模型接口（默认 DeepSeek），支持原生工具调用
- **沙盒差异说明**：Python 版使用 Docker 桌面沙盒（`--network none`、资源配额、只读根文件系统、noVNC 桌面）。Java 版以「受限执行器模拟沙盒」演示隔离机制：每任务独立工作目录 + 受限 shell 子进程，**进程仍共享宿主机网络**，真实网络隔离与资源配额需回退到 Docker（生产部署建议容器方案）。工作台「Agent 电脑」标签以沙盒活动日志呈现，替代 Python 版的真实桌面。

## 配置（环境变量）

缺省见 `src/main/resources/application.yml`。两套变量名均可（`BOOK_*` 与第 1 章一致，`LLM_*` 与 Python 版一致）：

| 变量 | 说明 | 缺省 |
| --- | --- | --- |
| `BOOK_BASE_URL` 或 `LLM_BASE_URL` | 模型服务地址 | `https://api.deepseek.com/v1` |
| `BOOK_API_KEY` 或 `LLM_API_KEY` | 模型 API Key | 必填 |
| `BOOK_MODEL` 或 `LLM_MODEL_ID` | 模型名 | `deepseek-chat` |
| `HOWAGENTIC_RESULTS_DIR` | 实验输出根目录 | `./results` |
| `HOWAGENTIC_WORKBENCH_DATA` | 工作台数据目录 | `./.runtime` |
| `HOWAGENTIC_WORKBENCH_PORT` / `HOWAGENTIC_PREVIEW_PORT` | 工作台主端口 / 预览端口 | `18780` / `18781` |
| `HOWAGENTIC_SLOTS` / `HOWAGENTIC_MAX_CALLS` | 并发执行位置 / 单任务请求上限 | `2` / `12` |

## 运行

在 `chapter10` 目录下，先 `export LLM_BASE_URL=... LLM_MODEL_ID=... LLM_API_KEY=...`（或 `BOOK_*`），然后：

```bash
# 实验 10-1 独立工作空间：两份同名材料各自完成交付
mvn spring-boot:run -Dspring-boot.run.arguments=--howagentic.chapter10.experiment=isolation

# 实验 10-2 中断与恢复（默认 after-result；before-result 演示"结果待核对"拒绝自动继续）
mvn spring-boot:run -Dspring-boot.run.arguments=--howagentic.chapter10.experiment=recovery
mvn spring-boot:run -Dspring-boot.run.arguments="--howagentic.chapter10.experiment=recovery --howagentic.chapter10.boundary=before-result"

# 实验 10-3 任务调度：三项任务共享执行位置，默认 slots=2
mvn spring-boot:run -Dspring-boot.run.arguments=--howagentic.chapter10.experiment=scheduling
# 单并发对照 + 同条件对比（对比命令不调用模型）
mvn spring-boot:run -Dspring-boot.run.arguments="--howagentic.chapter10.experiment=scheduling --howagentic.chapter10.slots=1"
mvn spring-boot:run -Dspring-boot.run.arguments="--howagentic.chapter10.experiment=scheduling --howagentic.chapter10.compare=<结果A>/result.json,<结果B>/result.json"

# 实验 10-4 运行预算：默认 4 次请求、600 秒时限；验证重启后额度不清零
mvn spring-boot:run -Dspring-boot.run.arguments=--howagentic.chapter10.experiment=budget
mvn spring-boot:run -Dspring-boot.run.arguments="--howagentic.chapter10.experiment=budget --howagentic.chapter10.max-calls=12 --howagentic.chapter10.seconds=900"

# 智能体工作台（长驻，Ctrl+C 退出；浏览器打开 http://127.0.0.1:18780/）
mvn spring-boot:run -Dspring-boot.run.arguments=--howagentic.chapter10.experiment=workbench
# 打开某次实验的数据目录复查
mvn spring-boot:run -Dspring-boot.run.arguments="--howagentic.chapter10.experiment=workbench --howagentic.chapter10.data=<实验输出>/workspace"
```

每个实验在 `results/<实验名>-<时间戳>-<随机>/` 下生成：`workspace/`（状态库）、`report.html`（结果报告）、`result.json`（结构化结果）、`workspace/artifacts/<任务id>.zip`（实际产物）。10-2 额外生成 `interrupted.zip` / `interruption.json`（中断瞬间证据）。

所有请求失败、检查失败与未完成任务均如实保留，未知用量单独标注、不按零计算。

## 代码结构（类清单）

```
com.howagentic.chapter10
├── Chapter10Application.java        入口：按 --howagentic.chapter10.experiment 分发
├── infra/
│   ├── Budget.java                  预算规则（max_calls / deadline / BudgetExceeded）
│   ├── Store.java                   持久化状态库（任务/事件/操作/跨度 + recover）
│   ├── SandboxRuntime.java          受限沙盒运行时（独立目录 + 命令超时 + 活动日志）
│   ├── ModelClient.java             Spring AI ChatModel 封装（identity + 超时 + 用量）
│   ├── Harness.java                 工具调用循环（结果落盘/复用、额度预占）
│   ├── Controller.java              有界调度器与任务生命周期
│   ├── WorkbenchTools.java          六个 @Tool 工具（read/write/list/run/check_page/check_delivery）
│   ├── Materials.java / Csv.java / Json.java / MessageCodec.java  材料校验、CSV、JSON 原子落盘、消息编解码
├── tasks/
│   ├── TaskKinds.java               任务类型/系统提示词/修复示例素材
│   ├── Settlement.java              结算任务契约（材料/期望汇总/验收）
│   └── Tasks.java                   素材准备、交付检查、成果打包
├── lab/Lab.java                     实验共享 I/O（newRun/execute/report/compareRuns）
├── experiment/
│   ├── ExperimentIsolation.java     10-1（边界检查在模型调用前完成）
│   ├── ExperimentRecovery.java      10-2（CrashStore + CrashSignal 模拟 os._exit(73)）
│   ├── ExperimentScheduling.java    10-3（slots 对照 + compare）
│   ├── ExperimentBudget.java        10-4（预算重启核对 + 恢复决策）
│   └── ExperimentWorkbench.java     工作台模式（长驻）
└── workbench/
    ├── WorkbenchServer.java         本机 HTTP 工作台（API + 预览 + 静态页）
    └── WorkbenchClient.java         本地 SDK（submit/task/action/wait）
```

## 与 Python 版对照阅读指引

1. **实验 10-1（隔离）**：阅读 `ExperimentIsolation`，先 `provision` 两个工作空间 → 向周末任务写入独有标记 → 从工作日空间读取必须失败 → 再交给 Controller 并发执行。对应 Python `run.py` 的边界检查段。
2. **实验 10-2（恢复）**：阅读 `ExperimentRecovery` 内的 `CrashStore`（覆盖 `finishOperation`，在第一个非空文件操作处保存证据并抛 `CrashSignal`）与 `Store.recover()`。`after-result` 复用已落盘工具结果（`result_reused` 事件）；`before-result` 进入「结果待核对」，`action('resume')` 必须被拒绝。
3. **实验 10-3（调度）**：阅读 `Controller.schedule()`（FIFO 派发、执行位置上限、查看会话占用）与 `Lab.compareRuns()`（校验服务/输入/预算/时间目标一致后才对照）。
4. **实验 10-4（预算）**：阅读 `Store.reserveModel()`（单写锁内核验未确认操作、截止时间、已用额度并原子登记）、`Harness.step()`（请求前预占、失败不退还）与 `Controller.action('resume')`（恢复前重新校验预算）。
5. **工作台**：`WorkbenchServer` 的 `/api/state`、`/api/tasks`、预览端口 CSP 沙盒对应 Python `server.py`；`web/` 界面对应 Python `web/`。模型连接（`/api/model`）通过 `ModelClient` 的运行时构造支持界面动态切换。

## 遗留说明

- 沙盒为模拟形态（见上文「环境要求」）：无真实 Docker 隔离与桌面，页面检查以文件 + HTML 结构判据代替 Chromium。
- 10-2 的「子进程崩溃」用线程 + `CrashSignal`（Error）模拟 `os._exit(73)`，`controller.run` 的收尾逻辑仍会执行（快照/释放），对恢复语义无影响。
- 状态库为 JSON 文件（原子写 + 单机锁），等价于 Python SQLite 单进程语义；多进程部署需换用数据库事务。
- 模型请求超时由 `ModelClient` 的执行器 `Future.get(timeout)` 实现；超时后底层请求线程可能仍在后台运行（与 Python 版中止 HTTP 略有差异），失败结果按「用量未知」如实记录。
- 10-2 的实际中断触发、10-3/10-4 的合格交付，均需要配置真实模型 Key 运行方可复现；无 Key 时任务会如实失败（`unknown_usage + 1`）而非伪造成功。
