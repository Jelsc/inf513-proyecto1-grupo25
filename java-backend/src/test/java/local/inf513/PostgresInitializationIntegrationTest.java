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
                assertEquals(40, result.getInt(1));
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
            try (var result = statement.executeQuery("SELECT COUNT(*) FROM navigation_item_roles")) {
                assertTrue(result.next());
                assertEquals(13, result.getInt(1));
            }
            try (var result = statement.executeQuery("SELECT COUNT(*) FROM roles")) {
                assertTrue(result.next());
                assertEquals(4, result.getInt(1));
            }
            try (var result = statement.executeQuery("SELECT COUNT(*) FROM migrations")) {
                assertTrue(result.next());
                assertEquals(0, result.getInt(1), "The consolidated schema does not claim legacy migrations ran");
            }
            try (var result = statement.executeQuery("""
                    SELECT COUNT(*) FROM pg_constraint
                    WHERE connamespace='public'::regnamespace AND contype='f'
                    """)) {
                assertTrue(result.next());
                assertEquals(47, result.getInt(1));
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

            long personId;
            try (var insert = connection.prepareStatement(
                    "INSERT INTO persons(name) VALUES('Disposable test') RETURNING id");
                 var result = insert.executeQuery()) {
                assertTrue(result.next());
                personId = result.getLong(1);
            }
            long userId;
            try (var insert = connection.prepareStatement("""
                    INSERT INTO users(person_id,email,password,role_id,is_active,created_at,updated_at)
                    VALUES(?, 'java-test@example.invalid','$2a$10$fixture',
                           (SELECT id FROM roles WHERE name='administrator'),TRUE,NOW(),NOW())
                    RETURNING id
                    """)) {
                insert.setLong(1, personId);
                try (var result = insert.executeQuery()) {
                    assertTrue(result.next());
                    userId = result.getLong(1);
                }
            }
            long unitId;
            try (var result = statement.executeQuery(
                    "INSERT INTO academic_units(name) VALUES('Integration unit') RETURNING id")) {
                assertTrue(result.next());
                unitId = result.getLong(1);
            }
            long lineId;
            try (var result = statement.executeQuery(
                    "INSERT INTO research_lines(name) VALUES('Integration line') RETURNING id")) {
                assertTrue(result.next());
                lineId = result.getLong(1);
            }
            long subjectId;
            try (var result = statement.executeQuery(
                    "INSERT INTO subject_areas(name) VALUES('Integration subject') RETURNING id")) {
                assertTrue(result.next());
                subjectId = result.getLong(1);
            }
            long productId;
            try (var insert = connection.prepareStatement("""
                    INSERT INTO academic_products
                    (code,owner_id,product_type_id,research_line_id,subject_area_id,title,academic_unit_id,
                     production_year,summary)
                    VALUES('AP-ABCDEFGHIJKLMNOPQRSTUVWXY1',?,?,?,?,'Integration product',?,2026,'summary')
                    RETURNING id
                    """)) {
                insert.setLong(1, userId);
                insert.setLong(2, 1);
                insert.setLong(3, lineId);
                insert.setLong(4, subjectId);
                insert.setLong(5, unitId);
                try (var result = insert.executeQuery()) {
                    assertTrue(result.next());
                    productId = result.getLong(1);
                }
            }
            statement.executeUpdate("INSERT INTO academic_product_authors VALUES("
                    + productId + "," + personId + ",0)");
            try (var result = statement.executeQuery("""
                    SELECT p.academic_unit_id, a.person_id
                    FROM academic_products p JOIN academic_product_authors a ON a.academic_product_id=p.id
                    WHERE p.id=
                    """ + productId)) {
                assertTrue(result.next());
                assertEquals(unitId, result.getLong(1));
                assertEquals(personId, result.getLong(2));
            }
            long projectId;
            try (var insert = connection.prepareStatement("""
                    INSERT INTO research_projects(owner_id,research_line_id,title,summary)
                    VALUES(?,?, 'Integration project', 'summary') RETURNING id
                    """)) {
                insert.setLong(1, userId);
                insert.setLong(2, lineId);
                try (var result = insert.executeQuery()) {
                    assertTrue(result.next());
                    projectId = result.getLong(1);
                }
            }
            statement.executeUpdate("INSERT INTO research_project_researchers VALUES("
                    + projectId + "," + personId + ",0)");
            long organizationId;
            try (var result = statement.executeQuery(
                    "INSERT INTO organizations(name) VALUES('Integration organization') RETURNING id")) {
                assertTrue(result.next());
                organizationId = result.getLong(1);
            }
            long extensionId;
            try (var insert = connection.prepareStatement("""
                    INSERT INTO extension_records(owner_id,extension_type_id,title,organization_id,summary)
                    VALUES(?,1,'Integration extension',?,'summary') RETURNING id
                    """)) {
                insert.setLong(1, userId);
                insert.setLong(2, organizationId);
                try (var result = insert.executeQuery()) {
                    assertTrue(result.next());
                    extensionId = result.getLong(1);
                }
            }
            statement.executeUpdate("INSERT INTO extension_record_participants VALUES("
                    + extensionId + "," + personId + ",0)");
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
            assertThrows(SQLException.class, () -> statement.executeUpdate(
                    "INSERT INTO repository_metrics(metric_key,count) VALUES('negative.metric',-1)"));
            assertThrows(SQLException.class, () -> statement.executeUpdate(
                    "INSERT INTO email_admission(id) VALUES(2)"));
            assertThrows(SQLException.class, () -> statement.executeUpdate(
                    "INSERT INTO keywords(name) VALUES('   ')"));
            statement.executeUpdate("INSERT INTO keywords(name) VALUES('Normalized Term')");
            assertThrows(SQLException.class, () -> statement.executeUpdate(
                    "INSERT INTO keywords(name) VALUES(' normalized term ')"));
            assertThrows(SQLException.class, () -> statement.executeUpdate("""
                    INSERT INTO news(created_by_id,title,slug,summary,body,status)
                    VALUES(?, 'Invalid publication', 'invalid-publication', 'summary', 'body', 'published')
                    """.replace("?", Long.toString(userId))));
            assertThrows(SQLException.class, () -> statement.executeUpdate("""
                    INSERT INTO academic_products
                    (code,owner_id,product_type_id,research_line_id,subject_area_id,title,academic_unit_id,
                     production_year,summary,status)
                    VALUES('ORPHAN',-77,1,1,1,'bad',1,2026,'bad','draft')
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
