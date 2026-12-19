package ru.vtb.vkod.platform2.storage.config;

import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.time.Duration;

@Configuration(proxyBeanMethods = false)
public class Resilience4jConfig {

    @Bean
    @ConditionalOnMissingBean(name = "vkodStorageCircuitBreakerConfig")
    public CircuitBreakerConfig vkodStorageCircuitBreakerConfig() {
        return CircuitBreakerConfig.custom()
                .slidingWindowSize(10)
                .minimumNumberOfCalls(5)
                .failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofSeconds(30))
                .permittedNumberOfCallsInHalfOpenState(2)
                .ignoreException(error -> error instanceof S3Exception s3 && s3.statusCode() < 500
                        && s3.statusCode() != 408 && s3.statusCode() != 429)
                .build();
    }

    @Bean
    @ConditionalOnMissingBean(name = "vkodStorageCircuitBreakerRegistry")
    public CircuitBreakerRegistry vkodStorageCircuitBreakerRegistry(
            @Qualifier("vkodStorageCircuitBreakerConfig") CircuitBreakerConfig config) {
        return CircuitBreakerRegistry.of(config);
    }
}
