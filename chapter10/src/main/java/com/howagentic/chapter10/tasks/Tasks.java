package com.howagentic.chapter10.tasks;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import com.howagentic.chapter10.infra.Csv;
import com.howagentic.chapter10.infra.Materials;
import com.howagentic.chapter10.infra.SandboxRuntime;

/**
 * 任务素材准备、交付检查与成果打包（对应 Python 版 {@code workbench/tasks.py}）。
 * 「检查运行在宿主侧（或沙盒内受信脚本）」，模型可能修改的测试文件不被采信。
 */
public final class Tasks {

    private Tasks() {
    }

    /** 任务开始前把素材写入沙盒：brief.txt + 附件 + （修复任务）初始代码与测试。 */
    @SuppressWarnings("unchecked")
    public static void prepare(SandboxRuntime runtime, Map<String, Object> task) {
        String ident = (String) task.get("id");
        runtime.file(ident, "write", "input/brief.txt", (String) task.get("prompt"));
        List<Map<String, Object>> attachments = (List<Map<String, Object>>) task.getOrDefault("attachments", List.of());
        for (Map<String, Object> item : attachments) {
            runtime.upload(ident, item);
        }
        if ("code_repair".equals(task.get("kind"))) {
            // 恢复时绝不覆盖可能已修复的输出。
            runtime.file(ident, "write", "input/booking_before.py", TaskKinds.BROKEN_CODE);
            runtime.file(ident, "write", "input/test_booking.py", TaskKinds.REPAIR_TESTS);
        }
    }

    /** 独立交付检查（Python check_delivery）。 */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> checkDelivery(SandboxRuntime runtime, Map<String, Object> task) {
        String ident = (String) task.get("id");
        String kind = (String) task.getOrDefault("kind", "webpage");
        if ("settlement".equals(kind)) {
            SandboxRuntime.ExportResult exported = runtime.export(ident);
            Map<String, Object> check = Settlement.checkArchive(task, exported.data());
            // 用宿主保存的原始材料重新运行交付脚本，证明可复算而非一次性静态答案。
            if (Boolean.TRUE.equals(check.get("passed"))) {
                boolean reproduces = false;
                try {
                    String original = Settlement.originalOrdersCsv(task);
                    runtime.file(ident, "write", "input/recheck-orders.csv", original);
                    Map<String, Object> result = runtime.shell(ident,
                            "python3 output/summarize.py input/recheck-orders.csv output/recheck.csv");
                    Map<String, Object> read = (Map<String, Object>) runtime.file(ident, "read", "output/recheck.csv", null);
                    String rerun = (String) read.get("content");
                    List<Map<String, String>> rows = Csv.read(rerun, true);
                    Map<String, List<Object>> actual = new LinkedHashMap<>();
                    for (Map<String, String> row : rows) {
                        List<Object> value = new ArrayList<>();
                        value.add(Integer.parseInt(row.get("paid_orders").trim()));
                        value.add(new java.math.BigDecimal(row.get("revenue").trim()).setScale(2).toPlainString());
                        actual.put(row.get("screening"), value);
                    }
                    reproduces = ((Number) result.get("exit_code")).intValue() == 0
                            && actual.equals(check.get("expected"))
                            && rows.size() == actual.size();
                } catch (Exception e) {
                    reproduces = false;
                }
                check.put("script_reproduces", reproduces);
                check.put("passed", Boolean.TRUE.equals(check.get("passed")) && reproduces);
            }
            return check;
        }
        if ("general".equals(kind)) {
            SandboxRuntime.ExportResult exported = runtime.export(ident);
            long bytes = exported.files().stream().mapToLong(f -> ((Number) f.get("size")).longValue()).sum();
            boolean passed = exported.files().stream()
                    .anyMatch(f -> ((Number) f.get("size")).longValue() > 0);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("passed", passed);
            result.put("scope", "files_only");
            result.put("files", exported.files().size());
            result.put("bytes", bytes);
            result.put("details", "仅检查 output/ 中有可导出的非空文件；内容、计算与业务要求需要逐项核对。");
            return result;
        }
        if ("webpage".equals(kind)) {
            return runtime.check(ident);
        }
        // code_repair：运行宿主提供的七项公开测试（受信脚本，与模型输出隔离）。
        return runRepairTests(runtime, ident);
    }

    /** 在沙盒内运行受信的预约程序测试（Python 版以 base64 内嵌避免引号问题）。 */
    private static Map<String, Object> runRepairTests(SandboxRuntime runtime, String ident) {
        String workspace = runtime.workspace(ident).toString();
        String testsB64 = Base64.getEncoder().encodeToString(
                TaskKinds.REPAIR_TESTS.getBytes(StandardCharsets.UTF_8));
        String source = "import sys, io, unittest, json, base64\n"
                + "sys.path.insert(0, " + pyString(workspace + "/output") + ")\n"
                + "TESTS = base64.b64decode(" + pyString(testsB64) + ").decode('utf8')\n"
                + "ns = {'__name__': 'acceptance'}\n"
                + "exec(TESTS, ns)\n"
                + "suite = unittest.defaultTestLoader.loadTestsFromTestCase(ns['BookingTests'])\n"
                + "stream = io.StringIO()\n"
                + "result = unittest.TextTestRunner(stream=stream, verbosity=2).run(suite)\n"
                + "from pathlib import Path\n"
                + "readme = Path(" + pyString(workspace + "/output/README.md") + ").is_file()\n"
                + "print(json.dumps({'passed': result.wasSuccessful() and readme,"
                + " 'tests': result.testsRun, 'failures': len(result.failures),"
                + " 'errors': len(result.errors), 'readme_present': readme,"
                + " 'details': stream.getvalue(), 'scope':'seven public functional checks'}))\n";
        String encoded = Base64.getEncoder().encodeToString(source.getBytes(StandardCharsets.UTF_8));
        Map<String, Object> result = runtime.shell(ident,
                "python3 -B -I -c \"import base64; exec(base64.b64decode('" + encoded + "'))\"");
        try {
            Object stdout = result.get("stdout");
            String output = stdout == null ? "" : stdout.toString();
            int start = output.indexOf('{');
            int end = output.lastIndexOf('}');
            if (start < 0 || end <= start) {
                throw new IllegalArgumentException("未取得完整测试结果");
            }
            Map<String, Object> check = com.howagentic.chapter10.infra.Json.parseMap(output.substring(start, end + 1));
            if (((Number) result.get("exit_code")).intValue() != 0) {
                check.put("passed", false);
            }
            return check;
        } catch (Exception e) {
            Map<String, Object> check = new LinkedHashMap<>();
            check.put("passed", false);
            check.put("error", "未取得完整测试结果（沙盒需要可用的 python3；请先确认环境）");
            check.put("details", result);
            return check;
        }
    }

    /** 生成 Python 单引号字符串字面量（转义反斜杠与引号）。 */
    private static String pyString(String value) {
        return "'" + value.replace("\\", "\\\\").replace("'", "\\'") + "'";
    }

    /** 成果打包：为修复任务附带宿主提供的便携检查脚本（不改写模型输出）。 */
    public static SandboxRuntime.ExportResult packageDelivery(Map<String, Object> task,
                                                              byte[] data, List<Map<String, Object>> files) {
        if (!"code_repair".equals(task.get("kind"))) {
            return new SandboxRuntime.ExportResult(data, files);
        }
        String checks = "import sys\nfrom pathlib import Path\n"
                + "sys.path.insert(0, str(Path(__file__).resolve().parents[1]))\n"
                + TaskKinds.REPAIR_TESTS;
        String guide = """
                # 在自己的电脑上检查交付物

                本目录由工作台随包提供，包含任务的七项公开检查；根目录的程序和 README 来自智能体。

                安装 Python 3.11 或更新版本，解压整个 ZIP，在解压后的根目录运行：

                ```bash
                python _workbench/test_booking.py
                ```

                不需要 Docker、模型 API 或第三方依赖。修改 booking.py 后再次运行，观察哪项检查发生变化。
                七项检查仅覆盖本例公开要求，不保证任意输入正确。模型 README 中的 /workspace 路径指原沙盒；下载后的检查入口以上面的相对路径为准。
                """;
        Map<String, byte[]> supplements = new LinkedHashMap<>();
        supplements.put("_workbench/test_booking.py", checks.getBytes(StandardCharsets.UTF_8));
        supplements.put("_workbench/README.md", guide.getBytes(StandardCharsets.UTF_8));
        List<Map<String, Object>> newFiles = new ArrayList<>();
        for (Map<String, Object> f : files) {
            if (!supplements.containsKey(f.get("path"))) {
                newFiles.add(f);
            }
        }
        ByteArrayOutputStream target = new ByteArrayOutputStream();
        try (ZipInputStream source = new ZipInputStream(new ByteArrayInputStream(data));
             ZipOutputStream archive = new ZipOutputStream(target)) {
            ZipEntry entry;
            while ((entry = source.getNextEntry()) != null) {
                if (!supplements.containsKey(entry.getName())) {
                    archive.putNextEntry(new ZipEntry(entry.getName()));
                    archive.write(source.readAllBytes());
                    archive.closeEntry();
                }
            }
            for (Map.Entry<String, byte[]> s : supplements.entrySet()) {
                archive.putNextEntry(new ZipEntry(s.getKey()));
                archive.write(s.getValue());
                archive.closeEntry();
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("path", s.getKey());
                item.put("size", s.getValue().length);
                item.put("sha256", Materials.sha256Hex(s.getValue()));
                newFiles.add(item);
            }
        } catch (java.io.IOException e) {
            throw new IllegalStateException("打包失败：" + e.getMessage(), e);
        }
        return new SandboxRuntime.ExportResult(target.toByteArray(), newFiles);
    }
}
