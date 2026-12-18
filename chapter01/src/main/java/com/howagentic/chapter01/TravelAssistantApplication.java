package com.howagentic.chapter01;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;

import com.howagentic.chapter01.agent.ManualAgentLoop;
import com.howagentic.chapter01.agent.TravelAgentService;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;

    /**
     * 第 1 章 认识智能体 —— 旅行助手入口。
     *
     * <p>任务：读取 A.md 中的旅行偏好和 B.md 中的行程约束，搜索相关资料，安排杭州两日游。
     * 运行方式（在 chapter01 目录下）：
     * <pre>
     *   mvn spring-boot:run
     * </pre>
     * 环境变量：BOOK_BASE_URL / BOOK_API_KEY / BOOK_MODEL / TAVILY_API_KEY
     * （缺省值见 application.yml）。
     *
     * <p>默认使用 {@link ManualAgentLoop}（手动循环，便于观察轨迹）；
     * 加参数 {@code --howagentic.chapter01.mode=auto} 可改用
     * {@link TravelAgentService}（ChatClient 自动工具循环）。
     */
    @SpringBootApplication
    public class TravelAssistantApplication {

        public static final String TASK = """
            读取 A.md 中的旅行偏好和 B.md 中的行程约束，搜索相关资料，为我安排杭州两日游。
            给出路线、交通建议、预算估算和需确认的事项，并附实际搜索所得的来源链接。
            """;

        @Value("${howagentic.chapter01.output-dir:./runs}")
        private String outputDir;

        public static void main(String[] args) {
            SpringApplication.run(TravelAssistantApplication.class, args);
        }

        @Bean
        ApplicationRunner runner(ManualAgentLoop manualLoop, TravelAgentService agentService,
                                 ApplicationContext context) {
            return new ApplicationRunner() {
                @Override
                public void run(ApplicationArguments args) {
                    boolean auto = args.getOptionValues("howagentic.chapter01.mode") != null
                            && args.getOptionValues("howagentic.chapter01.mode").contains("auto");
                    System.out.println(">>> 开始运行" + (auto ? "（ChatClient 自动循环）" : "（手动 Agent Loop）"));
                    String answer = auto ? agentService.chat(TASK)
                            : manualLoop.run(TravelAgentService.SYSTEM, TASK, 6);

                    try {
                        Path out = Path.of(outputDir)
                                .resolve(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")));
                        Files.createDirectories(out);
                        Files.writeString(out.resolve("answer.md"), answer);
                        Files.writeString(out.resolve("summary.json"), Json.pretty(Map.of(
                                "mode", auto ? "auto" : "manual",
                                "answer", answer)));
                        System.out.println("本次输出目录：" + out);
                    } catch (Exception e) {
                        System.err.println("输出落盘失败：" + e.getMessage());
                    }
                    System.out.println(answer);
                    SpringApplication.exit(context, () -> 0);
                }
            };
        }

        /** 极简 JSON 输出工具。 */
        static final class Json {
            static String pretty(Object value) {
                try {
                    return new com.fasterxml.jackson.databind.ObjectMapper()
                            .writerWithDefaultPrettyPrinter().writeValueAsString(value);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
        }
    }
