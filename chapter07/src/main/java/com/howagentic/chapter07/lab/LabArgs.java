package com.howagentic.chapter07.lab;

import java.util.List;

import org.springframework.boot.ApplicationArguments;

/**
 * 命令行参数小助手：把 Spring Boot 的 {@code --key=value} 风格参数转换成
 * Python 版 argparse 的取值语义（opt 取第一个值，flag 判断开关是否存在）。
 */
public final class LabArgs {

    private LabArgs() {
    }

    /** 取选项的第一个值；未提供返回 null。 */
    public static String opt(ApplicationArguments args, String name) {
        List<String> values = args.getOptionValues(name);
        return values == null || values.isEmpty() ? null : values.get(0);
    }

    /** 选项是否存在（如 --require-check）。 */
    public static boolean flag(ApplicationArguments args, String name) {
        return args.containsOption(name);
    }
}
