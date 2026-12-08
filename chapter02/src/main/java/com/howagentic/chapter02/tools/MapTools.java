package com.howagentic.chapter02.tools;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.howagentic.chapter02.core.ToolRegistry;

/**
 * 地图工具服务（本地模拟版）。
 *
 * <p>对应 Python 版 travel_assistant/plugins/maps.py：后者通过高德地图官方 MCP 服务
 * （https://mcp.amap.com/mcp?key=...）拉取工具清单并登记四个只读工具：
 * {@code maps_text_search}（关键字搜索 POI）、{@code maps_geo}（地理编码）、
 * {@code maps_search_detail}（POI 详情）、{@code maps_direction_walking}（步行路线）。
 * 本类以同样的工具名与返回字段提供确定性模拟服务，便于无密钥、离线复现实验：
 * <ul>
 *   <li>内置龙翔桥地铁站、断桥残雪、平湖秋月碑亭三个 POI（坐标与教材样例一致）；</li>
 *   <li>样例中的两段步行路线按记录值返回（1,831 米 / 1,465 秒；828 米 / 662 秒），
 *       其余组合按球面距离估算，预计时间统一按 1.25 米/秒换算成秒。</li>
 * </ul>
 * 若需真实数据，可对照 Python 版接入高德 MCP；返回字段结构保持不变。
 */
public class MapTools {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 模拟 POI 数据集（名称、ID、坐标、地址与样例记录一致）。 */
    record Poi(String id, String name, String location, String address, String type) {
    }

    private static final List<Poi> POIS = List.of(
            new Poi("BV10180770", "龙翔桥（地铁站）", "120.164052,30.254642", "1号线", "地铁站"),
            new Poi("B023B01EE6", "杭州西湖风景名胜区-断桥残雪", "120.151347,30.258151",
                    "龙井路1号杭州西湖风景名胜区内（东北角）", "风景名胜"),
            new Poi("B0HU44IKRD", "平湖秋月碑亭", "120.146142,30.252244", "北山街道西湖景区孤山路1号", "碑亭"));

    /** 登记四个模拟地图工具。 */
    public static void register(ToolRegistry registry) {
        registry.add("maps_text_search", "按关键字搜索地图 POI（地点），返回 id、名称、坐标、地址。",
                textSearchSchema(),
                args -> textSearch((String) args.get("keywords"), (String) args.get("city")));

        registry.add("maps_geo", "地理编码：按关键字返回匹配地点的名称与坐标。",
                textSearchSchema(),
                args -> geo((String) args.get("keywords"), (String) args.get("city")));

        registry.add("maps_search_detail", "按 POI ID 查询地点详情。",
                objectSchema("id", stringSchema(1, -1)),
                args -> detail((String) args.get("id")));

        registry.add("maps_direction_walking", "查询两点之间（坐标格式 lng,lat）的步行路线，返回距离（米）与预计时间（秒）。",
                objectSchema("origin", stringSchema(1, -1), "destination", stringSchema(1, -1)),
                args -> walking((String) args.get("origin"), (String) args.get("destination")));
    }

    /** maps_text_search：关键字模糊匹配 POI，返回列表。 */
    private static Map<String, Object> textSearch(String keywords, String city) {
        List<Map<String, Object>> matches = matchPois(keywords, city).stream()
                .map(p -> poiToMap(p, false)).toList();
        return Map.of("ok", true, "source", "高德地图 MCP（本地模拟）", "keywords", keywords, "pois", matches);
    }

    /** maps_geo：返回匹配地点的名称与坐标。 */
    private static Map<String, Object> geo(String keywords, String city) {
        List<Map<String, Object>> matches = matchPois(keywords, city).stream()
                .map(p -> Map.<String, Object>of("name", p.name(), "location", p.location())).toList();
        return Map.of("ok", true, "source", "高德地图 MCP（本地模拟）", "keywords", keywords, "geocodes", matches);
    }

    /** maps_search_detail：按 ID 返回单个 POI 详情。 */
    private static Map<String, Object> detail(String id) {
        Poi poi = POIS.stream().filter(p -> p.id().equals(id)).findFirst().orElse(null);
        if (poi == null) {
            return Map.of("ok", false, "error", "未找到该 POI ID，请先调用 maps_text_search。");
        }
        return Map.of("ok", true, "source", "高德地图 MCP（本地模拟）", "poi", poiToMap(poi, true));
    }

    /** 已知步行路线段（与教材样例记录一致；其余组合退回直线估算）。 */
    record Segment(String origin, String destination, long distanceMeters) {
    }

    /** 样例中真实查询到的两段步行距离（米）。 */
    private static final List<Segment> KNOWN_SEGMENTS = List.of(
            new Segment("120.164052,30.254642", "120.151347,30.258151", 1831),  // 龙翔桥 → 断桥残雪
            new Segment("120.151347,30.258151", "120.146142,30.252244", 828));   // 断桥残雪 → 平湖秋月碑亭

    /** maps_direction_walking：已知路线段返回样例记录值，否则按球面距离估算。 */
    private static Map<String, Object> walking(String origin, String destination) {
        double[] from = parseLocation(origin);
        double[] to = parseLocation(destination);
        if (from == null || to == null) {
            return Map.of("ok", false, "error", "起终点坐标格式应为 lng,lat，请先查询地点详情取得坐标。");
        }
        long distance = knownDistance(origin, destination);
        if (distance < 0) {
            distance = Math.round(haversineMeters(from[0], from[1], to[0], to[1]));
        }
        long duration = Math.round(distance / 1.25); // 步行 1.25 米/秒
        return Map.of("ok", true, "source", "高德地图 MCP（本地模拟）",
                "origin", origin, "destination", destination,
                "distance", distance, "duration", duration);
    }

    /** 在已知路线段表中查找距离；未命中返回 -1。 */
    private static long knownDistance(String origin, String destination) {
        for (Segment segment : KNOWN_SEGMENTS) {
            if (segment.origin().equals(origin) && segment.destination().equals(destination)) {
                return segment.distanceMeters();
            }
        }
        return -1;
    }

    /** 关键字匹配：名称包含关键字（忽略大小写），city 仅作提示不作硬性过滤。 */
    private static List<Poi> matchPois(String keywords, String city) {
        if (keywords == null || keywords.isBlank()) {
            return List.of();
        }
        String key = keywords.trim().toLowerCase();
        List<Poi> result = new ArrayList<>();
        for (Poi poi : POIS) {
            if (poi.name().toLowerCase().contains(key) || key.contains(poi.name().toLowerCase())) {
                result.add(poi);
            }
        }
        return result;
    }

    private static Map<String, Object> poiToMap(Poi poi, boolean withAddress) {
        if (withAddress) {
            return Map.of("id", poi.id(), "name", poi.name(), "location", poi.location(),
                    "address", poi.address(), "type", poi.type());
        }
        return Map.of("id", poi.id(), "name", poi.name(), "location", poi.location(), "type", poi.type());
    }

    private static double[] parseLocation(String location) {
        if (location == null || location.isBlank()) {
            return null;
        }
        String[] parts = location.trim().split(",");
        if (parts.length != 2) {
            return null;
        }
        try {
            return new double[]{Double.parseDouble(parts[0].trim()), Double.parseDouble(parts[1].trim())};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 球面距离（米），地球半径取 6,371,000 米。 */
    private static double haversineMeters(double lng1, double lat1, double lng2, double lat2) {
        double rad = Math.PI / 180.0;
        double dLat = (lat2 - lat1) * rad;
        double dLng = (lng2 - lng1) * rad;
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(lat1 * rad) * Math.cos(lat2 * rad)
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return 6371000.0 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    private static ObjectNode stringSchema(int minLength, int maxLength) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "string");
        node.put("minLength", minLength);
        if (maxLength > 0) {
            node.put("maxLength", maxLength);
        }
        return node;
    }

    /** 关键字搜索类工具的 Schema：keywords 必填，city 可选。 */
    private static ObjectNode textSearchSchema() {
        ObjectNode object = MAPPER.createObjectNode();
        object.put("type", "object");
        ObjectNode props = MAPPER.createObjectNode();
        props.set("keywords", stringSchema(1, -1));
        props.set("city", stringSchema(1, -1));
        object.set("properties", props);
        object.putArray("required").add("keywords");
        object.put("additionalProperties", false);
        return object;
    }

    private static ObjectNode objectSchema(String name1, ObjectNode schema1) {
        return objectSchema(name1, schema1, null, null);
    }

    private static ObjectNode objectSchema(String name1, ObjectNode schema1, String name2, ObjectNode schema2) {
        ObjectNode object = MAPPER.createObjectNode();
        object.put("type", "object");
        ObjectNode props = MAPPER.createObjectNode();
        com.fasterxml.jackson.databind.node.ArrayNode required = MAPPER.createArrayNode();
        props.set(name1, schema1);
        required.add(name1);
        if (name2 != null) {
            props.set(name2, schema2);
            required.add(name2);
        }
        object.set("properties", props);
        object.set("required", required);
        object.put("additionalProperties", false);
        return object;
    }
}
