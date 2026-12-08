package com.howagentic.chapter05.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 时间查询条件，对应 engine.py 的 temporal_query：
 * {key, effective_at, known_at}。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TemporalQuery(
        @JsonProperty("key") String key,
        @JsonProperty("effective_at") String effectiveAt,
        @JsonProperty("known_at") String knownAt) {
}
