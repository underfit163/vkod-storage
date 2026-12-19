package ru.vtb.vkod.platform2.storage.exceptions;

import java.util.Map;

public final class StorageException extends RuntimeException {

    private final Map<String, RuntimeException> failures;

    public StorageException(String operation, Map<String, RuntimeException> failures) {
        super(operation + " failed on " + failures.keySet());
        this.failures = Map.copyOf(failures);
        failures.values().forEach(this::addSuppressed);
    }

    public Map<String, RuntimeException> failures() {
        return failures;
    }
}
