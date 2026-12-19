package ru.vtb.vkod.platform2.storage.dto;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;

public record FileDownload(InputStream stream, String contentType, Long contentLength) implements Closeable {

    @Override
    public void close() throws IOException {
        stream.close();
    }
}
