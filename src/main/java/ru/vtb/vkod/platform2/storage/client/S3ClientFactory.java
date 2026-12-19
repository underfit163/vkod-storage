package ru.vtb.vkod.platform2.storage.client;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.retries.StandardRetryStrategy;
import software.amazon.awssdk.services.s3.S3Client;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Collections;

import ru.vtb.vkod.platform2.storage.config.properties.S3Properties;
import ru.vtb.vkod.platform2.storage.config.properties.S3Properties.NodeConfig;

public final class S3ClientFactory {

    private final UrlConnectionHttpClient.Builder http;

    public S3ClientFactory(S3Properties properties) throws GeneralSecurityException, IOException {
        http = UrlConnectionHttpClient.builder();
        if (properties.ssl().enabled()) {
            configureMtls(http, properties.ssl());
        }
    }

    public S3Client build(NodeConfig node) {
        StaticCredentialsProvider credentials = StaticCredentialsProvider.create(
                AwsBasicCredentials.create(node.accessKey(), node.secretKey()));
        return S3Client.builder()
                .endpointOverride(node.endpoint())
                .region(Region.of(node.region()))
                .credentialsProvider(credentials)
                .forcePathStyle(true)
                .serviceConfiguration(s3 -> s3.chunkedEncodingEnabled(false))
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .httpClientBuilder(http)
                .overrideConfiguration(config -> config.retryStrategy(StandardRetryStrategy.builder().maxAttempts(1).build()))
                .build();
    }

    private static void configureMtls(UrlConnectionHttpClient.Builder http, S3Properties.Ssl ssl)
            throws GeneralSecurityException, IOException {
        KeyStore keys = load(ssl.keyStoreLocation(), ssl.keyStorePassword());
        boolean hasPrivateKey = false;
        for (String alias : Collections.list(keys.aliases())) {
            if (keys.entryInstanceOf(alias, KeyStore.PrivateKeyEntry.class)) {
                hasPrivateKey = true;
                break;
            }
        }
        if (!hasPrivateKey) {
            throw new GeneralSecurityException("No client private key in s3.ssl.key-store-location");
        }
        KeyManagerFactory keyManagerFactory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagerFactory.init(keys, ssl.keyStorePassword().toCharArray());
        TrustManagerFactory trustManagerFactory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManagerFactory.init(load(ssl.trustStoreLocation(), ssl.trustStorePassword()));
        http.tlsKeyManagersProvider(keyManagerFactory::getKeyManagers)
                .tlsTrustManagersProvider(trustManagerFactory::getTrustManagers);
    }

    private static KeyStore load(String location, String password) throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream input = Files.newInputStream(Path.of(location))) {
            store.load(input, password.toCharArray());
        }
        return store;
    }
}
