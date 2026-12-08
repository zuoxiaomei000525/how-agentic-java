package com.howagentic.chapter07.town;

/**
 * 居民（Agent）模型。
 *
 * <p>灯火小镇里有两类角色：
 * <ul>
 *   <li><b>小灯</b>——小镇管理员，也是唯一真正「行动」的智能体：通过模型 + 工具完成筹备；</li>
 *   <li><b>场地主人</b>（团团、阿栗、墨墨）——提供台词与现场资料，配合小灯的行动。</li>
 * </ul>
 * 行动的正确性由 {@link World#checkPlan} 等确定性规则判定，模型只负责决策，
 * 因此 Agent 模型主要承载「身份 + 台词 + 位置」等叙事与上下文信息。
 */
public class Agent {

    private final String id;
    private final String name;
    private final String role;
    private final String location;
    private final String line;

    public Agent(String id, String name, String role, String location, String line) {
        this.id = id;
        this.name = name;
        this.role = role;
        this.location = location;
        this.line = line;
    }

    /** 小灯：小镇新管理员（唯一行动智能体）。 */
    public static Agent light() {
        return new Agent("xiaodeng", "小灯", "小镇管理员", "square",
                "帮助居民筹办灯会，做事认真但语言轻快。");
    }

    /** 根据场地表构造场地主人（团团 / 阿栗 / 墨墨）。 */
    public static Agent host(String placeKey) {
        World.Place place = World.PLACES.get(placeKey);
        if (place == null) {
            throw new IllegalArgumentException("未知地点：" + placeKey);
        }
        return new Agent(placeKey + "-host", place.host(), "场地主人", placeKey, place.line());
    }

    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getRole() {
        return role;
    }

    public String getLocation() {
        return location;
    }

    public String getLine() {
        return line;
    }

    @Override
    public String toString() {
        return name + "（" + role + "，位于" + location + "）";
    }
}
