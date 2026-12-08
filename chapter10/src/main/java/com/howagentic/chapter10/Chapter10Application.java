package com.howagentic.chapter10;

import java.util.List;

import com.howagentic.chapter10.experiment.Experiment;
import com.howagentic.chapter10.lab.Lab;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;

/**
 * 第 10 章 Agent Infra —— 主入口。
 *
 * <p>通过命令行选项选择实验（对应 Python 版各实验目录的 {@code run.py}）：
 * <pre>
 *   mvn spring-boot:run -Dspring-boot.run.arguments=--howagentic.chapter10.experiment=isolation
 *   ... experiment=recovery [--howagentic.chapter10.boundary=before-result]
 *   ... experiment=scheduling [--howagentic.chapter10.slots=1]
 *   ... experiment=budget
 *   ... experiment=workbench           # 长驻本机工作台，Ctrl+C 退出
 * </pre>
 * 模型配置见 {@code application.yml}（LLM_BASE_URL / LLM_MODEL_ID / LLM_API_KEY
 * 或 BOOK_BASE_URL / BOOK_MODEL / BOOK_API_KEY）。
 */
@SpringBootApplication
public class Chapter10Application {

    public static void main(String[] args) {
        SpringApplication.run(Chapter10Application.class, args);
    }

    @Bean
    ApplicationRunner runner(List<Experiment> experiments, ApplicationContext context) {
        return new ApplicationRunner() {
            @Override
            public void run(ApplicationArguments args) {
                String name = Lab.opt(args, "howagentic.chapter10.experiment", "");
                if (name.isBlank()) {
                    System.out.println("请指定要运行的实验：");
                    System.out.println("  --howagentic.chapter10.experiment=isolation     实验 10-1 独立工作空间");
                    System.out.println("  --howagentic.chapter10.experiment=recovery     实验 10-2 中断与恢复");
                    System.out.println("  --howagentic.chapter10.experiment=scheduling   实验 10-3 任务调度");
                    System.out.println("  --howagentic.chapter10.experiment=budget       实验 10-4 运行预算");
                    System.out.println("  --howagentic.chapter10.experiment=workbench    智能体工作台（长驻）");
                    SpringApplication.exit(context, () -> 1);
                    return;
                }
                Experiment experiment = experiments.stream()
                        .filter(e -> e.name().equals(name))
                        .findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("未知实验：" + name));
                System.out.println(">>> 开始运行第 10 章实验：" + name);
                try {
                    experiment.run(args);
                    if (!"workbench".equals(name)) {
                        SpringApplication.exit(context, () -> 0);
                    }
                } catch (Exception e) {
                    System.err.println("实验失败：" + e.getMessage());
                    if (!"workbench".equals(name)) {
                        SpringApplication.exit(context, () -> 1);
                    }
                }
            }
        };
    }
}
