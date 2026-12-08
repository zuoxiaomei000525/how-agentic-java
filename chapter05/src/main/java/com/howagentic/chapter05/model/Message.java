package com.howagentic.chapter05.model;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 消息记录，对应 store.py messages 表的一行：
 * {id, session_id, role, text, event_time, created}。
 *
 * <p>event_time 是事件时间（原话发生时间，可补录），created 是入库时间。
 */
public record Message(
        @JsonProperty("id") String id,
        @JsonProperty("session_id") String sessionId,
        @JsonProperty("role") String role,
        @JsonProperty("text") String text,
        @JsonProperty("event_time") String eventTime,
        @JsonProperty("created") String created) {
}
