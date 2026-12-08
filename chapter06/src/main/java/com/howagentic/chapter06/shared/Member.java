package com.howagentic.chapter06.shared;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.howagentic.chapter06.util.Json;

import org.springframework.ai.chat.client.ChatClient;

/**
 * 协作成员（对应 Python 版 {@code shared/member.py} 的 {@code Member}）。
 *
 * <p>每个成员 = 一个角色：持有自己的 {@link ChatClient} 实例（system 提示词已注入）、
 * 自己的历史记录。{@code ask(task)} 只会把「本成员此前的对话」和「显式交付的任务」
 * 组成材料发给模型，不泄露其他成员的会话——这正是 6-2 交接实验中「没有上一轮方案」
 * 与「保有上一轮方案」两种情形差异的来源。
 */
public class Member {

    private final String name;
    private final String instruction;
    private final ModelSession session;
    private final boolean asJson;
    private final ChatClient chatClient;
    private final List<Map<String, Object>> history = new ArrayList<>();

    public Member(String name, String instruction, ModelSession session, boolean asJson) {
        this.name = name;
        this.instruction = instruction;
        this.session = session;
        this.asJson = asJson;
        // 每个角色一个 ChatClient 实例：克隆共享 Builder 并注入该角色自己的 system 提示词。
        this.chatClient = session.newClient(instruction, asJson);
    }

    /** 只保留该成员此前的轮次与显式交付的任务。 */
    @SuppressWarnings("unchecked")
    public Object ask(Object task) {
        Map<String, Object> material = new LinkedHashMap<>();
        material.put("history", Json.deepCopy(history));
        material.put("task", Json.deepCopy(task));
        Object result = session.call(name, instruction, chatClient, material, asJson);
        Map<String, Object> turn = new LinkedHashMap<>();
        turn.put("task", Json.deepCopy(task));
        turn.put("reply", Json.deepCopy(result));
        history.add(turn);
        return result;
    }

    public String name() {
        return name;
    }

    public List<Map<String, Object>> history() {
        return history;
    }

    /** 覆盖历史（实验 6-2 用：新成员只“看到”交接摘要这一轮，而不是全部对话）。 */
    public void replaceHistory(List<Map<String, Object>> turns) {
        history.clear();
        history.addAll(turns);
    }
}
