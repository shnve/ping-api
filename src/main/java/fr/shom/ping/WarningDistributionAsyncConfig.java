package fr.shom.ping;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

// PISAC (spec-009 D-4 / B-1): despachador acotado dedicado para correos post-commit que NO implementa java.util.concurrent.Executor,
// preservando intacto el applicationTaskExecutor auto-configurado por Spring Boot para @EnableAsync en SpringAsyncConfig
@Configuration
@Slf4j
public class WarningDistributionAsyncConfig {

    public static final String DISTRIBUTION_MAIL_DISPATCHER = "pisacDistributionMailDispatcher";

    @FunctionalInterface
    public interface DistributionMailDispatcher {
        void dispatch(Runnable task);
    }

    @Bean(name = DISTRIBUTION_MAIL_DISPATCHER)
    public DistributionMailDispatcher pisacDistributionMailDispatcher() {
        return new ManagedDistributionMailDispatcher();
    }

    static final class ManagedDistributionMailDispatcher
        implements DistributionMailDispatcher, InitializingBean, DisposableBean {

        private final ThreadPoolTaskExecutor executor;

        ManagedDistributionMailDispatcher() {
            ThreadPoolTaskExecutor pool = new ThreadPoolTaskExecutor();
            pool.setCorePoolSize(2);
            pool.setMaxPoolSize(4);
            pool.setQueueCapacity(200);
            pool.setThreadNamePrefix("pisac-dist-mail-");
            pool.setWaitForTasksToCompleteOnShutdown(true);
            pool.setAwaitTerminationSeconds(15);
            pool.setRejectedExecutionHandler((runnable, threadPool) ->
                log.error(
                    "Cola de distribucion de correo llena (activos={}, enCola={}); tarea descartada sin afectar publicacion",
                    threadPool.getActiveCount(),
                    threadPool.getQueue().size()
                )
            );
            this.executor = pool;
        }

        @Override
        public void afterPropertiesSet() {
            this.executor.initialize();
        }

        @Override
        public void dispatch(Runnable task) {
            this.executor.execute(task);
        }

        @Override
        public void destroy() {
            this.executor.destroy();
        }
    }
}
