package com.howagentic.chapter05.model;

import java.util.Map;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 候选记录，对应 store.py proposals 表的一行：{id, data, status, created}。
 * data 为待确认的记忆候选（JSON 对象），Python 版以 JSON 文本存储，这里直接持有 Map。
 */
public record Proposal(
        @JsonProperty("id") String id,
        @JsonProperty("data") Map<String, Object> data,
        @JsonProperty("status") String status,
        @JsonProperty("created") String created) {
}
