package com.howagentic.chapter04;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.Scanner;
import java.util.UUID;

import com.howagentic.chapter04.config.Chapter04Properties;
import com.howagentic.chapter04.experiment.AssistantExperiment;
import com.howagentic.chapter04.experiment.GroundedAnswerExperiment;
import com.howagentic.chapter04.experiment.MemoryExperiment;
import com.howagentic.chapter04.experiment.RetrievalExperiment;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;

/**
 * 第 4 章 知识与记忆 —— 入口。
 *
 * <p>对应 Python 版 chapter04 目录下的三个实验与 travel_assistant：
 * <ul>
 *   <li>{@code --mode=retrieval}：实验 4-1，对比词项/向量/融合/重排四种检索；</li>
 *   <li>{@code --mode=rag}（默认）：实验 4-2，基于本地指南的有据回答；</li>
 *   <li>{@code --mode=memory}：实验 4-3，跨会话偏好记忆（--replay 按脚本回放）；</li>
 *   <li>{@code --mode=assistant}：travel_assistant 交互 CLI。</li>
 * </ul>
 * 环境变量：BOOK_BASE_URL / BOOK_API_KEY / BOOK_MODEL（必填）、BOOK_EMBEDDING_MODEL
 * （可选，dense 检索用）、TAVILY_API_KEY（可选，网页搜索用），缺省值见 application.yml。
 */
@SpringBootApplication
@EnableConfigurationProperties(Chapter04Properties.class)
public class Chapter04Application {

    public static void main(String[] args) {
        SpringApplication.run(Chapter04Application.class, args);
    }

    @Bean
    ApplicationRunner runner(ApplicationArguments appArgs, ApplicationContext context,
                             Chapter04Properties properties, RetrievalExperiment retrieval,
                             GroundedAnswerExperiment grounded, MemoryExperiment memory,
                             AssistantExperiment assistant) {
        return new ApplicationRunner() {
            @Override
            public void run(ApplicationArguments ignored) {
                String mode = option(appArgs, "mode", "rag");
                Path output = Path.of(properties.getOutputDir())
                        .resolve(mode + "-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
                                + "-" + UUID.randomUUID().toString().substring(0, 6));
                System.out.println(">>> 实验模式：" + mode + "；本次输出目录：" + output);
                try {
                    switch (mode) {
                        case "retrieval" -> {
                            List<String> modes = Arrays.stream(
                                    option(appArgs, "modes", "lexical,dense").split(","))
                                    .map(String::strip).filter(s -> !s.isEmpty()).toList();
                            retrieval.run(modes, option(appArgs, "case", "all"),
                                    option(appArgs, "query", null), output);
                        }
                        case "rag" -> grounded.run(option(appArgs, "question", "all"),
                                option(appArgs, "task", null),
                                option(appArgs, "retrieval", properties.getRetrievalMode()), output);
                        case "memory" -> memory.run(option(appArgs, "retrieval", "rerank"),
                                contains(appArgs, "replay"), contains(appArgs, "once"),
                                option(appArgs, "task", null), new Scanner(System.in), output);
                        case "assistant" -> assistant.run(option(appArgs, "retrieval", properties.getRetrievalMode()),
                                option(appArgs, "task", null), contains(appArgs, "once"),
                                new Scanner(System.in), output);
                        default -> throw new IllegalArgumentException("未知 mode：" + mode
                                + "，可选 retrieval/rag/memory/assistant");
                    }
                } catch (Exception e) {
                    System.err.println("运行失败：" + e.getMessage());
                    e.printStackTrace(System.err);
                    SpringApplication.exit(context, () -> 1);
                    return;
                }
                SpringApplication.exit(context, () -> 0);
            }
        };
    }

    /** 读取 --name=value 形式的参数，缺省时返回 fallback。 */
    private static String option(ApplicationArguments args, String name, String fallback) {
        List<String> values = args.getOptionValues(name);
        return (values == null || values.isEmpty()) ? fallback : values.get(values.size() - 1);
    }

    /** 判断 --flag 是否出现（无值参数）。 */
    private static boolean contains(ApplicationArguments args, String name) {
        return args.containsOption(name);
    }
}
