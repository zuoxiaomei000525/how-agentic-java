package com.howagentic.chapter10.infra;

import java.util.Map;

import com.howagentic.chapter10.tasks.Tasks;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * 工作台原生工具集（对应 Python 版 {@code agent.py} 中的 TOOLS 列表）。
 *
 * <p>每个 {@code @Tool} 方法会被 Spring AI 转成函数调用定义随请求发给模型；
 * 模型决定调用时由 {@link Harness} 手动执行并把结果回传给模型（不依赖
 * ChatClient 的自动工具循环，便于与持久化操作账本对接）。
 *
 * <p>注意：本类按「任务」实例化（每个任务一份），因为 {@code check_delivery}
 * 需要读取当前任务的类型与附件——Python 版通过 {@code store.get(ident)} 取到
 * 当前任务，Java 版把任务绑定到实例上，避免多任务并发时串台。
 */
public class WorkbenchTools {

    private final SandboxRuntime runtime;
    private final Store store;
    private final Map<String, Object> task;

    public WorkbenchTools(SandboxRuntime runtime, Store store, Map<String, Object> task) {
        this.runtime = runtime;
        this.store = store;
        this.task = task;
    }

    @Tool(description = "读取 /workspace 内的 UTF-8 文件")
    public Map<String, Object> readFile(@ToolParam(description = "相对 /workspace 的文件路径") String path) {
        return cast(runtime.file((String) task.get("id"), "read", path, null));
    }

    @Tool(description = "写入完整 UTF-8 文件，覆盖指定文件")
    public Map<String, Object> writeFile(@ToolParam(description = "相对 /workspace 的文件路径") String path,
                                         @ToolParam(description = "要写入的完整文件内容") String content) {
        return cast(runtime.file((String) task.get("id"), "write", path, content));
    }

    @Tool(description = "列出目录")
    public Map<String, Object> listFiles(@ToolParam(description = "相对 /workspace 的目录路径") String path) {
        return cast(runtime.file((String) task.get("id"), "list", path, null));
    }

    @Tool(description = "在沙盒运行 shell 命令，35 秒超时，无外网")
    public Map<String, Object> runCommand(@ToolParam(description = "要执行的 shell 命令") String command) {
        return cast(runtime.shell((String) task.get("id"), command));
    }

    @Tool(description = "用浏览器检查 output/index.html 是否可载入")
    public Map<String, Object> checkPage() {
        return cast(runtime.check((String) task.get("id")));
    }

    @Tool(description = "自定义任务检查交付文件；网页示例检查载入，程序示例运行功能测试。文件存在不代表内容正确")
    public Map<String, Object> checkDelivery() {
        return cast(Tasks.checkDelivery(runtime, task));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Object value) {
        return (Map<String, Object>) value;
    }
}
