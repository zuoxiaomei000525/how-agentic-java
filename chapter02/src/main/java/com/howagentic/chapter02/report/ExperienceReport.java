package com.howagentic.chapter02.report;

import java.nio.file.Path;
import java.util.List;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 实验报告生成：把实际回答与文件内容并排呈现，原始交互可展开查看。
 *
 * <p>对应 Python 版 travel_assistant/experience_report.py 的 {@code write_report}。
 * 输出 experience.html（样式与 Python 版保持一致），面板包含标题、正文、备注
 * 与可展开的 details（JSON）。
 */
public final class ExperienceReport {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 一个对照面板。 */
    public record Panel(String title, String text, String note, Object details) {
    }

    private ExperienceReport() {
    }

    /** 生成 experience.html。 */
    public static void writeReport(Path output, String title, List<Panel> panels) {
        StringBuilder cards = new StringBuilder();
        for (Panel panel : panels) {
            String details = esc(json(panel.details()));
            cards.append("<section><h2>").append(esc(panel.title())).append("</h2><p>")
                    .append(esc(panel.note() == null ? "" : panel.note()))
                    .append("</p><div class=\"document\">")
                    .append("<pre class=\"doc-text\">").append(esc(panel.text() == null ? "" : panel.text()))
                    .append("</pre></div><details><summary>查看实际输入与依据</summary><pre>")
                    .append(details).append("</pre></details></section>");
        }
        String page = """
                <!doctype html><html lang="zh"><meta charset="utf-8">
                <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'">
                <meta name="viewport" content="width=device-width,initial-scale=1">
                <title>%s</title><style>
                body{margin:0;background:#f5f6f1;color:#18352e;font:17px/1.75 system-ui}
                main{max-width:1160px;margin:48px auto;padding:0 24px}
                .grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%%,440px),1fr));gap:24px}
                section{background:white;border:1px solid #d5dfd5;border-radius:18px;padding:26px;min-width:0}
                h1{font-size:30px}h2{font-size:22px}
                pre{font:inherit;white-space:pre-wrap;overflow-wrap:anywhere;max-height:580px;overflow:auto}
                details pre{font-size:13px}
                .doc-text{max-height:580px;overflow:auto;font-size:16px}
                summary{cursor:pointer;color:#39765f}p{color:#61756e}
                </style></head><body><main><h1>%s</h1>
                <p>下面呈现本次实际运行的结果。展开各项可查看交互和依据。</p>
                <div class="grid">%s</div></main></body></html>
                """.formatted(esc(title), esc(title), cards);
        try {
            java.nio.file.Files.writeString(output.resolve("experience.html"), page);
        } catch (Exception e) {
            throw new IllegalStateException("experience.html 写入失败", e);
        }
    }

    /** 只记录异常类型，不输出可能带凭据的第三方异常原文（对应 error_kind）。 */
    public static String errorKind(Throwable throwable) {
        if (throwable == null) {
            return "";
        }
        String kind = throwable.getClass().getSimpleName();
        Throwable cause = throwable.getCause();
        return cause != null && cause != throwable
                ? kind + " → " + errorKind(cause)
                : kind;
    }

    private static String json(Object value) {
        try {
            return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(value);
        } catch (Exception e) {
            return "{}";
        }
    }

    private static String esc(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }
}
