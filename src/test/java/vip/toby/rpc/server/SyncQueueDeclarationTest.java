package vip.toby.rpc.server;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.context.support.GenericApplicationContext;
import vip.toby.rpc.annotation.RpcServer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static vip.toby.rpc.entity.RpcType.SYNC;

class SyncQueueDeclarationTest {
    @RpcServer(name = "test", type = SYNC, xMessageTTL = 1500)
    static class Server {}

    @Test void syncQueueIsDurableSharedAndAutoDeleted() {
        try (var context = new GenericApplicationContext()) {
            context.refresh();
            var processor = new RpcServerPostProcessor(context, mock(ConnectionFactory.class), null);
            processor.postProcessAfterInitialization(new Server(), "server");

            var queue = context.getBean("Queue-test.sync", Queue.class);
            assertTrue(queue.isDurable());
            assertFalse(queue.isExclusive());
            assertTrue(queue.isAutoDelete());
            assertEquals(1500, queue.getArguments().get("x-message-ttl"));
        }
    }
}
