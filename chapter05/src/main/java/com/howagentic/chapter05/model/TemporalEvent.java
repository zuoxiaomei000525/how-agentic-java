package com.howagentic.chapter05.model;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 时间事件，对应 temporal.py 的 temporal_events 表：
 * {id, key, scope, valid_from, received_on, operation, value, source_id, quote}。
 *
 * <p>valid_from 是生效日期，received_on 是收到日期（知识时间），按天精度。
 * operation 取值：set（设置）/ release（撤销专属要求，恢复一般偏好）。
 */
public record TemporalEvent(
        @JsonProperty("id") String id,
        @JsonProperty("key") String key,
        @JsonProperty("scope") String scope,
        @JsonProperty("valid_from") String validFrom,
        @JsonProperty("received_on") String receivedOn,
        @JsonProperty("operation") String operation,
        @JsonProperty("value") String value,
        @JsonProperty("source_id") String sourceId,
        @JsonProperty("quote") String quote) {
}
