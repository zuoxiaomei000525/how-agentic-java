package com.howagentic.chapter03.exp33;

import java.util.Random;

/**
 * 示意自回归语言模型（对应 Python 版 3-3 实验加载的真实小型语言模型）。
 *
 * <p>为演示「KV 缓存复用是否保持计算结果」这一机制，这里用确定性的线性模型
 * 替代真实神经网络：每个 token 有固定的"嵌入向量"，模型状态 = 前缀中所有
 * token 嵌入的累加，输出 logits = 状态与词表向量做内积。
 *
 * <p>由于状态是精确累加（double），"带缓存路径"（只累加新 token 的状态增量）
 * 与"全量重算路径"（从头累加全部前缀）在相同的加法顺序下结果逐位一致——
 * 这正是真实 KV 缓存实验要观察的数值等价性；真实模型中的浮点误差来自
 * 运算顺序与中间表示，这里仅作示意。
 */
public class LinearLanguageModel {

    /** 词表大小（logits 向量长度）。 */
    public static final int VOCAB = 32;
    /** 状态维度。 */
    public static final int DIM = 64;

    private final double[][] embeddings; // VOCAB × DIM
    private final double[] bias;          // VOCAB

    public LinearLanguageModel() {
        // 固定种子生成确定性参数，保证结果可复现（对应 protocol.json 的 seed）
        Random rnd = new Random(240928L);
        embeddings = new double[VOCAB][DIM];
        for (double[] row : embeddings) {
            for (int j = 0; j < DIM; j++) {
                row[j] = (rnd.nextDouble() - 0.5) * 0.1;
            }
        }
        bias = new double[VOCAB];
        for (int j = 0; j < VOCAB; j++) {
            bias[j] = (rnd.nextDouble() - 0.5) * 0.05;
        }
    }

    /** 全量重算路径：从零开始对前缀 token 逐个累加状态，再计算整表 logits。 */
    public double[] fullForward(int[] ids) {
        double[] state = new double[DIM];
        for (int id : ids) {
            addEmbedding(state, id);
        }
        return logits(state);
    }

    /** 带缓存路径：给定已有状态，只累加一个新 token 并计算整表 logits。 */
    public double[] cachedForward(double[] state, int tokenId) {
        addEmbedding(state, tokenId);
        return logits(state);
    }

    /** 由已有状态直接计算整表 logits（预填充完成后的首个预测位置）。 */
    public double[] logitsFromState(double[] state) {
        return logits(state); // logits 只读状态，不修改
    }

    /** 预填充：把前缀全部累加进缓存状态（一次性建立缓存）。 */
    public double[] prefill(int[] ids) {
        double[] state = new double[DIM];
        for (int id : ids) {
            addEmbedding(state, id);
        }
        return state;
    }

    private void addEmbedding(double[] state, int tokenId) {
        double[] embed = embeddings[Math.floorMod(tokenId, VOCAB)];
        for (int j = 0; j < DIM; j++) {
            state[j] += embed[j];
        }
    }

    private double[] logits(double[] state) {
        double[] logits = new double[VOCAB];
        for (int i = 0; i < VOCAB; i++) {
            double dot = 0;
            for (int j = 0; j < DIM; j++) {
                dot += state[j] * embeddings[i][j];
            }
            logits[i] = dot + bias[i];
        }
        return logits;
    }
}
