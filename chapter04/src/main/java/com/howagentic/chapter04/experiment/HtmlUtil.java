package com.howagentic.chapter04.experiment;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 极简 HTML 工具：转义与「Markdown 子集 → HTML」渲染。
 *
 * <p>Python 版用 markdown_it 渲染回答为 HTML（experience.py 的 page 函数）。
 * Java 版不引入外部依赖，只实现常用的子集：标题（#/##/###）、加粗、行内代码、
 * 链接、无序/有序列表、引用块与段落。用于生成可本地浏览的 experience.html。
 */
public final class HtmlUtil {

    private HtmlUtil() {
    }

    /** HTML 转义（对应 Python html.escape）。 */
    public static String escape(Object value) {
        String text = String.valueOf(value);
        StringBuilder out = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    /** Markdown 子集渲染为 HTML（先转义再套用行内格式）。 */
    public static String renderMarkdown(String markdown) {
        if (markdown == null || markdown.isBlank()) {
            return "";
        }
        StringBuilder html = new StringBuilder();
        boolean inList = false;
        boolean inQuote = false;
        for (String rawLine : markdown.split("\n", -1)) {
            String line = rawLine.strip();
            if (line.isEmpty()) {
                if (inList) {
                    html.append("</ul>");
                    inList = false;
                }
                if (inQuote) {
                    html.append("</blockquote>");
                    inQuote = false;
                }
                continue;
            }
            String escaped = escape(line);
            Matcher heading = Pattern.compile("^(#{1,3})\\s+(.*)$").matcher(escaped);
            if (heading.matches()) {
                if (inList) {
                    html.append("</ul>");
                    inList = false;
                }
                if (inQuote) {
                    html.append("</blockquote>");
                    inQuote = false;
                }
                int level = heading.group(1).length();
                html.append("<h").append(level).append(">")
                        .append(inline(heading.group(2)))
                        .append("</h").append(level).append(">");
                continue;
            }
            Matcher listItem = Pattern.compile("^[-*]\\s+(.*)$").matcher(escaped);
            if (listItem.matches()) {
                if (inQuote) {
                    html.append("</blockquote>");
                    inQuote = false;
                }
                if (!inList) {
                    html.append("<ul>");
                    inList = true;
                }
                html.append("<li>").append(inline(listItem.group(1))).append("</li>");
                continue;
            }
            Matcher ordered = Pattern.compile("^\\d+\\.\\s+(.*)$").matcher(escaped);
            if (ordered.matches()) {
                if (inQuote) {
                    html.append("</blockquote>");
                    inQuote = false;
                }
                if (!inList) {
                    html.append("<ol>");
                    inList = true;
                }
                html.append("<li>").append(inline(ordered.group(1))).append("</li>");
                continue;
            }
            Matcher quote = Pattern.compile("^&gt;\\s?(.*)$").matcher(escaped);
            if (quote.matches()) {
                if (inList) {
                    html.append("</ul>");
                    inList = false;
                }
                if (!inQuote) {
                    html.append("<blockquote>");
                    inQuote = true;
                }
                html.append(inline(quote.group(1))).append("<br/>");
                continue;
            }
            if (inList) {
                html.append("</ul>");
                inList = false;
            }
            if (inQuote) {
                html.append("</blockquote>");
                inQuote = false;
            }
            html.append("<p>").append(inline(escaped)).append("</p>");
        }
        if (inList) {
            html.append("</ul>");
        }
        if (inQuote) {
            html.append("</blockquote>");
        }
        return html.toString();
    }

    /** 行内格式：加粗、行内代码、链接。 */
    private static String inline(String escaped) {
        String text = escaped;
        // 行内代码 `...`
        text = text.replaceAll("`([^`]+)`", "<code>$1</code>");
        // 链接 [label](url)
        Matcher link = Pattern.compile("\\[([^\\]]+)\\]\\(([^)\\s]+)\\)").matcher(text);
        StringBuilder out = new StringBuilder();
        while (link.find()) {
            link.appendReplacement(out,
                    "<a href=\"" + Matcher.quoteReplacement(link.group(2)) + "\">"
                            + Matcher.quoteReplacement(link.group(1)) + "</a>");
        }
        link.appendTail(out);
        text = out.toString();
        // 加粗 **text**
        text = text.replaceAll("\\*\\*([^*]+)\\*\\*", "<strong>$1</strong>");
        return text;
    }
}
