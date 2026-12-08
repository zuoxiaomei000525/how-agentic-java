package com.howagentic.chapter02.plugin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.howagentic.chapter02.core.ToolRegistry;

import org.springframework.core.io.Resource;

/**
 * 按需加载的行程指南 Skill。
 *
 * <p>对应 Python 版 travel_assistant/plugins/skill.py：初始只向系统消息提供一行
 * 用途摘要，模型需要这些方法时才调用 {@code load_skill} 读取完整正文。
 * 加载只返回指南文本，不自动执行其中的文字；是否真正遵循其中的核对步骤，
 * 必须结合实际查询记录与保存的路线来判断（「加载」不等于「采用」）。
 */
public class SkillPlugin {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 登记 load_skill 工具并返回追加到系统消息的用途摘要。 */
    public static String registerSkill(ToolRegistry registry, Resource skillFile) {
        registry.add("load_skill", "加载 travel-plan：整理旅行约束、备选安排以及保存和回读行程的方法。",
                skillSchema(), args -> loadSkill(skillFile, (String) args.get("name")));
        return "可用技能 travel-plan：整理和修改旅行方案。需要这些方法时，先调用 load_skill 读取指导。";
    }

    /** load_skill：返回 SKILL.md 完整正文。 */
    private static Map<String, Object> loadSkill(Resource skillFile, String name) {
        if (!"travel-plan".equals(name)) {
            throw new IllegalArgumentException("仅支持加载 travel-plan 技能");
        }
        try {
            String text = skillFile.getContentAsString(StandardCharsets.UTF_8);
            return Map.of("ok", true, "name", name, "text", text);
        } catch (IOException e) {
            throw new IllegalStateException("技能文件读取失败", e);
        }
    }

    /** name 参数：枚举只允许 travel-plan。 */
    private static ObjectNode skillSchema() {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "string");
        node.putArray("enum").add("travel-plan");
        ObjectNode object = MAPPER.createObjectNode();
        object.put("type", "object");
        ObjectNode props = MAPPER.createObjectNode();
        props.set("name", node);
        object.set("properties", props);
        object.putArray("required").add("name");
        object.put("additionalProperties", false);
        return object;
    }
}
