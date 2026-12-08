package com.howagentic.chapter06.exp66;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.howagentic.chapter06.util.Json;

/**
 * 实验 6-6 自设计扩展：接点审阅（joint-point review）——把审阅意见绑定到素材版本。
 *
 * <p>来源问题（见 6-6 OPEN_DESIGN.md）：「你刚替换了揭罩那一镜，同伴打开片场后，
 * 还能分清上一次审阅对应的是哪一版素材吗？」本实现让每个相邻镜头的接点
 * （前一镜末帧 + 后一镜首帧）持有内容版本：审阅意见记录「审的是哪一版」；
 * 素材被替换后，旧版审阅自动标记为 stale，采用旧审阅的返工会被拒绝，
 * 必须针对新版本重新审阅——使后续修改有明确依据。
 *
 * <p>不调用模型，用确定性规则演示状态变化。
 */
public class JointReviewBoard {

    /** 镜头 → 素材版本号（每次替换 +1）。 */
    private final Map<String, Integer> assetVersions = new LinkedHashMap<>();
    /** 接点 id → {shot_a, shot_b, version, prev_end, next_start}。 */
    private final Map<String, Map<String, Object>> joints = new LinkedHashMap<>();
    /** 审阅 id → {joint, version, issues, status}。 */
    private final Map<String, Map<String, Object>> reviews = new LinkedHashMap<>();

    public JointReviewBoard(List<String> shotIds) {
        for (String id : shotIds) {
            assetVersions.put(id, 1);
        }
    }

    /** 注册一个接点：相邻镜头 + 前一镜末帧描述与后一镜首帧描述。 */
    public void registerJoint(String jointId, String shotA, String shotB,
                              String prevEnd, String nextStart) {
        Map<String, Object> joint = new LinkedHashMap<>();
        joint.put("shot_a", shotA);
        joint.put("shot_b", shotB);
        joint.put("prev_end", prevEnd);
        joint.put("next_start", nextStart);
        joint.put("version", jointVersion(shotA, shotB, prevEnd, nextStart));
        joints.put(jointId, joint);
    }

    private String jointVersion(String shotA, String shotB, String prevEnd, String nextStart) {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("shot_a", shotA);
        content.put("shot_b", shotB);
        content.put("asset_version_a", assetVersions.getOrDefault(shotA, 0));
        content.put("asset_version_b", assetVersions.getOrDefault(shotB, 0));
        content.put("prev_end", prevEnd);
        content.put("next_start", nextStart);
        return Json.sha256Sorted(content);
    }

    /** 替换某镜头的素材：版本号 +1，涉及它的接点版本随之更新。 */
    public Map<String, Object> replaceMaterial(String shotId) {
        int old = assetVersions.getOrDefault(shotId, 1);
        assetVersions.put(shotId, old + 1);
        List<String> touched = new ArrayList<>();
        for (Map.Entry<String, Map<String, Object>> entry : joints.entrySet()) {
            Map<String, Object> joint = entry.getValue();
            if (shotId.equals(joint.get("shot_a")) || shotId.equals(joint.get("shot_b"))) {
                String shotA = (String) joint.get("shot_a");
                String shotB = (String) joint.get("shot_b");
                joint.put("version", jointVersion(shotA, shotB,
                        (String) joint.get("prev_end"), (String) joint.get("next_start")));
                touched.add(entry.getKey());
            }
        }
        // 旧审阅自动标记为 stale。
        List<String> staleReviews = new ArrayList<>();
        for (Map.Entry<String, Map<String, Object>> entry : reviews.entrySet()) {
            Map<String, Object> review = entry.getValue();
            Map<String, Object> joint = joints.get(review.get("joint"));
            if (joint != null && !joint.get("version").equals(review.get("version"))) {
                review.put("status", "stale");
                staleReviews.add(entry.getKey());
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("shot", shotId);
        result.put("asset_version", assetVersions.get(shotId));
        result.put("touched_joints", touched);
        result.put("stale_reviews", staleReviews);
        return result;
    }

    /** 提交接点审阅：绑定当前接点版本。 */
    public String review(String jointId, String problem, String suggestion) {
        Map<String, Object> joint = joints.get(jointId);
        if (joint == null) {
            throw new IllegalArgumentException("unknown_joint:" + jointId);
        }
        String reviewId = "r" + (reviews.size() + 1);
        Map<String, Object> review = new LinkedHashMap<>();
        review.put("joint", jointId);
        review.put("version", joint.get("version"));
        review.put("problem", problem);
        review.put("suggestion", suggestion);
        review.put("status", "open");
        reviews.put(reviewId, review);
        return reviewId;
    }

    /** 按审阅返工：审阅版本必须等于接点当前版本，否则过时拒绝。 */
    public Map<String, Object> applyFix(String reviewId, String replacement) {
        Map<String, Object> review = reviews.get(reviewId);
        if (review == null) {
            throw new IllegalArgumentException("unknown_review:" + reviewId);
        }
        Map<String, Object> joint = joints.get(review.get("joint"));
        if (!joint.get("version").equals(review.get("version"))) {
            throw new IllegalArgumentException("stale_review: 素材版本已变，请针对新版重新审阅");
        }
        joint.put("next_start", replacement);
        review.put("status", "applied");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("review", reviewId);
        result.put("joint", review.get("joint"));
        result.put("applied_to_version", review.get("version"));
        result.put("next_start_after", replacement);
        return result;
    }

    /** 演示完整交互：注册接点 → 审阅 → 替换素材 → 旧审阅过时 → 新审阅 + 返工。 */
    public Map<String, Object> demo() {
        registerJoint("s02→s03", "s02", "s03", "蒸汽遮挡，切出", "餐罩关闭正面中景");
        registerJoint("s03→s04", "s03", "s04", "关闭姿态，握侧环", "关闭餐罩接续抬罩");

        String reviewId = review("s03→s04", "揭罩动作过快，餐罩接触不连续", "前 0.5 秒保持关闭再抬罩");
        Map<String, Object> applied = applyFix(reviewId, "关闭餐罩，前 0.5 秒保持后缓慢抬罩");

        Map<String, Object> replace = replaceMaterial("s04");
        boolean staleRejected = false;
        try {
            applyFix(reviewId, "旧返工不应生效");
        } catch (IllegalArgumentException e) {
            staleRejected = "stale_review".equals(e.getMessage().split(":")[0]);
        }
        if (!staleRejected) {
            throw new IllegalStateException("替换素材后旧审阅应被拒绝");
        }

        String reviewId2 = review("s03→s04", "新版揭罩动作仍偏快", "再放慢抬罩，保持罩底不碰杯");
        Map<String, Object> applied2 = applyFix(reviewId2, "缓慢抬罩，罩底与杯口留间隙");

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("joints", joints);
        result.put("first_review_applied", applied);
        result.put("replace_material", replace);
        result.put("stale_review_rejected", staleRejected);
        result.put("re_review_applied", applied2);
        result.put("reviews", reviews);
        return result;
    }
}
