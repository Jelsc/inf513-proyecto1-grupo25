package local.inf513.config;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

/**
 * Loads optional config.properties first, then lets environment variables
 * override it. Secrets are never logged and are never supplied as defaults.
 */
public final class Config {
    private final Properties properties = new Properties();
    private final Map<String, String> environment;

    private Config(Path file, Map<String, String> environment) {
        this.environment = Map.copyOf(environment);
        if (Files.exists(file)) {
            try (InputStream input = Files.newInputStream(file)) {
                properties.load(input);
            } catch (IOException exception) {
                throw new IllegalStateException("Unable to read configuration file");
            }
        } else if (!file.equals(Path.of("config.properties"))
                && environment.containsKey("P1_CONFIG_FILE")) {
            throw new IllegalStateException("Configured properties file does not exist");
        }
    }

    public static Config load() {
        Map<String, String> environment = System.getenv();
        String configuredPath = environment.getOrDefault("P1_CONFIG_FILE", "config.properties");
        return new Config(Path.of(configuredPath), environment);
    }

    public static Config load(Path file, Map<String, String> environment) {
        return new Config(file, environment);
    }

    public String get(String key) {
        if (environment.containsKey(key)) return environment.get(key);
        String fromFile = properties.getProperty(key);
        return fromFile;
    }

    public String getOrDefault(String key, String nonSecretDefault) {
        String value = get(key);
        return value == null ? nonSecretDefault : value;
    }

    public String required(String key) {
        String value = get(key);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Required configuration is missing: " + key);
        }
        return value;
    }

    public int integer(String key, int fallback, int minimum, int maximum) {
        String configured = get(key);
        if (configured == null) return fallback;
        try {
            int value = Integer.parseInt(configured);
            if (value < minimum || value > maximum) {
                throw new IllegalStateException(key + " is outside its allowed range");
            }
            return value;
        } catch (NumberFormatException exception) {
            throw new IllegalStateException(key + " must be an integer");
        }
    }

    public boolean bool(String key, boolean fallback) {
        String configured = get(key);
        if (configured == null) return fallback;
        if (configured.equalsIgnoreCase("true")) return true;
        if (configured.equalsIgnoreCase("false")) return false;
        throw new IllegalStateException(key + " must be true or false");
    }
}
