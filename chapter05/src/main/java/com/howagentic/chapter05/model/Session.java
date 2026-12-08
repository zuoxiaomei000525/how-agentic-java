package com.howagentic.chapter05.model;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 会话记录，对应 store.py sessions 表的一行：{id, title, scope, created}。
 */
public record Session(
        @JsonProperty("id") String id,
        @JsonProperty("title") String title,
        @JsonProperty("scope") String scope,
        @JsonProperty("created") String created) {
}
