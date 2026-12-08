# 第 6 章 多智能体协作（Java / Spring AI 版）

> Python 版对应目录：`code/how-agentic/code/chapter06/`
> 正文：[[学习/课程/How-Agentic-从零开始设计智能体/06-多智能体协作]]

本章围绕「咕铛的厨房」短片制作，讲解多智能体协作的六种模式：分镜协作、专家交接、
团队协商、信息分发、对账与片场扩展。Java 版与 Python 版**机制与算法一一对应**，
只替换了模型调用层（Spring AI ChatClient / ChatModel）与 JSON 工具（Jackson）。

| 实验 | Java 入口 | Python 对应 | 说明 |
| --- | --- | --- | --- |
| 6-1 分镜协作 | `exp61/StoryboardCollaborationRunner` | `6-1_storyboard_collaboration/run.py` | 两位分镜成员并发细化 → 统一审阅 → 至多一次局部修订 |
| 6-2 专家交接 | `exp62/SpecialistHandoffRunner` | `6-2_specialist_handoff/run.py` | 无上一轮方案的成员只能追问，保有方案的能直接选择 |
| 6-3 团队协商 | `exp63/TeamNegotiationRunner` | `6-3_team_negotiation/run.py` | 分镜 ↔ 剪辑/声音协商 + 程序独立时长计算对账 |
| 6-4 信息分发 | `exp64/InformationDistributionRunner` | `6-4_information_distribution/run.py` | 同一事实三种信息安排，程序用 `earliest()` 核对 |
| 6-5 对账 | `exp65/ReconciliationRunner` | `6-5_reconciliation/{lab.py,run.py,evaluator.py}` | 局部通过能否转化为整体交付（多成员并行修复 + 合并验收） |
| 6-6 片场扩展 | `exp66/FilmStudioExtensionRunner` | `reference_materials/runtime/{04,05,06}*.py` | 任务板 / 定向邮箱 / 版本绑定审阅，全确定性 |
| 片场工作流 | `film/FilmStudioRunner` | `film_studio/{gudang_resources,gudang_produce_plan,gudang_timeline}.py` | 计划校验导出 + 时间线渲染，全确定性 |

共享层：`shared/Member` + `shared/ModelSession` 对应 Python 版 `shared/member.py` + `shared/chat.py`；
`film/FilmPlanService` 对应 Python 版 `shared/film_plan.py` 与 `gudang_resources.py` 的计划部分。

## 环境要求

- JDK 17+、Maven 3.9+
- OpenAI 兼容模型服务（默认 DeepSeek）：**实验 1–4 的正式运行（`--run`）与实验 5 的
  solo / team 模式（`--live`）需要 `BOOK_API_KEY`**；其余路径（预览、实验 5 的
  baseline / merge、实验 6、片场工作流）完全离线、不调用模型。
- 原片素材包可选：缺省指向同仓库 Python 素材目录
  `code/how-agentic/code/chapter06/film_studio/examples/gudang`（存在则校验素材，
  不存在则保留相对文件名并跳过存在性检查，文字实验不受影响）。

## 配置

环境变量（缺省见 `src/main/resources/application.yml`）：

| 变量 | 说明 | 缺省 |
| --- | --- | --- |
| `BOOK_BASE_URL` | 模型服务地址（OpenAI 兼容） | `https://api.deepseek.com/v1` |
| `BOOK_API_KEY` | 模型 API Key（run / live 模式必填） | 空 |
| `BOOK_MODEL` | 模型名 | `deepseek-chat` |
| `HOWAGENTIC_OUTPUT_DIR` | 运行输出根目录（各实验建 `<实验名>/<时间戳>/` 子目录） | `./runs` |
| `HOWAGENTIC_MEDIA_DIR` | 原片素材目录 | `../../how-agentic/code/chapter06/film_studio/examples/gudang` |
| `HOWAGENTIC_REQUEST_CAP` | 模型调用上限（对应 Python 版 call cap；当前为文档化保留项） | `48` |

## 运行

在 `chapter06` 目录下执行（`mvn spring-boot:run` 支持用 `--howagentic.chapter06.*`
参数控制；`-Dspring-boot.run.arguments` 内多个参数用空格分隔）：

```bash
# 预览（不调用模型）：任何实验不带 --run 时只打印任务材料与调用范围
mvn spring-boot:run -Dspring-boot.run.arguments="--howagentic.chapter06.experiment=1"

# 正式运行（需要 BOOK_API_KEY）
mvn spring-boot:run -Dspring-boot.run.arguments="--howagentic.chapter06.experiment=1 --howagentic.chapter06.run=true"
```

各实验入口命令：

| 实验 | 命令（`-Dspring-boot.run.arguments=` 后的内容） |
| --- | --- |
| 6-1 分镜协作 | `--howagentic.chapter06.experiment=1 [--howagentic.chapter06.run=true] [--howagentic.chapter06.cut-note="剪辑约定"]` |
| 6-2 专家交接 | `--howagentic.chapter06.experiment=2 [--howagentic.chapter06.run=true]` |
| 6-3 团队协商 | `--howagentic.chapter06.experiment=3 [--howagentic.chapter06.run=true]` |
| 6-4 信息分发 | `--howagentic.chapter06.experiment=4 [--howagentic.chapter06.run=true] [--howagentic.chapter06.condition=all\|solo_full\|solo_split\|team] [--howagentic.chapter06.variant=original\|changed\|both]`；另有 `--howagentic.chapter06.check-start=HH:MM`（本地核对拟议时刻） |
| 6-5 对账 | `--howagentic.chapter06.experiment=5` 下再选子命令（见下） |
| 6-6 片场扩展 | `--howagentic.chapter06.experiment=6`（确定性，离线） |
| 片场工作流 | `--howagentic.chapter06.experiment=7`（确定性，离线） |

实验 5 的子命令（`--howagentic.chapter06.experiment=5` 必带）：

```bash
mvn spring-boot:run -Dspring-boot.run.arguments="--howagentic.chapter06.experiment=5 --howagentic.chapter06.plan=true"        # 打印计划
mvn spring-boot:run -Dspring-boot.run.arguments="--howagentic.chapter06.experiment=5 --howagentic.chapter06.mode=baseline"  # 只评估给定有缺陷文件（离线）
mvn spring-boot:run -Dspring-boot.run.arguments="--howagentic.chapter06.experiment=5 --howagentic.chapter06.mode=merge"     # 恢复预置团队交付并验收（离线）
mvn spring-boot:run -Dspring-boot.run.arguments="--howagentic.chapter06.experiment=5 --howagentic.chapter06.mode=solo --howagentic.chapter06.live=true"   # 单成员修复（需密钥）
mvn spring-boot:run -Dspring-boot.run.arguments="--howagentic.chapter06.experiment=5 --howagentic.chapter06.mode=team --howagentic.chapter06.live=true"   # 双成员并行修复→合并→整体验收（需密钥）
# 可选：--howagentic.chapter06.inject-stale=true（solo 注入外部编辑制造版本冲突）；
#       --howagentic.chapter06.check-work=<目录> [--howagentic.chapter06.acceptance=true]（检查已有工作副本）
```

输出统一写入 `runs/<实验名>/<时间戳>/`（可用 `HOWAGENTIC_OUTPUT_DIR` 换根目录）：
各实验保留输入、调用记录（`calls/NN.json`）、中间产物与 `summary.json`；
模型调用失败不自动重试，错误与部分产物原样保留（与 Python 版一致）。

## 对照正文阅读

1. **6-1 分镜协作**：阅读 `exp61/StoryboardCollaborationRunner.workflow`——
   并发分工（`ExecutorService` + 两个 `Member`）→ 统一审阅 → `checkShots` 校验
   「只返回指派镜头」→ 至多一次局部修订。对照正文中「两份分镜怎样接成一个故事」。
2. **6-2 专家交接**：`SpecialistHandoffRunner.run` 中 `fresh.replaceHistory(...)`
   构造「只看到交接摘要」的新成员，与保有完整历史的 `editor` 对比同一追问的两种回答。
3. **6-3 团队协商**：`TeamNegotiationRunner.run` 末尾的独立时长计算
   `filmPlan.durationCheck`——程序用整帧往返算法核对成员给出的冲突数据，
   对应正文「局部通过不能当作整体交付」的机制。
4. **6-4 信息分发**：`InformationDistributionRunner.solve` 中 `team` 分支的
   「成员甲 → 消息 → 成员乙」与单体分支对比；`earliest()` 是确定性地平线，
   对应正文对「信息如何分布」影响共同判断的验证。
5. **6-5 对账**：`exp65` 是本例最重的实验——`Evaluator`（独立于候选工作区的
   测试器，编译 + 反射执行 holdout 用例）、`RepairWorkspace`（隔离副本 + 版本
   哈希冲突检测 + `merge` 前置校验）、`CodingAgent`（底层 `ChatModel` +
   `ToolCallingChatOptions` 手动工具循环，对照正文"必须实际使用工具"的约定）。
6. **6-6 片场扩展**：`exp66` 三个确定性机制（`TaskBoard` 唯一领取、`Mailbox`
   定向去重、`ReviewLedger` 版本绑定审阅）+ `JointReviewBoard` 自设计扩展
   （把审阅意见绑定到素材版本，替换素材后旧审阅自动 stale）。
7. **片场工作流**：`film/FilmStudioRunner` 演示计划候选校验导出（produce-plan
   dry-run）与 24fps 整帧时间线渲染（timeline），对应 `film_studio` 命令行脚本。

## 遗留说明

- 实验 5 的评估器为进程内执行（JDK 编译器 + 反射），不设墙钟超时：若候选代码
  死循环会导致进程挂起（Python 版以 4 秒子进程超时隔离）。
- 实验 1–4 的正式运行与实验 5 的 solo / team 依赖模型服务的稳定性；失败按
  「记录 + 不自动重试」策略处理，调用记录可在 `calls/` 中复查。
- 素材包缺省指向 Python 仓库目录，README 中 `../../how-agentic/...` 相对路径
  以本模块（`chapter06`）为基准；若仓库布局不同，请用 `HOWAGENTIC_MEDIA_DIR` 显式指定。
