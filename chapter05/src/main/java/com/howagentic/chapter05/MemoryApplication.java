package com.howagentic.chapter05;

import java.util.List;
import java.util.Map;

import com.howagentic.chapter05.common.JsonUtil;
import com.howagentic.chapter05.experiment.HistoryReadingRunner;
import com.howagentic.chapter05.experiment.ReadbackRunner;
import com.howagentic.chapter05.experiment.RelationRunner;
import com.howagentic.chapter05.experiment.TemporalExperiment;
import com.howagentic.chapter05.feya.Engine;
import com.howagentic.chapter05.feya.FeyaDemo;
import com.howagentic.chapter05.feya.ModelProvider;
import com.howagentic.chapter05.feya.ModelSettings;
import com.howagentic.chapter05.feya.ReadSourceTool;
import com.howagentic.chapter05.feya.Store;
import com.howagentic.chapter05.model.AnswerResult;
import com.howagentic.chapter05.model.Session;
import com.howagentic.chapter05.model.Snapshot;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;

/**
 * 第 5 章 智能体记忆 —— 入口（Java / Spring AI 版）。
 *
 * <p>启动后依次运行各「无模型」演示：Feya 跨会话记忆、实验 5-2 时间与版本、
 * 实验 5-1 历史读取、实验 5-3 关联读取、实验 5-4 摘要回读，
 * 全程不调用模型即可观察记忆的写入、版本与检索算法。
 * 配置 {@code BOOK_API_KEY} 并把 {@code --howagentic.chapter05.run-llm=true}
 * 传给 JVM 后，会追加一轮 Feya 的真实回答与记忆整理。
 *
 * <p>实验 5-5（记忆整理模型微调）为 Python 深度学习实验，Java 版保留原样，
 * 相关说明见 {@code docs/5-5-memory-writer-python/} 与
 * {@link com.howagentic.chapter05.experiment.MemoryOrganizer}。
 */
@SpringBootApplication
public class MemoryApplication {

    public static void main(String[] args) {
        SpringApplication.run(MemoryApplication.class, args);
    }

    /** 演示用内存记忆库（对应 Python 的 feya.sqlite；进程内有效，不落盘）。 */
    @Bean
    Store demoStore() {
        return new Store();
    }

    /** 默认模型提供者：配置来自 application.yml（BOOK_BASE_URL / BOOK_API_KEY / BOOK_MODEL）。 */
    @Bean
    ModelProvider defaultProvider(Store store,
                                  @Value("${spring.ai.openai.base-url:}") String baseUrl,
                                  @Value("${spring.ai.openai.api-key:}") String apiKey,
                                  @Value("${spring.ai.openai.chat.options.model:}") String model) {
        return new ModelProvider(store, new ModelSettings(baseUrl, model, true, false, "api", "external_api"), apiKey);
    }

    @Bean
    ApplicationRunner runner(Store store, ModelProvider provider, ReadSourceTool readSourceTool,
                             @Value("${howagentic.chapter05.run-llm:false}") boolean runLlm,
                             ApplicationContext context) {
        return new ApplicationRunner() {
            @Override
            public void run(ApplicationArguments args) {
                System.out.println(">>> 第 5 章 智能体记忆（Java / Spring AI 版）演示开始\n");

                System.out.println("=== Feya 跨会话记忆（写入/版本/隔离/未决事项/原文回查） ===");
                print(FeyaDemo.run(store));

                System.out.println("=== 实验 5-2 时间与版本：同一安排在不同日期下的适用版本 ===");
                print(TemporalExperiment.resolveDemo());

                System.out.println("=== 实验 5-1 历史读取：三种读取条件的证据覆盖 ===");
                print(HistoryReadingRunner.demo());

                System.out.println("=== 实验 5-3 关联读取：content 与 oracle 图的选择差异 ===");
                print(RelationRunner.demo());

                System.out.println("=== 实验 5-4 摘要回读：规划器 + 回读选择（固定示例） ===");
                print(ReadbackRunner.demo());

                boolean keyConfigured = provider.configured();
                if (runLlm && keyConfigured) {
                    runLlmDemo(store, provider, readSourceTool);
                } else {
                    System.out.println("（未配置 BOOK_API_KEY 或未开启 --howagentic.chapter05.run-llm=true，跳过模型调用环节）");
                }
                System.out.println("\n>>> 演示结束");
                SpringApplication.exit(context, () -> 0);
            }
        };
    }

    /** 模型调用环节：Feya 真实回答 + 记忆整理（需配置 API 密钥）。 */
    private static void runLlmDemo(Store store, ModelProvider provider, ReadSourceTool readSourceTool) {
        System.out.println("=== Feya 模型调用环节（需要 BOOK_API_KEY） ===");
        Engine engine = new Engine(store, provider, provider, readSourceTool);
        String runId = store.startRun("chat", null, Map.of(), store.uid());
        Session session = store.session(
                store.sessions().stream().filter(s -> "读书计划对话".equals(s.title()))
                        .findFirst().orElseThrow().id());
        store.addMessage(session.id(), "user", "现在的读书安排是什么？", null);
        Snapshot snapshot = engine.snapshot("读书计划", "读书安排", null);
        AnswerResult answer = engine.respond(runId, "现在的读书安排是什么？", snapshot, "memory",
                store.messages(session.id()), "chat");
        store.addMessage(session.id(), "assistant", answer.text(), null);
        store.finish(runId, Map.of("answer", answer), "completed");
        print(Map.of("回答", answer.text(), "选入记忆", answer.memories(),
                "运行记录", Engine.usage(store.run(runId))));
    }

    private static void print(Object value) {
        System.out.println(JsonUtil.pretty(value));
        System.out.println();
    }
}
