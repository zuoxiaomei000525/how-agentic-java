package com.howagentic.chapter03.common;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 结果可视化（对应 Python 版 result_view.py）。
 *
 * <p>把各实验写入的测量数据渲染成独立的 experience.html 页面：
 * 实验 3-1 查看 token 切分色块与数量，实验 3-2 对照行程与实际输入，
 * 实验 3-3 核对 KV 复用容差与耗时，实验 3-4 查看缓存命中量。
 * 渲染只读取已有测量值，不修改数据；缺失的服务指标显示为"未提供"。
 */
public final class ResultView {

    private static final String CSS = """
            body{font:17px/1.7 system-ui;background:#f4f6f2;color:#18352e;margin:0}
            main{max-width:1050px;margin:40px auto;padding:0 20px}
            section{padding:22px;background:white;border:1px solid #dae2d7;border-radius:15px;margin:18px 0}
            h1{font-size:28px}h2{font-size:19px}
            .tokens span{display:inline-block;padding:4px 8px;margin:3px;background:#e8eff8;border-radius:5px;white-space:pre-wrap}
            .tokens span:nth-child(even){background:#e9f2e4}
            p,td{overflow-wrap:anywhere}.scroll{overflow:auto}
            td,th{border-bottom:1px solid #dce3db;text-align:left;padding:10px;min-width:70px}
            table{border-collapse:collapse;width:100%}
            pre{white-space:pre-wrap;background:#f7f9f6;border:1px solid #dae2d7;border-radius:8px;padding:12px;font-size:14px}
            """;

    private ResultView() {
    }

    public static String escape(Object value) {
        String s = String.valueOf(value);
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    /** 组装完整 HTML 页。 */
    public static String html(String title, String note, String body) {
        return "<!doctype html><html lang=\"zh\"><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>" + escape(title) + "</title><style>" + CSS + "</style>"
                + "<main><h1>" + escape(title) + "</h1><p>" + escape(note) + "</p>"
                + body + "</main></html>";
    }

    /** 一个区块。 */
    public static String section(String title, String content) {
        return "<section><h2>" + escape(title) + "</h2>" + content + "</section>";
    }

    /** 通用表格。 */
    public static String table(List<String> headers, List<List<String>> rows) {
        StringBuilder sb = new StringBuilder("<div class=\"scroll\"><table><thead><tr>");
        for (String h : headers) {
            sb.append("<th>").append(escape(h)).append("</th>");
        }
        sb.append("</tr></thead><tbody>");
        for (List<String> row : rows) {
            sb.append("<tr>");
            for (String c : row) {
                sb.append("<td>").append(escape(c)).append("</td>");
            }
            sb.append("</tr>");
        }
        return sb.append("</tbody></table></div>").toString();
    }

    /** 折叠区块（默认收起，点击展开明细）。 */
    public static String details(String summary, String content) {
        return "<details><summary>" + escape(summary) + "</summary>" + content + "</details>";
    }

    /** 预格式化文本块。 */
    public static String pre(String text) {
        return "<pre>" + escape(text) + "</pre>";
    }

    /** 把 HTML 写入 folder/experience.html。 */
    public static void write(Path folder, String title, String note, String body) throws Exception {
        Path dest = folder.resolve("experience.html");
        Files.writeString(dest, html(title, note, body), StandardCharsets.UTF_8);
        System.out.println("打开结果页：" + dest.toAbsolutePath());
    }
}
