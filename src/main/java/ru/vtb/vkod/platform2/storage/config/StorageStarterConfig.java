package ru.vtb.vkod.platform2.storage.config;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Import;

@AutoConfiguration
@ConditionalOnProperty(prefix = "s3", name = "enabled", matchIfMissing = true)
@Import({Resilience4jConfig.class, S3Config.class})
public class StorageStarterConfig {
}
