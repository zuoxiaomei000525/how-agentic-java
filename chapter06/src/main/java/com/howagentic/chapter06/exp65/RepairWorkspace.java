package com.howagentic.chapter06.exp65;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.howagentic.chapter06.util.Json;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * 成员工作区（对应 Python 版 {@code lab.py} 的 {@code Workspace}）。
 *
 * <p>每个修复成员在自己的隔离副本上工作：只能修改分派给它的文件（{@code allowed}），
 * 修改前必须读取过精确版本（{@code base_sha}），测试通过后才能提交；可选地注入
 * 「并发维护者外部编辑」制造版本冲突，观察成员如何重新读取并 rebase。
 * 四个方法都以 {@code @Tool} 暴露给模型：read_file / patch_file / run_tests / submit。
 */
public class RepairWorkspace {

    private final String name;
    private final Path folder;
    private final Path out;
    private final Set<String> allowed;
    private final Trace trace;
    private final Evaluator evaluator;
    private final String requiredGroup;
    private final Map<String, String> base = new LinkedHashMap<>();
    private final Set<String> readHashes = new HashSet<>();
    private final Map<String, Map<String, Object>> receipts = new LinkedHashMap<>();
    private final boolean injectStale;
    private boolean injected = false;
    private Map<String, Object> submitted = null;

    public RepairWorkspace(Path root, String name, List<String> allowed, Trace trace,
                           Evaluator evaluator, boolean injectStale, String requiredGroup) {
        this.name = name;
        this.trace = trace;
        this.evaluator = evaluator;
        this.requiredGroup = requiredGroup;
        this.injectStale = injectStale;
        this.allowed = new LinkedHashSet<>(allowed);
        this.folder = root.resolve("work").resolve(name);
        this.out = root.resolve("members").resolve(name);
        try {
            Files.createDirectories(folder);
            Files.createDirectories(out);
            // 把约定文档与三份候选文件复制进工作副本（对应 Python 版 fixtures 拷贝）。
            Files.writeString(folder.resolve("CONTRACT.md"), Json.readResource(Evaluator.CONTRACT_RESOURCE),
                    StandardCharsets.UTF_8);
            for (String file : Evaluator.FILES) {
                Files.writeString(folder.resolve(file),
                        Json.readResource("data/exp65/fixtures/" + file), StandardCharsets.UTF_8);
                base.put(file, Evaluator.digest(folder.resolve(file)));
            }
        } catch (java.io.IOException e) {
            throw new IllegalStateException("工作副本初始化失败：" + e.getMessage(), e);
        }
    }

    public String name() {
        return name;
    }

    /** 该成员允许写入的文件名（供提示词使用）。 */
    public Set<String> allowedNames() {
        return new LinkedHashSet<>(allowed);
    }

    public Path folder() {
        return folder;
    }

    public Trace trace() {
        return trace;
    }

    public boolean isSubmitted() {
        return submitted != null;
    }

    public Map<String, Object> submittedInfo() {
        return submitted;
    }

    /** 当前文件哈希（对应 Python 版 hashes）。 */
    public Map<String, String> hashes() {
        Map<String, String> hashes = new LinkedHashMap<>();
        for (String file : Evaluator.FILES) {
            hashes.put(file, Evaluator.digest(folder.resolve(file)));
        }
        return hashes;
    }

    @Tool(description = "读取允许的文件并返回内容哈希。")
    public Map<String, Object> read_file(@ToolParam(description = "文件路径：CONTRACT.md 或三个候选文件之一") String path) {
        if (path == null) {
            throw new IllegalArgumentException("path_not_allowed");
        }
        Path target;
        if ("CONTRACT.md".equals(path)) {
            target = folder.resolve(path);
        } else if (Evaluator.FILES.contains(path)) {
            target = folder.resolve(path);
        } else {
            throw new IllegalArgumentException("path_not_allowed");
        }
        try {
            String content = Files.readString(target, StandardCharsets.UTF_8);
            String sha = Json.sha256(content.getBytes(StandardCharsets.UTF_8));
            readHashes.add(path + "|" + sha);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("path", path);
            result.put("sha256", sha);
            result.put("content", content);
            return result;
        } catch (java.io.IOException e) {
            throw new IllegalArgumentException("文件无法读取：" + e.getMessage());
        }
    }

    @Tool(description = "基于读到的哈希精确替换一段文本；版本不一致时拒绝。")
    public Map<String, Object> patch_file(
            @ToolParam(description = "文件路径（仅限自己负责的模块）") String path,
            @ToolParam(description = "读取该文件时返回的 sha256") String baseSha,
            @ToolParam(description = "文件中原样出现的一段文本，必须恰好出现一次") String old,
            @ToolParam(description = "替换后的文本，长度不超过 16000 字符") String replacement) {
        if (path == null || !allowed.contains(path)) {
            throw new IllegalArgumentException("write_not_owned_by_member");
        }
        Path target = folder.resolve(path);
        if (!readHashes.contains(path + "|" + baseSha)) {
            throw new IllegalArgumentException("read_the_exact_version_before_editing");
        }
        try {
            // 受控的外部编辑会使第一次尝试的补丁失效（仅 solo + inject-stale 时生效）。
            if (injectStale && !injected) {
                Files.writeString(target,
                        Files.readString(target, StandardCharsets.UTF_8)
                                + "\n// Concurrent maintainer note: retain exact cents.\n",
                        StandardCharsets.UTF_8);
                injected = true;
                trace.add("external_edit", Map.of("actor", name, "path", path,
                        "new_sha", Evaluator.digest(target)));
            }
            if (!Evaluator.digest(target).equals(baseSha)) {
                trace.add("stale_patch_rejected", Map.of("actor", name, "path", path));
                throw new IllegalArgumentException("version_conflict: re-read the file and rebase the patch");
            }
            String source = Files.readString(target, StandardCharsets.UTF_8);
            if (old == null || old.isEmpty() || countOccurrences(source, old) != 1) {
                throw new IllegalArgumentException("old_text_must_match_exactly_once");
            }
            if (replacement == null || replacement.length() > 16000) {
                throw new IllegalArgumentException("patch_too_large");
            }
            String changed = source.replace(old, replacement);
            if (changed.length() > 24000) {
                throw new IllegalArgumentException("file_too_large");
            }
            Evaluator.validate(changed);
            Files.writeString(target, changed, StandardCharsets.UTF_8);
            trace.add("patch_applied", Map.of("actor", name, "path", path,
                    "before", baseSha, "after", Evaluator.digest(target)));
            return Map.of("updated", path, "sha256", Evaluator.digest(target));
        } catch (java.io.IOException e) {
            throw new IllegalArgumentException("文件写入失败：" + e.getMessage());
        }
    }

    @Tool(description = "运行公开测试，返回可引用的验收凭据。")
    public Map<String, Object> run_tests(
            @ToolParam(description = "测试组：normalizer / ledger / report / integration / all") String group) {
        if (!Evaluator.GROUPS.contains(group) && !"all".equals(group)) {
            throw new IllegalArgumentException("unknown_test_group");
        }
        Map<String, Object> receipt = evaluator.evaluate(folder, group, false);
        String receiptId = name + "-" + (receipts.size() + 1);
        receipts.put(receiptId, receipt);
        Json.save(out.resolve(receiptId + ".json"), receipt);
        trace.add("tested", Map.of("actor", name, "receipt", receiptId,
                "passed", receipt.get("passed"), "group", group));
        Map<String, Object> result = new LinkedHashMap<>(receipt);
        result.put("receipt", receiptId);
        return result;
    }

    @Tool(description = "提交当前版本的通过凭据与交接摘要。")
    public Map<String, Object> submit(
            @ToolParam(description = "通过测试返回的 receipt 编号") String receipt,
            @ToolParam(description = "交接摘要文本") String summary) {
        Map<String, Object> r = receipts.get(receipt);
        if (r == null || !Boolean.TRUE.equals(r.get("passed"))) {
            throw new IllegalArgumentException("passing_test_receipt_required");
        }
        if (!Set.of(requiredGroup, "all").contains(String.valueOf(r.get("group")))) {
            throw new IllegalArgumentException("wrong_test_scope");
        }
        if (r.get("hashes") == null || !r.get("hashes").equals(hashes())) {
            throw new IllegalArgumentException("stale_test_receipt: rerun tests after editing");
        }
        if (!String.valueOf(r.get("contract_sha")).equals(Evaluator.contractSha())
                || !String.valueOf(r.get("evaluator_sha")).equals(Evaluator.EVALUATOR_SHA)) {
            throw new IllegalArgumentException("test_basis_changed");
        }
        Map<String, Object> submittedValue = new LinkedHashMap<>();
        submittedValue.put("receipt", receipt);
        submittedValue.put("summary", summary);
        submittedValue.put("hashes", hashes());
        submitted = submittedValue;
        return Map.of("accepted", true);
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int idx = 0;
        while ((idx = text.indexOf(needle, idx)) >= 0) {
            count++;
            idx += needle.length();
        }
        return count;
    }

    /**
     * 分支合并（对应 Python 版 merge）：写任何文件之前先核对全部前置条件——
     * 目标工作区的文件必须仍是源分支的基础版本，否则拒绝合并。
     */
    public static void merge(RepairWorkspace source, RepairWorkspace target, List<String> filenames) {
        for (String name : filenames) {
            if (!Evaluator.digest(target.folder.resolve(name)).equals(source.base.get(name))) {
                throw new IllegalArgumentException("merge_conflict:" + name);
            }
        }
        for (String name : filenames) {
            try {
                Files.copy(source.folder.resolve(name), target.folder.resolve(name),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (java.io.IOException e) {
                throw new IllegalStateException("合并拷贝失败：" + name + "：" + e.getMessage(), e);
            }
            target.trace.add("merged", Map.of("source", source.name, "target", target.name,
                    "path", name, "sha", Evaluator.digest(target.folder.resolve(name))));
        }
    }

    /** 未使用保留：读取过的哈希集合（供诊断）。 */
    public Set<String> readHashes() {
        return new HashSet<>(readHashes);
    }

    /** 已提交内容（供 runner 记录）。 */
    public List<String> submittedReceipts() {
        return new ArrayList<>(receipts.keySet());
    }
}
