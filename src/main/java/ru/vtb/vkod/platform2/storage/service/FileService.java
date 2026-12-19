package ru.vtb.vkod.platform2.storage.service;

import org.springframework.core.io.InputStreamSource;

import ru.vtb.vkod.platform2.storage.dto.FileDownload;

/** The bucket argument is a configured key or, if unmatched, a physical bucket name. */
public interface FileService {

    void put(String bucket, String key, byte[] data);

    void put(String bucket, String key, InputStreamSource source, long length, String contentType);

    byte[] get(String bucket, String key);

    FileDownload getStream(String bucket, String key);

    boolean bucketExists(String bucket);

    boolean fileExists(String bucket, String key);

    void delete(String bucket, String key);
}
