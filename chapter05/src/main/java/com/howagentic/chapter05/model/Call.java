package com.howagentic.chapter05.model;

import java.util.Map;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 单次模型调用记录，对应 store.py calls 表的一行：
 * {id, run_id, label, status, request, response, created}。
 * request / response 为 JSON 对象，Python 版以 JSON 文本存储。
 */
public record Call(
        @JsonProperty("id") String id,
        @JsonProperty("run_id") String runId,
        @JsonProperty("label") String label,
        @JsonProperty("status") String status,
        @JsonProperty("request") Map<String, Object> request,
        @JsonProperty("response") Map<String, Object> response,
        @JsonProperty("created") String created) {
}
