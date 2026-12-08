package com.howagentic.chapter02.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * 工具登记表：把「工具说明 + 参数 Schema + 执行函数」登记在一起，执行前统一校验。
 *
 * <p>对应 Python 版 travel_assistant/registry.py 的 {@code ToolRegistry}。三个职责：
 * <ul>
 *   <li>{@link #add} 登记工具并检查 Schema 合法性（重复注册直接报错）；</li>
 *   <li>{@link #definitions} 生成发给模型的工具定义（受 {@link #visible} 过滤）；</li>
 *   <li>{@link #execute} 统一执行：预算检查 → 参数 JSON 解析 → 可见性校验 →
 *       参数 Schema 校验 → 调用处理函数，并把结果记入 {@link #events}。</li>
 * </ul>
 * 错误处理与 Python 版保持一致：参数/名称类错误返回
 * 「工具名称、参数或目标无效；请按工具说明修正。」，外部服务类异常返回
 * 「执行失败，请检查连接或回读当前结果。」（不回显可能带凭据的异常原文）。
 */
public class ToolRegistry {

    /** 一个已登记工具的全部信息。 */
    public record Entry(String name, String description, ObjectNode schema, Handler handler) {
    }

    /** 工具处理函数：接收已通过 Schema 校验的参数，返回结构化结果。 */
    @FunctionalInterface
    public interface Handler {
        Map<String, Object> apply(Map<String, Object> arguments);
    }

    /** 一次工具执行事件（工具名 + 结果），供实验报告与排查使用。 */
    public record Event(String tool, Map<String, Object> result) {
    }

    /** 极简 JSON 序列化工具。 */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Map<String, Entry> tools = new LinkedHashMap<>();
    private final int maxTools;
    private int calls = 0;
    private final List<Event> events = new ArrayList<>();
    /** null 表示全部工具可见；非空集合表示「本轮已加载」的工具（按需发现时使用）。 */
    private Set<String> visible = null;

    public ToolRegistry(int maxTools) {
        this.maxTools = maxTools;
    }

    /** 登记一个工具；名称重复或 Schema 非法时抛出异常。 */
    public void add(String name, String description, JsonNode schema, Handler handler) {
        if (tools.containsKey(name)) {
            throw new IllegalArgumentException("工具重复注册：" + name);
        }
        SchemaValidator.checkSchema(schema);
        tools.put(name, new Entry(name, description, (ObjectNode) schema, handler));
    }

    /** 返回全部登记工具（名称 → 说明），供工具目录使用。 */
    public Map<String, String> toolCatalog() {
        Map<String, String> catalog = new LinkedHashMap<>();
        for (Entry entry : tools.values()) {
            catalog.put(entry.name(), entry.description());
        }
        return catalog;
    }

    /** 当前可见工具的完整定义（type:function），用于随请求发给模型。 */
    public List<Map<String, Object>> definitions() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Entry entry : tools.values()) {
            if (!isVisible(entry.name())) {
                continue;
            }
            result.add(Map.of("type", "function", "function", Map.of(
                    "name", entry.name(),
                    "description", entry.description(),
                    "parameters", entry.schema())));
        }
        return result;
    }

    /** 把当前可见工具适配为 Spring AI 的 ToolCallback 列表（每轮动态构建，可见集变化后自动生效）。 */
    public List<org.springframework.ai.tool.ToolCallback> toolCallbacks() {
        List<org.springframework.ai.tool.ToolCallback> callbacks = new ArrayList<>();
        for (Entry entry : tools.values()) {
            if (isVisible(entry.name())) {
                callbacks.add(new RegistryToolCallback(this, entry));
            }
        }
        return callbacks;
    }

    /** 按 OpenAI 风格调用对象执行：{@code {"function": {"name": ..., "arguments": "..."}}}。 */
    public String executeJsonCall(String callJson) {
        try {
            JsonNode call = MAPPER.readTree(callJson);
            JsonNode function = call.path("function");
            String name = function.path("name").asText("");
            String arguments = function.path("arguments").asText("");
            return execute(name, arguments);
        } catch (Exception e) {
            return toJson(Map.of("ok", false, "error", "工具请求格式无效；请按工具说明修正。"));
        }
    }

    /**
     * 执行一个工具调用。预算耗尽时直接抛出 {@link IllegalStateException}（终止循环），
     * 与 Python 版 execute 的 {@code RuntimeError("已达到工具调用上限")} 行为一致。
     */
    public String execute(String name, String argumentsJson) {
        if (calls >= maxTools) {
            throw new IllegalStateException("已达到工具调用上限 " + maxTools + " 次");
        }
        calls++;
        Map<String, Object> result;
        try {
            Entry entry = tools.get(name);
            if (entry == null) {
                throw new IllegalArgumentException("未知工具名称：" + name);
            }
            if (!isVisible(name)) {
                throw new IllegalArgumentException("工具尚未加载：" + name);
            }
            JsonNode arguments = MAPPER.readTree(argumentsJson);
            SchemaValidator.validate(arguments, entry.schema());
            Map<String, Object> params = MAPPER.convertValue(arguments, MAPPER.getTypeFactory()
                    .constructMapType(LinkedHashMap.class, String.class, Object.class));
            result = entry.handler().apply(params);
        } catch (IllegalArgumentException e) {
            // 名称、参数或 Schema 校验失败：提示修正，不回显内部细节。
            result = Map.of("ok", false, "error", "工具名称、参数或目标无效；请按工具说明修正。");
        } catch (Exception e) {
            // 外部服务异常可能带有凭据，不将原始异常正文交给模型。
            result = Map.of("ok", false, "error", "执行失败，请检查连接或回读当前结果。");
        }
        events.add(new Event(name, result));
        System.out.println("  " + name + ": " + (result.get("ok") != null && !Boolean.TRUE.equals(result.get("ok"))
                ? "失败" : "完成"));
        return toJson(result);
    }

    /** 实验 2-2 用：替换某个工具的处理函数（模拟「结果在返回途中丢失」）。 */
    public void replaceHandler(String name, Handler handler) {
        Entry entry = tools.get(name);
        if (entry == null) {
            throw new IllegalArgumentException("未知工具名称：" + name);
        }
        tools.put(name, new Entry(entry.name(), entry.description(), entry.schema(), handler));
    }

    /** 实验 2-2 用：取回某个工具当前的处理函数。 */
    public Handler getHandler(String name) {
        Entry entry = tools.get(name);
        return entry == null ? null : entry.handler();
    }

    /** 按需发现：加载一批工具名（加入 visible 集合）。 */
    public void loadTools(Set<String> names) {
        if (visible == null) {
            visible = new LinkedHashSet<>();
        }
        visible.addAll(names);
    }

    /** 设置可见集合（null 表示全部提供）。 */
    public void setVisible(Set<String> visible) {
        this.visible = visible;
    }

    /** 当前工具是否对模型可见。 */
    public boolean isVisible(String name) {
        return visible == null || visible.contains(name);
    }

    /** 已执行的工具调用次数。 */
    public int calls() {
        return calls;
    }

    /** 本次运行的全部工具执行事件。 */
    public List<Event> events() {
        return events;
    }

    /** 把结果对象序列化为 JSON 字符串。 */
    public static String toJson(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("结果序列化失败", e);
        }
    }
}
