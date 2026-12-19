package local.inf513;

import local.inf513.command.CommandParser;
import local.inf513.command.PublicCommands;
import local.inf513.email.inbound.EmailEnvelopeDecoder;
import local.inf513.email.inbound.EnvelopeAuthenticator;
import local.inf513.email.pipeline.EmailPipeline;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PostgresInitializationIntegrationTest {
    @Test
    void freshSchemaSupportsJavaAuthEmailLedgerAndMetricTrigger() throws Exception {
        String url = System.getenv("P1_TEST_POSTGRES_URL");
        Assumptions.assumeTrue(url != null && !url.isBlank(), "Disposable PostgreSQL test is opt-in");
        Properties properties = new Properties();
        properties.setProperty("user", System.getenv().getOrDefault("P1_TEST_POSTGRES_USER", "postgres"));
        String password = System.getenv("P1_TEST_POSTGRES_PASSWORD");
        if (password != null) properties.setProperty("password", password);

        try (Connection connection = DriverManager.getConnection(url, properties);
             Statement statement = connection.createStatement()) {
            try (var result = statement.executeQuery("""
                    SELECT COUNT(*) FROM information_schema.tables
                    WHERE table_schema='public' AND table_type='BASE TABLE'
                    """)) {
                assertTrue(result.next());
                assertEquals(35, result.getInt(1));
            }
            try (var result = statement.executeQuery("SELECT COUNT(*) FROM product_types")) {
                assertTrue(result.next());
                assertEquals(17, result.getInt(1));
            }
            try (var result = statement.executeQuery("SELECT COUNT(*) FROM extension_types")) {
                assertTrue(result.next());
                assertEquals(6, result.getInt(1));
            }
            try (var result = statement.executeQuery("SELECT COUNT(*) FROM navigation_items")) {
                assertTrue(result.next());
                assertEquals(6, result.getInt(1));
            }
            try (var result = statement.executeQuery("SELECT COUNT(*) FROM migrations")) {
                assertTrue(result.next());
                assertEquals(13, result.getInt(1));
            }
            try (var result = statement.executeQuery("""
                    SELECT COUNT(*) FROM pg_constraint
                    WHERE connamespace='public'::regnamespace AND contype='f'
                    """)) {
                assertTrue(result.next());
                assertEquals(27, result.getInt(1));
            }
            try (var result = statement.executeQuery("""
                    SELECT COUNT(*) FROM pg_indexes
                    WHERE schemaname='public' AND indexname IN
                    ('users_role_index','academic_products_owner_id_updated_at_index',
                     'email_messages_envelope_key_key')
                    """)) {
                assertTrue(result.next());
                assertEquals(3, result.getInt(1));
            }
            try (var result = statement.executeQuery("""
                    SELECT COUNT(*) FROM pg_trigger
                    WHERE NOT tgisinternal AND tgname='repository_metric_events_increment_counter'
                    """)) {
                assertTrue(result.next());
                assertEquals(1, result.getInt(1));
            }
            try (var result = statement.executeQuery("SELECT COUNT(*) FROM users")) {
                assertTrue(result.next());
                assertEquals(0, result.getInt(1), "Bootstrap must not create a default account");
            }

            long userId;
            try (var insert = connection.prepareStatement("""
                    INSERT INTO users(name,email,password,role,is_active,created_at,updated_at)
                    VALUES('Disposable test','java-test@example.invalid','$2a$10$fixture','administrator',TRUE,NOW(),NOW())
                    RETURNING id
                    """);
                 var result = insert.executeQuery()) {
                assertTrue(result.next());
                userId = result.getLong(1);
            }
            UUID eventId = UUID.randomUUID();
            try (var insert = connection.prepareStatement("""
                    INSERT INTO repository_metric_events
                    (id,event_type,metric_key,outcome,user_id,source_ip,created_at,updated_at)
                    VALUES(?, 'view', 'test.metric', 'success', ?, '127.0.0.1', NOW(), NOW())
                    """)) {
                insert.setObject(1, eventId);
                insert.setLong(2, userId);
                assertEquals(1, insert.executeUpdate());
            }
            try (var result = statement.executeQuery(
                    "SELECT count FROM repository_metrics WHERE metric_key='test.metric'")) {
                assertTrue(result.next());
                assertEquals(1, result.getLong(1));
            }
            assertThrows(SQLException.class, () -> statement.executeUpdate("""
                    INSERT INTO academic_products
                    (code,owner_id,product_type_id,research_line_id,subject_area_id,title,career_unit,
                     production_year,summary,keywords,status)
                    VALUES('ORPHAN',-77,1,1,1,'bad','bad',2026,'bad','[]','draft')
                    """));
        }

        EmailEnvelopeDecoder ingress = new EmailEnvelopeDecoder("repository@p1.invalid", "example.invalid");
        PublicCommands publicCommands = new PublicCommands(() -> DriverManager.getConnection(url, properties));
        EmailPipeline pipeline = new EmailPipeline(
                () -> DriverManager.getConnection(url, properties), ingress,
                new EnvelopeAuthenticator(Map.of(), false), new CommandParser(), publicCommands);
        String payload = """
                {"from":"reader@example.invalid","to":"repository@p1.invalid",
                 "message_id":"<postgres-integration@example.invalid>","subject":"AYUDA[]","body":""}
                """;
        EmailPipeline.IngestResult result = pipeline.ingest(payload);
        assertEquals("completed", result.status());
        assertEquals("ok", result.resultCode());
    }
}
