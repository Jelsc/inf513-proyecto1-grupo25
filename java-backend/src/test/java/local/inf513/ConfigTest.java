package local.inf513;

import local.inf513.config.Config;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ConfigTest {
    @TempDir Path directory;

    @Test
    void environmentOverridesPropertiesFileAndMissingCredentialsHaveNoDefaults() throws Exception {
        Path properties = directory.resolve("config.properties");
        Files.writeString(properties, "DB_HOST=properties-db\nDB_PASSWORD=file-secret\nAPP_ENV=testing\n");
        Config config = Config.load(properties,
                Map.of("DB_HOST", "environment-db", "DB_PASSWORD", "environment-secret"));

        assertEquals("environment-db", config.required("DB_HOST"));
        assertEquals("environment-secret", config.required("DB_PASSWORD"));
        assertEquals("testing", config.required("APP_ENV"));
        assertThrows(IllegalStateException.class, () -> config.required("DB_USERNAME"));

        Config blankOverride = Config.load(properties, Map.of("DB_PASSWORD", ""));
        assertThrows(IllegalStateException.class, () -> blankOverride.required("DB_PASSWORD"));
        Config invalidPollRate = Config.load(properties, Map.of("P1_POP_POLL_INTERVAL_SECONDS", "9"));
        assertThrows(IllegalStateException.class,
                () -> invalidPollRate.integer("P1_POP_POLL_INTERVAL_SECONDS", 30, 10, 86_400));
    }
}
