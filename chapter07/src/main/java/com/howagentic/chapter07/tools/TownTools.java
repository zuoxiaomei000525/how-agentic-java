package com.howagentic.chapter07.tools;

import java.util.Map;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * 小镇工具集合（对应 Python 版 engine.py 中的 TOOLS 定义）。
 *
 * <p>每个 {@code @Tool} 方法会被 Spring AI 自动转成函数调用定义随请求发给模型
 * （工具名 / 描述 / 参数说明），执行逻辑委托给 {@link ToolExecutor}。
 * 一个 {@link TownTools} 实例绑定一个执行器（独立实验或四幕游戏），
 * 因此每次执行会话都新建实例，避免跨任务串状态。
 *
 * <p>plan 参数以 {@code Map<String,Object>} 承载（与 Python 版把方案当对象一致），
 * 字段说明写在描述里，供模型生成完整方案对象。
 */
public class TownTools {

    private final ToolExecutor executor;

    public TownTools(ToolExecutor executor) {
        this.executor = executor;
    }

    @Tool(description = "到一个地点查阅本场活动资料。shop 提供本批库存，场地提供要求、开放时间与计算规则。")
    public Map<String, Object> inspect(@ToolParam(description = "地点名称（square / river / shop / library）") String place) {
        return executor.inspect(place);
    }

    @Tool(description = "读取当前采用的技能及其版本，之后可以按其中做法处理当前任务。")
    public Map<String, Object> loadSkill() {
        return executor.loadSkill();
    }

    @Tool(description = "用环境检查器检查方案，不领取物资，不修改世界。plan 包含 place, guests, start, end, lanterns, chairs, speakers, volume。")
    public Map<String, Object> preview(@ToolParam(description = "活动方案对象") Map<String, Object> plan) {
        return executor.preview(plan);
    }

    @Tool(description = "运行已检查通过、由你生成的核对组件。返回程序判定及版本。plan 字段同上。")
    public Map<String, Object> runComponent(@ToolParam(description = "活动方案对象") Map<String, Object> plan) {
        return executor.runComponent(plan);
    }

    @Tool(description = "交付当前方案；环境独立检查通过后领取本批物资并完成任务。plan 字段同上。")
    public Map<String, Object> deliver(@ToolParam(description = "活动方案对象") Map<String, Object> plan) {
        return executor.deliver(plan);
    }
}
