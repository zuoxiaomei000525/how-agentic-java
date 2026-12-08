package com.howagentic.chapter07.town;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import com.howagentic.chapter07.llm.JsonUtil;

/**
 * 读取已有旅程，供实验提取经历与技能，对应 Python 版 town/journey_io.py。
 *
 * <p>旅程存档结构（state.json）：id / stage / events / deliveries / skills / active_skill /
 * component / choice / location / completed 等。三个独立实验只读不改写这些目录。
 */
public final class JourneyIo {

    private JourneyIo() {
    }

    /**
     * 加载旅程状态。
     *
     * @param value   旅程编号（如 20261111-225736-8f9dab）或含 state.json 的目录路径
     * @param runsDir 旅程存档根目录（对应 application.yml 的 runs-dir）
     * @return 目录路径 + 状态 Map
     */
    public static Map.Entry<Path, Map<String, Object>> loadJourney(String value, Path runsDir) {
        Path path = Path.of(value);
        if (!Files.isDirectory(path)) {
            path = runsDir.resolve(value);
        }
        path = path.toAbsolutePath().normalize();
        Path file = path.resolve("state.json");
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("没有找到旅程。请提供旅程编号，或解压后含 state.json 的目录。");
        }
        return Map.entry(path, JsonUtil.readMap(file));
    }
}
