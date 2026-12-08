package com.howagentic.chapter03;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

import com.howagentic.chapter03.agent.ContextAwareManualLoop;
import com.howagentic.chapter03.agent.TravelAssistantService;
import com.howagentic.chapter03.context.ContextBuilder;
import com.howagentic.chapter03.context.TaskState;
import com.howagentic.chapter03.context.ViewMessage;
import com.howagentic.chapter03.exp31.TokenizationExperiment;
import com.howagentic.chapter03.exp32.ContextRecoveryExperiment;
import com.howagentic.chapter03.exp33.KVCacheReuseExperiment;
import com.howagentic.chapter03.exp34.PrefixCacheExperiment;
import com.howagentic.chapter03.practice.ContextPractice;
import com.howagentic.chapter03.tools.TravelPlanTools;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;

/**
 * 第 3 章 理解上下文 —— 入口。
 *
 * <p>运行方式（在 chapter03 目录下）：
 * <pre>
 *   mvn spring-boot:run
 * </pre>
 * 默认离线演示全部机制（练习 + 实验 3-1 ~ 3-4），所有结果页写入 {@code runs/} 下；
 * 配置 BOOK_API_KEY 后额外运行旅行助手真实对话（手动组装循环 + ChatMemory 多轮记忆）。
 * 环境变量：BOOK_BASE_URL / BOOK_API_KEY / BOOK_MODEL / TAVILY_API_KEY
 * （缺省值见 application.yml）。
 */
@SpringBootApplication
public class ContextChapterApplication {

    public static final String TASK = """
            读取 A.md 中的旅行偏好和 B.md 中的行程约束，搜索相关资料，为我安排杭州两日游。
            给出路线、交通建议、预算估算和需确认的事项，并附实际搜索所得的来源链接。
            将方案保存为 itinerary.md，再回读确认。
            """;

    @Value("${howagentic.chapter03.max-calls:8}")
    private int maxCalls;

    public static void main(String[] args) {
        SpringApplication.run(ContextChapterApplication.class, args);
    }

    @Bean
    ApplicationRunner runner(ContextPractice practice,
                             TokenizationExperiment exp31,
                             ContextRecoveryExperiment exp32,
                             KVCacheReuseExperiment exp33,
                             PrefixCacheExperiment exp34,
                             ObjectProvider<ContextAwareManualLoop> manualLoopProvider,
                             ObjectProvider<TravelAssistantService> assistantServiceProvider,
                             TravelPlanTools tools,
                             ApplicationContext context) {
        return new ApplicationRunner() {
            @Override
            public void run(ApplicationArguments args) throws Exception {
                System.out.println(">>> 第 3 章 理解上下文（Java / Spring AI 版）开始运行");

                // 1) 四个本地练习：input / state / budget / recover（不调用模型）
                for (String stage : ContextPractice.STAGES) {
                    Path out = practice.run(stage, 6000, 1500, tools);
                    System.out.println(">>> [练习] " + stage + " -> " + out);
                }

                // 2) 实验 3-1：文本长度与 token 长度（模拟分词器）
                exp31.run();

                // 3) 实验 3-2：多轮行程中的压缩与恢复（合成历史演示）
                exp32.run();

                // 4) 实验 3-3：KV 复用是否保持计算结果（模拟模型演示）
                exp33.run();

                // 5) 实验 3-4：共同前缀与缓存命中（有 Key 在线实测，否则离线模拟）
                boolean live = hasModelKey();
                System.out.println(">>> 实验 3-4 使用" + (live ? "在线实测" : "离线模拟") + "模式");
                exp34.run(live);

                // 6) 旅行助手 Agent：真实模型调用（需要 BOOK_API_KEY）
                if (live) {
                    runAgentDemo(manualLoopProvider.getObject(), assistantServiceProvider.getObject(), tools);
                } else {
                    System.out.println(">>> 未配置 BOOK_API_KEY，跳过真实模型调用（上述机制演示不依赖模型服务）");
                }

                System.out.println(">>> 全部完成。体验页位于 runs/ 下各实验目录的 experience.html");
                SpringApplication.exit(context, () -> 0);
            }
        };
    }

    /** 真实模型对话演示：手动组装循环 + ChatMemory 多轮记忆。 */
    private void runAgentDemo(ContextAwareManualLoop manualLoop, TravelAssistantService service,
                              TravelPlanTools tools) throws Exception {
        Path runDir = Path.of("runs").resolve("agent-" + LocalDateTime.now()
                .format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")));
        Files.createDirectories(runDir);

        // —— A. 手动组装循环（ContextBuilder 每轮按预算组装输入视图）——
        System.out.println(">>> 旅行助手 Agent（手动组装循环）开始…");
        TaskState state = new TaskState();
        state.confirm("walk_km_per_day", 8, "初始用户确认");
        ContextBuilder builder = new ContextBuilder(state, tools.archive(), 12000, 3000);
        List<ViewMessage> history = new ArrayList<>();
        String answer = manualLoop.run(TravelAssistantService.SYSTEM, TASK, state, builder, history,
                maxCalls, runDir.resolve("requests.jsonl"));
        Files.writeString(runDir.resolve("answer.md"), answer, StandardCharsets.UTF_8);
        System.out.println(">>> 手动循环回答已写入 " + runDir.resolve("answer.md"));

        // —— B. ChatMemory 多轮记忆（MessageChatMemoryAdvisor 自动读写历史）——
        System.out.println(">>> 旅行助手 Agent（ChatMemory 多轮记忆）开始…");
        String conversationId = "chapter03-demo";
        String first = service.chat(conversationId, "读取 A.md 与 B.md，先给出预算估算。");
        String second = service.chat(conversationId, "把每天步行上限改为 5 公里，更新方案并保存 itinerary.md。");
        Files.writeString(runDir.resolve("memory-demo.md"),
                "第一轮回答：\n" + first + "\n\n第二轮回答：\n" + second, StandardCharsets.UTF_8);
        System.out.println(">>> 多轮记忆演示已写入 " + runDir.resolve("memory-demo.md"));
    }

    private static boolean hasModelKey() {
        String key = System.getenv("BOOK_API_KEY");
        return key != null && !key.isBlank();
    }
}
