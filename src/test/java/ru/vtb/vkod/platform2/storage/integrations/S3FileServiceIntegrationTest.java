package ru.vtb.vkod.platform2.storage.integrations;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;
import java.util.UUID;

import ru.vtb.vkod.platform2.storage.client.NodeClient;
import ru.vtb.vkod.platform2.storage.dto.FileDownload;
import ru.vtb.vkod.platform2.storage.exceptions.StorageException;
import ru.vtb.vkod.platform2.storage.facade.VkodObjectStorage;
import ru.vtb.vkod.platform2.storage.service.FileService;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(classes = StorageTest.App.class)
@ActiveProfiles("test")
class S3FileServiceIntegrationTest extends BaseContainersTest {

    private static final String BUCKET_KEY = "GENERATED_REPORT";

    @Autowired
    private VkodObjectStorage storage;

    @Autowired
    @Qualifier("s3Nodes")
    private List<NodeClient> nodes;

    @Test
    @DisplayName("Чтение и запись по общему физическому имени на обеих нодах")
    void shouldUseEntityBucketName() {
        FileService files = storage.files();
        String bucketName = "shared-templates";
        String key = UUID.randomUUID().toString();
        byte[] content = {4, 5, 6};

        files.put(bucketName, key, content);
        try {
            assertArrayEquals(content, files.get(bucketName, key));
            for (NodeClient node : nodes) {
                assertArrayEquals(content, node.s3Client().getObjectAsBytes(request ->
                        request.bucket(bucketName).key(key)).asByteArray());
            }
        } finally {
            files.delete(bucketName, key);
        }
        assertFalse(files.fileExists(bucketName, key));
    }

    @Test
    @DisplayName("Если бакета нет на обеих нодах, HEAD возвращает false, а PUT и GET завершаются ошибкой")
    void shouldReportMissingBucket() {
        FileService files = storage.files();
        String bucket = "missing-" + UUID.randomUUID();

        assertFalse(files.bucketExists(bucket));
        StorageException failure = assertThrows(StorageException.class,
                () -> files.put(bucket, "key", new byte[]{1}));
        assertEquals(2, failure.failures().size());
        assertThrows(StorageException.class, () -> files.get(bucket, "key"));
    }

    @Test
    @DisplayName("Один ключ адресует разные физические бакеты на двух узлах")
    void shouldWriteToBothBuckets() {
        String key = UUID.randomUUID().toString();
        byte[] content = {1, 2, 3};
        FileService files = storage.files();
        files.put(BUCKET_KEY, key, content);
        try {
            assertEquals(2, nodes.size());
            for (NodeClient node : nodes) {
                byte[] copy = node.s3Client().getObjectAsBytes(request ->
                        request.bucket(node.name() + "-generated-report").key(key)).asByteArray();
                assertArrayEquals(content, copy);
            }
        } finally {
            files.delete(BUCKET_KEY, key);
        }
        assertFalse(files.fileExists(BUCKET_KEY, key));
    }

    @Test
    @DisplayName("Потоковая загрузка и чтение с метаданными")
    void shouldStreamFile() throws IOException {
        FileService files = storage.files();
        String key = UUID.randomUUID().toString();
        byte[] content = new byte[256 * 1024];
        content[content.length - 1] = 42;

        assertTrue(files.bucketExists(BUCKET_KEY));
        files.put(BUCKET_KEY, key, () -> new ByteArrayInputStream(content), content.length, "application/pdf");
        try (FileDownload file = files.getStream(BUCKET_KEY, key)) {
            assertTrue(files.fileExists(BUCKET_KEY, key));
            assertEquals("application/pdf", file.contentType());
            assertEquals((long) content.length, file.contentLength());
            assertArrayEquals(content, file.stream().readAllBytes());
        } finally {
            files.delete(BUCKET_KEY, key);
        }
    }
}
