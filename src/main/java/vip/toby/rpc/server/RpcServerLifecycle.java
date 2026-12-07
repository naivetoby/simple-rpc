package vip.toby.rpc.server;

import com.rabbitmq.client.ShutdownSignalException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.connection.ConnectionListener;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import vip.toby.rpc.server.RpcServerPostProcessor.ManagedContainer;

import javax.annotation.Nonnull;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 统一托管 RPC 监听容器启动，等待 RabbitMQ 就绪后再拉起消费并在运行期断线恢复时输出简洁状态日志。
 *
 * @author toby
 */
@Slf4j
@Component
public class RpcServerLifecycle implements SmartLifecycle {

    static final long DEFAULT_RETRY_INTERVAL_MS = 2_000L;
    static final long DEFAULT_FAST_LOG_INTERVAL_MS = 10_000L;
    static final long DEFAULT_SLOW_LOG_INTERVAL_MS = 60_000L;
    static final long DEFAULT_SLOW_LOG_THRESHOLD_MS = 60_000L;

    private final RpcServerPostProcessor rpcServerPostProcessor;
    private final ConnectionFactory connectionFactory;
    private final long retryIntervalMs;
    private final long fastLogIntervalMs;
    private final long slowLogIntervalMs;
    private final long slowLogThresholdMs;

    private final Object lifecycleMonitor = new Object();
    private final AtomicBoolean initialStarted = new AtomicBoolean(false);
    private final AtomicBoolean disconnected = new AtomicBoolean(false);

    private volatile boolean running;
    private Thread waiterThread;
    private ConnectionListener connectionListener;

    @Autowired
    public RpcServerLifecycle(
            RpcServerPostProcessor rpcServerPostProcessor,
            @Lazy ConnectionFactory connectionFactory
    ) {
        this(
                rpcServerPostProcessor,
                connectionFactory,
                DEFAULT_RETRY_INTERVAL_MS,
                DEFAULT_FAST_LOG_INTERVAL_MS,
                DEFAULT_SLOW_LOG_INTERVAL_MS,
                DEFAULT_SLOW_LOG_THRESHOLD_MS
        );
    }

    RpcServerLifecycle(
            RpcServerPostProcessor rpcServerPostProcessor,
            ConnectionFactory connectionFactory,
            long retryIntervalMs,
            long fastLogIntervalMs,
            long slowLogIntervalMs,
            long slowLogThresholdMs
    ) {
        this.rpcServerPostProcessor = rpcServerPostProcessor;
        this.connectionFactory = connectionFactory;
        this.retryIntervalMs = retryIntervalMs;
        this.fastLogIntervalMs = fastLogIntervalMs;
        this.slowLogIntervalMs = slowLogIntervalMs;
        this.slowLogThresholdMs = slowLogThresholdMs;
    }

    @Override
    public void start() {
        final List<ManagedContainer> containers = this.rpcServerPostProcessor.getListenerContainers();
        if (containers.isEmpty()) {
            return;
        }
        synchronized (this.lifecycleMonitor) {
            if (this.running) {
                return;
            }
            this.running = true;
            this.initialStarted.set(false);
            this.disconnected.set(false);
            registerConnectionListener();
        }

        final long startNanos = System.nanoTime();
        try {
            probeRabbitMq();
        } catch (Exception firstEx) {
            final String firstCause = summarizeCause(firstEx);
            log.warn("等待 RabbitMQ 就绪... ({})", firstCause);
            startWaiterThread(containers, startNanos, firstCause);
            return;
        }
        startContainers(containers);
    }

    @Override
    public void stop() {
        final Thread threadToInterrupt;
        final ConnectionListener listenerToRemove;
        synchronized (this.lifecycleMonitor) {
            if (!this.running) {
                return;
            }
            this.running = false;
            threadToInterrupt = this.waiterThread;
            this.waiterThread = null;
            listenerToRemove = this.connectionListener;
            this.connectionListener = null;
        }

        if (threadToInterrupt != null) {
            threadToInterrupt.interrupt();
            try {
                threadToInterrupt.join(1_000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (listenerToRemove != null) {
            this.connectionFactory.removeConnectionListener(listenerToRemove);
        }
        for (ManagedContainer managed : this.rpcServerPostProcessor.getListenerContainers()) {
            managed.container().stop();
        }
    }

    @Override
    public boolean isRunning() {
        return this.running;
    }

    private void registerConnectionListener() {
        final ConnectionListener listener = new ConnectionListener() {
            @Override
            public void onCreate(@Nonnull Connection connection) {
                if (RpcServerLifecycle.this.running
                        && RpcServerLifecycle.this.initialStarted.get()
                        && RpcServerLifecycle.this.disconnected.compareAndSet(true, false)) {
                    log.info("RabbitMQ 连接已恢复");
                }
            }

            @Override
            public void onShutDown(@Nonnull ShutdownSignalException signal) {
                if (RpcServerLifecycle.this.running
                        && RpcServerLifecycle.this.initialStarted.get()
                        && !signal.isInitiatedByApplication()
                        && RpcServerLifecycle.this.disconnected.compareAndSet(false, true)) {
                    log.warn("RabbitMQ 连接已断开 ({})", summarizeCause(signal));
                }
            }
        };
        this.connectionListener = listener;
        this.connectionFactory.addConnectionListener(listener);
    }

    private void startWaiterThread(List<ManagedContainer> containers, long startNanos, String initialCause) {
        synchronized (this.lifecycleMonitor) {
            if (!this.running) {
                return;
            }
            final Thread thread = new Thread(
                    () -> waitForRabbitMqAndStart(containers, startNanos, initialCause),
                    "simple-rpc-rabbitmq-waiter"
            );
            thread.setDaemon(false);
            this.waiterThread = thread;
            thread.start();
        }
    }

    private void waitForRabbitMqAndStart(List<ManagedContainer> containers, long startNanos, String initialCause) {
        long lastLogNanos = startNanos;
        String lastCause = initialCause;
        while (this.running && !Thread.currentThread().isInterrupted()) {
            try {
                Thread.sleep(this.retryIntervalMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (!this.running) {
                return;
            }
            try {
                probeRabbitMq();
            } catch (Exception ex) {
                final long now = System.nanoTime();
                final long elapsedMs = TimeUnit.NANOSECONDS.toMillis(now - startNanos);
                final long sinceLastLogMs = TimeUnit.NANOSECONDS.toMillis(now - lastLogNanos);
                final long logIntervalMs = elapsedMs >= this.slowLogThresholdMs
                        ? this.slowLogIntervalMs
                        : this.fastLogIntervalMs;
                final String cause = summarizeCause(ex);
                if (!cause.equals(lastCause) || sinceLastLogMs >= logIntervalMs) {
                    log.warn("等待 RabbitMQ 就绪... ({}, {})", formatElapsed(elapsedMs), cause);
                    lastLogNanos = now;
                    lastCause = cause;
                }
                continue;
            }
            startContainers(containers);
            return;
        }
    }

    private void probeRabbitMq() {
        try (Connection connection = this.connectionFactory.createConnection()) {
            if (connection == null || !connection.isOpen()) {
                throw new IllegalStateException("RabbitMQ connection is not open");
            }
        }
    }

    private void startContainers(List<ManagedContainer> containers) {
        final Set<String> startedRpcNames = new LinkedHashSet<>();
        synchronized (this.lifecycleMonitor) {
            if (!this.running) {
                return;
            }
            for (ManagedContainer managed : containers) {
                if (!managed.container().isRunning()) {
                    managed.container().start();
                }
                startedRpcNames.add(managed.rpcName());
            }
            this.initialStarted.set(true);
            this.waiterThread = null;
        }
        for (String rpcName : startedRpcNames) {
            log.info("{} 已启动", rpcName);
        }
    }

    static String formatElapsed(long elapsedMs) {
        final long seconds = Math.max(1L, TimeUnit.MILLISECONDS.toSeconds(elapsedMs));
        if (seconds <= 60L) {
            return seconds + "s";
        }
        final long minutes = Math.max(2L, Math.round(seconds / 60.0));
        return minutes + "m";
    }

    static String summarizeCause(Throwable throwable) {
        Throwable root = throwable;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        final String message = root.getMessage();
        return (message == null || message.isBlank()) ? root.getClass().getSimpleName() : message;
    }

}
