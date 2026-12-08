package com.howagentic.chapter02.plugin;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.howagentic.chapter02.core.ToolRegistry;

/**
 * 工具按需发现：在原登记表中按需暴露工具定义，不改变工具的实现与执行路径。
 *
 * <p>对应 Python 版 travel_assistant/plugins/discovery.py：
 * <ul>
 *   <li>{@code discover_tools} 不传 names 时返回工具目录（名称 + 用途），
 *       传入工具名列表时把完整定义加载进 visible 集合；</li>
 *   <li>初始只对模型暴露 {@code discover_tools} 本身；未加载的工具不能执行
 *       （执行前同步校验，见 {@link ToolRegistry#execute}）。</li>
 * </ul>
 * 该机制只控制上下文中展示哪些工具定义，不能替代业务权限控制。
 */
public class DiscoveryPlugin {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 登记 discover_tools 并返回追加到系统消息的用法说明。 */
    public static String registerDiscovery(ToolRegistry registry) {
        registry.add("discover_tools", "不传 names 时查看工具目录；传入工具名列表时加载完整定义，随后再调用。",
                discoverSchema(), args -> discover(registry, castNames(args.get("names"))));
        // 初始只暴露发现入口本身。
        registry.setVisible(new LinkedHashSet<>(Set.of("discover_tools")));
        return "工具按需加载。先调用 discover_tools 查看目录，再加载所需工具的定义；未加载的工具不能执行。";
    }

    /** discover_tools：目录查询或按名加载。 */
    private static Map<String, Object> discover(ToolRegistry registry, List<String> names) {
        if (names == null || names.isEmpty()) {
            // 目录：全部工具的名称与说明（不含 discover_tools 自身）。
            List<Map<String, Object>> catalog = new ArrayList<>();
            for (Map.Entry<String, String> item : registry.toolCatalog().entrySet()) {
                if (!item.getKey().equals("discover_tools")) {
                    catalog.add(Map.of("name", item.getKey(), "description", item.getValue()));
                }
            }
            return Map.of("ok", true, "catalog", catalog);
        }
        for (String name : names) {
            if (!registry.toolCatalog().containsKey(name)) {
                return Map.of("ok", false, "error", "unknown_tool", "hint", "先查询目录，再选择其中的工具。");
            }
        }
        registry.loadTools(new LinkedHashSet<>(names));
        // 返回已加载工具的完整定义（此时 visible 已更新）。
        List<Map<String, Object>> definitions = new ArrayList<>();
        for (Map<String, Object> item : registry.definitions()) {
            @SuppressWarnings("unchecked")
            Map<String, Object> function = (Map<String, Object>) item.get("function");
            if (names.contains(function.get("name"))) {
                definitions.add(item);
            }
        }
        return Map.of("ok", true, "definitions", definitions);
    }

    /** names 参数缺省时不传值（required 为空）；数组元素为字符串，最多 8 个且必须唯一。 */
    private static ObjectNode discoverSchema() {
        ObjectNode string = MAPPER.createObjectNode();
        string.put("type", "string");
        ObjectNode items = string;

        ObjectNode array = MAPPER.createObjectNode();
        array.put("type", "array");
        array.set("items", items);
        array.put("maxItems", 8);
        array.put("uniqueItems", true);

        ObjectNode object = MAPPER.createObjectNode();
        object.put("type", "object");
        ObjectNode props = MAPPER.createObjectNode();
        props.set("names", array);
        object.set("properties", props);
        // required 为空：允许不传 names 直接查看目录。
        object.putArray("required");
        object.put("additionalProperties", false);
        return object;
    }

    /** 把参数里的 names（可能是 List）安全转成字符串列表。 */
    private static List<String> castNames(Object raw) {
        if (raw == null) {
            return null;
        }
        List<String> names = new ArrayList<>();
        for (Object item : (List<?>) raw) {
            names.add(String.valueOf(item));
        }
        return names;
    }
}
