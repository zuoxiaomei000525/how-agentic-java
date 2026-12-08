package com.howagentic.chapter05.common;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 词项切分工具，对应 Python 版两套 terms()：
 *
 * <ul>
 *   <li>{@link #englishTerms}：实验 5-1 / 5-3 的英文词项（小写 [a-z0-9]+，剔除停用词）；</li>
 *   <li>{@link #mixedTerms}：Feya engine.py 的中英文混合词项（英文 [a-z0-9_]+，
 *       中文按连续汉字段切二元组，单字时保留单字）。</li>
 * </ul>
 *
 * 这套词项匹配是「透明的词法检索」，不是向量嵌入或图检索，与 Python 版口径一致。
 */
public final class TextTerms {

    private TextTerms() {
    }

    /** 5-1 / 5-3 使用的英文停用词表（与 reading.py 的 STOP 一致）。 */
    public static final Set<String> STOP = new HashSet<>(Set.of(
            "a", "an", "the", "is", "are", "was", "were", "what", "when", "where", "which",
            "who", "how", "does", "do", "did", "has", "have", "had", "of", "to", "for", "in",
            "on", "at", "with", "and", "or", "be", "been", "by", "from", "it", "its", "s"));

    private static final Pattern ENGLISH = Pattern.compile("[a-z0-9]+");
    private static final Pattern ENGLISH_UNDERSCORE = Pattern.compile("[a-z0-9_]+");
    private static final Pattern CJK = Pattern.compile("[\\u4e00-\\u9fff]+");

    /** 实验 5-1 / 5-3 的 terms()：英文小写词，剔除停用词。 */
    public static Set<String> englishTerms(String text) {
        Set<String> result = new HashSet<>();
        Matcher matcher = ENGLISH.matcher(text.toLowerCase(Locale.ROOT));
        while (matcher.find()) {
            String term = matcher.group();
            if (!STOP.contains(term)) {
                result.add(term);
            }
        }
        return result;
    }

    /** Feya engine.py 的 terms()：英文 [a-z0-9_]+ 与中文二元组并集。 */
    public static Set<String> mixedTerms(String text) {
        String lowered = text.toLowerCase(Locale.ROOT);
        Set<String> result = new HashSet<>();
        Matcher en = ENGLISH_UNDERSCORE.matcher(lowered);
        while (en.find()) {
            result.add(en.group());
        }
        Matcher cjk = CJK.matcher(text);
        while (cjk.find()) {
            String phrase = cjk.group();
            int steps = Math.max(1, phrase.length() - 1);
            for (int i = 0; i < steps; i++) {
                result.add(phrase.substring(i, Math.min(i + 2, phrase.length())));
            }
        }
        return result;
    }
}
