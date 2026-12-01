package vip.toby.rpc.server;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.support.GenericApplicationContext;
import vip.toby.rpc.annotation.RpcServer;

import static org.mockito.Mockito.*;
import static vip.toby.rpc.entity.RpcType.*;

class ServerPrefetchTest {
    @RpcServer(name = "test", type = {SYNC, ASYNC, DELAY}, partitionNum = 2)
    static class Server {}

    @Test void onlySyncConsumersSetPrefetch() {
        try (var context = new GenericApplicationContext()) {
            context.getBeanFactory().addBeanPostProcessor(new BeanPostProcessor() {
                @Override public Object postProcessAfterInitialization(Object bean, String name) {
                    return bean instanceof SimpleMessageListenerContainer listener ? spy(listener) : bean;
                }
            });
            context.refresh();
            var processor = new RpcServerPostProcessor(context, mock(ConnectionFactory.class), null);
            processor.postProcessAfterInitialization(new Server(), "server");

            verify(listener(context, "sync")).setPrefetchCount(1);
            for (String suffix : new String[]{"async", "async.0", "async.1", "delay", "delay.0", "delay.1"}) {
                verify(listener(context, suffix), never()).setPrefetchCount(anyInt());
            }
        }
    }

    private SimpleMessageListenerContainer listener(GenericApplicationContext context, String suffix) {
        return context.getBean("MessageListenerContainer-test." + suffix, SimpleMessageListenerContainer.class);
    }
}
