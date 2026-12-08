package com.howagentic.chapter04.memory;

import java.util.List;

import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.stereotype.Component;

/**
 * 会话记忆（Spring AI ChatMemory）：管理跨轮对话消息，对应规则第 5 条要求。
 *
 * <p>Python 版在宿主代码里用 messages 列表自行维护会话历史；Java 版改用 Spring AI 的
 * {@link ChatMemory}（org.springframework.ai.chat.memory 包）封装：
 * <ul>
 *   <li>每轮结束把完整消息写入指定会话；</li>
 *   <li>下一轮开始时取回历史（MessageWindowChatMemory 保留最近 N 条）；</li>
 *   <li>{@code /new} 清空会话（clear），已确认的偏好记忆仍保留。</li>
 * </ul>
 * 偏好记忆（跨会话）与对话记忆（会话内）是两层：前者见 {@link PreferenceMemory}。
 */
@Component
public class ConversationMemory {

    private final ChatMemory chatMemory;

    public ConversationMemory() {
        this.chatMemory = MessageWindowChatMemory.builder().maxMessages(48).build();
    }

    /** 保存一轮消息到指定会话。 */
    public void save(String conversationId, List<Message> messages) {
        chatMemory.add(conversationId, messages);
    }

    /** 读取指定会话的消息历史（最近 N 条）。 */
    public List<Message> load(String conversationId) {
        return chatMemory.get(conversationId);
    }

    /** 清空指定会话（对应 /new：对话历史清空，持久偏好保留）。 */
    public void clear(String conversationId) {
        chatMemory.clear(conversationId);
    }
}
