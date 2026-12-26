package io.github.zgxhzhr.meowarchive.exporter.render;

import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CaptureTasksTest {
    private final ArrayDeque<Runnable> server = new ArrayDeque<>();
    private final ArrayDeque<Runnable> client = new ArrayDeque<>();
    private final CaptureTasks tasks = new CaptureTasks(server::add, client::add);
    private final List<String> events = new ArrayList<>();

    @Test
    void cancelBeforeSpawnSkipsQueuedWorkAndCleansOnce() {
        tasks.submit(() -> events.add("spawn"));
        tasks.submit(() -> events.add("teleport"));
        tasks.retire(() -> events.add("cleanup"));
        tasks.retire(() -> events.add("duplicate"));
        while (!server.isEmpty()) server.remove().run();
        assertEquals(java.util.Arrays.asList("cleanup"), events);
    }

    @Test
    void queuedFailureCannotAffectNextAttempt() {
        tasks.report(() -> events.add("old failure"));
        tasks.retire(() -> events.add("cleanup"));
        CaptureTasks next = new CaptureTasks(server::add, client::add);
        next.submit(() -> next.report(() -> events.add("ready")));
        while (!server.isEmpty()) server.remove().run();
        while (!client.isEmpty()) client.remove().run();
        assertEquals(java.util.Arrays.asList("cleanup", "ready"), events);
    }

    @Test
    void cancelDuringSpawnCleansFinalIdBeforeRestore() {
        int[] id = {-1};
        tasks.submit(() -> {
            tasks.retire(() -> events.add("cleanup " + id[0]));
            server.add(() -> events.add("restore"));
            id[0] = 42;
            tasks.report(() -> events.add("late failure"));
        });
        while (!server.isEmpty()) server.remove().run();
        while (!client.isEmpty()) client.remove().run();
        assertEquals(java.util.Arrays.asList("cleanup 42", "restore"), events);
    }
}
