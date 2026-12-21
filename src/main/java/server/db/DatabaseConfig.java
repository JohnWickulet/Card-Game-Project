package server.db;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * Loads PostgreSQL connection settings from system environment variables,
 * falling back to a local ".env" file in the project root.
 */
public record DatabaseConfig(
        String url,
        String user,
        String password,
        int maxPoolSize
) {
    private static final int DEFAULT_MAX_POOL_SIZE = 10;

    public static DatabaseConfig load() {
        return load(Path.of(".env"));
    }

    public static DatabaseConfig load(Path envFilePath) {
        Map<String, String> dotEnv = parseDotEnv(envFilePath);

        String url = requireSetting("DB_URL", dotEnv);
        String user = requireSetting("DB_USER", dotEnv);
        String password = requireSetting("DB_PASSWORD", dotEnv);

        String rawPoolSize = getSetting("DB_MAX_POOL_SIZE", dotEnv);
        int poolSize = DEFAULT_MAX_POOL_SIZE;
        if (rawPoolSize != null && !rawPoolSize.isBlank()) {
            try {
                poolSize = Integer.parseInt(rawPoolSize.trim());
                if (poolSize < 1) {
                    throw new IllegalStateException("DB_MAX_POOL_SIZE must be >= 1, got: " + poolSize);
                }
            } catch (NumberFormatException e) {
                throw new IllegalStateException("Invalid DB_MAX_POOL_SIZE value: " + rawPoolSize, e);
            }
        }

        return new DatabaseConfig(url, user, password, poolSize);
    }

    private static String requireSetting(String key, Map<String, String> dotEnv) {
        String value = getSetting(key, dotEnv);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(
                    "Missing required database setting '" + key + "'. "
                            + "Copy .env.example to .env in the project root (or set environment variables)."
            );
        }
        return value;
    }

    private static String getSetting(String key, Map<String, String> dotEnv) {
        String fromEnv = System.getenv(key);
        if (fromEnv != null && !fromEnv.isBlank()) {
            return fromEnv.trim();
        }
        return dotEnv.get(key);
    }

    private static Map<String, String> parseDotEnv(Path envFilePath) {
        Map<String, String> values = new HashMap<>();
        if (!Files.exists(envFilePath)) {
            return values;
        }

        try {
            for (String rawLine : Files.readAllLines(envFilePath)) {
                String line = rawLine.trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                int eqIndex = line.indexOf('=');
                if (eqIndex <= 0) {
                    continue;
                }
                String key = line.substring(0, eqIndex).trim();
                String value = stripQuotes(line.substring(eqIndex + 1).trim());
                values.put(key, value);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read " + envFilePath.toAbsolutePath(), e);
        }

        return values;
    }

    private static String stripQuotes(String value) {
        if (value.length() >= 2) {
            char first = value.charAt(0);
            char last = value.charAt(value.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return value.substring(1, value.length() - 1);
            }
        }
        return value;
    }
}
