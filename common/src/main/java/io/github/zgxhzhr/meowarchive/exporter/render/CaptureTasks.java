package io.github.zgxhzhr.meowarchive.exporter.render;

import java.util.concurrent.Executor;

/**
 * 单个目标的跨线程任务。取消时立即禁止未开始的工作，已开始的工作交给同一服务端队列收尾。
 * 新目标使用独立实例，旧目标的失败回调也不能再改变新目标的状态。
 */
final class CaptureTasks {
    private final Executor server;
    private final Executor client;
    private volatile boolean retired;

    CaptureTasks(Executor server, Executor client) {
        this.server = server;
        this.client = client;
    }

    void submit(Runnable task) {
        server.execute(() -> {
            if (!retired) task.run();
        });
    }

    void report(Runnable task) {
        client.execute(() -> {
            if (!retired) task.run();
        });
    }

    /** 仅在客户端调用。清理任务内再读取实体 ID，不能在排队时提前读取。 */
    void retire(Runnable cleanup) {
        if (retired) return;
        retired = true;
        server.execute(cleanup);
    }
}
