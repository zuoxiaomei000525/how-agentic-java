package com.howagentic.chapter03.common;

import java.util.ArrayList;
import java.util.List;

/**
 * 简易参考分词器（示意实现，不引入真实分词器依赖）。
 *
 * <p>对应 Python 版三处"分词"需求：
 * <ul>
 *   <li>实验 3-1 使用的真实分词器（Qwen3 / SmolLM2，从 HuggingFace 下载）；</li>
 *   <li>travel_assistant/context.py 中 tiktoken cl100k_base 的参考计数口径；</li>
 *   <li>实验 3-3 中把文本编码成 token id 序列的步骤。</li>
 * </ul>
 *
 * <p>本模块用确定性的启发式规则模拟「同一段文字被切成多少个 token」这一机制：
 * <ul>
 *   <li>汉字（Han 文字）：每字 1 个 token；</li>
 *   <li>ASCII 单词：按 profile 的块大小切子词（不同分词器块大小不同，体现切分差异）；</li>
 *   <li>空白：不单独成 token，而是并入下一个 token 的开头（与真实分词器一致）；</li>
 *   <li>{@code <|...|>} 形式的特殊 token（如 {@code <|im_start|>}）：整体 1 个 token；</li>
 *   <li>其他字符（标点、emoji 等）：每字符 1 个 token。</li>
 * </ul>
 *
 * <p>token id 由片段内容确定性散列得到，仅用于示意，不等同于真实词表。
 * 计数只能用于理解机制，不能等同于远端模型服务商的实际计费账单。
 */
public final class SimpleTokenizer {

    /** 模拟的"分词器档案"，对应实验 3-1 的 tokenizers.json 中的 profile。 */
    public enum Profile {
        /** 对应 Qwen3 分词器：英文单词按约 3 字符切子词。 */
        QWEN3_SIM(3, "qwen3-sim"),
        /** 对应 SmolLM2 分词器：英文单词整体保留（近似空格分词）。 */
        SMOLLM2_SIM(Integer.MAX_VALUE, "smollm2-sim"),
        /** 对应 tiktoken cl100k_base 参考口径（上下文预算估算用）。 */
        CL100K_SIM(4, "cl100k-sim");

        private final int asciiChunk;
        private final String id;

        Profile(int asciiChunk, String id) {
            this.asciiChunk = asciiChunk;
            this.id = id;
        }

        public String id() {
            return id;
        }
    }

    /** 模拟词表大小（id 取值区间）。 */
    public static final int VOCAB = 50000;

    /** 单个 token 的切分结果：id、片段与在原文本中的字符区间。 */
    public record Token(int id, String piece, int charStart, int charEnd) {
    }

    private final Profile profile;

    public SimpleTokenizer(Profile profile) {
        this.profile = profile;
    }

    /** 统计 token 数量（正文，不含特殊 token）。 */
    public int count(String text) {
        return tokenize(text).size();
    }

    /** 统计"聊天模板展开后"的 token 数量：在正文前附加角色与轮次边界标记。 */
    public int countRendered(String text) {
        String rendered = "<|im_start|>user\n" + text + "\n<|im_end|>\n<|im_start|>assistant\n<|im_end|>";
        return count(rendered);
    }

    /** 聊天模板展开后的完整文本（对应 Python 版 apply_chat_template 的渲染结果）。 */
    public String renderChatTemplate(String text) {
        return "<|im_start|>user\n" + text + "\n<|im_end|>\n<|im_start|>assistant\n<|im_end|>";
    }

    /** 逐 token 切分，返回带原文字符区间的片段列表。 */
    public List<Token> tokenize(String text) {
        List<Token> result = new ArrayList<>();
        int[] cps = text.codePoints().toArray();
        int charPos = 0;   // 当前 UTF-16 字符位置（等价于 String 下标）
        String pendingWs = null; // 待并入下一个 token 的空白前缀
        int wsStart = 0;
        int i = 0;
        while (i < cps.length) {
            int cp = cps[i];
            if (Character.isWhitespace(cp)) {
                if (pendingWs == null) {
                    pendingWs = "";
                    wsStart = charPos;
                }
                pendingWs += new String(Character.toChars(cp));
                charPos += Character.charCount(cp);
                i++;
                continue;
            }
            String prefix = pendingWs == null ? "" : pendingWs;
            int start = pendingWs == null ? charPos : wsStart;
            pendingWs = null;
            if (cp == '<') {
                // 特殊 token <|...|>：整体作为 1 个 token
                int j = i;
                StringBuilder special = new StringBuilder("<");
                while (j + 1 < cps.length && cps[j + 1] != '>') {
                    special.appendCodePoint(cps[j + 1]);
                    j++;
                }
                if (j + 1 < cps.length && special.toString().startsWith("<|")) {
                    special.append('>');
                    j++;
                    int width = 0;
                    for (int k = i; k < j; k++) {
                        width += Character.charCount(cps[k]);
                    }
                    String piece = prefix + special;
                    result.add(new Token(idOf(piece), piece, start, charPos + width));
                    charPos += width;
                    i = j;
                    continue;
                }
            }
            if (isHan(cp)) {
                String piece = prefix + new String(Character.toChars(cp));
                int end = charPos + Character.charCount(cp);
                result.add(new Token(idOf(piece), piece, start, end));
                charPos = end;
                i++;
                continue;
            }
            if (isAsciiWordChar(cp)) {
                int wordStartChar = charPos;
                StringBuilder word = new StringBuilder();
                while (i < cps.length && isAsciiWordChar(cps[i])) {
                    word.appendCodePoint(cps[i]);
                    charPos += Character.charCount(cps[i]);
                    i++;
                }
                String w = word.toString();
                int prefixChars = wordStartChar - start; // 并入的空白字符数
                if (profile.asciiChunk == Integer.MAX_VALUE) {
                    String piece = prefix + w;
                    result.add(new Token(idOf(piece), piece, start, charPos));
                } else {
                    // 按块大小切子词，模拟 BPE 式子词切分；第一块带上空白前缀
                    int n = w.length();
                    int firstLen = Math.min(profile.asciiChunk, n);
                    String first = prefix + w.substring(0, firstLen);
                    result.add(new Token(idOf(first), first, start, start + prefixChars + firstLen));
                    int offset = firstLen;
                    int cur = wordStartChar + firstLen;
                    while (offset < n) {
                        int len = Math.min(profile.asciiChunk, n - offset);
                        String chunk = w.substring(offset, offset + len);
                        result.add(new Token(idOf(chunk), chunk, cur, cur + len));
                        cur += len;
                        offset += len;
                    }
                }
                continue;
            }
            // 标点与其他字符：每字符一个 token
            String piece = prefix + new String(Character.toChars(cp));
            int end = charPos + Character.charCount(cp);
            result.add(new Token(idOf(piece), piece, start, end));
            charPos = end;
            i++;
        }
        if (pendingWs != null) {
            result.add(new Token(idOf(pendingWs), pendingWs, wsStart, charPos));
        }
        return result;
    }

    /** 把一段文本编码为 token id 列表（模拟实验 3-3 的 encode 步骤）。 */
    public List<Integer> encode(String text) {
        return tokenize(text).stream().map(Token::id).toList();
    }

    /** 由片段内容确定性散列出模拟 token id。 */
    private static int idOf(String piece) {
        return Math.floorMod(piece.hashCode(), VOCAB);
    }

    private static boolean isHan(int cp) {
        return Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN;
    }

    private static boolean isAsciiWordChar(int cp) {
        return (cp >= 'a' && cp <= 'z') || (cp >= 'A' && cp <= 'Z') || (cp >= '0' && cp <= '9') || cp == '_';
    }
}
