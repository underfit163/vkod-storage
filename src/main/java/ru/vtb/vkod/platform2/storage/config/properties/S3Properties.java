package ru.vtb.vkod.platform2.storage.config.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.Assert;

import java.net.URI;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Настройки подключения к S3.
 *
 * @param nodes узлы S3 по имени. Адреса узлов могут совпадать. Запись идёт на все узлы, чтение — по приоритету.
 * @param ssl общие настройки клиентского сертификата и доверенных сертификатов для всех узлов.
 */
@ConfigurationProperties(prefix = "s3")
public record S3Properties(Map<String, NodeConfig> nodes, @DefaultValue Ssl ssl) {

    public S3Properties {
        Assert.notEmpty(nodes, "s3.nodes is required");
        nodes = Collections.unmodifiableMap(new LinkedHashMap<>(nodes));
        Set<String> bucketKeys = nodes.values().iterator().next().buckets().keySet();
        nodes.forEach((name, node) -> {
            Assert.hasText(name, "S3 node name is required");
            Assert.isTrue(node.buckets().keySet().equals(bucketKeys),
                    "All nodes must define the same bucket keys. Check node " + name);
            Assert.isTrue(!ssl.enabled() || "https".equalsIgnoreCase(node.endpoint().getScheme()),
                    "mTLS requires HTTPS for node " + name);
        });
    }

    /**
     * Настройки отдельного узла S3.
     *
     * @param endpoint адрес S3 с протоколом HTTP или HTTPS. Для mTLS требуется HTTPS.
     * @param region регион для подписи запросов.
     * @param accessKey идентификатор ключа доступа к узлу.
     * @param secretKey секретный ключ для подписи запросов.
     * @param priority приоритет чтения. Меньшее значение проверяется первым, при равенстве сохраняется порядок привязки Spring.
     * @param buckets соответствие ключей физическим именам бакетов. При отсутствии ключа используется переданное имя.
     */
    public record NodeConfig(URI endpoint, String region, String accessKey,
                             String secretKey, int priority, Map<String, String> buckets) {

        public NodeConfig {
            Assert.notNull(endpoint, "Missing endpoint");
            Assert.isTrue(endpoint.getHost() != null && ("https".equalsIgnoreCase(endpoint.getScheme())
                    || "http".equalsIgnoreCase(endpoint.getScheme())), "Invalid HTTP(S) endpoint");
            Assert.isTrue(endpoint.getUserInfo() == null && endpoint.getQuery() == null && endpoint.getFragment() == null,
                    "Endpoint must not contain credentials, query or fragment");
            Assert.hasText(region, "Missing region");
            Assert.hasText(accessKey, "Missing access-key");
            Assert.hasText(secretKey, "Missing secret-key");
            buckets = buckets == null ? Map.of() : Map.copyOf(buckets);
            buckets.forEach((key, value) -> {
                Assert.hasText(key, "Empty bucket key");
                Assert.hasText(value, "Empty bucket name for key " + key);
            });
        }

        @Override
        public String toString() {
            return "NodeConfig[region=" + region + ", priority=" + priority + "]";
        }
    }

    /**
     * Настройки взаимной TLS-аутентификации.
     *
     * @param enabled включает mTLS для всех узлов. По умолчанию mTLS выключен.
     * @param keyStoreLocation путь к файлу PKCS#12 с закрытым ключом и цепочкой сертификатов клиента.
     * @param keyStorePassword общий пароль хранилища и закрытого ключа клиента.
     * @param trustStoreLocation путь к файлу PKCS#12 с доверенными сертификатами для проверки серверов.
     * @param trustStorePassword пароль хранилища доверенных сертификатов.
     */
    public record Ssl(boolean enabled, String keyStoreLocation, String keyStorePassword,
                      String trustStoreLocation, String trustStorePassword) {
        public Ssl {
            if (enabled) {
                Assert.hasText(keyStoreLocation, "Missing s3.ssl.key-store-location");
                Assert.hasText(keyStorePassword, "Missing s3.ssl.key-store-password");
                Assert.hasText(trustStoreLocation, "Missing s3.ssl.trust-store-location");
                Assert.hasText(trustStorePassword, "Missing s3.ssl.trust-store-password");
            }
        }

        @Override
        public String toString() {
            return "Ssl[enabled=" + enabled + "]";
        }
    }
}
