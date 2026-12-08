package com.howagentic.chapter05.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 进入模型输入的统一记忆视图。
 *
 * <p>普通记忆（store.memories）与时间事件记忆（temporal.memories）字段并不完全一致，
 * 这里合并为一份视图：时间事件记忆多出 received_on / operation 两个字段，
 * 普通记忆多出 created / status / previous_id。为忠实还原 Python 的 dict 结构，
 * 空字段在序列化时省略（{@link JsonInclude#NON_NULL}）。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record MemoryView(
        @JsonProperty("id") String id,
        @JsonProperty("key") String key,
        @JsonProperty("scope") String scope,
        @JsonProperty("title") String title,
        @JsonProperty("value") String value,
        @JsonProperty("kind") String kind,
        @JsonProperty("source_id") String sourceId,
        @JsonProperty("quote") String quote,
        @JsonProperty("event_time") String eventTime,
        @JsonProperty("received_on") String receivedOn,
        @JsonProperty("operation") String operation,
        @JsonProperty("created") String created,
        @JsonProperty("status") String status,
        @JsonProperty("previous_id") String previousId) {

    /** 由 store 行记录转为引擎视图。 */
    public static MemoryView from(Memory m) {
        return new MemoryView(m.id(), m.key(), m.scope(), m.title(), m.value(), m.kind(),
                m.sourceId(), m.quote(), m.eventTime(), null, null, m.created(), m.status(), m.previousId());
    }

    /** 由时间事件构造视图（title 取事件 key，kind 固定为 preference，与 temporal.py 一致）。 */
    public static MemoryView from(TemporalEvent event) {
        String value = "set".equals(event.operation())
                ? event.value()
                : "撤销专属要求，恢复一般偏好";
        return new MemoryView(event.id(), event.key(), event.scope(), event.key(), value,
                "preference", event.sourceId(), event.quote(), event.validFrom(),
                event.receivedOn(), event.operation(), null, null, null);
    }
}
