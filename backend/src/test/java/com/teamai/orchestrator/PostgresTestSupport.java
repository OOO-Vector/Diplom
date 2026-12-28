package com.teamai.orchestrator;

import java.nio.file.Path;
import java.nio.file.Files;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.UUID;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

@org.springframework.test.context.TestPropertySource(properties="teamai.analytics.processor-enabled=false")
public abstract class PostgresTestSupport {
    static final KeyPair KEYS;
    static final Path PRIVATE_KEY, PUBLIC_KEY;
    static {
        try {
            var generator = KeyPairGenerator.getInstance("RSA"); generator.initialize(2048); KEYS = generator.generateKeyPair();
            PRIVATE_KEY = pem("PRIVATE KEY", KEYS.getPrivate().getEncoded());
            PUBLIC_KEY = pem("PUBLIC KEY", KEYS.getPublic().getEncoded());
        } catch (Exception exception) { throw new ExceptionInInitializerError(exception); }
    }
    static Path pem(String type, byte[] bytes) throws Exception {
        Path file = Files.createTempFile("team-ai-test-key-", ".pem");
        file.toFile().deleteOnExit();
        Files.writeString(file, "-----BEGIN " + type + "-----\n" + Base64.getMimeEncoder(64, new byte[]{10}).encodeToString(bytes)
                + "\n-----END " + type + "-----\n");
        return file;
    }
    static final String APP_PASSWORD = UUID.randomUUID().toString();
    static final PostgreSQLContainer DATABASE = new PostgreSQLContainer(
            DockerImageName.parse(System.getenv().getOrDefault("TEAMAI_TEST_POSTGRES_IMAGE", "pgvector/pgvector:pg16")).asCompatibleSubstituteFor("postgres"))
            .withTmpFs(java.util.Map.of("/var/lib/postgresql/data", "rw"))
            .withDatabaseName("team_ai_db").withUsername("team_ai_admin").withPassword(UUID.randomUUID().toString())
            .withCommand("postgres","-c","track_commit_timestamp=on")
            .withEnv("DB_APP_PASSWORD", APP_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(
                    Path.of("../database/security/002-init-roles.sh").toAbsolutePath(), 0755),
                    "/docker-entrypoint-initdb.d/002-init-roles.sh");
    static { DATABASE.start(); }

    @org.junit.jupiter.api.AfterEach
    void removeCommittedFixtures() throws Exception {
        // Use only this disposable container's admin connection. App grants remain unchanged.
        // Tests intentionally commit and exercise deferred constraints, so rollback fixtures are insufficient.
        try (var connection = java.sql.DriverManager.getConnection(
                DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword())) {
            connection.setAutoCommit(false);
            try (var statement = connection.createStatement()) {
                statement.execute("set constraints all deferred");
                // Operation fixtures commit durable records protected by retention/immutability triggers.
                // This is the disposable test container, never the configured application database.
                statement.execute("truncate table analytics_events, analytics_revisions, analytics_operation_facts, analytics_review_facts, ai_operations, github_jobs, chat_sessions, outbox_events, job_idempotency, github_connections, github_authorization_attempts, github_webhook_deliveries, knowledge_sources, architectural_decisions, approved_decision_generations, ml_datasets cascade");
                statement.executeUpdate("delete from refresh_sessions");
                statement.executeUpdate("delete from refresh_token_families");
                statement.executeUpdate("delete from project_members");
                statement.executeUpdate("delete from specifications");
                statement.executeUpdate("delete from projects");
                statement.executeUpdate("delete from users");
                statement.execute("truncate table ai_daily_spend");
            }
            connection.commit();
        }
    }

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        // Test contexts share one disposable database. Only the test that owns a job dispatches it.
        registry.add("teamai.operations.worker-enabled", () -> "false");
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", () -> "team_ai_app");
        registry.add("spring.datasource.password", () -> APP_PASSWORD);
        registry.add("spring.liquibase.url", DATABASE::getJdbcUrl);
        registry.add("spring.liquibase.user", DATABASE::getUsername);
        registry.add("spring.liquibase.password", DATABASE::getPassword);
        registry.add("app.security.allowed-origins", () -> "https://app.example.test");
        registry.add("app.security.jwt.issuer", () -> "https://issuer.example.test");
        registry.add("app.security.jwt.audience", () -> "team-ai-api");
        registry.add("app.security.jwt.key-id", () -> "ephemeral-test");
        registry.add("app.security.jwt.private-key", () -> PRIVATE_KEY.toUri().toString());
        registry.add("app.security.jwt.public-key", () -> PUBLIC_KEY.toUri().toString());
    }
}
