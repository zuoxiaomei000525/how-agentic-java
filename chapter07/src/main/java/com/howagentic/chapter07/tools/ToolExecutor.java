package com.howagentic.chapter07.tools;

import java.util.Map;

/**
 * 小镇工具执行器：定义五个工具（inspect / loadSkill / preview / runComponent / deliver）的
 * 执行语义。两个实现分别对应 Python 版的两套语义：
 *
 * <ul>
 *   <li>{@link LabToolExecutor}——lab_core.py execute() 里的工具行为（独立实验，交付可要求
 *       「先由本任务产生的组件回执核对同一份方案」）；</li>
 *   <li>{@link JourneyToolExecutor}——engine.py execute_tool() 里的工具行为（四幕游戏：
 *       交付要求先读技能 / 先由已采用组件核对，并记录小镇事件与交付）。</li>
 * </ul>
 *
 * <p>工具对外定义（schema）由 {@link TownTools} 的 {@code @Tool} 方法生成；
 * 执行循环按工具名分派到这里的实现（与 Python 版按 name 分派一致）。
 */
public interface ToolExecutor {

    /** 到一处地点查阅本场活动资料；shop 提供本批库存，场地提供要求、开放时间与计算规则。 */
    Map<String, Object> inspect(String place);

    /** 读取当前采用的技能及其版本。 */
    Map<String, Object> loadSkill();

    /** 用环境检查器检查方案，不领取物资，不修改世界。 */
    Map<String, Object> preview(Map<String, Object> plan);

    /** 运行已检查通过、由智能体生成的核对组件，返回程序判定及版本。 */
    Map<String, Object> runComponent(Map<String, Object> plan);

    /** 交付当前方案；环境独立检查通过后领取本批物资并完成任务。 */
    Map<String, Object> deliver(Map<String, Object> plan);
}
