package com.howagentic.chapter10.experiment;

import org.springframework.boot.ApplicationArguments;

/**
 * 第 10 章实验入口契约。每个实验对应 Python 版的一个 {@code run.py}。
 * 由 {@link com.howagentic.chapter10.Chapter10Application} 按
 * {@code --howagentic.chapter10.experiment=<name>} 分发到对应实现。
 */
public interface Experiment {

    /** 实验标识（isolation / recovery / scheduling / budget / workbench）。 */
    String name();

    /** 运行实验。 */
    void run(ApplicationArguments args) throws Exception;
}
