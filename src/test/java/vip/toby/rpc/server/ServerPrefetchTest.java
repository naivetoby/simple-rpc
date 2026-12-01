package vip.toby.rpc.server;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.context.properties.ConfigurationPropertiesBindingPostProcessor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.util.Map;
import vip.toby.rpc.annotation.RpcServer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static vip.toby.rpc.entity.RpcType.*;

class ServerPrefetchTest {
    @RpcServer(name = "default", type = {SYNC, ASYNC, DELAY}, partitionNum = 2) static class DefaultPrefetch {}
    @RpcServer(name = "custom", type = {SYNC, ASYNC, DELAY}, partitionNum = 2, prefetch = 5) static class Custom {}
    @RpcServer(name = "legacy", prefetch = 250) static class LegacySync {}
    @RpcServer(name = "max", prefetch = 65535) static class Max {}
    @RpcServer(name = "invalid", prefetch = 0) static class Zero {}
    @RpcServer(name = "invalid", prefetch = -2) static class Negative {}
    @RpcServer(name = "invalid", prefetch = 65536) static class Overflow {}

    @ParameterizedTest
    @CsvSource({"false,1,250,250", "true,20,12,15"})
    void resolvesPrefetchPerServiceAndType(boolean configured, int sync, int async, int delay) {
        try (var context = new AnnotationConfigApplicationContext()) {
            ConfigurationPropertiesBindingPostProcessor.register(context);
            if (configured) {
                context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", Map.of(
                        "simple-rpc.server-sync-prefetch", "20", "simple-rpc.server-async-prefetch", "12",
                        "simple-rpc.server-delay-prefetch", "15")));
            }
            context.getBeanFactory().addBeanPostProcessor(new BeanPostProcessor() {
                @Override public Object postProcessAfterInitialization(Object bean, String name) {
                    return bean instanceof SimpleMessageListenerContainer listener ? spy(listener) : bean;
                }
            });
            context.refresh();
            var processor = new RpcServerPostProcessor(context, mock(ConnectionFactory.class), null);
            processor.postProcessAfterInitialization(new DefaultPrefetch(), "default");
            processor.postProcessAfterInitialization(new Custom(), "custom");
            processor.postProcessAfterInitialization(new Max(), "max");
            processor.postProcessAfterInitialization(new LegacySync(), "legacy");

            verify(listener(context, "legacy.sync")).setPrefetchCount(250);
            verify(listener(context, "max.sync")).setPrefetchCount(65535);
            for (String suffix : new String[]{"sync", "async", "async.0", "async.1", "delay", "delay.0", "delay.1"}) {
                int expected = suffix.equals("sync") ? sync : suffix.startsWith("async") ? async : delay;
                verify(listener(context, "default." + suffix)).setPrefetchCount(expected);
                verify(listener(context, "custom." + suffix)).setPrefetchCount(5);
            }
        }
    }

    @Test void rejectsOutOfRangeApplicationPrefetch() {
        try (var context = new AnnotationConfigApplicationContext()) {
            ConfigurationPropertiesBindingPostProcessor.register(context);
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test",
                    Map.of("simple-rpc.server-sync-prefetch", "-1")));
            context.refresh();
            var processor = new RpcServerPostProcessor(context, mock(ConnectionFactory.class), null);
            assertThrows(IllegalArgumentException.class,
                    () -> processor.postProcessAfterInitialization(new DefaultPrefetch(), "default"));
            assertFalse(context.containsBean("Queue-default.sync"));
        }
    }

    private SimpleMessageListenerContainer listener(GenericApplicationContext context, String name) {
        return context.getBean("MessageListenerContainer-" + name, SimpleMessageListenerContainer.class);
    }

    @ParameterizedTest
    @ValueSource(classes = {Zero.class, Negative.class, Overflow.class})
    void rejectsInvalidPrefetchBeforeRegisteringQueues(Class<?> type) throws Exception {
        try (var context = new GenericApplicationContext()) {
            context.refresh();
            var processor = new RpcServerPostProcessor(context, mock(ConnectionFactory.class), null);
            var server = type.getDeclaredConstructor().newInstance();
            var error = assertThrows(IllegalArgumentException.class,
                    () -> processor.postProcessAfterInitialization(server, "invalid"));
            assertTrue(error.getMessage().contains("prefetch"));
            assertFalse(context.containsBean("Queue-invalid.sync"));
        }
    }
}
