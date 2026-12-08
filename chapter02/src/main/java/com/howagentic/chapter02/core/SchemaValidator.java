package com.howagentic.chapter02.core;

import java.util.Iterator;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 极简 JSON Schema 校验器（仅覆盖本章用到的子集）。
 *
 * <p>对应 Python 版 registry.py 中的 jsonschema 校验，但只实现本章工具 Schema
 * 用到的规则，避免引入重型依赖：
 * <ul>
 *   <li>{@code object}：校验 {@code properties}、{@code required}、{@code additionalProperties: false}；</li>
 *   <li>{@code string}：校验 {@code minLength}、{@code maxLength}、{@code enum}；</li>
 *   <li>{@code array}：校验 {@code items}（元素类型）、{@code maxItems}、{@code uniqueItems}。</li>
 * </ul>
 * 校验失败统一抛 {@link IllegalArgumentException}，由 {@link ToolRegistry#execute}
 * 转换为「工具名称、参数或目标无效；请按工具说明修正。」。
 */
public final class SchemaValidator {

    private SchemaValidator() {
    }

    /** 注册工具前检查 Schema 本身合法（对应 jsonschema 的 check_schema）。 */
    public static void checkSchema(JsonNode schema) {
        if (schema == null || !schema.isObject()) {
            throw new IllegalArgumentException("工具参数 Schema 必须是 JSON 对象");
        }
        String type = schema.path("type").asText("");
        if (!type.isEmpty() && !type.equals("object") && !type.equals("string") && !type.equals("array")) {
            throw new IllegalArgumentException("不支持的 Schema 类型：" + type);
        }
    }

    /** 校验实例数据是否符合 Schema。 */
    public static void validate(JsonNode instance, JsonNode schema) {
        if (schema == null || !schema.isObject()) {
            throw new IllegalArgumentException("缺少参数 Schema");
        }
        String type = schema.path("type").asText("");
        if (type.equals("object") || schema.has("properties")) {
            validateObject(instance, schema);
        } else if (type.equals("string")) {
            validateString(instance, schema);
        } else if (type.equals("array")) {
            validateArray(instance, schema);
        } else if (!type.isEmpty()) {
            throw new IllegalArgumentException("不支持的 Schema 类型：" + type);
        }
    }

    private static void validateObject(JsonNode instance, JsonNode schema) {
        if (!instance.isObject()) {
            throw new IllegalArgumentException("参数必须是对象");
        }
        JsonNode properties = schema.path("properties");
        Iterator<Map.Entry<String, JsonNode>> fields = instance.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            String name = field.getKey();
            JsonNode fieldSchema = properties.path(name);
            if (fieldSchema.isMissingNode()) {
                // additionalProperties: false —— 不允许出现 Schema 之外的参数。
                if (schema.path("additionalProperties").asBoolean(false)) {
                    throw new IllegalArgumentException("未知参数：" + name);
                }
                continue;
            }
            validate(field.getValue(), fieldSchema);
        }
        JsonNode required = schema.path("required");
        if (required.isArray()) {
            for (JsonNode req : required) {
                if (!instance.has(req.asText())) {
                    throw new IllegalArgumentException("缺少必填参数：" + req.asText());
                }
            }
        }
    }

    private static void validateString(JsonNode instance, JsonNode schema) {
        if (!instance.isTextual()) {
            throw new IllegalArgumentException("参数必须是字符串");
        }
        String value = instance.asText();
        int minLength = schema.path("minLength").asInt(0);
        int maxLength = schema.path("maxLength").asInt(-1);
        if (value.length() < minLength) {
            throw new IllegalArgumentException("字符串长度小于 " + minLength);
        }
        if (maxLength >= 0 && value.length() > maxLength) {
            throw new IllegalArgumentException("字符串长度超过 " + maxLength);
        }
        JsonNode enumValues = schema.path("enum");
        if (enumValues.isArray() && enumValues.size() > 0) {
            boolean matched = false;
            for (JsonNode option : enumValues) {
                if (option.asText().equals(value)) {
                    matched = true;
                    break;
                }
            }
            if (!matched) {
                throw new IllegalArgumentException("字符串不在允许的取值范围内");
            }
        }
    }

    private static void validateArray(JsonNode instance, JsonNode schema) {
        if (!instance.isArray()) {
            throw new IllegalArgumentException("参数必须是数组");
        }
        int maxItems = schema.path("maxItems").asInt(-1);
        if (maxItems >= 0 && instance.size() > maxItems) {
            throw new IllegalArgumentException("数组元素个数超过 " + maxItems);
        }
        JsonNode items = schema.path("items");
        if (items.isObject()) {
            for (JsonNode element : instance) {
                validate(element, items);
            }
        }
        if (schema.path("uniqueItems").asBoolean(false)) {
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (JsonNode element : instance) {
                if (!seen.add(element.asText())) {
                    throw new IllegalArgumentException("数组元素必须唯一");
                }
            }
        }
    }
}
