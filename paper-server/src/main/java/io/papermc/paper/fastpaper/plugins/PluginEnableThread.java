package io.papermc.paper.fastpaper.plugins;

import ca.spottedleaf.moonrise.common.util.TickThread;

/**
 * Runs the {@code onEnable} of one plugin while the main thread waits. It counts as the main thread, but only while it
 * holds the server lock of {@link PluginEnableScheduler}: every main thread check takes that lock first.
 */
public final class PluginEnableThread extends TickThread {

    private final PluginEnableScheduler scheduler;
    final PluginEnableScheduler.Context context;

    PluginEnableThread(final PluginEnableScheduler scheduler, final Runnable task, final String name) {
        super(task, name);
        this.scheduler = scheduler;
        this.context = new PluginEnableScheduler.Context(this);
    }

    /**
     * The calling thread, or the main thread when a plugin is being enabled on the calling thread, which then holds the
     * server lock. For code that remembers its owner thread or compares against it: this thread ends after startup, so
     * a world it creates has to belong to the main thread.
     */
    public static Thread actingThread() {
        final Thread thread = Thread.currentThread();
        if (thread instanceof final PluginEnableThread enableThread) {
            enableThread.takeServer();
            return enableThread.scheduler.mainThread();
        }
        return thread;
    }

    /** Makes this thread the only one using the server until its plugin is enabled. Must be called on this thread. */
    public void takeServer() {
        this.scheduler.takeServer(this.context);
    }

    boolean belongsTo(final PluginEnableScheduler scheduler) {
        return this.scheduler == scheduler;
    }
}
