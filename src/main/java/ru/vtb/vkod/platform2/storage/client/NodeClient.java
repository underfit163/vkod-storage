package ru.vtb.vkod.platform2.storage.client;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import lombok.extern.slf4j.Slf4j;
import software.amazon.awssdk.services.s3.S3Client;

import java.net.URI;
import java.util.Map;
import java.util.function.Function;

@Slf4j
public record NodeClient(String name, URI endpoint, S3Client s3Client, CircuitBreaker circuitBreaker,
                         int priority, Map<String, String> buckets) implements AutoCloseable {

    public NodeClient {
        buckets = Map.copyOf(buckets);
    }

    public <T> T execute(Function<S3Client, T> operation) {
        return circuitBreaker.executeSupplier(() -> operation.apply(s3Client));
    }

    @Override
    public void close() {
        try {
            s3Client.close();
        } catch (RuntimeException error) {
            log.warn("Failed to close S3 client. Node: {}.", name, error);
        }
    }
}
