package com.howagentic.chapter06.exp66;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 定向消息邮箱（对应 Python 版 {@code reference_materials/runtime/05_mailbox.py}）：
 * 同编号重发相同内容返回 false（去重）；同编号不同内容抛冲突；
 * 发出消息不等于对方已读——成员只在显式 receive 时把消息加入自己的会话历史。
 * 不调用模型。
 */
public class Mailbox {

    private final Map<String, Map<String, Object>> seen = new LinkedHashMap<>();
    private final Map<String, List<Map<String, Object>>> inbox = new LinkedHashMap<>();

    /** 发送：首次返回 true；同编号同内容返回 false；同编号不同内容抛冲突。 */
    public boolean send(String messageId, String sender, String recipient, String text) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("sender", sender);
        envelope.put("recipient", recipient);
        envelope.put("text", text);
        if (seen.containsKey(messageId)) {
            if (!seen.get(messageId).equals(envelope)) {
                throw new IllegalArgumentException("message_id_collision");
            }
            return false;
        }
        seen.put(messageId, envelope);
        inbox.computeIfAbsent(recipient, k -> new ArrayList<>()).add(envelope);
        return true;
    }

    /** 接收：取走并清空该成员的收件箱。 */
    public List<Map<String, Object>> receive(String member) {
        List<Map<String, Object>> messages = inbox.remove(member);
        return messages == null ? List.of() : messages;
    }

    /** 运行确定性状态实验并返回成员会话历史（对应 Python 版 run()）。 */
    public List<Map<String, Object>> run() {
        List<Map<String, Object>> history = new ArrayList<>();
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("role", "user");
        first.put("content", "准备把 id 改成 record_id。");
        history.add(first);

        String id = "m1";
        String caller = "caller";
        String designer = "designer";
        String text = "调用方仍读取 id，请保留旧字段。";
        if (!send(id, caller, designer, text)) {
            throw new IllegalStateException("首次发送断言失败");
        }
        if (send(id, caller, designer, text)) {
            throw new IllegalStateException("同编号重发应返回 false（去重）");
        }
        if (history.size() != 1) {
            throw new IllegalStateException("发出消息不等于对方已读");
        }
        for (Map<String, Object> message : receive(designer)) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("role", "user");
            entry.put("content", message.get("sender") + ": " + message.get("text"));
            history.add(entry);
        }
        if (history.size() != 2 || !receive(designer).isEmpty()) {
            throw new IllegalStateException("接收后收件箱应清空");
        }
        // 同编号不同内容 → 冲突
        try {
            send(id, caller, designer, "改口了");
            throw new IllegalStateException("同编号不同内容应抛 message_id_collision");
        } catch (IllegalArgumentException expected) {
            // 符合预期
        }
        return history;
    }
}
