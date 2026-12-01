package vip.toby.rpc.properties;

import lombok.Getter;
import lombok.Setter;
import org.apache.commons.lang3.StringUtils;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * RpcProperties
 *
 * @author toby
 */
@Getter
@Setter
@Configuration
@ConfigurationProperties(prefix = "simple-rpc", ignoreInvalidFields = true)
public class RpcProperties {

    private Double clientSlowCallTimePercent;

    private Double serverSlowCallTimePercent;

    private String validatorFailFast;

    /** 同步消费者默认每次预取一条，让等待中的请求尽量留在队列内。 */
    private int serverSyncPrefetch = 1;

    /** 异步消费者预取数，主队列和分区队列共用。 */
    private int serverAsyncPrefetch = 250;

    /** 延迟消费者预取数，主队列和分区队列共用。 */
    private int serverDelayPrefetch = 250;

    public double getClientSlowCallTimePercent() {
        return slowCallTimePercentOrDefault(clientSlowCallTimePercent);
    }

    public double getServerSlowCallTimePercent() {
        return slowCallTimePercentOrDefault(serverSlowCallTimePercent);
    }

    private static double slowCallTimePercentOrDefault(Double value) {
        return value == null || value <= 0.0 || value >= 1.0 ? 0.6 : value;
    }

    public String getValidatorFailFast() {
        return StringUtils.defaultIfBlank(validatorFailFast, "true");
    }

}
