package com.howagentic.chapter04.context;

import java.util.ArrayList;
import java.util.List;

import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.stereotype.Component;

/**
 * 上下文窗口（简化实现）：控制单次模型输入的规模。
 *
 * <p>对应 Python 版 context.ContextBuilder：Python 用 tiktoken（cl100k_base）精确估算
 * token 并预留预算、对超长工具结果做归档压缩（read_archive）。Java 版按转换规则做
 * 简化：以「字符数」近似 token 数（中文约 1 字符 ≈ 1 token），超过预算时按"轮"为单位
 * 丢弃最早的历史轮次——以用户消息分轮，保证一轮中的工具请求与结果不会被拆开，
 * 当前轮（最新用户任务及其工具交互）永远保留。差异说明见 README。
 */
@Component
public class ContextWindow {

    /** 默认字符预算（≈ Python 版 limit 28000 token 的近似值）。 */
    public static final int DEFAULT_MAX_CHARS = 26000;

    private final int maxChars;

    public ContextWindow() {
        this(DEFAULT_MAX_CHARS);
    }

    public ContextWindow(int maxChars) {
        if (maxChars <= 0) {
            throw new IllegalArgumentException("上下文预算必须大于 0");
        }
        this.maxChars = maxChars;
    }

    /** 按预算修剪历史：系统消息始终保留，尽量多保留最近轮次，当前轮绝不丢弃。 */
    public List<Message> window(List<Message> messages) {
        List<Message> system = new ArrayList<>();
        List<List<Message>> turns = new ArrayList<>();
        List<Message> current = new ArrayList<>();
        for (Message message : messages) {
            if (message instanceof SystemMessage) {
                system.add(message);
                continue;
            }
            if (message instanceof UserMessage && !current.isEmpty()) {
                turns.add(current);
                current = new ArrayList<>();
            }
            current.add(message);
        }
        if (!current.isEmpty()) {
            turns.add(current);
        }
        if (turns.isEmpty()) {
            return system;
        }
        // 从最新一轮向前回溯，加入尽可能多的历史轮次。
        List<Message> keptTurns = new ArrayList<>();
        keptTurns.addAll(turns.get(turns.size() - 1));
        int total = estimate(system) + estimate(keptTurns);
        for (int i = turns.size() - 2; i >= 0 && total <= maxChars; i--) {
            int size = estimate(turns.get(i));
            if (total + size > maxChars) {
                break;
            }
            keptTurns.addAll(0, turns.get(i));
            total += size;
        }
        List<Message> view = new ArrayList<>(system);
        view.addAll(keptTurns);
        return view;
    }

    /** 字符估算（近似 token 数）。 */
    public static int estimate(List<Message> messages) {
        int total = 0;
        for (Message message : messages) {
            String text = message.getText();
            if (text != null) {
                total += text.length();
            }
        }
        return total;
    }
}
