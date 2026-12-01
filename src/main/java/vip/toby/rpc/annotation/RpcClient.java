package vip.toby.rpc.annotation;

import org.springframework.stereotype.Component;
import vip.toby.rpc.entity.RpcType;

import java.lang.annotation.*;

/**
 * RpcClient
 *
 * @author toby
 */
@Target({ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Component
public @interface RpcClient {

    String name();

    /**
     * 同步 RPC 的回包等待期限。设服务端队列 TTL（{@link RpcServer#xMessageTTL()}）为 {@code T}，
     * 推荐将此值设为 {@code 2T}：一份预算用于排队，另一份用于执行和回包。
     * <p>在预取为 1、忽略传输和调度开销时，已投递请求的排队时间满足 {@code w < T}。
     * 若业务执行时间 {@code t ≤ T}，则 {@code w + t < 2T}，请求可在等待期限内完成。
     * 两端独立配置；实际预算应计入传输和调度开销。客户端超时仅结束等待，不会取消已投递的请求。
     *
     * @return 等待回包的毫秒数，默认 3000。
     */
    int replyTimeout() default 3000;

    int partitionNum() default 1;

    RpcType type() default RpcType.SYNC;

}
