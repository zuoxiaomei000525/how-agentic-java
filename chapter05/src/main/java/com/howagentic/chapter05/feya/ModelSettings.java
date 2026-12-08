package com.howagentic.chapter05.feya;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 模型与整理器设置，对应 engine.py / app.py 的 settings 字典：
 * {base_url, model, thinking_disabled, auto_save, writer_mode, transport}。
 *
 * <p>transport 标记调用通道：external_api（外部模型 API）或 local_model（实验 5-5 本地整理模型）。
 */
public class ModelSettings {

    @JsonProperty("base_url")
    private String baseUrl;

    @JsonProperty("model")
    private String model;

    @JsonProperty("thinking_disabled")
    private boolean thinkingDisabled = true;

    @JsonProperty("auto_save")
    private boolean autoSave = false;

    @JsonProperty("writer_mode")
    private String writerMode = "api";

    @JsonProperty("transport")
    private String transport = "external_api";

    public ModelSettings() {
    }

    public ModelSettings(String baseUrl, String model, boolean thinkingDisabled,
                         boolean autoSave, String writerMode, String transport) {
        this.baseUrl = baseUrl;
        this.model = model;
        this.thinkingDisabled = thinkingDisabled;
        this.autoSave = autoSave;
        this.writerMode = writerMode;
        this.transport = transport;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getModel() {
        return model;
    }

    public void setModel(String model) {
        this.model = model;
    }

    public boolean isThinkingDisabled() {
        return thinkingDisabled;
    }

    public void setThinkingDisabled(boolean thinkingDisabled) {
        this.thinkingDisabled = thinkingDisabled;
    }

    public boolean isAutoSave() {
        return autoSave;
    }

    public void setAutoSave(boolean autoSave) {
        this.autoSave = autoSave;
    }

    public String getWriterMode() {
        return writerMode;
    }

    public void setWriterMode(String writerMode) {
        this.writerMode = writerMode;
    }

    public String getTransport() {
        return transport;
    }

    public void setTransport(String transport) {
        this.transport = transport;
    }
}
