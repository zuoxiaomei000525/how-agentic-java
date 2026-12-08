package com.howagentic.chapter06.exp66;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * 共享任务板（对应 Python 版 {@code reference_materials/runtime/04_task_board.py}）：
 * 任务领取的「检查 + 修改」必须在同一临界区内完成——唯一领取、依赖满足后才放行，
 * 不接受重复领取。不调用模型。
 */
public class TaskBoard {

    private final Object lock = new Object();
    private final Map<String, Map<String, Object>> tasks = new LinkedHashMap<>();

    public TaskBoard() {
        tasks.put("write", task("pending", null, java.util.List.of()));
        tasks.put("review", task("pending", null, java.util.List.of("write")));
    }

    /** 构造任务状态：Map.of 不接受 null 值，因此用普通 Map 手工构造。 */
    private static Map<String, Object> task(String state, String owner, java.util.List<String> deps) {
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("state", state);
        task.put("owner", owner);
        task.put("deps", deps);
        return task;
    }

    /** 领取任务：未开始、前置依赖已验收才允许；成功则标记 running 并归属该成员。 */
    public boolean claim(String name, String member) {
        synchronized (lock) {
            Map<String, Object> task = tasks.get(name);
            if (task == null || !"pending".equals(task.get("state"))) {
                return false;
            }
            @SuppressWarnings("unchecked")
            java.util.List<String> deps = (java.util.List<String>) task.get("deps");
            for (String dep : deps) {
                if (!"accepted".equals(tasks.get(dep).get("state"))) {
                    return false;
                }
            }
            task.put("state", "running");
            task.put("owner", member);
            return true;
        }
    }

    /** 验收任务：只有当前负责人能验收。 */
    public void accept(String name, String member) {
        synchronized (lock) {
            Map<String, Object> task = tasks.get(name);
            if (task == null || !"running".equals(task.get("state"))
                    || !member.equals(task.get("owner"))) {
                throw new IllegalArgumentException("not_current_owner");
            }
            task.put("state", "accepted");
        }
    }

    /** 运行确定性状态实验并返回结果（对应 Python 版 run()）。 */
    public Map<String, Object> run() {
        boolean blocked = !claim("review", "reviewer");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> f1 = pool.submit(() -> claim("write", "alice"));
            Future<Boolean> f2 = pool.submit(() -> claim("write", "bob"));
            java.util.List<Boolean> claims = java.util.List.of(f1.get(), f2.get());
            long wins = claims.stream().filter(Boolean::booleanValue).count();
            if (wins != 1 || !blocked) {
                throw new IllegalStateException("唯一领取或依赖放行断言失败");
            }
            String owner = (String) tasks.get("write").get("owner");
            accept("write", owner);
            if (!claim("review", "reviewer")) {
                throw new IllegalStateException("前置完成后的 review 领取断言失败");
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("blocked_before_write", blocked);
            result.put("claims", claims);
            result.put("tasks", tasks);
            return result;
        } catch (Exception e) {
            throw new IllegalStateException("任务板实验失败：" + e.getMessage(), e);
        } finally {
            pool.shutdownNow();
        }
    }
}
