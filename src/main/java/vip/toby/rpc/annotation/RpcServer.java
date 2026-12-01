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

    int xMessageTTL() default 1500;

    int threadNum() default 10;

    int AUTO_PREFETCH = -1;

    int prefetch() default AUTO_PREFETCH;

    int partitionNum() default 1;

    RpcType[] type() default RpcType.SYNC;

}
