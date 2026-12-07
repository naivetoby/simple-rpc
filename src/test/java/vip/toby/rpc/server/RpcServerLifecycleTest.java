package vip.toby.rpc.server;

import com.rabbitmq.client.ShutdownSignalException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.connection.ConnectionListener;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.support.GenericApplicationContext;
import vip.toby.rpc.annotation.RpcServer;
import vip.toby.rpc.server.RpcServerPostProcessor.ManagedContainer;

import java.net.ConnectException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static vip.toby.rpc.entity.RpcType.ASYNC;
import static vip.toby.rpc.entity.RpcType.SYNC;

class RpcServerLifecycleTest {

    @RpcServer(name = "demo", type = {SYNC, ASYNC}, partitionNum = 2)
    static class SampleServer {}

    static class StubContainer extends SimpleMessageListenerContainer {
        final AtomicInteger starts = new AtomicInteger();
        final AtomicInteger stops = new AtomicInteger();
        final CountDownLatch startedLatch = new CountDownLatch(1);
        private volatile boolean started;

        StubContainer(String queueName, ConnectionFactory connectionFactory) {
            super(connectionFactory);
            setQueueNames(queueName);
            setAutoStartup(false);
        }

        @Override
        public void start() {
            if (!started) {
                started = true;
                starts.incrementAndGet();
                startedLatch.countDown();
            }
        }

        @Override
        public void stop() {
            if (started) {
                started = false;
                stops.incrementAndGet();
            }
        }
    }

    @Test
    void postProcessorDisablesAutoStartupAndMissingQueuesFatalAndGroupsPartitionsByRpcName() {
        try (var context = new GenericApplicationContext()) {
            context.getBeanFactory().addBeanPostProcessor(new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String name) {
                    return bean instanceof SimpleMessageListenerContainer listener ? spy(listener) : bean;
                }
            });
            context.refresh();
            var processor = new RpcServerPostProcessor(context, mock(ConnectionFactory.class), null);
            processor.postProcessAfterInitialization(new SampleServer(), "sampleServer");

            var managed = processor.getListenerContainers();
            assertEquals(4, managed.size());
            assertEquals(List.of("demo.sync", "demo.async", "demo.async", "demo.async"),
                    managed.stream().map(ManagedContainer::rpcName).toList());
            for (ManagedContainer entry : managed) {
                assertFalse(entry.container().isAutoStartup());
                verify(entry.container()).setAutoStartup(false);
                verify(entry.container()).setMissingQueuesFatal(false);
            }
        }
    }

    @Test
    void startsContainersSynchronouslyWhenRabbitMqIsReady() {
        var processor = mock(RpcServerPostProcessor.class);
        var connectionFactory = mock(ConnectionFactory.class);
        var sync = new StubContainer("nook.sync", connectionFactory);
        var async = new StubContainer("nook.async", connectionFactory);
        var asyncPart0 = new StubContainer("nook.async.0", connectionFactory);
        when(processor.getListenerContainers()).thenReturn(List.of(
                new ManagedContainer("nook.sync", sync),
                new ManagedContainer("nook.async", async),
                new ManagedContainer("nook.async", asyncPart0)
        ));

        var connection = mock(Connection.class);
        when(connection.isOpen()).thenReturn(true);
        when(connectionFactory.createConnection()).thenReturn(connection);

        var lifecycle = new RpcServerLifecycle(processor, connectionFactory, 20L, 40L, 100L, 80L);
        try {
            lifecycle.start();

            assertTrue(lifecycle.isRunning());
            assertEquals(1, sync.starts.get());
            assertEquals(1, async.starts.get());
            assertEquals(1, asyncPart0.starts.get());
            verify(connection, times(1)).close();
            verify(connectionFactory, times(1)).addConnectionListener(any(ConnectionListener.class));
        } finally {
            lifecycle.stop();
        }
        assertFalse(lifecycle.isRunning());
        assertEquals(1, sync.stops.get());
        assertEquals(1, async.stops.get());
        assertEquals(1, asyncPart0.stops.get());
        verify(connectionFactory, times(1)).removeConnectionListener(any(ConnectionListener.class));
    }

    @Test
    void waitsInBackgroundAndStartsWhenRabbitMqRecovers() throws Exception {
        var processor = mock(RpcServerPostProcessor.class);
        var connectionFactory = mock(ConnectionFactory.class);
        var container = new StubContainer("push.async", connectionFactory);
        when(processor.getListenerContainers()).thenReturn(List.of(new ManagedContainer("push.async", container)));

        var connection = mock(Connection.class);
        when(connection.isOpen()).thenReturn(true);
        var attempts = new AtomicInteger();
        when(connectionFactory.createConnection()).thenAnswer(invocation -> {
            int n = attempts.incrementAndGet();
            if (n <= 2) {
                throw new AmqpConnectException(new ConnectException("Connection refused"));
            }
            if (n == 3) {
                throw new IllegalStateException("ACCESS_REFUSED");
            }
            return connection;
        });

        var lifecycle = new RpcServerLifecycle(processor, connectionFactory, 20L, 40L, 100L, 80L);
        try {
            lifecycle.start();

            assertEquals(0, container.starts.get());
            assertTrue(container.startedLatch.await(3, TimeUnit.SECONDS), "container should start after RabbitMQ becomes ready");
            assertEquals(1, container.starts.get());
            assertEquals(4, attempts.get());
        } finally {
            lifecycle.stop();
        }
    }

    @Test
    void stopCancelsWaiterSilentlyWithoutStartingContainers() throws Exception {
        var processor = mock(RpcServerPostProcessor.class);
        var connectionFactory = mock(ConnectionFactory.class);
        var container = new StubContainer("push.async", connectionFactory);
        when(processor.getListenerContainers()).thenReturn(List.of(new ManagedContainer("push.async", container)));

        when(connectionFactory.createConnection())
                .thenThrow(new AmqpConnectException(new ConnectException("Connection refused")));

        var lifecycle = new RpcServerLifecycle(processor, connectionFactory, 50L, 100L, 200L, 150L);
        lifecycle.start();
        lifecycle.stop();

        assertFalse(lifecycle.isRunning());
        Thread.sleep(100L);
        assertEquals(0, container.starts.get());
        verify(connectionFactory, times(1)).removeConnectionListener(any(ConnectionListener.class));
    }

    @Test
    void doesNothingWhenNoRpcServerContainersExist() {
        var processor = mock(RpcServerPostProcessor.class);
        when(processor.getListenerContainers()).thenReturn(List.of());
        var connectionFactory = mock(ConnectionFactory.class);

        var lifecycle = new RpcServerLifecycle(processor, connectionFactory, 20L, 40L, 100L, 80L);
        lifecycle.start();

        assertFalse(lifecycle.isRunning());
        verifyNoInteractions(connectionFactory);
    }

    @Test
    void handlesRuntimeDisconnectAndReconnectCleanly() {
        var processor = mock(RpcServerPostProcessor.class);
        var connectionFactory = mock(ConnectionFactory.class);
        var container = new StubContainer("push.async", connectionFactory);
        when(processor.getListenerContainers()).thenReturn(List.of(new ManagedContainer("push.async", container)));

        var connection = mock(Connection.class);
        when(connection.isOpen()).thenReturn(true);
        when(connectionFactory.createConnection()).thenReturn(connection);

        var listenerCaptor = ArgumentCaptor.forClass(ConnectionListener.class);
        var lifecycle = new RpcServerLifecycle(processor, connectionFactory, 20L, 40L, 100L, 80L);
        try {
            lifecycle.start();
            verify(connectionFactory).addConnectionListener(listenerCaptor.capture());

            var brokerShutdown = mock(ShutdownSignalException.class);
            when(brokerShutdown.isInitiatedByApplication()).thenReturn(false);
            when(brokerShutdown.getMessage()).thenReturn("connection closed");

            var listener = listenerCaptor.getValue();
            assertDoesNotThrow(() -> {
                listener.onShutDown(brokerShutdown);
                listener.onCreate(connection);
            });
        } finally {
            lifecycle.stop();
        }
    }

    @Test
    void formatsElapsedDurationForSecondsAndMinutes() {
        assertEquals("1s", RpcServerLifecycle.formatElapsed(500L));
        assertEquals("10s", RpcServerLifecycle.formatElapsed(10_000L));
        assertEquals("60s", RpcServerLifecycle.formatElapsed(60_000L));
        assertEquals("2m", RpcServerLifecycle.formatElapsed(120_000L));
        assertEquals("3m", RpcServerLifecycle.formatElapsed(180_000L));
    }
}
