package com.howagentic.chapter06.exp61;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.howagentic.chapter06.shared.Member;
import com.howagentic.chapter06.shared.ModelSession;
import com.howagentic.chapter06.util.Json;

import org.springframework.stereotype.Component;

/**
 * 实验 6-1：两份分镜怎样接成一个故事（对应 Python 版
 * {@code 6-1_storyboard_collaboration/run.py}）。
 *
 * <p>协作模式：两位分镜成员各自细化前半（s01-s02）与后半（s03-s04），
 * 并发执行后用「统一审阅」成员检查跨成员接点；若未通过，只对指出的镜头
 * 做一次局部修订，再复审。三个角色分别持有一个 ChatClient 实例（JSON 输出模式）。
 */
@Component
public class StoryboardCollaborationRunner {

    public static final String BRIEF_RESOURCE = "data/exp61/brief.json";
    public static final String FIRST_CUT_RESOURCE = "data/film/locked-plan-v1.json";

    private static final String DRAW_INSTRUCTION = """
            根据共同故事细化指派镜头，返回 shots。每项包含 id, action, start_state, end_state, transition。
            保留故事顺序和结尾；transition说明与下一镜的连接或允许省略的动作。只交付指派范围。
            若有 cut_note，这是两组共同收到的剪辑约定。previous_cut 是待改的早期分镜。""";

    private static final String REVIEW_INSTRUCTION = """
            检查整份分镜是否遵守共同故事，重点检查跨成员接点、道具和揭晓时机。
            只审文字，不能宣称看过视频。返回 approved:boolean, issues:[{shot_id,problem,suggestion}]。
            若有 cut_note，具体核对第二镜的动作与结束状态、第三镜的开场能否兑现约定。
            若已经符合要求，直接通过；不要为了产生反馈而编造问题。""";

    private static final String PATCH_INSTRUCTION = """
            依据审阅修订。只返回 requested 中的镜头，按其顺序提供完整字段；不要改写其他镜头。""";

    /** 预览：只展示任务材料与调用范围，不调用模型（对应省略 --run）。 */
    public void preview(Map<String, Object> brief) {
        Map<String, Object> preview = new LinkedHashMap<>();
        preview.put("mode", "preview");
        preview.put("brief", brief);
        preview.put("text_request_cap", 5);
        preview.put("media_requests", 0);
        System.out.println(Json.pretty(preview));
    }

    /** 运行完整工作流。 */
    public Map<String, Object> run(ModelSession session, Map<String, Object> brief, Path outputDir) {
        Json.save(outputDir.resolve("brief.json"), brief);
        Map<String, Object> result;
        try {
            result = workflow(brief, session, outputDir);
        } catch (Exception error) {
            Map<String, Object> failed = new LinkedHashMap<>();
            failed.put("status", "failed");
            failed.put("error_type", error.getClass().getSimpleName());
            failed.putAll(session.usage());
            Json.save(outputDir.resolve("summary.json"), failed);
            throw new IllegalStateException("Experiment stopped; partial artifacts and call records retained.",
                    error);
        }
        Map<String, Object> summary = new LinkedHashMap<>(result);
        summary.putAll(session.usage());
        summary.put("boundary", "Text storyboard only; requires human review and later inspection of real footage.");
        Json.save(outputDir.resolve("summary.json"), summary);
        showCut((Map<String, Object>) result.get("final"));
        return result;
    }

    /** 组装任务材料：brief + 早期分镜（s02/s03 动作）+ 可选剪辑约定。 */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> buildBrief(String cutNote) {
        Map<String, Object> brief = Json.parseObject(Json.readResource(BRIEF_RESOURCE));
        brief.put("previous_cut", originalCut());
        if (cutNote != null) {
            String note = cutNote.strip();
            if (note.isBlank()) {
                throw new IllegalArgumentException("--cut-note 需要填写想让两组共同遵守的剪辑约定");
            }
            brief.put("cut_note", note);
        }
        return brief;
    }

    /** 早期分镜：locked-plan-v1.json 中 s02/s03 的动作。 */
    private static Map<String, Object> originalCut() {
        JsonNode plan = Json.readNodeResource(FIRST_CUT_RESOURCE);
        Map<String, Object> actions = new LinkedHashMap<>();
        for (JsonNode shot : plan.path("shots")) {
            String id = shot.path("id").asText();
            if ("s02".equals(id) || "s03".equals(id)) {
                actions.put(id, shot.path("action").asText());
            }
        }
        return actions;
    }

    /** 主流程：并发分工 → 审阅 → （至多一次）局部修订 → 复审。 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> workflow(Map<String, Object> brief, ModelSession session, Path outputDir) {
        List<String> ids = new ArrayList<>();
        for (Object s : (List<Object>) brief.get("shots")) {
            ids.add((String) ((Map<String, Object>) s).get("id"));
        }
        if (!ids.equals(List.of("s01", "s02", "s03", "s04"))) {
            throw new IllegalArgumentException("This exercise uses four shots: s01..s04");
        }

        Member first = new Member("分镜1", DRAW_INSTRUCTION, session, true);
        Member second = new Member("分镜3", DRAW_INSTRUCTION, session, true);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Object> f1 = pool.submit(() -> draw(first, brief, ids, 0, 2));
            Future<Object> f2 = pool.submit(() -> draw(second, brief, ids, 2, 4));
            List<Object> shots = new ArrayList<>();
            shots.addAll(checkShots(f1.get(), List.of("s01", "s02")));
            shots.addAll(checkShots(f2.get(), List.of("s03", "s04")));
            Map<String, Object> plan = new LinkedHashMap<>();
            plan.put("shots", shots);
            Json.save(outputDir.resolve("plan-v1.json"), plan);

            Member reviewer = new Member("统一审阅", REVIEW_INSTRUCTION, session, true);
            Map<String, Object> firstReview = review(reviewer, brief, plan, ids, outputDir, "review-v1.json");
            if (Boolean.TRUE.equals(firstReview.get("approved"))) {
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("status", "text_review_passed");
                result.put("revision_performed", false);
                result.put("final", plan);
                return result;
            }

            List<String> targets = new ArrayList<>();
            for (Object issueObj : (List<Object>) firstReview.get("issues")) {
                Map<String, Object> issue = (Map<String, Object>) issueObj;
                String shotId = (String) issue.get("shot_id");
                if (!targets.contains(shotId)) {
                    targets.add(shotId);
                }
            }

            Member patcher = new Member("局部修订", PATCH_INSTRUCTION, session, true);
            Map<String, Object> patchMaterial = new LinkedHashMap<>();
            patchMaterial.put("brief", brief);
            patchMaterial.put("plan", plan);
            patchMaterial.put("review", firstReview);
            patchMaterial.put("requested", targets);
            Object patchReply = patcher.ask(patchMaterial);
            List<Object> revisedShots = checkShots(patchReply, targets);
            Map<String, Object> revisedById = new LinkedHashMap<>();
            for (Object s : revisedShots) {
                Map<String, Object> shot = (Map<String, Object>) s;
                // id 是字符串字段，显式转换以满足 Map<String, Object> 的键类型。
                revisedById.put((String) shot.get("id"), shot);
            }
            List<Object> finalShots = new ArrayList<>();
            for (Object s : (List<Object>) plan.get("shots")) {
                Map<String, Object> shot = (Map<String, Object>) s;
                Object replacement = revisedById.get(shot.get("id"));
                finalShots.add(replacement != null ? replacement : shot);
            }
            Map<String, Object> finalPlan = new LinkedHashMap<>();
            finalPlan.put("shots", finalShots);
            Json.save(outputDir.resolve("plan-v2.json"), finalPlan);

            Map<String, Object> lastReview = review(reviewer, brief, finalPlan, ids, outputDir, "review-v2.json");
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("status", Boolean.TRUE.equals(lastReview.get("approved"))
                    ? "text_review_passed" : "needs_revision");
            result.put("revision_performed", true);
            result.put("changed_shots", targets);
            result.put("final", finalPlan);
            return result;
        } catch (Exception e) {
            if (e instanceof RuntimeException re) {
                throw re;
            }
            throw new IllegalStateException("并发分工或审阅失败：" + e.getMessage(), e);
        } finally {
            pool.shutdownNow();
        }
    }

    /** 一个成员细化指派镜头（对应 Python 版 draw()）。 */
    private Object draw(Member member, Map<String, Object> brief, List<String> ids, int from, int to) {
        List<Object> assigned = new ArrayList<>(ids.subList(from, to));
        Map<String, Object> material = new LinkedHashMap<>();
        material.put("shared_story", brief);
        material.put("assigned", assigned);
        return member.ask(material);
    }

    /** 校验镜头列表（对应 Python 版 check_shots）。 */
    @SuppressWarnings("unchecked")
    private List<Object> checkShots(Object value, List<String> expected) {
        Map<String, Object> map = (Map<String, Object>) value;
        Object shotsObj = map.get("shots");
        if (!(shotsObj instanceof List<?> shots)) {
            throw new IllegalArgumentException("Return exactly the assigned shots, in order");
        }
        List<String> actualIds = new ArrayList<>();
        for (Object s : shots) {
            actualIds.add((String) ((Map<String, Object>) s).get("id"));
        }
        if (!actualIds.equals(expected)) {
            throw new IllegalArgumentException("Return exactly the assigned shots, in order");
        }
        for (Object s : shots) {
            Map<String, Object> shot = (Map<String, Object>) s;
            for (String field : List.of("action", "start_state", "end_state", "transition")) {
                Object v = shot.get(field);
                if (!(v instanceof String str) || str.isBlank()) {
                    throw new IllegalArgumentException("Each shot requires " + field);
                }
            }
        }
        return new ArrayList<>((List<Object>) shots);
    }

    /** 统一审阅（对应 Python 版 review()）。 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> review(Member reviewer, Map<String, Object> brief, Map<String, Object> candidate,
                                       List<String> ids, Path outputDir, String fileName) {
        Map<String, Object> material = new LinkedHashMap<>();
        material.put("brief", brief);
        material.put("plan", candidate);
        Object reply = reviewer.ask(material);
        Map<String, Object> value = checkReview(reply, ids);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("plan_sha256", Json.sha256Sorted(candidate));
        result.putAll(value);
        Json.save(outputDir.resolve(fileName), result);
        return result;
    }

    /** 校验审阅结果（对应 Python 版 check_review）。 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> checkReview(Object value, List<String> ids) {
        Map<String, Object> map = (Map<String, Object>) value;
        if (!(map.get("approved") instanceof Boolean approved)
                || !(map.get("issues") instanceof List<?> issues)) {
            throw new IllegalArgumentException("Review requires approved and issues");
        }
        for (Object issueObj : issues) {
            Map<String, Object> issue = (Map<String, Object>) issueObj;
            Object shotId = issue.get("shot_id");
            if (!ids.contains(shotId)) {
                throw new IllegalArgumentException("Issues must identify an existing shot, problem and suggestion");
            }
            for (String key : List.of("problem", "suggestion")) {
                Object v = issue.get(key);
                if (!(v instanceof String str) || str.isBlank()) {
                    throw new IllegalArgumentException("Issues must identify an existing shot, problem and suggestion");
                }
            }
        }
        if (approved != issues.isEmpty()) {
            throw new IllegalArgumentException("Approval and issue list disagree");
        }
        return map;
    }

    /** 打印最终分镜中前后两组交接的五个关键字段（对应 Python 版 show_cut）。 */
    @SuppressWarnings("unchecked")
    private void showCut(Object planObj) {
        Map<String, Object> plan = (Map<String, Object>) planObj;
        Map<String, Object> byId = new LinkedHashMap<>();
        for (Object s : (List<Object>) plan.get("shots")) {
            Map<String, Object> shot = (Map<String, Object>) s;
            byId.put((String) shot.get("id"), shot);
        }
        List<Object[]> rows = new ArrayList<>();
        rows.add(new Object[]{"前组 · 第二镜的动作", ((Map<String, Object>) byId.get("s02")).get("action")});
        rows.add(new Object[]{"前组 · 第二镜收在哪里", ((Map<String, Object>) byId.get("s02")).get("end_state")});
        rows.add(new Object[]{"前组 · 怎样切出", ((Map<String, Object>) byId.get("s02")).get("transition")});
        rows.add(new Object[]{"后组 · 第三镜从哪里接", ((Map<String, Object>) byId.get("s03")).get("start_state")});
        rows.add(new Object[]{"后组 · 接下来发生什么", ((Map<String, Object>) byId.get("s03")).get("action")});
        for (Object[] row : rows) {
            System.err.println(row[0] + "：" + row[1]);
        }
    }

    /** 输出子目录名。 */
    public static Path freshOutput(Path base, String exp) {
        return base.resolve(exp).resolve(
                LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")));
    }
}
