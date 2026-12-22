# vkod-storage

Стартер для работы с S3-совместимыми хранилищами в приложениях на Spring Boot 3.5.16 и Java 21. Использует синхронный клиент AWS SDK v2 и отдельный Circuit Breaker для каждой ноды. Записывает файлы на все доступные ноды и читает с первой ноды, вернувшей файл.

[История изменений](CHANGELOG.md)

## Подключение

Для локальной сборки выполните `mvn install` в каталоге стартера. Добавьте зависимость в `pom.xml` приложения.

```xml
<dependency>
    <groupId>ru.vtb.vkod.platform2</groupId>
    <artifactId>vkod-storage</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

Spring Boot подключает стартер автоматически. Пример сервиса с внедрением `VkodObjectStorage` через конструктор использует ключ `FILES` из [примера конфигурации](examples/application-files.yml).

```java
import org.springframework.stereotype.Service;
import ru.vtb.vkod.platform2.storage.facade.VkodObjectStorage;

@Service
class DocumentService {
    private final VkodObjectStorage storage;

    DocumentService(VkodObjectStorage storage) {
        this.storage = storage;
    }

    void save(String key, byte[] data) {
        storage.files().put("FILES", key, data);
    }

    byte[] load(String key) {
        return storage.files().get("FILES", key);
    }
}
```

## Выбор бакета

Первый аргумент всех методов `FileService` — непустой `String bucket`. В одном приложении можно использовать и ключи, и физические имена бакетов. Каждая нода ищет ключ в своей `map` из `s3.nodes.<имя>.buckets`. Если ключ найден, нода использует соответствующее имя бакета. Иначе стартер передаёт строку в S3 без изменений.

Набор ключей должен совпадать на всех нодах. Физические имена для одного ключа могут различаться. Если сервис передаёт только физические имена, секцию `buckets` можно опустить на всех нодах.

```java
// Пример для локального стенда MinIO из examples/application-local.yml
FileService files = storage.files();
files.put("GENERATED_REPORT", key, bytes); // eu-generated-report и us-generated-report
files.put("shared-templates", key, bytes); // одно имя на двух нодах
byte[] copy = files.get("shared-templates", key);
```

Если имя совпадает с ключом, приоритет у ключа. Опечатка может адресовать другой существующий бакет.

Стартер не выполняет дополнительный HEAD перед записью или чтением. Если бакета нет ни на одной ноде, PUT и GET выбрасывают `StorageException`. Если бакета нет только на одной ноде, действует обычная политика отказоустойчивости.

## Операции с файлами

Получите `FileService` через `storage.files()` или внедрите его в конструктор. Параметр `key` — ключ объекта внутри бакета, например `documents/manual.pdf`.

| Операция | Вызов |
|---|---|
| Записать массив байтов | `files.put(bucket, key, bytes)` |
| Загрузить файл из источника | `files.put(bucket, key, source, length, contentType)` |
| Прочитать файл в память | `byte[] data = files.get(bucket, key)` |
| Открыть поток с метаданными | `FileDownload file = files.getStream(bucket, key)` |
| Проверить наличие бакета | `files.bucketExists(bucket)` |
| Проверить наличие объекта | `files.fileExists(bucket, key)` |
| Удалить объект | `files.delete(bucket, key)` |

### Потоковая загрузка и чтение

Для загрузки передайте `InputStreamSource`, например `FileSystemResource`. Стартер открывает поток заново для каждой ноды. Источник должен каждый раз возвращать одинаковые данные, а длина в байтах должна совпадать с переданным размером. Если MIME-тип не указан, стартер использует `application/octet-stream`.

```java
FileSystemResource source = new FileSystemResource(path);
files.put(bucket, key, source, source.contentLength(), "application/pdf");
```

Метод `getStream` возвращает `ru.vtb.vkod.platform2.storage.dto.FileDownload` с потоком, типом содержимого и размером файла. После чтения закройте его через `try-with-resources`.

```java
try (FileDownload file = files.getStream(bucket, key)) {
    file.stream().transferTo(outputStream);
}
```

## Локальный запуск

Compose и Testcontainers используют `firstfinger/minio:1.7.3`. В каталоге стартера выполните `docker compose up -d` и `docker compose wait init`. После проверки готовности init создаёт три бакета на каждой ноде. Именованные volumes сохраняют данные после остановки. Стенд работает на 127.0.0.1 по HTTP, учётные данные только для локального запуска.

| Нода | API | Консоль | Логин | Пароль |
|---|---|---|---|---|
| eu | 9000 | [9001](http://127.0.0.1:9001) | key-eu | secret-eu |
| us | 9002 | [9003](http://127.0.0.1:9003) | key-us | secret-us |

Скопируйте [application-local.yml](examples/application-local.yml) в рабочий каталог приложения и запустите его с аргументом `--spring.config.additional-location=file:./application-local.yml`. Проверьте, что активный профиль задаёт только локальные узлы в `s3.nodes`.

- `mvn test` требует запущенный Docker и keytool из JDK. Testcontainers стартует две временные ноды с динамическими портами, профиль test загружает src/test/resources/application-test.yml. Compose запускать для тестов не нужно.
- `mvn "-Dtest=S3FileServiceTest,StorageTest" test` запускает проверки без Docker, включая mTLS.
- Для проверки отказа сохраните объект, выполните `docker compose stop s3-a` и прочитайте его снова. Верните узел через `docker compose start s3-a`.
- `docker compose stop` останавливает стенд.

## Настройки S3 и mTLS

В [примере конфигурации](examples/application-s3.yml) каждый ключ в `s3.nodes` задаёт имя узла и его Circuit Breaker. Для одной ноды достаточно одной записи. Укажите адрес, регион подписи и приоритет чтения.

```yaml
s3:
  nodes:
    primary:
      endpoint: https://s3.example.com
      region: us-east-1
      priority: 1
    second:
      endpoint: https://s3.example.com
      region: us-west-1
      priority: 2
```

Ключи доступа можно предоставить отдельно. Например, в дополнительном YAML, который загружает Spring через `spring.config.import`, задайте следующие свойства.

```yaml
s3.nodes.primary.access-key: ${S3_PRIMARY_ACCESS_KEY}
s3.nodes.primary.secret-key: ${S3_PRIMARY_SECRET_KEY}
s3.nodes.second.access-key: ${S3_SECOND_ACCESS_KEY}
s3.nodes.second.secret-key: ${S3_SECOND_SECRET_KEY}
```

Spring объединяет свойства по имени узла. Для одинаковых адресов стартер создаёт отдельные клиенты. Если оба имени указывают на один и тот же бакет в одном хранилище, PUT и DELETE могут выполняться дважды. Такая конфигурация сама по себе не создаёт независимых копий.

Настройки `s3.ssl` общие. Значение `s3.enabled=false` отключает автоконфигурацию.

`S3Config` создаёт бин `s3Nodes` типа `List<NodeClient>`. Для каждого узла `S3ClientFactory` собирает отдельный клиент, а `vkodStorageCircuitBreakerRegistry` выдаёт Circuit Breaker по имени узла. `S3FileServiceImpl` получает отсортированный список и закрывает клиентов при остановке приложения.

При `s3.ssl.enabled=true` укажите пути к файлам PKCS#12. Keystore должен содержать закрытый ключ и цепочку клиентского сертификата. Пароль ключа должен совпадать с паролем keystore. Truststore содержит доверенные сертификаты для проверки серверов. Настройки действуют только на HTTP-клиенты стартера. С выключенным mTLS для HTTPS используется стандартная проверка TLS.

## Поведение при сбоях

- PUT последовательно обходит все узлы через их Circuit Breaker, даже после первой успешной записи. Достаточно подтверждения от одного узла. При частичном успехе стартер пишет в журнал предупреждение с именами узлов, не подтвердивших запись. Фоновой досинхронизации нет.
- GET через `get` идёт по возрастанию `priority` до первого полностью прочитанного объекта. При равном приоритете сохраняется порядок, в котором Spring собрал map. Для предсказуемого порядка между несколькими файлами задайте разные приоритеты. После любой ошибки вызова узла, включая 404, 503, таймаут или отказ открытого Circuit Breaker, стартер пробует следующий узел.
- `getStream` переключает узлы до открытия потока. При обрыве во время чтения уже выданного потока вызывающий код получает ошибку ввода-вывода. Повторное скачивание нужно начинать заново.
- `bucketExists` и `fileExists` выполняют HEAD до первого успеха. Только 404 от всех узлов означает `false`. Если успеха нет и хотя бы один ответ отличается от 404, возникает `StorageException`.
- DELETE обходит все узлы и требует подтверждения от каждого. При частичном удалении `StorageException.failures()` содержит ошибки по имени узла. Ответ 404 с кодом NoSuchKey допустим, NoSuchBucket и неопределённый 404 считаются ошибками. Отката нет, уцелевшие копии могут читаться. Повторите удаление после восстановления узлов.
- Если все узлы отказали, PUT и GET выбрасывают `StorageException`. Метод `failures()` возвращает причины по имени ноды. После частичной перезаписи первая доступная копия может быть старой. Предпочтительны уникальные ключи для каждой версии файла.
- Применяются сетевые таймауты SDK, общий лимит времени операции стартер не задаёт. SDK делает одну попытку. При последовательном обходе время ожидания суммируется. Для больших файлов используйте потоковые методы. Байтовые методы держат файл в памяти.
- Circuit Breaker общий для всех операций одного узла. Окно 10 вызовов, минимум 5, порог ошибок 50 %. Через 30 секунд допускаются два пробных вызова. Ошибки S3 4xx кроме 408 и 429 не влияют на статистику. Для изменения правил определите бин CircuitBreakerConfig с именем `vkodStorageCircuitBreakerConfig`.
