package com.howagentic.chapter07;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import com.howagentic.chapter07.lab.CandidateArchiveLab;
import com.howagentic.chapter07.lab.LabArgs;
import com.howagentic.chapter07.lab.ProgramEvolutionLab;
import com.howagentic.chapter07.lab.SkillEvolutionLab;
import com.howagentic.chapter07.llm.JsonUtil;
import com.howagentic.chapter07.town.Agent;
import com.howagentic.chapter07.town.Event;
import com.howagentic.chapter07.town.Journey;
import com.howagentic.chapter07.town.JourneyIo;
import com.howagentic.chapter07.town.World;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;

/**
 * 第 7 章 自进化智能体 —— 灯火小镇入口（Java / Spring AI 版）。
 *
 * <p>运行方式（在 chapter07 目录下），环境变量见 README 与 application.yml：
 * <pre>
 *   mvn spring-boot:run -Dspring-boot.run.arguments="--lab=demo"                                  # 离线小镇漫游
 *   mvn spring-boot:run -Dspring-boot.run.arguments="--lab=7-1 --command=review"                  # 实验 7-1 离线审查
 *   mvn spring-boot:run -Dspring-boot.run.arguments="--lab=7-1 --command=collect --workspace=results/my-skill"
 *   mvn spring-boot:run -Dspring-boot.run.arguments="--lab=7-2 --command=generate --workspace=results/my-program"
 *   mvn spring-boot:run -Dspring-boot.run.arguments="--lab=7-3 --command=prepare --skill=src/main/resources/data/skill-v1-sample.md --choice=quiet --workspace=results/my-archive"
 *   mvn spring-boot:run -Dspring-boot.run.arguments="--lab=journey --choice=quiet"                # 四幕游戏 CLI 模式
 * </pre>
 */
@SpringBootApplication
public class TownApplication {

    private final SkillEvolutionLab skillEvolutionLab;
    private final ProgramEvolutionLab programEvolutionLab;
    private final CandidateArchiveLab candidateArchiveLab;
    private final ObjectProvider<ChatModel> chatModelProvider;
    private final TownConfig config;

    public TownApplication(SkillEvolutionLab skillEvolutionLab,
                           ProgramEvolutionLab programEvolutionLab,
                           CandidateArchiveLab candidateArchiveLab,
                           ObjectProvider<ChatModel> chatModelProvider,
                           TownConfig config) {
        this.skillEvolutionLab = skillEvolutionLab;
        this.programEvolutionLab = programEvolutionLab;
        this.candidateArchiveLab = candidateArchiveLab;
        this.chatModelProvider = chatModelProvider;
        this.config = config;
    }

    public static void main(String[] args) {
        SpringApplication.run(TownApplication.class, args);
    }

    @Bean
    ApplicationRunner runner(ApplicationContext context) {
        return args -> {
            String lab = LabArgs.opt(args, "lab");
            try {
                if (lab == null || "help".equals(lab)) {
                    printUsage();
                } else {
                    switch (lab) {
                        case "7-1" -> skillEvolutionLab.run(args);
                        case "7-2" -> programEvolutionLab.run(args);
                        case "7-3" -> candidateArchiveLab.run(args);
                        case "journey" -> runJourney(args);
                        case "demo" -> demo();
                        default -> throw new IllegalArgumentException("未知实验：" + lab);
                    }
                }
            } catch (Exception error) {
                System.err.println("未完成：" + error.getMessage());
            }
            SpringApplication.exit(context, () -> 0);
        };
    }

    /** 四幕游戏 CLI 模式：新建或加载旅程，逐幕推进到终章（对应 Python 版 app.py 的推进语义）。 */
    private void runJourney(ApplicationArguments args) {
        ChatModel chatModel = chatModelProvider.getIfAvailable();
        if (chatModel == null) {
            throw new IllegalArgumentException("运行旅程需要配置模型服务（BOOK_BASE_URL / BOOK_MODEL / BOOK_API_KEY）");
        }
        Path runs = config.getRunsDirPath();
        Journey journey;
        String existing = LabArgs.opt(args, "journey");
        if (existing != null) {
            Map.Entry<Path, Map<String, Object>> loaded = JourneyIo.loadJourney(existing, runs);
            journey = new Journey(loaded.getKey(), chatModel, config.getBaseUrl(),
                    config.getModel(), config.getSourceDirPath());
        } else {
            journey = Journey.newJourney(runs, chatModel, config.getBaseUrl(),
                    config.getModel(), config.getSourceDirPath());
        }
        String choice = LabArgs.opt(args, "choice");
        int steps = LabArgs.opt(args, "steps") != null
                ? Integer.parseInt(LabArgs.opt(args, "steps")) : 5;
        System.out.println(">>> 灯火小镇 · 四幕游戏（旅程：" + journey.path() + "）");
        for (int i = 0; i < steps; i++) {
            if (Boolean.TRUE.equals(journey.getState().get("completed"))) {
                break;
            }
            String stage = String.valueOf(journey.getState().get("stage"));
            if ("choice".equals(stage)) {
                journey.advance(choice != null ? choice : "quiet");
            } else {
                journey.advance(null);
            }
        }
        List<Map<String, Object>> events = JsonUtil.castMapList(journey.getState().get("events"));
        int from = Math.max(0, events.size() - 12);
        for (int i = from; i < events.size(); i++) {
            Event event = Event.fromMap(events.get(i));
            String line = "[" + event.getKind() + "] " + event.getTitle()
                    + (event.getText() == null || event.getText().isBlank() ? "" : "：" + event.getText());
            System.out.println(line);
        }
        System.out.println(">>> 存档：" + journey.path().resolve("state.json"));
    }

    /** 离线小镇漫游：不需要模型，展示场地、任务规则与方案检查（含一个合法与一个违规样例）。 */
    private void demo() {
        System.out.println(">>> 灯火小镇 · 离线漫游（不调用模型）");
        Agent light = Agent.light();
        System.out.println("管理员：" + light.getName() + "（" + light.getRole() + "）");
        for (Map.Entry<String, World.Place> entry : World.PLACES.entrySet()) {
            Agent host = Agent.host(entry.getKey());
            System.out.println("  场地 " + entry.getKey() + "：" + entry.getValue().name()
                    + "，主人 " + host.getName() + "，" + entry.getValue().line());
        }
        Map<String, Object> task = World.mission(1, null);
        System.out.println("\n第一幕任务：「" + task.get("title") + "」——" + task.get("rules"));
        Map<String, Object> good = World.samplePlan(task);
        Map<String, Object> checkGood = World.checkPlan(good, task);
        System.out.println("样例方案 " + JsonUtil.json(good) + " → "
                + (Boolean.TRUE.equals(checkGood.get("ok")) ? "通过" : "未通过")
                + "（" + checkGood.get("watts") + " W）");
        Map<String, Object> bad = JsonUtil.deepCopy(good);
        bad.put("lanterns", 0);
        Map<String, Object> checkBad = World.checkPlan(bad, task);
        System.out.println("违规方案（灯笼为 0）→ 未通过：" + checkBad.get("errors"));
        System.out.println("\n离线命令示例：");
        System.out.println("  --lab=7-1 --command=review");
        System.out.println("  --lab=7-3 --command=show --workspace=results/my-archive");
    }

    private void printUsage() {
        System.out.println("""
                >>> 第 7 章 自进化智能体（灯火小镇）Java 版
                usage: mvn spring-boot:run -Dspring-boot.run.arguments="--lab=<实验> [其他参数]"

                --lab=demo                                    离线小镇漫游（不需要模型）
                --lab=journey [--journey=<编号>] [--choice=quiet|story] [--steps=N]   四幕游戏 CLI
                --lab=7-1 --command=review                    离线：检验一条经验（不用模型）
                --lab=7-1 --command=collect --workspace=<目录> [--journey=<编号>]    采集经历
                --lab=7-1 --command=distill --workspace=<目录> --evidence=<证据.json>  提炼技能
                --lab=7-1 --command=compare --workspace=<目录> --candidate=<技能.md> [--baseline=<技能.md>]
                --lab=7-2 --command=generate --workspace=<目录> [--skill=<技能.md>] [--feedback=<development.json>]
                --lab=7-2 --command=check --workspace=<目录> --source=<源码.java>
                --lab=7-2 --command=use --workspace=<目录> --gate=<gate.json> [--skill=<技能.md>] [--require-check]
                --lab=7-3 --command=prepare --workspace=<目录> (--skill=<技能.md> | --journey=<编号>) --choice=quiet|story
                --lab=7-3 --command=propose --workspace=<目录>
                --lab=7-3 --command=compare --workspace=<目录> --candidate=<候选.md>
                --lab=7-3 --command=adopt --workspace=<目录> --report=<comparison.json>
                --lab=7-3 --command=switch --workspace=<目录> --version=<baseline|candidate-...>
                --lab=7-3 --command=show --workspace=<目录>
                --lab=7-3 --command=use --workspace=<目录> --place=square|library
                """);
    }
}
