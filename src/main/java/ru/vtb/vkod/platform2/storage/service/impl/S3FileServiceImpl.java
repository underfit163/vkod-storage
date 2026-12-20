package ru.vtb.vkod.platform2.storage.service.impl;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.InputStreamSource;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.ContentStreamProvider;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import ru.vtb.vkod.platform2.storage.client.NodeClient;
import ru.vtb.vkod.platform2.storage.dto.FileDownload;
import ru.vtb.vkod.platform2.storage.exceptions.StorageException;
import ru.vtb.vkod.platform2.storage.service.FileService;

@Slf4j
public class S3FileServiceImpl implements FileService, AutoCloseable {

    private final List<NodeClient> nodes;

    public S3FileServiceImpl(List<NodeClient> nodes) {
        Assert.notEmpty(nodes, "At least one S3 node is required");
        this.nodes = List.copyOf(nodes);
    }

    @Override
    public void put(String bucket, String key, byte[] data) {
        upload(bucket, key, RequestBody.fromBytes(data));
    }

    @Override
    public void put(String bucket, String key, InputStreamSource source, long length, String contentType) {
        Assert.notNull(source, "File source is required");
        Assert.isTrue(length >= 0, "File length must not be negative");
        String type = StringUtils.hasText(contentType) ? contentType : "application/octet-stream";
        ContentStreamProvider provider = ContentStreamProvider.fromInputStreamSupplier(() -> {
            try {
                return source.getInputStream();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        upload(bucket, key, RequestBody.fromContentProvider(provider, length, type));
    }

    private void upload(String bucket, String key, RequestBody body) {
        Map<String, RuntimeException> failures = executeOnAll(bucket, (client, bucketName) -> {
            PutObjectRequest request = PutObjectRequest.builder()
                    .bucket(bucketName).key(key).contentType(body.contentType()).build();
            return client.putObject(request, body);
        });
        if (failures.size() == nodes.size()) {
            throw new StorageException("PUT", failures);
        }
        if (failures.isEmpty()) {
            log.info("Successfully uploaded S3 object to all nodes. Bucket: {}. Key: {}.", bucket, key);
        } else {
            log.warn("S3 upload partially succeeded. Bucket: {}. Key: {}. Unconfirmed nodes: {}.",
                    bucket, key, failures.keySet());
        }
    }

    @Override
    public byte[] get(String bucket, String key) {
        return firstSuccess("GET", bucket, key, (client, bucketName) ->
                client.getObjectAsBytes(getRequest(bucketName, key)).asByteArrayUnsafe());
    }

    @Override
    public FileDownload getStream(String bucket, String key) {
        ResponseInputStream<GetObjectResponse> stream = firstSuccess("GET", bucket, key,
                (client, bucketName) -> client.getObject(getRequest(bucketName, key)));
        GetObjectResponse response = stream.response();
        return new FileDownload(stream, response.contentType(), response.contentLength());
    }

    @Override
    public boolean bucketExists(String bucket) {
        return exists("HEAD bucket", bucket, null, (client, bucketName) ->
                client.headBucket(HeadBucketRequest.builder().bucket(bucketName).build()));
    }

    @Override
    public boolean fileExists(String bucket, String key) {
        return exists("HEAD object", bucket, key, (client, bucketName) ->
                client.headObject(HeadObjectRequest.builder().bucket(bucketName).key(key).build()));
    }

    @Override
    public void delete(String bucket, String key) {
        Map<String, RuntimeException> failures = executeOnAll(bucket, (client, bucketName) ->
                client.deleteObject(DeleteObjectRequest.builder().bucket(bucketName).key(key).build()));
        failures.values().removeIf(this::isMissingKey);
        if (!failures.isEmpty()) {
            throw new StorageException("DELETE", failures);
        }
        log.info("Successfully completed S3 delete on all nodes. Bucket: {}. Key: {}.", bucket, key);
    }

    private boolean isMissingKey(RuntimeException error) {
        if (!(error instanceof S3Exception s3) || s3.statusCode() != 404) {
            return false;
        }
        return s3 instanceof NoSuchKeyException
                || (s3.awsErrorDetails() != null && "NoSuchKey".equals(s3.awsErrorDetails().errorCode()));
    }

    private boolean exists(String operation, String bucket, String key, BiFunction<S3Client, String, ?> head) {
        try {
            firstSuccess(operation, bucket, key, head);
            return true;
        } catch (StorageException e) {
            if (e.failures().values().stream().allMatch(error -> error instanceof S3Exception s3 && s3.statusCode() == 404)) {
                return false;
            }
            throw e;
        }
    }

    private <T> T firstSuccess(String operation, String bucket, String key, BiFunction<S3Client, String, T> action) {
        Assert.hasText(bucket, "Bucket is required");
        Map<String, RuntimeException> failures = new LinkedHashMap<>();
        for (NodeClient node : nodes) {
            String bucketName = node.buckets().getOrDefault(bucket, bucket);
            T result;
            try {
                result = node.execute(client -> action.apply(client, bucketName));
            } catch (RuntimeException error) {
                failures.put(node.name(), error);
                continue;
            }
            log.debug("S3 {} succeeded. Bucket: {}. Key: {}. Node: {}. Failed nodes: {}.",
                    operation, bucketName, key == null ? "-" : key, node.name(), failures.keySet());
            return result;
        }
        throw new StorageException(operation, failures);
    }

    private Map<String, RuntimeException> executeOnAll(String bucket, BiFunction<S3Client, String, ?> action) {
        Assert.hasText(bucket, "Bucket is required");
        Map<String, RuntimeException> failures = new LinkedHashMap<>();
        for (NodeClient node : nodes) {
            try {
                node.execute(client -> action.apply(client, node.buckets().getOrDefault(bucket, bucket)));
            } catch (RuntimeException error) {
                failures.put(node.name(), error);
            }
        }
        return failures;
    }

    private GetObjectRequest getRequest(String bucketName, String key) {
        return GetObjectRequest.builder().bucket(bucketName).key(key).build();
    }

    @Override
    public void close() {
        nodes.forEach(NodeClient::close);
    }
}
