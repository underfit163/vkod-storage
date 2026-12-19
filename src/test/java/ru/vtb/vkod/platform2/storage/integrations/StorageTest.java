package ru.vtb.vkod.platform2.storage.integrations;

import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsServer;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.BeansException;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import ru.vtb.vkod.platform2.storage.dto.FileDownload;
import ru.vtb.vkod.platform2.storage.facade.VkodObjectStorage;
import ru.vtb.vkod.platform2.storage.service.FileService;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StorageTest {
    private static final byte[] DATA = {1, 2, 3};

    @EnableAutoConfiguration
    static class App {
    }

    private static AnnotationConfigApplicationContext connect(Map<String, Object> options) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", options));
        context.register(App.class);
        context.refresh();
        return context;
    }

    @Test
    @DisplayName("Разные наборы ключей бакетов отклоняются при запуске")
    void shouldRejectInconsistentBucketKeys() {
        Map<String, Object> options = new HashMap<>();
        addNode(options, 0, "eu", "https://eu.example.com", "eu-west-1", 1);
        addNode(options, 1, "us", "https://us.example.com", "us-east-1", 2);
        options.put("s3.nodes[1].buckets.EXTRA", "extra");
        BeansException error = assertThrows(BeansException.class,
                () -> connect(options));
        assertTrue(error.getMostSpecificCause().getMessage().contains("same bucket keys"));
    }

    @Test
    @DisplayName("Чтение начинается с приоритетного узла, каждый запрос подписан ключом своего региона")
    void shouldUseRegionalCredentialsInPriorityOrder() throws Exception {
        List<String> signatures = new CopyOnWriteArrayList<>();
        HttpServer server = TestS3Server.regional(signatures, DATA);
        String url = "http://127.0.0.1:" + server.getAddress().getPort();
        Map<String, Object> options = new HashMap<>();
        addNode(options, 0, "us", url + "/us", "us-east-1", 2);
        addNode(options, 1, "eu", url + "/eu", "eu-west-1", 1);
        try (AnnotationConfigApplicationContext context = connect(options)) {
            FileService files = context.getBean(VkodObjectStorage.class).files();
            assertThrows(IllegalArgumentException.class, () -> files.get(null, "key"));
            assertArrayEquals(DATA, files.get("REPORT_TEMPLATE", "key"));
            assertEquals(2, signatures.size());
            try (FileDownload download = files.getStream("REPORT_TEMPLATE", "key")) {
                assertArrayEquals(DATA, download.stream().readAllBytes());
            }
            assertEquals(4, signatures.size());
            assertTrue(signatures.get(0).matches(".*Credential=key-eu/[0-9]{8}/eu-west-1/s3/aws4_request.*"));
            assertTrue(signatures.get(1).matches(".*Credential=key-us/[0-9]{8}/us-east-1/s3/aws4_request.*"));
            CircuitBreakerRegistry registry = context.getBean("vkodStorageCircuitBreakerRegistry", CircuitBreakerRegistry.class);
            assertTrue(registry.find("eu").isPresent());
            assertTrue(registry.find("us").isPresent());
        } finally {
            server.stop(0);
        }
    }

    private static void addNode(Map<String, Object> options, int index, String name, String endpoint,
                        String region, int priority) {
        String prefix = "s3.nodes[" + index + "].";
        options.put(prefix + "name", name);
        options.put(prefix + "endpoint", endpoint);
        options.put(prefix + "region", region);
        options.put(prefix + "access-key", "key-" + name);
        options.put(prefix + "secret-key", "secret-" + name);
        options.put(prefix + "priority", priority);
        options.put(prefix + "buckets.REPORT_TEMPLATE", "reports");
    }

    @Test
    @DisplayName("Подключение к одному узлу S3 с обязательным клиентским сертификатом")
    void shouldReadFileUsingMutualTls(@TempDir Path dir) throws Exception {
        String password = "test-only";
        Path path = dir.resolve("test.p12");
        HttpsServer server = TestS3Server.mutualTls(path, password, DATA);
        Map<String, Object> options = new HashMap<>(Map.of(
                "s3.ssl.enabled", true,
                "s3.ssl.key-store-location", path.toString(),
                "s3.ssl.key-store-password", password,
                "s3.ssl.trust-store-location", path.toString(),
                "s3.ssl.trust-store-password", password));
        addNode(options, 0, "eu", "https://127.0.0.1:" + server.getAddress().getPort(), "eu-west-1", 1);
        options.remove("s3.nodes[0].buckets.REPORT_TEMPLATE");
        try (AnnotationConfigApplicationContext context = connect(options)) {
            FileService files = context.getBean(VkodObjectStorage.class).files();
            assertArrayEquals(DATA, files.get("reports", "key"));
        } finally {
            server.stop(0);
        }
    }
}
