package com.howagentic.chapter05.model;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 时间事件解析结果，对应 temporal.py resolve() 的返回：
 * {key, scope, effective_at, known_at, value, events, status}。
 * status：known（已解析到适用值）/ unknown（两个日期条件下均无适用事件）。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Resolution(
        @JsonProperty("key") String key,
        @JsonProperty("scope") String scope,
        @JsonProperty("effective_at") String effectiveAt,
        @JsonProperty("known_at") String knownAt,
        @JsonProperty("value") String value,
        @JsonProperty("events") List<TemporalEvent> events,
        @JsonProperty("status") String status) {
}
