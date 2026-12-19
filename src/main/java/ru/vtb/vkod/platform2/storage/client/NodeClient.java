package ru.vtb.vkod.platform2.storage.client;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import software.amazon.awssdk.services.s3.S3Client;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

public record NodeClient(String name, URI endpoint, S3Client s3Client, CircuitBreaker circuitBreaker,
                         int priority, Map<String, String> buckets) implements AutoCloseable {

    public NodeClient {
        buckets = Map.copyOf(buckets);
    }

    public static void closeAll(List<NodeClient> nodes, RuntimeException cause) {
        RuntimeException failure = cause;
        for (NodeClient node : nodes) {
            try {
                node.close();
            } catch (RuntimeException error) {
                if (failure == null) {
                    failure = error;
                } else if (failure != error) {
                    failure.addSuppressed(error);
                }
            }
        }
        if (cause == null && failure != null) {
            throw failure;
        }
    }

    public <T> T execute(Function<S3Client, T> operation) {
        return circuitBreaker.executeSupplier(() -> operation.apply(s3Client));
    }

    @Override
    public void close() {
        s3Client.close();
    }
}
