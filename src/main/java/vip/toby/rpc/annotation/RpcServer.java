package vip.toby.rpc.annotation;

import org.springframework.stereotype.Component;
import vip.toby.rpc.entity.RpcType;

import java.lang.annotation.*;

/**
 * RpcServer
 *
 * @author toby
 */
@Target({ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Component
@Inherited
public @interface RpcServer {

    String name();

    /**
     * 同步请求在 RabbitMQ 队列中等待投递的有效期。同步默认预取 1 条，让等待中的请求留在队列内，
     * 超过此期限即可在投递前过期。投递后的本地排队和业务执行时间均不计入队列 TTL。
     * <p>推荐客户端 {@link RpcClient#replyTimeout()} 取该值的两倍，为接近投递期限的请求预留执行和回包时间。
     *
     * @return 同步请求队列的消息 TTL，单位为毫秒，默认 1500。
     */
    int xMessageTTL() default 1500;

    int threadNum() default 10;

    int AUTO_PREFETCH = -1;

    int prefetch() default AUTO_PREFETCH;

    int partitionNum() default 1;

    RpcType[] type() default RpcType.SYNC;

}
