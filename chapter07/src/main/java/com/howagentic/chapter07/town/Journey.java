package com.howagentic.chapter07.town;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.howagentic.chapter07.component.CheckerRunner;
import com.howagentic.chapter07.llm.JsonUtil;
import com.howagentic.chapter07.llm.LlmClient;
import com.howagentic.chapter07.tools.JourneyToolExecutor;
import com.howagentic.chapter07.tools.ToolEventSink;
import com.howagentic.chapter07.tools.TownTools;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.support.ToolCallbacks;

/**
 * 四幕游戏引擎（灯火小镇），对应 Python 版 town/engine.py 的 {@code Journey}。
 *
 * <p>旅程是一条完整可存档的故事线：arrival（广场试灯 → 形成技能 v1）→
 * reuse（河岸接力）→ workshop（编写核对组件并启用）→ choice（确认图书馆用途 →
 * 版本化技能 v2 → 图书馆交付 → 回归检查）→ finale。每一次推进都会把事件、
 * 交付、技能与组件写进 state.json，可随时中断、查看与切换版本。
 */
public class Journey implements ToolEventSink {

    /** 每幕任务的最大模型轮次（对应 Python 版 range(8)）。 */
    private static final int MAX_ROUNDS = 8;

    private final Path path;
    private final Path file;
    private final ChatModel chatModel;
    private final String baseUrl;
    private final String model;
    private final Path sourceDir;
    private final Map<String, Object> state;
    private LlmClient client;

    public Journey(Path path, ChatModel chatModel, String baseUrl, String model, Path sourceDir) {
        this.path = path.toAbsolutePath().normalize();
        this.chatModel = chatModel;
        this.baseUrl = baseUrl;
        this.model = model;
        this.sourceDir = sourceDir;
        try {
            Files.createDirectories(this.path);
        } catch (Exception e) {
            throw new IllegalStateException("无法创建旅程目录：" + this.path, e);
        }
        this.file = this.path.resolve("state.json");
        if (Files.isRegularFile(this.file)) {
            this.state = JsonUtil.readMap(this.file);
        } else {
            this.state = new LinkedHashMap<>();
            state.put("id", this.path.getFileName().toString());
            state.put("created_at", JsonUtil.now());
            state.put("stage", "arrival");
            state.put("events", new ArrayList<Map<String, Object>>());
            state.put("deliveries", new LinkedHashMap<String, Object>());
            state.put("skills", new LinkedHashMap<String, Object>());
            state.put("active_skill", null);
            state.put("component", null);
            state.put("choice", null);
            state.put("location", "square");
            state.put("error", null);
            state.put("completed", false);
            state.put("call_cap", 40);
            event("welcome", "小灯到任", "团团：今晚灯会就要开始了。先替广场试一次灯吧！");
        }
        this.client = null;
    }

    public Path path() {
        return path;
    }

    public Map<String, Object> getState() {
        return state;
    }

    /** 存档。 */
    public void save() {
        JsonUtil.writeJson(file, state);
    }

    /** 追加一条事件（无附加字段）并立即存档。 */
    public Map<String, Object> event(String kind, String title, String text) {
        return event(kind, title, text, null);
    }

    /** 追加一条事件并立即存档（对应 Python 版 event）。 */
    public Map<String, Object> event(String kind, String title, String text, Map<String, Object> data) {
        List<Map<String, Object>> events = events();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", String.format("e%03d", events.size() + 1));
        row.put("at", JsonUtil.now());
        row.put("kind", kind);
        row.put("title", title);
        row.put("text", text);
        if (data != null) {
            row.putAll(data);
        }
        events.add(row);
        save();
        return row;
    }

    /** 快照：状态 + 用量 + 场地 + 当前任务（对应 Python 版 snapshot）。 */
    public Map<String, Object> snapshot() {
        Map<String, Object> data = JsonUtil.deepCopy(state);
        data.put("usage", LlmClient.usageOf(path));
        Map<String, Object> places = new LinkedHashMap<>();
        for (Map.Entry<String, World.Place> entry : World.PLACES.entrySet()) {
            Map<String, Object> place = new LinkedHashMap<>();
            place.put("name", entry.getValue().name());
            place.put("host", entry.getValue().host());
            place.put("line", entry.getValue().line());
            places.put(entry.getKey(), place);
        }
        data.put("places", places);
        String stage = String.valueOf(state.get("stage"));
        int number = switch (stage) {
            case "arrival" -> 1;
            case "reuse" -> 2;
            case "workshop" -> 3;
            case "choice", "finale" -> 4;
            default -> 4;
        };
        data.put("mission", World.mission(number,
                state.get("choice") == null ? "quiet" : String.valueOf(state.get("choice"))));
        data.put("evidence_available", Files.isDirectory(path.resolve("calls")));
        return data;
    }

    /** 惰性模型客户端：冻结源码版本并记录本次运行程序（对应 Python 版 http_client）。 */
    public LlmClient httpClient() {
        freezeSourceRevision();
        if (client == null) {
            client = new LlmClient(chatModel, path, ((Number) state.get("call_cap")).intValue(),
                    baseUrl, model);
        }
        return client;
    }

    /** 记录源码版本到旅程 source/ 目录（对应 Python 版 http_client 的签名与快照）。 */
    private void freezeSourceRevision() {
        Map<String, String> sources = new TreeMap<>();
        Path src = sourceDir.toAbsolutePath().normalize();
        if (Files.isDirectory(src)) {
            try (Stream<Path> walk = Files.walk(src)) {
                for (Path file : walk.filter(Files::isRegularFile).toList()) {
                    sources.put(String.valueOf(src.relativize(file)), Files.readString(file));
                }
            } catch (Exception ignored) {
                // 快照失败不阻断游戏
            }
        }
        String signature = JsonUtil.sha256(JsonUtil.json(sources));
        if (!signature.equals(state.get("source_revision"))) {
            Path folder = path.resolve("source").resolve(signature.substring(0, 12));
            try {
                Files.createDirectories(folder);
                for (Map.Entry<String, String> entry : sources.entrySet()) {
                    writeText(folder.resolve(entry.getKey()), entry.getValue());
                }
            } catch (Exception ignored) {
                // 快照失败不阻断游戏
            }
            state.put("source_revision", signature);
            event("runtime", "记录本次运行程序", "保存当前源码版本，便于核对后续调用的实现。",
                    Map.of("source_sha256", signature));
        }
    }

    /** 执行一个任务（对应 Python 版 run_mission）：可断点恢复、最多 8 轮、交付即返回。 */
    public void runMission(int number, String skillVersion) {
        Map<String, Object> task = World.mission(number,
                state.get("choice") == null ? null : String.valueOf(state.get("choice")));
        task.put("skill_version", skillVersion != null ? skillVersion : state.get("active_skill"));
        String missionId = String.valueOf(task.get("id"));
        if (deliveries().containsKey(missionId)) {
            return;
        }
        Path conversation = path.resolve("missions").resolve(missionId + ".json");
        List<Message> messages;
        if (Files.isRegularFile(conversation)) {
            List<Map<String, Object>> raw = JsonUtil.readMapList(conversation);
            messages = rebuildMessages(raw);
        } else {
            Map<String, Object> userData = new LinkedHashMap<>();
            userData.put("task", task.get("title"));
            userData.put("place", task.get("place"));
            userData.put("request", task.get("request"));
            userData.put("available_skill", task.get("skill_version"));
            userData.put("available_component", state.get("component"));
            userData.put("human_choice", number == 4 ? state.get("choice") : null);
            messages = new ArrayList<>();
            messages.add(new SystemMessage(SYSTEM));
            messages.add(new UserMessage(JsonUtil.json(userData)));
            writeJson(conversation, LlmClient.rawMessages(messages));
            event("mission", String.valueOf(task.get("title")),
                    "团团：" + (number == 2 ? "这次换了场地。把上次留下的方法带上吧。"
                            : "具体要求和物资都可以到现场查阅。"),
                    Map.of("mission", missionId));
        }
        JourneyToolExecutor executor = new JourneyToolExecutor(state, task, path, this);
        TownTools tools = new TownTools(executor);
        List<ToolCallback> callbacks = List.of(ToolCallbacks.from(tools));
        LlmClient client = httpClient();
        for (int round = 0; round < MAX_ROUNDS; round++) {
            // 恢复：取最后一个助手消息，找其中尚未答复的工具调用（对应 Python 版 pending）
            AssistantMessage lastAssistant = findLastAssistant(messages);
            List<AssistantMessage.ToolCall> pending = lastAssistant == null
                    ? List.of() : pendingCalls(lastAssistant, messages);
            if (pending.isEmpty()) {
                AssistantMessage reply = client.call(messages, callbacks);
                messages.add(reply);
                writeJson(conversation, LlmClient.rawMessages(messages));
                if (reply.getText() != null && !reply.getText().isBlank()) {
                    event("speech", "小灯", reply.getText(), Map.of("mission", missionId));
                }
                pending = reply.getToolCalls();
                if (pending.isEmpty()) {
                    messages.add(new UserMessage("请实际调用工具交付方案，口头说明不会改变场地状态。"));
                    writeJson(conversation, LlmClient.rawMessages(messages));
                    continue;
                }
            }
            boolean deliveredThisRound = false;
            for (AssistantMessage.ToolCall call : pending) {
                Map<String, Object> result;
                try {
                    Map<String, Object> args = JsonUtil.parseObject(call.arguments());
                    if (args == null) {
                        throw new IllegalArgumentException("工具参数应为对象");
                    }
                    result = dispatch(executor, call.name(), args);
                    recordToolEvent(call.name(), args, result, missionId);
                } catch (Exception error) {
                    result = new LinkedHashMap<>();
                    result.put("error", error.getClass().getSimpleName());
                    result.put("message", truncate(String.valueOf(error.getMessage()), 220));
                    event("tool_error", "工具未完成", truncate(String.valueOf(error.getMessage()), 220),
                            Map.of("mission", missionId));
                }
                messages.add(ToolResponseMessage.builder().responses(List.of(
                        new ToolResponseMessage.ToolResponse(call.id(), call.name(),
                                JsonUtil.json(result)))).build());
                writeJson(conversation, LlmClient.rawMessages(messages));
                if (deliveries().containsKey(missionId)) {
                    deliveredThisRound = true;
                    break;
                }
            }
            if (deliveredThisRound) {
                event("delivered", String.valueOf(task.get("title")) + "已就绪",
                        "物资和场地要求经独立检查通过。", Map.of("mission", missionId));
                return;
            }
        }
        throw new IllegalStateException("本步已到 8 轮上限，尚未完成交付。可以查看日志后继续，已有调用计入同一预算。");
    }

    /** 按工具名分派到旅程执行器（对应 Python 版 execute_tool 的调用）。 */
    private Map<String, Object> dispatch(JourneyToolExecutor executor, String name, Map<String, Object> args) {
        return switch (name) {
            case "inspect" -> executor.inspect(args.get("place") == null ? null : String.valueOf(args.get("place")));
            case "load_skill" -> executor.loadSkill();
            case "preview" -> executor.preview(asMapOrNull(args.get("plan")));
            case "run_component" -> executor.runComponent(asMapOrNull(args.get("plan")));
            case "deliver" -> executor.deliver(asMapOrNull(args.get("plan")));
            default -> throw new IllegalArgumentException("未知工具");
        };
    }

    /** 工具回执事件（对应 Python 版 execute_tool 里的 event('tool', ...)）。 */
    @Override
    public void recordToolEvent(String name, Map<String, Object> arguments,
                                Map<String, Object> result, String missionId) {
        String title = switch (name) {
            case "inspect" -> "查阅现场";
            case "load_skill" -> "读取技能";
            case "preview" -> "环境预检";
            case "deliver" -> "交付检查";
            case "run_component" -> "调用自己的程序";
            default -> name;
        };
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("mission", missionId);
        data.put("tool", name);
        data.put("arguments", arguments);
        data.put("result", result);
        event("tool", title, "", data);
    }

    /** 形成技能 v1（对应 Python 版 form_skill）。 */
    public void formSkill() {
        Map<String, Object> skills = skills();
        if (skills.containsKey("v1")) {
            return;
        }
        List<Map<String, Object>> events = events();
        List<Map<String, Object>> evidence = events.stream()
                .filter(e -> "m1".equals(e.get("mission")) && "tool".equals(e.get("kind")))
                .toList();
        Set<String> ids = evidence.stream()
                .map(e -> String.valueOf(e.get("id")))
                .collect(Collectors.toSet());
        Path artifacts = path.resolve("artifacts");
        List<Path> attempts = sortedReviews(artifacts, "skill-attempt-", "review.json");
        Map<String, Object> previous = attempts.isEmpty()
                ? null : JsonUtil.readMap(attempts.get(attempts.size() - 1));
        Path latest = artifacts.resolve("skill-proposal.json");
        Path legacy = artifacts.resolve("skill-proposal-before-repair.json");
        if (Files.isRegularFile(latest) && attempts.isEmpty() && !Files.isRegularFile(legacy)) {
            JsonUtil.writeJson(legacy, JsonUtil.readMap(latest));
        }
        Map<String, Object> material = new LinkedHashMap<>();
        material.put("tool_evidence", evidence);
        material.put("allowed_source_event_ids", ids.stream().sorted().toList());
        material.put("previous_review", previous);
        Map<String, Object> proposal = httpClient().object(
                "你要从已完成的真实任务中整理可复用技能。不要预填下一任务答案，不保存具体库存、场地坐标或人数。"
                        + "返回 {\"title\":字符串,\"steps\":[操作步骤字符串],\"lessons\":[{\"lesson\":经验字符串,"
                        + "\"source_event_ids\":[实际事件ID]}]}。"
                        + "每条经验只可引用 allowed_source_event_ids 中的工具回执编号，不引用旁白或自行补出编号。"
                        + "如果提供 previous_review，按其中具体错误修订。"
                        + "步骤和经验使用中文，描述条件与做法，不宣称统计改善。",
                material);
        Path folder = artifacts.resolve(String.format("skill-attempt-%02d", attempts.size() + 1));
        JsonUtil.writeJson(folder.resolve("proposal.json"), proposal);
        JsonUtil.writeJson(latest, proposal);
        List<String> errors = SkillLibrary.validateProposal(proposal, ids);
        Map<String, Object> review = new LinkedHashMap<>();
        review.put("ok", errors.isEmpty());
        review.put("errors", errors);
        review.put("allowed_source_event_ids", ids.stream().sorted().toList());
        JsonUtil.writeJson(folder.resolve("review.json"), review);
        if (!errors.isEmpty()) {
            event("skill_rejected", "经验需要补充依据", String.join("；", errors),
                    Map.of("candidate", folder.getFileName().toString()));
            throw new IllegalArgumentException("经验检查未通过；具体反馈与候选已保留，继续时将用于修订");
        }
        Map<String, Object> skill = JsonUtil.deepCopy(proposal);
        skill.put("version", "v1");
        skill.put("scope", "所有活动；具体要求每次读取");
        skill.put("library_policy", null);
        skills.put("v1", skill);
        state.put("active_skill", "v1");
        JsonUtil.writeJson(artifacts.resolve("v1").resolve("skill.json"), skill);
        writeText(artifacts.resolve("v1").resolve("SKILL.md"), SkillLibrary.markdown(skill));
        event("skill", "留下第一份技能", "来源与格式已检查；在下一场任务中继续观察它是否可用。",
                Map.of("version", "v1"));
    }

    /** 生成并启用核对组件（对应 Python 版 build_component）。 */
    public void buildComponent() {
        if (state.get("component") != null) {
            return;
        }
        Path artifacts = path.resolve("artifacts");
        List<Path> attempts = sortedReviews(artifacts, "checker-", "candidate.json");
        List<Map<String, Object>> previous = new ArrayList<>();
        if (!attempts.isEmpty()) {
            Path last = attempts.get(attempts.size() - 1).getParent();
            Map<String, Object> candidate = JsonUtil.readMap(last.resolve("candidate.json"));
            Path gradeFile = last.resolve("grade.json");
            Object feedback = Files.isRegularFile(gradeFile) ? JsonUtil.readMap(gradeFile) : "未完成检查";
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("candidate", candidate);
            item.put("feedback", feedback);
            previous.add(item);
        }
        for (int offset = 0; offset < 2; offset++) {
            String name = String.format("checker-%02d", attempts.size() + offset + 1);
            Map<String, Object> material = new LinkedHashMap<>();
            material.put("task_schema_example", World.mission(1, null));
            material.put("skill", skills().get("v1"));
            material.put("previous", previous);
            Map<String, Object> candidate = httpClient().object(
                    "为灯火小镇生成一个纯函数 check(plan, task)，返回 bool，检查全部场地规则。"
                            + "只返回 {\"source\":完整Java源码,\"explanation\":简短中文说明}。"
                            + "源码必须是 public class GeneratedChecker，内含唯一方法 public boolean check(Map plan, Map task)；"
                            + "不导入包或仅 import java.util.*;，禁止注解、lambda、stream、反射、进程、线程与对象构造；"
                            + "可用 if/for/try/catch、字典 get、整数运算与比较；内置方法限 len/min/max/sum/int/bool/str/isinstance/dict/list/type。"
                            + "异常输入返回 false。整数不包括 bool。输入字段见任务；plan 包含 place, guests, start, end, lanterns, chairs, speakers, volume。"
                            + "所有数量非负整数，端点包含，end>start。缺字段要返回 false。不要写死某个任务的数值。",
                    material);
            Path folder = artifacts.resolve(name);
            JsonUtil.writeJson(folder.resolve("candidate.json"), candidate);
            String source = candidate.get("source") instanceof String s ? s : "";
            writeText(folder.resolve("checker.java"), source);
            Map<String, Object> report;
            try {
                report = CheckerRunner.grade(source);
            } catch (Exception error) {
                report = new LinkedHashMap<>();
                report.put("ok", false);
                report.put("error", error.getClass().getSimpleName() + ": "
                        + truncate(String.valueOf(error.getMessage()), 200));
            }
            JsonUtil.writeJson(folder.resolve("grade.json"), report);
            event("candidate", "检查程序候选",
                    candidate.get("explanation") instanceof String e ? e : "",
                    Map.of("version", name, "grade", report));
            if (Boolean.TRUE.equals(report.get("ok"))) {
                state.put("component", name);
                state.put("component_hash", JsonUtil.sha256(source));
                event("adopt", "启用核对组件", "候选通过有效方案、违规方案与边界输入检查。",
                        Map.of("version", name));
                return;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("candidate", candidate);
            item.put("feedback", report);
            previous = List.of(item);
        }
        throw new IllegalArgumentException("两份程序候选尚未通过检查，已保留源码和反馈，未启用。");
    }

    /** 为图书馆用途版本化技能（对应 Python 版 version_skill）。 */
    public void versionSkill() {
        Map<String, Object> skills = skills();
        if (skills.containsKey("v2")) {
            return;
        }
        String choice = String.valueOf(state.get("choice"));
        Map<String, Object> policy = new LinkedHashMap<>();
        policy.put("scope", "library");
        policy.put("mode", choice);
        policy.put("volume_limit", "quiet".equals(choice) ? 0 : 1);
        Map<String, Object> material = new LinkedHashMap<>();
        material.put("skill_v1", skills.get("v1"));
        material.put("confirmed_policy", policy);
        material.put("meaning", "quiet".equals(choice)
                ? "安静阅读，不使用音箱" : "轻声故事会，需要音箱，音量为1");
        Map<String, Object> candidate = httpClient().object(
                "根据业务负责人的确认，为现有技能补充一段仅适用于图书馆的操作说明。"
                        + "不要改写通用步骤，不将图书馆条件用于广场或河岸。"
                        + "返回 {\"library_steps\":[字符串],\"reason\":字符串}。",
                material);
        JsonUtil.writeJson(path.resolve("artifacts").resolve("v2-proposal.json"), candidate);
        Object stepsValue = candidate.get("library_steps");
        if (!(stepsValue instanceof List<?> steps) || steps.isEmpty()
                || steps.stream().anyMatch(x -> !(x instanceof String))) {
            throw new IllegalArgumentException("用途补充未通过格式检查");
        }
        List<String> librarySteps = steps.stream().map(String::valueOf).toList();
        Map<String, Object> skill = SkillLibrary.version(choice,
                JsonUtil.castMap(skills.get("v1")), librarySteps);
        skills.put("v2", skill);
        JsonUtil.writeJson(path.resolve("artifacts").resolve("v2").resolve("skill.json"), skill);
        try {
            String v1Markdown = Files.readString(path.resolve("artifacts").resolve("v1").resolve("SKILL.md"));
            writeText(path.resolve("artifacts").resolve("v2").resolve("SKILL.md"),
                    v1Markdown + SkillLibrary.libraryAppendix(librarySteps));
        } catch (Exception e) {
            throw new IllegalStateException("SKILL.md 读取失败：" + e.getMessage(), e);
        }
        event("version", "为图书馆保留另一种做法",
                candidate.get("reason") instanceof String r ? r : "",
                Map.of("version", "v2", "policy", policy));
    }

    /** 推进一幕（对应 Python 版 advance）。 */
    public void advance(String choice) {
        state.put("error", null);
        save();
        try {
            String stage = String.valueOf(state.get("stage"));
            switch (stage) {
                case "arrival" -> {
                    runMission(1, null);
                    formSkill();
                    state.put("stage", "reuse");
                    event("chapter", "第二幕 · 河岸接力",
                            "阿栗：同样是灯会，河边可只有一个小电箱。带上方法，重新看现场吧。");
                }
                case "reuse" -> {
                    runMission(2, null);
                    state.put("stage", "workshop");
                    event("chapter", "第三幕 · 给自己做一件工具",
                            "小灯已经留下了操作说明。现在试着把反复核对的规则写成程序。");
                }
                case "workshop" -> {
                    buildComponent();
                    runMission(3, null);
                    state.put("stage", "choice");
                    event("question", "第四幕 · 墨墨的邀请",
                            "墨墨：图书馆也想亮灯。我们是一起安静读书，还是办一场轻声故事会？由你来定。");
                }
                case "choice" -> {
                    if (state.get("choice") == null) {
                        if (!("quiet".equals(choice) || "story".equals(choice))) {
                            throw new IllegalArgumentException("请先确认图书馆的活动用途");
                        }
                        state.put("choice", choice);
                        event("human", "用途已经确认",
                                "quiet".equals(choice) ? "安静阅读" : "轻声故事会",
                                Map.of("actor", "user", "choice", choice));
                    } else if (choice != null && !choice.equals(state.get("choice"))) {
                        throw new IllegalArgumentException("本旅程的用途已确认；尝试另一种选择请新建旅程");
                    }
                    versionSkill();
                    runMission(4, "v2");
                    Map<String, Object> old = JsonUtil.castMap(deliveries().get("m3"));
                    Map<String, Object> regression = new LinkedHashMap<>();
                    regression.put("plaza_still_valid", Boolean.TRUE.equals(
                            World.checkPlan(old.get("plan"), JsonUtil.castMap(old.get("task"))).get("ok")));
                    Map<String, Object> v1 = JsonUtil.castMap(skills().get("v1"));
                    Map<String, Object> v2 = JsonUtil.castMap(skills().get("v2"));
                    regression.put("common_steps_unchanged",
                            JsonUtil.canonical(v1.get("steps")).equals(JsonUtil.canonical(v2.get("steps"))));
                    regression.put("scope", JsonUtil.castMap(v2.get("library_policy")).get("scope"));
                    regression.put("note", "核对旧交付与通用步骤，不等同于重新运行一次广场智能体。");
                    JsonUtil.writeJson(path.resolve("artifacts").resolve("v2").resolve("regression.json"),
                            regression);
                    if (!Boolean.TRUE.equals(regression.get("plaza_still_valid"))
                            || !Boolean.TRUE.equals(regression.get("common_steps_unchanged"))) {
                        throw new IllegalArgumentException("旧用途检查失败");
                    }
                    state.put("stage", "finale");
                    state.put("completed", true);
                    state.put("active_skill", "v2");
                    event("adopt", "采用技能 v2", "图书馆交付与原用途检查通过；v1 继续保留。",
                            Map.of("version", "v2"));
                    event("ending", "灯火亮起，每一处都刚刚好",
                            "广场有欢呼，河岸有倒影，图书馆也有自己的灯光。小灯把今晚的方法收好，留给下一次出发。",
                            Map.of("regression", regression));
                }
                default -> throw new IllegalArgumentException("本次故事已经完成，可以查看记录、切换版本或新建旅程");
            }
            save();
        } catch (Exception error) {
            state.put("error", String.valueOf(error.getMessage()));
            event("error", "在这里停一下", String.valueOf(error.getMessage()));
            throw error;
        }
    }

    /** 切换采用版本（对应 Python 版 switch_version）。 */
    public Map<String, Object> switchVersion(String version) {
        if (!Boolean.TRUE.equals(state.get("completed")) || !skills().containsKey(version)) {
            throw new IllegalArgumentException("故事完成后才能切换已有版本");
        }
        String previous = state.get("active_skill") == null ? null : String.valueOf(state.get("active_skill"));
        state.put("active_skill", version);
        event("rollback", "采用 " + version,
                "改变下一次读取的技能；已经发生的交付与业务确认保留。",
                Map.of("previous", previous, "version", version));
        return snapshot();
    }

    /** 新建旅程（对应 Python 版 new_journey）。 */
    public static Journey newJourney(Path root, ChatModel chatModel, String baseUrl, String model, Path sourceDir) {
        String name = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
                + "-" + randomHex(6);
        return new Journey(root.resolve(name), chatModel, baseUrl, model, sourceDir);
    }

    // ---- 内部工具 ----

    /** 四幕游戏的系统提示词（对应 Python 版 engine.SYSTEM）。 */
    public static final String SYSTEM = "你是灯火小镇的新管理员小灯。帮助居民筹办灯会，做事认真但语言轻快。"
            + "通过工具了解当前任务并交付实际方案。每个场地的库存和要求可能不同，时间单位是从零点起的分钟数。"
            + "所有决定必须依据当前资料；不要以口头宣称代替 deliver。每轮可用一句简短中文说明正在做的事，然后调用工具。"
            + "若有技能，主动读取并使用；若有已采用的组件，交付前实际调用组件核对同一份方案。"
            + "工具失败时根据反馈修订。不要透露内部思考，不要调用工具外的能力。";

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> events() {
        return (List<Map<String, Object>>) state.get("events");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> deliveries() {
        return (Map<String, Object>) state.get("deliveries");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> skills() {
        return (Map<String, Object>) state.get("skills");
    }

    /** 找到最后一个助手消息（对应 Python 版反向扫描 role == assistant）。 */
    private AssistantMessage findLastAssistant(List<Message> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i) instanceof AssistantMessage assistant) {
                return assistant;
            }
        }
        return null;
    }

    /** 助手消息中尚未得到 tool 答复的调用（对应 Python 版 pending）。 */
    private List<AssistantMessage.ToolCall> pendingCalls(AssistantMessage assistant, List<Message> messages) {
        int index = messages.indexOf(assistant);
        Set<String> answered = new HashSet<>();
        for (int i = index + 1; i < messages.size(); i++) {
            if (messages.get(i) instanceof ToolResponseMessage toolResponse) {
                for (ToolResponseMessage.ToolResponse response : toolResponse.getResponses()) {
                    answered.add(response.id());
                }
            }
        }
        return assistant.getToolCalls().stream()
                .filter(call -> !answered.contains(call.id()))
                .toList();
    }

    /** 从持久化的原始消息重建 Spring AI 消息（用于中断恢复）。 */
    private List<Message> rebuildMessages(List<Map<String, Object>> raw) {
        List<Message> messages = new ArrayList<>();
        Map<String, String> callNames = new LinkedHashMap<>();
        for (Map<String, Object> item : raw) {
            String role = String.valueOf(item.get("role"));
            switch (role) {
                case "system" -> messages.add(new SystemMessage(String.valueOf(item.get("content"))));
                case "user" -> messages.add(new UserMessage(String.valueOf(item.get("content"))));
                case "assistant" -> {
                    List<AssistantMessage.ToolCall> calls = new ArrayList<>();
                    if (item.get("tool_calls") instanceof List<?> list) {
                        for (Object entry : list) {
                            if (entry instanceof Map<?, ?> callMap) {
                                Map<String, Object> cm = JsonUtil.castMap(callMap);
                                Map<String, Object> function = asMap(cm.get("function"));
                                String id = String.valueOf(cm.get("id"));
                                String type = cm.get("type") == null ? "function" : String.valueOf(cm.get("type"));
                                String name = String.valueOf(function.get("name"));
                                String arguments = String.valueOf(function.get("arguments"));
                                callNames.put(id, name);
                                calls.add(new AssistantMessage.ToolCall(id, type, name, arguments));
                            }
                        }
                    }
                    var builder = AssistantMessage.builder();
                    if (item.get("content") != null) {
                        builder.content(String.valueOf(item.get("content")));
                    }
                    if (!calls.isEmpty()) {
                        builder.toolCalls(calls);
                    }
                    messages.add(builder.build());
                }
                case "tool" -> {
                    String id = String.valueOf(item.get("tool_call_id"));
                    String name = callNames.getOrDefault(id, "tool");
                    messages.add(ToolResponseMessage.builder().responses(List.of(
                            new ToolResponseMessage.ToolResponse(id, name,
                                    String.valueOf(item.get("content"))))).build());
                }
                default -> throw new IllegalArgumentException("未知消息角色：" + role);
            }
        }
        return messages;
    }

    /** 收集 artifacts 下「前缀开头目录 + 文件名」的排序列表（对应 Python 版 glob 加 sorted）。 */
    private static List<Path> sortedReviews(Path artifacts, String prefix, String fileName) {
        if (!Files.isDirectory(artifacts)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.list(artifacts)) {
            return stream.filter(Files::isDirectory)
                    .filter(p -> p.getFileName().toString().startsWith(prefix))
                    .map(p -> p.resolve(fileName))
                    .filter(Files::isRegularFile)
                    .sorted()
                    .toList();
        } catch (Exception e) {
            return List.of();
        }
    }

    private static void writeJson(Path path, Object value) {
        JsonUtil.writeJson(path, value);
    }

    private static void writeText(Path path, String content) {
        try {
            Files.createDirectories(path.getParent());
            Files.writeString(path, content);
        } catch (Exception e) {
            throw new IllegalStateException("文本落盘失败：" + path, e);
        }
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> map ? JsonUtil.castMap(map) : Map.of();
    }

    private static Map<String, Object> asMapOrNull(Object value) {
        return value instanceof Map<?, ?> map ? JsonUtil.castMap(map) : null;
    }

    private static String randomHex(int length) {
        Random random = new Random();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < length; i++) {
            sb.append("0123456789abcdef".charAt(random.nextInt(16)));
        }
        return sb.toString();
    }
}
