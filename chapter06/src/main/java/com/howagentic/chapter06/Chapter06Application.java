package com.howagentic.chapter06;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

import com.howagentic.chapter06.exp61.StoryboardCollaborationRunner;
import com.howagentic.chapter06.exp62.SpecialistHandoffRunner;
import com.howagentic.chapter06.exp63.TeamNegotiationRunner;
import com.howagentic.chapter06.exp64.InformationDistributionRunner;
import com.howagentic.chapter06.exp65.Evaluator;
import com.howagentic.chapter06.exp65.ReconciliationRunner;
import com.howagentic.chapter06.exp66.FilmStudioExtensionRunner;
import com.howagentic.chapter06.film.FilmPlanService;
import com.howagentic.chapter06.film.FilmStudioRunner;
import com.howagentic.chapter06.shared.ModelSession;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;

/**
 * 第 6 章 多智能体协作 —— 入口。
 *
 * <p>在 chapter06 目录下运行：
 * <pre>
 *   mvn spring-boot:run -Dspring-boot.run.arguments="--howagentic.chapter06.experiment=1"
 * </pre>
 * 不传 {@code --howagentic.chapter06.run=true} 时仅预览材料与调用范围（不调用模型）；
 * 实验 5 的 baseline / merge、实验 6 与实验 7（片场工作流）的确定性机制始终不调用模型。
 * 全部参数见 README.md 的运行命令表。
 */
@SpringBootApplication
public class Chapter06Application {

    @Value("${howagentic.chapter06.output-dir:./runs}")
    private String outputBase;

    @Value("${howagentic.chapter06.media-dir:}")
    private String mediaDir;

    @Value("${spring.ai.openai.base-url:}")
    private String baseUrl;

    @Value("${spring.ai.openai.chat.options.model:}")
    private String modelId;

    public static void main(String[] args) {
        SpringApplication.run(Chapter06Application.class, args);
    }

    @Bean
    FilmPlanService filmPlanService() {
        return new FilmPlanService(mediaDir);
    }

    @Bean
    Evaluator evaluator() {
        return new Evaluator();
    }

    @Bean
    ReconciliationRunner reconciliationRunner(Evaluator evaluator, ChatModel chatModel) {
        return new ReconciliationRunner(evaluator, chatModel);
    }

    @Bean
    FilmStudioRunner filmStudioRunner(FilmPlanService filmPlan) {
        return new FilmStudioRunner(filmPlan);
    }

    @Bean
    ApplicationRunner runner(StoryboardCollaborationRunner storyboard,
                             SpecialistHandoffRunner handoff,
                             TeamNegotiationRunner negotiation,
                             InformationDistributionRunner distribution,
                             ReconciliationRunner reconciliation,
                             FilmStudioExtensionRunner extension,
                             FilmStudioRunner filmStudio,
                             ChatClient.Builder chatBuilder,
                             ApplicationContext context) {
        return new ApplicationRunner() {
            @Override
            public void run(ApplicationArguments args) {
                // lambda 只能引用 effectively final 变量，用数组承载可变退出码。
                int[] exitCode = { 0 };
                try {
                    dispatch(args, storyboard, handoff, negotiation, distribution,
                            reconciliation, extension, filmStudio, chatBuilder);
                } catch (Exception error) {
                    System.err.println(">>> 运行失败：" + error.getMessage());
                    error.printStackTrace(System.err);
                    exitCode[0] = 1;
                }
                SpringApplication.exit(context, () -> exitCode[0]);
            }
        };
    }

    private void dispatch(ApplicationArguments args,
                          StoryboardCollaborationRunner storyboard,
                          SpecialistHandoffRunner handoff,
                          TeamNegotiationRunner negotiation,
                          InformationDistributionRunner distribution,
                          ReconciliationRunner reconciliation,
                          FilmStudioExtensionRunner extension,
                          FilmStudioRunner filmStudio,
                          ChatClient.Builder chatBuilder) {
        int experiment = intOpt(args, "howagentic.chapter06.experiment", 1);
        boolean run = boolOpt(args, "howagentic.chapter06.run", false);

        switch (experiment) {
            case 1 -> {
                String cutNote = one(args, "howagentic.chapter06.cut-note");
                var brief = StoryboardCollaborationRunner.buildBrief(cutNote);
                if (!run) {
                    storyboard.preview(brief);
                    return;
                }
                ModelSession session = newSession(chatBuilder, "exp61", 5);
                storyboard.run(session, brief, session.output());
                System.out.println(">>> 输出目录：" + session.output());
            }
            case 2 -> {
                if (!run) {
                    handoff.preview();
                    return;
                }
                ModelSession session = newSession(chatBuilder, "exp62", 4);
                handoff.run(session, session.output());
                System.out.println(">>> 输出目录：" + session.output());
            }
            case 3 -> {
                if (!run) {
                    negotiation.preview();
                    return;
                }
                ModelSession session = newSession(chatBuilder, "exp63", 3);
                negotiation.run(session, session.output());
                System.out.println(">>> 输出目录：" + session.output());
            }
            case 4 -> {
                List<String> conditions = parseConditions(one(args, "howagentic.chapter06.condition"));
                List<String> variants = parseList(one(args, "howagentic.chapter06.variant"), "original",
                        List.of("original", "changed"));
                String checkStart = one(args, "howagentic.chapter06.check-start");
                if (checkStart != null) {
                    distribution.checkStart(checkStart, variants);
                    return;
                }
                if (!run) {
                    distribution.preview(conditions, variants);
                    return;
                }
                ModelSession session = newSession(chatBuilder, "exp64", 2 * conditions.size() * variants.size());
                distribution.run(conditions, variants, session, session.output());
            }
            case 5 -> {
                if (boolOpt(args, "howagentic.chapter06.plan", false)) {
                    reconciliation.plan();
                    return;
                }
                String checkWork = one(args, "howagentic.chapter06.check-work");
                if (checkWork != null) {
                    boolean acceptance = boolOpt(args, "howagentic.chapter06.acceptance", false);
                    boolean ok = reconciliation.checkWork(Path.of(checkWork), acceptance);
                    if (!ok) {
                        throw new IllegalStateException("检查未通过（--check-work）");
                    }
                    return;
                }
                String mode = one(args, "howagentic.chapter06.mode");
                if (mode == null) {
                    mode = "baseline";
                }
                boolean live = boolOpt(args, "howagentic.chapter06.live", false);
                boolean injectStale = boolOpt(args, "howagentic.chapter06.inject-stale", false);
                if ("merge".equals(mode)) {
                    reconciliation.restoreMerge(freshOutput("exp5", "merge_"));
                    return;
                }
                if (!"baseline".equals(mode) && !live) {
                    throw new IllegalArgumentException(
                            "solo/team call a real model; add --live after configuring credentials");
                }
                if ("baseline".equals(mode) && (live || injectStale)) {
                    throw new IllegalArgumentException("baseline only evaluates the supplied faulty files");
                }
                Path out = freshOutput("exp5", mode + "_");
                reconciliation.execute(mode, injectStale, out, live);
                System.out.println(">>> 输出目录：" + out);
            }
            case 6 -> extension.run();
            case 7 -> filmStudio.run(Path.of(outputBase));
            default -> throw new IllegalArgumentException("未知实验编号：" + experiment + "（支持 1..7）");
        }
    }

    // ---- 参数与输出小工具 -------------------------------------------------

    private Path freshOutput(String exp, String prefix) {
        return Path.of(outputBase).resolve(exp).resolve(prefix + LocalDateTime.now()
                .format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")));
    }

    private ModelSession newSession(ChatClient.Builder builder, String exp, int cap) {
        Path out = Path.of(outputBase).resolve(exp).resolve(LocalDateTime.now()
                .format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")));
        return new ModelSession(out, cap, builder, baseUrl, modelId);
    }

    private static String one(ApplicationArguments args, String name) {
        List<String> values = args.getOptionValues(name);
        if (values == null || values.isEmpty()) {
            return null;
        }
        return values.get(0);
    }

    private static int intOpt(ApplicationArguments args, String name, int def) {
        String value = one(args, name);
        if (value == null) {
            return def;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " 需要整数：" + value);
        }
    }

    private static boolean boolOpt(ApplicationArguments args, String name, boolean def) {
        String value = one(args, name);
        if (value == null) {
            return def;
        }
        return Boolean.parseBoolean(value);
    }

    /** 实验 6-4 条件解析：all 展开为三种信息安排。 */
    private static List<String> parseConditions(String value) {
        if (value == null || value.isBlank() || value.equals("all")) {
            return List.of("solo_full", "solo_split", "team");
        }
        if (!List.of("solo_full", "solo_split", "team").contains(value)) {
            throw new IllegalArgumentException("未知 condition：" + value + "（可选 all / solo_full / solo_split / team）");
        }
        return List.of(value);
    }

    /** 实验 6-4 变体解析：both 展开为原日程与修改后。 */
    private static List<String> parseList(String value, String def, List<String> choices) {
        if (value == null || value.isBlank()) {
            return List.of(def);
        }
        if ("both".equals(value)) {
            return List.of("original", "changed");
        }
        if (!choices.contains(value)) {
            throw new IllegalArgumentException("未知取值：" + value + "（可选 " + choices + " 或 both）");
        }
        return List.of(value);
    }
}
