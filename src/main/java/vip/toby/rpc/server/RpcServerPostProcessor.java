package vip.toby.rpc.server;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.hibernate.validator.HibernateValidator;
import org.springframework.amqp.core.AbstractExchange;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.CustomExchange;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.thread.Threading;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.Environment;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.stereotype.Component;
import vip.toby.rpc.annotation.RpcServer;
import vip.toby.rpc.entity.RpcType;
import vip.toby.rpc.util.RpcUtil;

import javax.annotation.Nonnull;
import java.lang.annotation.Annotation;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * RpcServerPostProcessor
 *
 * @author toby
 */
@Component
public class RpcServerPostProcessor implements BeanPostProcessor {

    private final ConfigurableApplicationContext applicationContext;
    private final ConnectionFactory connectionFactory;
    private final RpcServerHandlerInterceptor rpcServerHandlerInterceptor;

    @Autowired
    public RpcServerPostProcessor(
            ConfigurableApplicationContext applicationContext,
            @Lazy ConnectionFactory connectionFactory,
            @Lazy RpcServerHandlerInterceptor rpcServerHandlerInterceptor
    ) {
        this.applicationContext = applicationContext;
        this.connectionFactory = connectionFactory;
        this.rpcServerHandlerInterceptor = rpcServerHandlerInterceptor;
    }

    record ManagedContainer(String rpcName, SimpleMessageListenerContainer container) {
    }

    private AbstractExchange syncDirectExchange;
    private AbstractExchange asyncDirectExchange;
    private AbstractExchange delayDirectExchange;
    private Validator validator;
    private final List<ManagedContainer> listenerContainers = new CopyOnWriteArrayList<>();

    List<ManagedContainer> getListenerContainers() {
        return Collections.unmodifiableList(this.listenerContainers);
    }

    @Override
    public Object postProcessBeforeInitialization(
            @Nonnull Object bean,
            @Nonnull String beanName
    ) throws BeansException {
        return bean;
    }

    @Override
    public Object postProcessAfterInitialization(@Nonnull Object bean, @Nonnull String beanName) throws BeansException {
        final Class<?> rpcServerClass = AopProxyUtils.ultimateTargetClass(bean);
        for (Annotation annotation : rpcServerClass.getAnnotations()) {
            if (annotation instanceof RpcServer) {
                rpcServerStart(bean, (RpcServer) annotation);
            }
        }
        return bean;
    }

    /**
     * 启动服务监听
     */
    private void rpcServerStart(Object rpcServerBean, RpcServer rpcServer) {
        final String rpcValue = rpcServer.name();
        for (RpcType rpcType : rpcServer.type()) {
            final String rpcName = RpcUtil.getRpcName(rpcType, rpcValue);
            switch (rpcType) {
                case SYNC -> {
                    final Map<String, Object> params = new HashMap<>(1);
                    params.put("x-message-ttl", rpcServer.xMessageTTL());
                    final RpcServerHandler syncServerHandler = rpcServerHandler(rpcName, rpcType, rpcServerBean, getValidator(), rpcServer.xMessageTTL(), rpcServerHandlerInterceptor);
                    final Queue syncQueue = queue(rpcName, true, params);
                    binding(rpcName, rpcType, syncQueue);
                    messageListenerContainer(rpcName, rpcName, syncQueue, syncServerHandler, rpcServer.threadNum()).setPrefetchCount(1);
                }
                case ASYNC, DELAY -> {
                    final int partitionNum = rpcServer.partitionNum();
                    final RpcServerHandler asyncServerHandler = rpcServerHandler(rpcName, rpcType, rpcServerBean, getValidator(), 0, rpcServerHandlerInterceptor);
                    final Queue asyncQueue = queue(rpcName, false, null);
                    binding(rpcName, rpcType, asyncQueue);
                    messageListenerContainer(rpcName, rpcName, asyncQueue, asyncServerHandler, rpcServer.threadNum());
                    if (RpcUtil.partitionEnabled(partitionNum)) {
                        for (int partition = 0; partition < partitionNum; partition++) {
                            final Queue partitionQueue = queue(RpcUtil.getPartitionRoutingKey(rpcName, partition), false, null, true);
                            binding(partitionQueue.getName(), rpcType, partitionQueue);
                            messageListenerContainer(rpcName, partitionQueue.getName(), partitionQueue, asyncServerHandler, 1);
                        }
                    }
                }
                default -> {
                }
            }
        }
    }

    /**
     * 实例化 Queue
     */
    private Queue queue(String rpcName, boolean autoDelete, Map<String, Object> params) {
        return queue(rpcName, autoDelete, params, false);
    }

    private Queue queue(String rpcName, boolean autoDelete, Map<String, Object> params, boolean singleActiveConsumer) {
        final Map<String, Object> queueArgs = params == null ? new HashMap<>() : new HashMap<>(params);
        if (singleActiveConsumer) {
            queueArgs.put("x-single-active-consumer", true);
        }
        return registerBean(this.applicationContext, "Queue-" + rpcName, Queue.class, rpcName, true, false, autoDelete, queueArgs.isEmpty() ? null : queueArgs);
    }

    /**
     * 实例化 Binding
     */
    private void binding(String rpcName, RpcType rpcType, Queue queue) {
        registerBean(this.applicationContext, "Binding-" + rpcName, Binding.class, queue.getName(), Binding.DestinationType.QUEUE, getDirectExchange(rpcType).getName(), queue.getName(), Collections.<String, Object>emptyMap());
    }

    /**
     * 实例化 RpcServerHandler
     */
    private RpcServerHandler rpcServerHandler(
            String rpcName,
            RpcType rpcType,
            Object rpcServerBean,
            Validator validator,
            int xMessageTTL,
            RpcServerHandlerInterceptor rpcServerHandlerInterceptor
    ) {
        return registerBean(this.applicationContext, "RpcServerHandler-" + rpcName, RpcServerHandler.class, rpcServerBean, rpcName, rpcType, validator, xMessageTTL, rpcServerHandlerInterceptor);
    }

    /**
     * 实例化 SimpleMessageListenerContainer
     */
    private SimpleMessageListenerContainer messageListenerContainer(
            String rpcName,
            String containerName,
            Queue queue,
            RpcServerHandler rpcServerHandler,
            int threadNum
    ) {
        final SimpleMessageListenerContainer messageListenerContainer = registerBean(this.applicationContext, "MessageListenerContainer-" + containerName, SimpleMessageListenerContainer.class, this.connectionFactory);
        messageListenerContainer.setQueueNames(queue.getName());
        messageListenerContainer.setMessageListener(rpcServerHandler);
        messageListenerContainer.setAcknowledgeMode(AcknowledgeMode.MANUAL);
        messageListenerContainer.setAutoStartup(false);
        messageListenerContainer.setMissingQueuesFatal(false);
        configureConsumerThreads(messageListenerContainer, threadNum, this.applicationContext.getEnvironment());
        this.listenerContainers.add(new ManagedContainer(rpcName, messageListenerContainer));
        return messageListenerContainer;
    }

    static void configureConsumerThreads(SimpleMessageListenerContainer container, int threadNum, Environment environment) {
        if (Threading.VIRTUAL.isActive(environment)) {
            // 沿用 Spring AMQP 的消费者线程名称，只切换线程类型。
            var executor = new SimpleAsyncTaskExecutor(container.getListenerId() + "-");
            executor.setVirtualThreads(true);
            container.setTaskExecutor(executor);
        }
        container.setConcurrentConsumers(threadNum);
    }

    /**
     * 实例化 Validator
     */
    private Validator getValidator() {
        if (this.validator == null) {
            final ValidatorFactory validatorFactory = Validation.byProvider(HibernateValidator.class)
                    .configure()
                    .failFast(true)
                    .buildValidatorFactory();
            this.validator = validatorFactory.getValidator();
        }
        return this.validator;
    }

    /**
     * 实例化 DirectExchange
     */
    private AbstractExchange getDirectExchange(RpcType rpcType) {
        // 同步
        if (rpcType == RpcType.SYNC) {
            if (this.syncDirectExchange == null) {
                if (this.applicationContext.containsBean("syncDirectExchange")) {
                    this.syncDirectExchange = this.applicationContext.getBean("syncDirectExchange", DirectExchange.class);
                } else {
                    this.syncDirectExchange = registerBean(this.applicationContext, "syncDirectExchange", DirectExchange.class, "simple.rpc.sync", true, false);
                }
            }
            return this.syncDirectExchange;
        }
        // 异步
        if (rpcType == RpcType.ASYNC) {
            if (this.asyncDirectExchange == null) {
                if (this.applicationContext.containsBean("asyncDirectExchange")) {
                    this.asyncDirectExchange = this.applicationContext.getBean("asyncDirectExchange", DirectExchange.class);
                } else {
                    this.asyncDirectExchange = registerBean(this.applicationContext, "asyncDirectExchange", DirectExchange.class, "simple.rpc.async", true, false);
                }
            }
            return this.asyncDirectExchange;
        }
        // 延迟
        if (this.delayDirectExchange == null) {
            if (this.applicationContext.containsBean("delayDirectExchange")) {
                this.delayDirectExchange = this.applicationContext.getBean("delayDirectExchange", CustomExchange.class);
            } else {
                final Map<String, Object> args = new HashMap<>();
                args.put("x-delayed-type", "direct");
                this.delayDirectExchange = registerBean(this.applicationContext, "delayDirectExchange", CustomExchange.class, "simple.rpc.delay", "x-delayed-message", true, false, args);
            }
        }
        return this.delayDirectExchange;
    }

    /**
     * 对象实例化并注册到 Spring 上下文
     */
    private <T> T registerBean(
            ConfigurableApplicationContext applicationContext,
            String name,
            Class<T> clazz,
            Object... args
    ) {
        final BeanDefinitionBuilder beanDefinitionBuilder = BeanDefinitionBuilder.genericBeanDefinition(clazz);
        for (Object arg : args) {
            beanDefinitionBuilder.addConstructorArgValue(arg);
        }
        final BeanDefinition beanDefinition = beanDefinitionBuilder.getRawBeanDefinition();
        final BeanDefinitionRegistry beanFactory = (BeanDefinitionRegistry) (applicationContext).getBeanFactory();
        if (beanFactory.isBeanNameInUse(name)) {
            throw new RuntimeException("BeanName: " + name + " 重复");
        }
        beanFactory.registerBeanDefinition(name, beanDefinition);
        return applicationContext.getBean(name, clazz);
    }

}
