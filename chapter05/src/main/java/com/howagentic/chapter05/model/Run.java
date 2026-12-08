package com.howagentic.chapter05.model;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 运行记录，对应 store.py runs 表的一行：{id, kind, session_id, status, data, created}。
 * calls 为关联的调用记录（Python 版在 run() 读取时联表查询填充）。
 */
public record Run(
        @JsonProperty("id") String id,
        @JsonProperty("kind") String kind,
        @JsonProperty("session_id") String sessionId,
        @JsonProperty("status") String status,
        @JsonProperty("data") Map<String, Object> data,
        @JsonProperty("created") String created,
        @JsonProperty("calls") List<Call> calls) {
}
