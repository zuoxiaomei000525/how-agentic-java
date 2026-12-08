package com.howagentic.chapter05.model;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 记忆记录，对应 store.py memories 表的一行：
 * {id, key, scope, title, value, kind, source_id, quote, event_time, created, status, previous_id}。
 *
 * <p>status 取值：active（当前有效）/ superseded（已被新版本接替）/
 * historical（补录的旧事件，不覆盖较新版本）/ withdrawn（人工停用）。
 */
public record Memory(
        @JsonProperty("id") String id,
        @JsonProperty("key") String key,
        @JsonProperty("scope") String scope,
        @JsonProperty("title") String title,
        @JsonProperty("value") String value,
        @JsonProperty("kind") String kind,
        @JsonProperty("source_id") String sourceId,
        @JsonProperty("quote") String quote,
        @JsonProperty("event_time") String eventTime,
        @JsonProperty("created") String created,
        @JsonProperty("status") String status,
        @JsonProperty("previous_id") String previousId) {
}
