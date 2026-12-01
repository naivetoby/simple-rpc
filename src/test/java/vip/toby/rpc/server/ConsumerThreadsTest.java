package vip.toby.rpc.server;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ConsumerThreadsTest {
    static class TestContainer extends SimpleMessageListenerContainer {
        Executor consumerExecutor() { return getTaskExecutor(); }
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"false", "true"})
    void selectsConsumerExecutorOnlyWhenEnabled(String setting) throws Exception {
        var environment = new StandardEnvironment();
        var sources = environment.getPropertySources();
        sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        if (setting != null) {
            sources.addFirst(new MapPropertySource("test", Map.of("spring.threads.virtual.enabled", setting)));
        }
        var container = new TestContainer();
        container.setBeanName("MessageListenerContainer-order.async.0");
        container.initialize();
        var original = container.consumerExecutor();
        RpcServerPostProcessor.configureConsumerThreads(container, 1, environment);

        boolean virtual = Boolean.parseBoolean(setting);
        if (!virtual) assertSame(original, container.consumerExecutor());
        for (int i = 1; i <= 2; i++) {
            var task = new FutureTask<>(Thread::currentThread);
            container.consumerExecutor().execute(task);
            var consumer = task.get(5, TimeUnit.SECONDS);
            assertEquals("MessageListenerContainer-order.async.0-" + i, consumer.getName());
            assertEquals(virtual, consumer.isVirtual());
        }
    }
}
