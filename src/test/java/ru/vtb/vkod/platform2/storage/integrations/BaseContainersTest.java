package ru.vtb.vkod.platform2.storage.integrations;

import org.junit.jupiter.api.BeforeAll;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@Testcontainers(parallel = true)
abstract class BaseContainersTest {

    private static final DockerImageName IMAGE = DockerImageName.parse(
            "firstfinger/minio:1.7.3");

    @Container
    private static final GenericContainer<?> EU = minio("eu", "eu-west-1");

    @Container
    private static final GenericContainer<?> US = minio("us", "us-east-1");

    private static GenericContainer<?> minio(String name, String region) {
        return new GenericContainer<>(IMAGE)
                .withEnv("MINIO_ROOT_USER", "key-" + name)
                .withEnv("MINIO_ROOT_PASSWORD", "secret-" + name)
                .withEnv("MINIO_SITE_REGION", region)
                .withCommand("minio", "server", "/data", "--console-address", ":9001")
                .withExposedPorts(9000)
                .waitingFor(Wait.forHttp("/minio/health/ready"));
    }

    @DynamicPropertySource
    static void endpoints(DynamicPropertyRegistry registry) {
        registry.add("minio.eu", () -> endpoint(EU));
        registry.add("minio.us", () -> endpoint(US));
    }

    private static String endpoint(GenericContainer<?> node) {
        return "http://" + node.getHost() + ":" + node.getMappedPort(9000);
    }

    @BeforeAll
    static void createBuckets() throws Exception {
        createBuckets(EU, "eu");
        createBuckets(US, "us");
    }

    private static void createBuckets(GenericContainer<?> node, String name) throws Exception {
        ExecResult result = node.execInContainer("sh", "-ec",
                "mc alias set local http://localhost:9000 \"$MINIO_ROOT_USER\" \"$MINIO_ROOT_PASSWORD\" && "
                        + "mc mb --ignore-existing local/" + name + "-report-template local/"
                        + name + "-generated-report local/shared-templates");
        if (result.getExitCode() != 0) {
            throw new IllegalStateException("MinIO setup failed: " + result.getStderr());
        }
    }
}
