# 第 3 章 理解上下文（Java / Spring AI 版）

> Python 版对应目录：`code/how-agentic/code/chapter03/`
> 正文：`wiki/学习/课程/How-Agentic-从零开始设计智能体/`

本章回答一个问题：当旅行要求不断更新、历史交互越积越长时，哪些内容应当进入下一次模型调用，哪些可以压缩归档或暂时移出？Java 版忠实转换了全部机制，其中**需要真实分词器、本地小模型或真实地图服务的部分用确定性模拟实现**，机制不变、依赖不引入：

| Python 版 | Java 版 | 说明 |
| --- | --- | --- |
| `travel_assistant/`（主案例） | `context/` + `tools/` + `agent/` + `practice/` | 上下文组装器（TaskState / Archive / ContextBuilder）+ 行程工具 + 两种 Agent 循环 |
| `3-1_tokenization/`（真实分词器 Qwen3/SmolLM2） | `exp31/`（模拟分词器 qwen3-sim / smollm2-sim） | 文本长度与 token 长度、聊天模板展开、对照关系核验 |
| `3-2_context_recovery/`（真实地图 + 模型） | `exp32/`（合成历史演示） | 两种输入预算下的压缩与回读 |
| `3-3_kv_reuse/`（真实小模型 PyTorch） | `exp33/`（确定性线性模型） | KV 复用是否保持计算结果、两阶段耗时 |
| `3-4_prefix_cache/`（真实模型服务） | `exp34/`（离线模拟 + 可选在线实测） | 共同前缀与实际缓存命中 |
| `result_view.py` | `common/ResultView.java` | 各实验生成 `experience.html` 结果页 |

## 环境要求

- JDK 17+、Maven 3.9+
- **默认全程离线**：练习与四个实验都不需要模型服务
- 可选：OpenAI 兼容模型服务（默认 DeepSeek）与 Tavily，用于旅行助手真实对话

## 配置

环境变量（缺省见 `src/main/resources/application.yml`）：

| 变量 | 说明 | 缺省 |
| --- | --- | --- |
| `BOOK_BASE_URL` | 模型服务地址 | `https://api.deepseek.com/v1` |
| `BOOK_API_KEY` | 模型 API Key | 必填（仅真实对话需要） |
| `BOOK_MODEL` | 模型名 | `deepseek-chat` |
| `TAVILY_API_KEY` | Tavily 搜索 Key | 必填（仅真实对话需要） |
| `HOWAGENTIC_OUTPUT_DIR` | 输出目录 | `./runs` |

章节自有配置（`howagentic.chapter03.*`）：`max-calls`（默认 8）、`context.max-tokens` / `context.reserve-tokens`（对应 Python 版 `config.toml` 的 `[context]` 段，默认 12000 / 3000）。

## 运行

在 `chapter03` 目录下：

```bash
mvn -q compile          # 编译验收
mvn spring-boot:run     # 离线演示：练习 + 实验 3-1 ~ 3-4，全部写入 runs/ 下
```

配置 `BOOK_API_KEY`（建议同时配置 `TAVILY_API_KEY`）后再运行，会在上述机制演示之后追加旅行助手真实对话（手动组装循环 + ChatMemory 多轮记忆），结果写入 `runs/agent-<时间戳>/`。

## 类结构清单

```
com.howagentic.chapter03
├── ContextChapterApplication       入口：SpringBootApplication + ApplicationRunner
├── common/
│   ├── SimpleTokenizer             模拟分词器（qwen3-sim / smollm2-sim / cl100k-sim）
│   ├── ResultView                  结果页渲染（对应 result_view.py）
│   └── JsonUtil                    JSON 工具（Jackson）
├── context/                        ← 本章核心：上下文组装器
│   ├── ViewMessage                 消息视图（role/content/tool_calls/tool_call_id）
│   ├── TaskState                   已确认约束状态（confirm / message）
│   ├── Archive                     长工具正文归档（SHA-256 去重 + 完整性校验）
│   ├── ContextBuilder              分轮 / 估算 / 压缩 / 预算内组装
│   └── ContextBudgetExceeded       必选输入超预算异常
├── tools/
│   └── TravelPlanTools             @Tool 五件套：read_document / search_web / read_plan / save_plan / read_archive
├── agent/
│   ├── ContextAwareManualLoop      手动循环 + 每轮 ContextBuilder 组装输入（对应 harness.py + loop.py）
│   └── TravelAssistantService      ChatClient + ChatMemory（MessageWindowChatMemory + Advisor）多轮状态
├── practice/
│   └── ContextPractice             本地练习：input / state / budget / recover（对应 practice.py）
├── exp31/TokenizationExperiment    实验 3-1：文本长度与 token 长度
├── exp32/ContextRecoveryExperiment 实验 3-2：多轮行程中的压缩与恢复
├── exp33/LinearLanguageModel       示意自回归模型（确定性线性模型）
│   └── KVCacheReuseExperiment      实验 3-3：KV 复用是否保持计算结果
└── exp34/PrefixCacheExperiment     实验 3-4：共同前缀与缓存命中（离线模拟 + 在线实测）
```

## 对照正文阅读指引

1. **正文"上下文组装"一节**：读 `context/ContextBuilder.java` 的 `build` 方法——必选部分（系统 + 当前约束 + 最新一轮）优先，旧轮次按从近到远在预算内逐个加入，超限即停止；`compact` 把超过 500 字符的工具正文归档为"预览 + 标识"，`read_archive` 按标识回读。
2. **实验 3-1**：跑完后打开 `runs/exp31-*/experience.html`。先看中文样本的 token 色块，再对比 `json_compact` 与 `json_pretty`（语义相同、仅排版空白不同，token 数量一致）；`unicode_nfc` 与 `unicode_nfd` 在两种模拟分词器下计数不同，体现"不同分词器切分差异"。注意：计数为示意口径，不等同于真实计费。
3. **实验 3-2**：打开 `runs/exp32-*/experience.html`，展开"实际输入与依据"：宽预算（28000）保留全部旧轮次，紧预算（3000）只保留最近的一轮，长工具正文均被压缩并可通过 `read_archive` 回读——对照 Python 版"同一行程，两种输入预算"的观察重点。
4. **实验 3-3**：`runs/exp33-*/experience.html` 中每个解码位置都应在容差内一致（模拟模型下逐位一致），且缓存路径每步只处理 1 个新 token、耗时更低——理解"KV 复用不引入额外信息，只省去重复计算"。耗时仅作示意。
5. **实验 3-4**：`runs/exp34-*/experience.html`。离线模拟下"稳定资料在前"（late）命中约 2073/2077，而"变化字段在前"（early）命中降至 118/2078——共同前缀越长，服务端缓存命中越多。页面明确标注"模拟服务端命中"，不冒充真实命中量；配置 `BOOK_API_KEY` 后自动转为在线实测，读取服务端 `prompt_cache_hit_tokens`。

## 与 Python 版的差异说明

- **分词**：Python 版下载真实分词器文件并运行真实编码；Java 版用启发式规则模拟（汉字每字 1 token、英文按块切子词、空白并入下一 token、`<|...|>` 整体 1 token），机制一致、数值不同。
- **KV 缓存**：Python 版运行 SmolLM2 135M 真实权重（约 269 MB 下载）；Java 版用确定性线性模型（状态 = 前缀嵌入累加）演示"缓存 = 复用前缀中间计算"，结果逐位一致。
- **上下文恢复**：Python 版由真实模型 + 高德地图生成三轮行程；Java 版用程序构造的多轮历史（含"模拟地图路线"长工具正文）演示压缩与回读，不依赖地图服务。
- **前缀缓存**：Python 版只做在线实测且绝不用客户端公共前缀冒充命中量；Java 版默认离线模拟（命中量明确标注为模拟值），配置 Key 后与 Python 版同样读取服务端 usage。
- **多轮状态**：Java 版额外演示 Spring AI 官方 `ChatMemory`（`MessageWindowChatMemory` + `MessageChatMemoryAdvisor`），与自定义 `ContextBuilder` 组装形成框架层 vs 机制层对照。
