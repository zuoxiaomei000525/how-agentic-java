package com.howagentic.chapter06.exp66;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.howagentic.chapter06.util.Json;

import org.springframework.stereotype.Component;

/**
 * 实验 6-6：为片场增加一项协作能力（对应 Python 版
 * {@code reference_materials/runtime} 的 board / mailbox / review 三个确定性机制，
 * 以及 6-6 开放设计中「把审阅意见绑定到素材版本」的自设计扩展）。
 *
 * <p>全部为本地确定性状态实验，不调用模型，对应 Python 版
 * {@code python run.py --basic board / mailbox / review} 的行为。
 */
@Component
public class FilmStudioExtensionRunner {

    /** 运行全部机制并把结果打印为 JSON。 */
    public void run() {
        Map<String, Object> output = new LinkedHashMap<>();

        Map<String, Object> board = new TaskBoard().run();
        output.put("task_board", board);

        Map<String, Object> mailbox = new LinkedHashMap<>();
        mailbox.put("history", new Mailbox().run());
        output.put("mailbox", mailbox);

        output.put("review_ledger", new ReviewLedger().run());

        output.put("joint_review_extension", new JointReviewBoard(List.of("s02", "s03", "s04")).demo());

        System.out.println(Json.pretty(output));

        // 同时落盘一份供查阅。
        Path out = Path.of("runs").resolve("exp66").resolve(
                LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")));
        Json.save(out.resolve("mechanisms.json"), output);
    }
}
