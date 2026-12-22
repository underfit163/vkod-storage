package ru.vtb.vkod.platform2.storage.config;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import ru.vtb.vkod.platform2.storage.client.NodeClient;
import ru.vtb.vkod.platform2.storage.client.S3ClientFactory;
import ru.vtb.vkod.platform2.storage.config.properties.S3Properties;
import ru.vtb.vkod.platform2.storage.config.properties.S3Properties.NodeConfig;
import ru.vtb.vkod.platform2.storage.facade.VkodObjectStorage;
import ru.vtb.vkod.platform2.storage.service.FileService;
import ru.vtb.vkod.platform2.storage.service.impl.S3FileServiceImpl;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(S3Properties.class)
@RequiredArgsConstructor
public class S3Config {

    private final S3Properties properties;

    @Bean
    @ConditionalOnMissingBean(FileService.class)
    public List<NodeClient> s3Nodes(
            @Qualifier("vkodStorageCircuitBreakerRegistry") CircuitBreakerRegistry registry)
            throws GeneralSecurityException, IOException {
        S3ClientFactory factory = new S3ClientFactory(properties);
        List<NodeClient> nodes = new ArrayList<>();
        try {
            for (Map.Entry<String, NodeConfig> entry : properties.nodes().entrySet()) {
                String name = entry.getKey();
                NodeConfig node = entry.getValue();
                CircuitBreaker breaker = registry.circuitBreaker(name);
                nodes.add(new NodeClient(name, node.endpoint(), factory.build(node), breaker,
                        node.priority(), node.buckets()));
            }
            nodes.sort(Comparator.comparingInt(NodeClient::priority));
            return List.copyOf(nodes);
        } catch (RuntimeException error) {
            nodes.forEach(NodeClient::close);
            throw error;
        }
    }

    @Bean
    @ConditionalOnMissingBean(FileService.class)
    public FileService vkodFileService(@Qualifier("s3Nodes") List<NodeClient> nodes) {
        return new S3FileServiceImpl(nodes);
    }

    @Bean
    @ConditionalOnMissingBean
    public VkodObjectStorage vkodObjectStorage(FileService files) {
        return new VkodObjectStorage(files);
    }
}
