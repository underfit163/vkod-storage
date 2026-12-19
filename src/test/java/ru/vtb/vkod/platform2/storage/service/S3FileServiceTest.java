package ru.vtb.vkod.platform2.storage.service;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.net.URI;
import java.util.List;
import java.util.Map;

import ru.vtb.vkod.platform2.storage.client.NodeClient;
import ru.vtb.vkod.platform2.storage.config.Resilience4jConfig;
import ru.vtb.vkod.platform2.storage.exceptions.StorageException;
import ru.vtb.vkod.platform2.storage.service.impl.S3FileServiceImpl;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class S3FileServiceTest {

    private static final byte[] DATA = {1, 2, 3};
    private static final GetObjectRequest GET = GetObjectRequest.builder().bucket("reports").key("key").build();

    @Mock
    private S3Client first;
    @Mock
    private S3Client second;
    @Mock
    private S3Client third;

    @Test
    @DisplayName("Достаточно одной записи, остальные узлы опрашиваются до открытия их Circuit Breaker")
    void shouldSucceedWhenOnlySecondNodeAcceptsWrite() {
        FileService service = createService();
        when(first.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenThrow(S3Exception.builder().statusCode(503).build());
        when(third.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenThrow(SdkClientException.create("Connection timed out"));

        for (int i = 0; i < 6; i++) {
            assertDoesNotThrow(() -> service.put("REPORT_TEMPLATE", "key", DATA));
        }

        verify(first, times(5)).putObject(any(PutObjectRequest.class), any(RequestBody.class));
        verify(second, times(6)).putObject(any(PutObjectRequest.class), any(RequestBody.class));
        verify(third, times(5)).putObject(any(PutObjectRequest.class), any(RequestBody.class));
    }

    @Test
    @DisplayName("Если запись не подтвердил ни один узел, возвращаются все причины отказа")
    void shouldFailWhenAllWritesFail() {
        FileService service = createService();
        for (S3Client client : List.of(first, second, third)) {
            when(client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                    .thenThrow(S3Exception.builder().statusCode(503).build());
        }

        StorageException error = assertThrows(StorageException.class,
                () -> service.put("REPORT_TEMPLATE", "key", DATA));
        assertEquals(3, error.failures().size());
    }

    @Test
    @DisplayName("После ошибки сервера и сетевого сбоя файл читается с третьего узла")
    void shouldReadAfterServerAndNetworkFailures() {
        FileService service = createService();
        when(first.getObjectAsBytes(GET)).thenThrow(S3Exception.builder().statusCode(503).build());
        when(second.getObjectAsBytes(GET)).thenThrow(SdkClientException.create("Connection timed out"));
        when(third.getObjectAsBytes(GET)).thenReturn(ResponseBytes.fromByteArray(GetObjectResponse.builder().build(), DATA));

        assertArrayEquals(DATA, service.get("REPORT_TEMPLATE", "key"));
        verify(first).getObjectAsBytes(GET);
        verify(second).getObjectAsBytes(GET);
    }

    @Test
    @DisplayName("После 404 чтение продолжается до первого успеха без отключения узла")
    void shouldStopReadingAtFirstSuccess() {
        FileService service = createService();
        when(first.getObjectAsBytes(GET)).thenThrow(S3Exception.builder().statusCode(404).build());
        when(second.getObjectAsBytes(GET)).thenReturn(ResponseBytes.fromByteArray(GetObjectResponse.builder().build(), DATA));

        for (int i = 0; i < 6; i++) {
            assertArrayEquals(DATA, service.get("REPORT_TEMPLATE", "key"));
        }

        verify(first, times(6)).getObjectAsBytes(GET);
        verifyNoInteractions(third);
    }

    @Test
    @DisplayName("Если файл недоступен, исключение содержит ошибки всех узлов")
    void shouldReportAllReadFailures() {
        FileService service = createService();
        for (S3Client client : List.of(first, second, third)) {
            when(client.getObjectAsBytes(GET)).thenThrow(S3Exception.builder().statusCode(500).build());
        }

        StorageException error = assertThrows(StorageException.class, () -> service.get("REPORT_TEMPLATE", "key"));
        assertEquals(3, error.failures().size());
    }

    @Test
    @DisplayName("При частичном удалении возвращаются ошибки, все узлы получают запрос")
    void shouldRequireEveryNodeToConfirmDeletion() {
        DeleteObjectRequest request = DeleteObjectRequest.builder().bucket("reports").key("key").build();
        when(second.deleteObject(request)).thenThrow(S3Exception.builder().statusCode(503).build());

        StorageException error = assertThrows(StorageException.class,
                () -> createService().delete("REPORT_TEMPLATE", "key"));

        assertEquals(1, error.failures().size());
        assertTrue(error.failures().containsKey("b"));
        verify(first).deleteObject(request);
        verify(third).deleteObject(request);
    }

    @Test
    @DisplayName("Объект отсутствует только при 404 от всех узлов")
    void shouldDistinguishMissingObjectFromUnavailableNode() {
        FileService service = createService();
        HeadObjectRequest request = HeadObjectRequest.builder().bucket("reports").key("key").build();
        RuntimeException missing = S3Exception.builder().statusCode(404).build();
        when(first.headObject(request)).thenThrow(missing);
        when(second.headObject(request)).thenThrow(missing);
        when(third.headObject(request)).thenThrow(missing).thenThrow(S3Exception.builder().statusCode(403).build());

        assertFalse(service.fileExists("REPORT_TEMPLATE", "key"));
        assertThrows(StorageException.class, () -> service.fileExists("REPORT_TEMPLATE", "key"));
    }

    @Test
    @DisplayName("Проверка бакета переходит к следующей ноде")
    void shouldResolveAliasAndFindBucketOnSecondNode() {
        FileService service = createService();
        HeadBucketRequest request = HeadBucketRequest.builder().bucket("reports").build();
        when(first.headBucket(request)).thenThrow(S3Exception.builder().statusCode(404).build());

        assertTrue(service.bucketExists("REPORT_TEMPLATE"));
        verify(second).headBucket(request);
        verifyNoInteractions(third);
    }

    @Test
    @DisplayName("При удалении допускается только отсутствие объекта, но не бакета")
    void shouldIgnoreOnlyMissingKey() {
        FileService files = createService();
        DeleteObjectRequest request = DeleteObjectRequest.builder().bucket("reports").key("key").build();
        when(first.deleteObject(request)).thenThrow(NoSuchKeyException.builder().statusCode(404).build())
                .thenThrow(NoSuchBucketException.builder().statusCode(404).build())
                .thenThrow(S3Exception.builder().statusCode(404).build());

        assertDoesNotThrow(() -> files.delete("REPORT_TEMPLATE", "key"));
        assertThrows(StorageException.class, () -> files.delete("REPORT_TEMPLATE", "key"));
        assertThrows(StorageException.class, () -> files.delete("REPORT_TEMPLATE", "key"));
    }

    @Test
    @DisplayName("Пустые значения bucket отклоняются до вызова S3")
    void shouldValidateBucketBeforeCallingNodes() {
        FileService files = createService();
        for (String invalid : new String[]{null, "", " "}) {
            assertThrows(IllegalArgumentException.class, () -> files.put(invalid, "key", DATA));
            assertThrows(IllegalArgumentException.class, () -> files.get(invalid, "key"));
        }
        verifyNoInteractions(first, second, third);
    }

    @Test
    @DisplayName("Сбой закрытия не мешает закрыть остальные клиенты и не скрывает ошибку запуска")
    void shouldCloseEveryClient() {
        doThrow(new IllegalStateException("close")).when(first).close();
        IllegalStateException startup = new IllegalStateException("startup");
        NodeClient.closeAll(List.of(node("a", first), node("b", second)), startup);
        assertEquals(1, startup.getSuppressed().length);
        verify(second).close();
        assertThrows(IllegalStateException.class, () -> createService().close());
        verify(third).close();
    }

    @Test
    @DisplayName("Spring закрывает клиентов при регистрации бина по интерфейсу")
    void shouldCloseClientsWhenContextStops() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(FileService.class, this::createService);
            context.refresh();
        }
        verify(first).close();
        verify(second).close();
        verify(third).close();
    }

    @Test
    @DisplayName("Физическое имя из сущности используется на всех узлах без подстановки ключа")
    void shouldUseSharedBucketName() {
        FileService files = createService();
        when(first.getObjectAsBytes(GET)).thenReturn(ResponseBytes.fromByteArray(GetObjectResponse.builder().build(), DATA));
        files.put("reports", "key", DATA);
        assertArrayEquals(DATA, files.get("reports", "key"));
        for (S3Client client : List.of(first, second, third)) {
            verify(client).putObject(org.mockito.ArgumentMatchers.<PutObjectRequest>argThat(
                    request -> "reports".equals(request.bucket())), any(RequestBody.class));
        }
    }

    private S3FileServiceImpl createService() {
        return new S3FileServiceImpl(List.of(node("a", first), node("b", second), node("c", third)));
    }

    private NodeClient node(String name, S3Client client) {
        CircuitBreaker breaker = CircuitBreaker.of(name, new Resilience4jConfig().vkodStorageCircuitBreakerConfig());
        return new NodeClient(name, URI.create("https://" + name), client, breaker, 1, Map.of("REPORT_TEMPLATE", "reports"));
    }
}
