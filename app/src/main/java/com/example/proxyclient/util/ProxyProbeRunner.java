package com.example.proxyclient.util;

import java.util.concurrent.*;
import java.util.function.Consumer;

/** One active check, bounded worker backlog, and a deadline independent of DNS/socket I/O. */
public final class ProxyProbeRunner implements AutoCloseable {
    public interface Work {
        ProxyConnectionTester.Result run(ProxyConnectionTester.Cancellation cancellation);
    }
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0L,
            TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(1), runnable -> {
                Thread thread = new Thread(runnable, "TorProxy-probe");
                thread.setDaemon(true);
                return thread;
            });
    private final ScheduledThreadPoolExecutor clock = new ScheduledThreadPoolExecutor(1, runnable -> {
        Thread thread = new Thread(runnable, "TorProxy-probe-deadline");
        thread.setDaemon(true);
        return thread;
    });
    private Job active;
    private boolean closed;
    private static final class Job {
        final ProxyConnectionTester.Cancellation cancellation = new ProxyConnectionTester.Cancellation();
        FutureTask<Void> task;
        ScheduledFuture<?> deadline;
        Consumer<ProxyConnectionTester.Result> completion;
    }
    public ProxyProbeRunner() { clock.setRemoveOnCancelPolicy(true); }

    public synchronized boolean start(Work work, long timeoutMs,
            Consumer<ProxyConnectionTester.Result> completion) {
        if (closed || active != null) return false;
        Job job = new Job();
        job.completion = completion;
        active = job;
        job.task = new FutureTask<>(() -> {
            ProxyConnectionTester.Result result;
            try { result = work.run(job.cancellation); }
            catch (RuntimeException error) {
                result = ProxyConnectionTester.Result.failure("Unable to complete proxy check.");
            }
            finish(job, result);
            return null;
        });
        job.deadline = clock.schedule(() -> {
            finish(job, ProxyConnectionTester.Result.failure("Proxy check deadline exceeded."));
            job.cancellation.cancel();
            job.task.cancel(true);
            worker.purge();
        }, timeoutMs, TimeUnit.MILLISECONDS);
        worker.purge();
        try { worker.execute(job.task); }
        catch (RejectedExecutionException error) {
            job.deadline.cancel(false);
            active = null;
            return false;
        }
        return true;
    }

    private void finish(Job job, ProxyConnectionTester.Result result) {
        synchronized (this) {
            if (active != job || closed) return;
            active = null;
            if (job.deadline != null) job.deadline.cancel(false);
        }
        job.completion.accept(result);
    }

    public void cancel() {
        Job job;
        synchronized (this) { job = active; active = null; }
        if (job == null) return;
        job.deadline.cancel(false);
        job.cancellation.cancel();
        job.task.cancel(true);
        worker.purge();
    }

    @Override public void close() {
        synchronized (this) { closed = true; }
        cancel();
        worker.shutdownNow();
        clock.shutdownNow();
    }
}
