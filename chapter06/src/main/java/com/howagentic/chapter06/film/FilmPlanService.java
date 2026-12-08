package com.howagentic.chapter06.film;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.howagentic.chapter06.shared.ModelSession;
import com.howagentic.chapter06.util.Json;

/**
 * 短片分镜计划领域逻辑（对应 Python 版 {@code shared/film_plan.py} 与
 * {@code film_studio/gudang_resources.py} 中与计划相关的部分）。
 *
 * <p>输入输出都直接操作 JSON 节点（等价于 Python 版的 dict），因此能忠实保留
 * 计划中的全部字段（action_timing、sound_policy、reference_roles 等）。
 * 核心能力：
 * <ul>
 *   <li>{@link #loadMaterial}：加载《咕铛的厨房》已锁定计划并核对素材（素材包可选）；</li>
 *   <li>{@link #buildPlan}：把模型给出的「修改候选」应用到原计划：重新计算时间线、
 *       改写第三镜为等长正反往返、更新提示音与声音策略、解析素材绝对路径；</li>
 *   <li>{@link #exportProposal}：导出前先做范围校验，冲突时明确拒绝；</li>
 *   <li>{@link #durationCheck}：独立于模型的时长可行性计算（6-3 对账用）。</li>
 * </ul>
 */
public class FilmPlanService {

    /** 原计划来源（classpath）。 */
    public static final String SOURCE_RESOURCE = "data/film/timing-plan-sound-v3.json";

    /** 提示音默认时长（对应 Python 版 CUE_DURATION）。 */
    public static final Map<String, Double> CUE_DURATION = Map.of(
            "low_drum", 0.42, "rising_note", 0.48, "electronic_tap", 0.12,
            "signature_low", 0.28, "signature_high", 0.55,
            "water_pour", 2.9, "metal_lid", 0.30);

    /** 已知原片素材名（对应 Python 版 ORIGINAL_MEDIA）。 */
    public static final Set<String> ORIGINAL_MEDIA = Set.of(
            "s01-video-v1.mp4", "s02-pour-video-v2.mp4", "s03-video-v1.mp4",
            "s04-cup-video-v2.mp4", "reveal-pilot-v1.mp4",
            "character-concept-v1.png", "s01-keyframe-v1.png", "s02-keyframe-v1.png",
            "s02-pour-keyframe-v2.png", "reveal-after-v1.png");

    /** 修改候选 JSON 格式说明（对应 Python 版 PATCH_SCHEMA）。 */
    public static final String PATCH_SCHEMA = """
            最后只返回 JSON 对象：
            {"status":"ready 或 conflict","reason":"判断依据与修改说明",
             "wait_seconds":2,"wait_cues":[
             {"kind":"low_drum","offset_seconds":0.3,"duration_seconds":0.42},
             {"kind":"rising_note","offset_seconds":1.3,"duration_seconds":0.48}]}
            ready 时必须给出实际方案数值，不要照抄示例。wait_cues 按原顺序保留等待段两种声音，
            可调整时间与长度；其他镜头、素材、动作、声音保持原样。不能满足约束则 status=conflict，说明冲突。""";

    private final Path mediaDir;
    private final ObjectNode originalPlan;
    private final byte[] originalBytes;

    public FilmPlanService(String mediaDir) {
        if (mediaDir != null && !mediaDir.isBlank()) {
            this.mediaDir = Path.of(mediaDir).toAbsolutePath().normalize();
        } else {
            this.mediaDir = null;
        }
        this.originalBytes = Json.readResourceBytes(SOURCE_RESOURCE);
        this.originalPlan = (ObjectNode) Json.readTree(new String(originalBytes, java.nio.charset.StandardCharsets.UTF_8));
    }

    /** 原计划（深拷贝，调用方可修改）。 */
    public ObjectNode originalPlan() {
        return originalPlan.deepCopy();
    }

    /**
     * 加载材料（对应 Python 版 {@code load_material}）：
     * 返回 {title, fps, total_seconds, shots 子集, beats}，
     * 并在任何模型请求之前核对原素材是否存在（素材包可选时给出警告）。
     */
    public Map<String, Object> loadMaterial() {
        for (JsonNode shot : originalPlan.path("shots")) {
            resolveMedia(shot.path("source_path").asText());
            for (JsonNode ref : shot.path("reference_images")) {
                resolveMedia(ref.asText());
            }
        }
        List<Map<String, Object>> shots = new ArrayList<>();
        for (JsonNode s : originalPlan.path("shots")) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (String key : List.of("id", "title", "target_seconds", "action", "editorial_mode")) {
                m.put(key, Json.toJava(s.get(key)));
            }
            shots.add(m);
        }
        Map<String, Object> material = new LinkedHashMap<>();
        material.put("title", originalPlan.path("title").asText());
        material.put("fps", originalPlan.path("fps").asDouble());
        material.put("total_seconds", originalPlan.path("total_seconds").asDouble());
        material.put("shots", shots);
        material.put("beats", Json.toJava(originalPlan.path("beats")));
        return material;
    }

    /**
     * 解析素材路径（对应 Python 版 {@code resolve_media}）：
     * 优先使用素材目录内的同名文件；已知原片素材在没有素材包时保留原名并发出警告，
     * 以便不带视频素材的环境仍能完成文字实验与范围校验。
     */
    public String resolveMedia(String name) {
        if (name == null || name.isBlank()) {
            return name;
        }
        if (mediaDir != null) {
            Path local = mediaDir.resolve(name).normalize();
            if (Files.isRegularFile(local)) {
                return local.toString();
            }
        }
        if (ORIGINAL_MEDIA.contains(name)) {
            System.err.println("[提示] 未在素材目录找到 " + name + "，本次保留相对名（素材包可选）");
            return name;
        }
        throw new IllegalArgumentException("未找到计划中的素材：" + name);
    }

    /** 校验必须是有限数值（对应 Python 版 {@code number}）。 */
    public static double number(Object value) {
        if (value instanceof Boolean) {
            throw new IllegalArgumentException("Expected a finite numeric value");
        }
        if (!(value instanceof Number)) {
            throw new IllegalArgumentException("Expected a finite numeric value");
        }
        double v = ((Number) value).doubleValue();
        if (!Double.isFinite(v)) {
            throw new IllegalArgumentException("Expected a finite numeric value");
        }
        return v;
    }

    private static double number(JsonNode node) {
        if (node == null || node.isNull() || !node.isNumber()) {
            throw new IllegalArgumentException("Expected a finite numeric value");
        }
        return number(Json.toJava(node));
    }

    /** Python 版 f'{v:g}' 的近似：整数不带小数点，小数去掉尾零。 */
    public static String fmtG(double value) {
        if (value == Math.rint(value)) {
            return String.format("%.0f", value);
        }
        String s = Double.toString(value);
        if (s.contains("E")) {
            return String.format("%g", value);
        }
        return s;
    }

    /** 6-3 独立时长计算（对应 Python 版 {@code duration_check}）。 */
    public Map<String, Object> durationCheck(ObjectNode original, Map<String, Object> constraints) {
        double fixed = 0;
        double available = 0;
        for (JsonNode shot : original.path("shots")) {
            double target = shot.path("target_seconds").asDouble();
            if ("s03".equals(shot.path("id").asText())) {
                available = target;
            } else {
                fixed += target;
            }
        }
        double fps = original.path("fps").asDouble();
        double minimum = number(constraints.get("min_wait_seconds"));
        double limit = number(constraints.get("max_total_seconds"));
        if (minimum < 0 || limit <= 0) {
            throw new IllegalArgumentException("Invalid duration constraints");
        }
        // 正放 + 反放的往返剪辑需要两个相等且非空的整帧半段。
        long waitFrames = 2 * Math.max(1L, (long) Math.ceil(minimum * fps / 2));
        double wait = waitFrames / fps;
        double shortest = fixed + wait;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("fixed_seconds", fixed);
        result.put("minimum_wait_frames", waitFrames);
        result.put("minimum_wait_seconds", wait);
        result.put("available_wait_seconds", available);
        result.put("shortest_total_seconds", shortest);
        result.put("extra_seconds_needed", Math.max(0.0, shortest - limit));
        result.put("duration_feasible", wait <= available && shortest <= limit);
        return result;
    }

    /**
     * 应用修改候选（对应 Python 版 {@code build_plan}）。
     * 校验范围：第三镜时长须为 24fps 整帧且偶数帧、位于允许区间、总长不超上限、
     * 等待段两种提示音顺序不变、只允许调整位置与长度、声音不越出镜头。
     */
    public ObjectNode buildPlan(ObjectNode original, ObjectNode patch, Map<String, Object> constraints) {
        JsonNode statusNode = patch.get("status");
        JsonNode reasonNode = patch.get("reason");
        if (statusNode == null || !"ready".equals(statusNode.asText())
                || reasonNode == null || !reasonNode.isTextual() || reasonNode.asText().isBlank()) {
            throw new IllegalArgumentException("A ready proposal with reasons is required");
        }
        double wait = number(patch.get("wait_seconds"));
        double frames = wait * 24;
        // 往返剪辑使用两个相等的整帧半段。
        if (frames != Math.rint(frames)) {
            throw new IllegalArgumentException("Waiting duration must use whole frames");
        }
        if ((long) frames % 2 != 0) {
            throw new IllegalArgumentException("Waiting duration must use an even frame count");
        }
        double minWait = number(constraints.get("min_wait_seconds"));
        double maxTotal = number(constraints.get("max_total_seconds"));
        if (minWait > wait || wait > 3) {
            throw new IllegalArgumentException("Waiting duration violates the permitted interval/frame boundary");
        }
        double total = 0;
        for (JsonNode shot : original.path("shots")) {
            if (!"s03".equals(shot.path("id").asText())) {
                total += shot.path("target_seconds").asDouble();
            }
        }
        total += wait;
        if (total > maxTotal) {
            throw new IllegalArgumentException("Total duration exceeds the confirmed limit");
        }

        JsonNode cuesNode = patch.get("wait_cues");
        List<JsonNode> oldCues = new ArrayList<>();
        for (JsonNode beat : original.path("beats")) {
            if ("s03".equals(beat.path("shot_id").asText())) {
                oldCues.add(beat);
            }
        }
        if (cuesNode == null || !cuesNode.isArray() || cuesNode.size() != oldCues.size()) {
            throw new IllegalArgumentException("Keep the existing waiting cues and their order");
        }
        List<String> oldKinds = oldCues.stream().map(b -> b.path("kind").asText()).toList();
        List<String> newKinds = new ArrayList<>();
        for (JsonNode cue : cuesNode) {
            newKinds.add(cue.path("kind").asText());
        }
        if (!newKinds.equals(oldKinds)) {
            throw new IllegalArgumentException("Keep the existing waiting cues and their order");
        }

        ObjectNode plan = original.deepCopy();
        ArrayNode beats = (ArrayNode) plan.get("beats");
        ArrayNode newBeats = Json.MAPPER.createArrayNode();
        List<JsonNode> newCueList = new ArrayList<>();
        int cueIndex = 0;
        for (JsonNode beat : beats) {
            if ("s03".equals(beat.path("shot_id").asText())) {
                JsonNode changed = cuesNode.get(cueIndex++);
                Set<String> keys = new java.util.LinkedHashSet<>();
                changed.fieldNames().forEachRemaining(keys::add);
                if (!keys.equals(Set.of("kind", "offset_seconds", "duration_seconds"))) {
                    throw new IllegalArgumentException("Only waiting cue position and length can change");
                }
                ObjectNode cue = ((ObjectNode) beat).deepCopy();
                cue.put("offset_seconds", number(changed.get("offset_seconds")));
                cue.put("duration_seconds", number(changed.get("duration_seconds")));
                newBeats.add(cue);
                newCueList.add(cue);
            } else {
                newBeats.add(beat);
            }
        }
        plan.set("beats", newBeats);

        double cursor = 0;
        for (JsonNode shotNode : plan.path("shots")) {
            ObjectNode shot = (ObjectNode) shotNode;
            String id = shot.path("id").asText();
            if ("s03".equals(id)) {
                shot.put("target_seconds", wait);
                shot.put("seconds", wait);
                shot.put("source_window_seconds", wait / 2);
                shot.put("duration_reason", reasonNode.asText());
                shot.put("action", "复用源片前 " + fmtG(wait / 2) + " 秒并反放一次，保持餐罩关闭，总长 "
                        + fmtG(wait) + " 秒。");
                shot.put("video_prompt", "仅使用现有素材作往返剪辑，不提交视频生成请求。");
            }
            shot.put("timeline_start_seconds", cursor);
            cursor += shot.path("target_seconds").asDouble();
            // 导出的计划在素材目录之外依然可用：把 source_path 解析为绝对路径。
            shot.put("source_path", resolveMedia(shot.path("source_path").asText()));
            if (shot.has("reference_images")) {
                ArrayNode refs = Json.MAPPER.createArrayNode();
                for (JsonNode ref : shot.path("reference_images")) {
                    refs.add(resolveMedia(ref.asText()));
                }
                shot.set("reference_images", refs);
            }
        }

        Map<String, Double> shotTargets = new LinkedHashMap<>();
        for (JsonNode shot : plan.path("shots")) {
            shotTargets.put(shot.path("id").asText(), shot.path("target_seconds").asDouble());
        }
        for (JsonNode cue : plan.path("beats")) {
            double offset = number(cue.get("offset_seconds"));
            JsonNode durNode = cue.get("duration_seconds");
            double duration = number(durNode == null || durNode.isNull()
                    ? CUE_DURATION.get(cue.path("kind").asText()) : durNode.asDouble());
            double maximum = "water_pour".equals(cue.path("kind").asText()) ? 5 : 2;
            double shotTarget = shotTargets.getOrDefault(cue.path("shot_id").asText(), 0.0);
            if (offset < 0 || !(duration > 0 && duration <= maximum)
                    || offset + duration > shotTarget + 1e-9) {
                throw new IllegalArgumentException("A sound cue extends outside its shot");
            }
        }

        plan.put("title", "咕铛的厨房：后期修改候选");
        plan.put("version", "learner-edit-candidate");
        plan.put("total_seconds", cursor);
        plan.put("total_frames", Math.round(cursor * 24));
        plan.put("coordination_status", "awaiting_human_confirmation");
        plan.put("api_review_approved", false);
        plan.put("video_accepted", false);
        plan.put("coordination_note", "文字方案通过范围检查，等待你确认、导出并审片。");
        // 旧的绝对时间描述与生成审批不再适用于本次修改。
        ObjectNode soundPolicy = Json.MAPPER.createObjectNode();
        soundPolicy.put("model_audio_used", false);
        soundPolicy.put("audio_listened", false);
        soundPolicy.put("timing_basis", "使用 beats 中的镜头内偏移；全片起点由新时间线计算。");
        plan.set("sound_policy", soundPolicy);
        ObjectNode revision = Json.MAPPER.createObjectNode();
        revision.put("source_sha256", Json.sha256(originalBytes));
        revision.put("reason", reasonNode.asText());
        ArrayNode changedShots = Json.MAPPER.createArrayNode();
        changedShots.add("s03");
        revision.set("changed_shots", changedShots);
        revision.put("new_media_requests", 0);
        plan.set("revision", revision);
        return plan;
    }

    /**
     * 导出提议（对应 Python 版 {@code export_proposal}）：
     * 先落盘 proposal.json；conflict 则明确拒绝；ready 则通过 {@link #buildPlan}
     * 生成 edit-plan.json 并返回待人工确认的交付信息。
     */
    public Map<String, Object> exportProposal(Object reply, ModelSession session,
                                              ObjectNode original, Map<String, Object> constraints) {
        ObjectNode patch;
        if (reply instanceof String s) {
            patch = (ObjectNode) Json.readTree(Json.compact(Json.parseObject(s)));
        } else if (reply instanceof Map<?, ?> m) {
            patch = (ObjectNode) Json.MAPPER.valueToTree(m);
        } else {
            throw new IllegalArgumentException("导出需要 ready/conflict 的修改候选 JSON");
        }
        Json.save(session.output().resolve("proposal.json"), Json.toJava(patch));
        if ("conflict".equals(patch.path("status").asText())) {
            JsonNode reason = patch.get("reason");
            if (reason == null || !reason.isTextual() || reason.asText().isBlank()) {
                throw new IllegalArgumentException("Conflict must explain the incompatible requirements");
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("status", "conflict");
            result.put("reason", reason.asText());
            result.put("plan_exported", false);
            return result;
        }
        ObjectNode plan = buildPlan(original, patch, constraints);
        Json.save(session.output().resolve("edit-plan.json"), Json.toJava(plan));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "awaiting_human_confirmation");
        result.put("plan", "edit-plan.json");
        result.put("total_seconds", plan.path("total_seconds").asDouble());
        result.put("new_media_requests", 0);
        result.put("checks", "修改范围、总长、往返帧边界与声音范围；未评价节奏和画面");
        return result;
    }
}
