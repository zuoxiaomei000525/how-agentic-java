package com.howagentic.chapter06.film;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.howagentic.chapter06.util.Json;

/**
 * 片场工作流最小入口（对应 Python 版 {@code film_studio/gudang_produce_plan.py}
 * 的 dry-run 校验与 {@code gudang_timeline.py} 的时间线渲染）。
 *
 * <p>全部为本地确定性流程，不调用模型：
 * <ul>
 *   <li>produce_plan：以当前锁定计划为基准，用「保持现状」的修改候选跑一遍
 *       {@link FilmPlanService#buildPlan} 的范围校验并导出 edit-plan.json
 *       （对应 gudang_produce_plan 在发送任何生成请求前的逐镜头校验环节）；</li>
 *   <li>timeline：按 24fps 整帧重新渲染每镜时间线（timeline_start_seconds / frames），
 *       输出待剪辑的静音时间线（对应 gudang_timeline 的 load_plan + render）。</li>
 * </ul>
 * 入口：{@code mvn spring-boot:run -Dspring-boot.run.arguments=--howagentic.chapter06.experiment=7}
 * （由 {@code Chapter06Application} 的 ApplicationRunner 分发）。
 */
public class FilmStudioRunner {

    private final FilmPlanService filmPlan;

    public FilmStudioRunner(FilmPlanService filmPlan) {
        this.filmPlan = filmPlan;
    }

    /** 运行确定性片场流程，输出到 {@code <outputBase>/film_studio/<时间戳>/}。 */
    public void run(Path outputBase) {
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("material", filmPlan.loadMaterial());
        output.put("produce_plan", producePlan());
        output.put("timeline", timeline());
        System.out.println(Json.pretty(output));
        Path out = outputBase.resolve("film_studio").resolve(
                LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")));
        Json.save(out.resolve("studio-run.json"), output);
        System.out.println(">>> 输出目录：" + out);
    }

    /**
     * 生成计划候选（确定性）：以「第三镜保持原时长与提示音」为修改候选，
     * 走完整范围校验与导出链路，验证 produce-plan 机制而不依赖模型。
     */
    private Map<String, Object> producePlan() {
        ObjectNode original = filmPlan.originalPlan();
        // 第三镜（s03）的当前时长作为「保持现状」候选的等待时长。
        double wait = 0;
        for (com.fasterxml.jackson.databind.JsonNode shot : original.path("shots")) {
            if ("s03".equals(shot.path("id").asText())) {
                wait = shot.path("target_seconds").asDouble();
                break;
            }
        }
        ObjectNode patch = Json.MAPPER.createObjectNode();
        patch.put("status", "ready");
        patch.put("reason", "保持现状的候选：不改动第三镜时长与提示音（用于验证范围校验与导出链路）");
        patch.put("wait_seconds", wait);
        ArrayNode cues = Json.MAPPER.createArrayNode();
        for (com.fasterxml.jackson.databind.JsonNode beat : original.path("beats")) {
            if ("s03".equals(beat.path("shot_id").asText())) {
                ObjectNode cue = Json.MAPPER.createObjectNode();
                cue.put("kind", beat.path("kind").asText());
                cue.put("offset_seconds", beat.path("offset_seconds").asDouble());
                cue.put("duration_seconds", FilmPlanService.CUE_DURATION.getOrDefault(
                        beat.path("kind").asText(), 0.0));
                cues.add(cue);
            }
        }
        patch.set("wait_cues", cues);
        Map<String, Object> constraints = new LinkedHashMap<>();
        constraints.put("min_wait_seconds", 1.0);
        constraints.put("max_total_seconds", original.path("total_seconds").asDouble());
        ObjectNode plan = filmPlan.buildPlan(original, patch, constraints);
        return Map.of(
                "status", "awaiting_human_confirmation",
                "total_seconds", plan.path("total_seconds").asDouble(),
                "edit_plan", Json.toJava(plan));
    }

    /** 时间线渲染（确定性）：按 24fps 整帧逐镜累计起点，输出待剪辑时间线。 */
    private Map<String, Object> timeline() {
        ObjectNode plan = filmPlan.originalPlan();
        double cursor = 0;
        List<Map<String, Object>> rows = new ArrayList<>();
        for (com.fasterxml.jackson.databind.JsonNode shot : plan.path("shots")) {
            double seconds = shot.path("target_seconds").asDouble();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", shot.path("id").asText());
            row.put("target_seconds", seconds);
            row.put("timeline_start_seconds", cursor);
            row.put("frames", Math.round(seconds * 24));
            if ("s03".equals(shot.path("id").asText())) {
                // 第三镜为等长正反往返：正放 + 反放各一半。
                row.put("edit", "往返剪辑：正放 " + FilmPlanService.fmtG(seconds / 2)
                        + " 秒 + 反放 " + FilmPlanService.fmtG(seconds / 2) + " 秒");
            }
            rows.add(row);
            cursor += seconds;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("fps", 24);
        result.put("total_seconds", cursor);
        result.put("total_frames", Math.round(cursor * 24));
        result.put("shots", rows);
        return result;
    }
}
