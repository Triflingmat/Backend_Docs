package com.knowledgebase;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

class PublicationMigrationIntegrationTest {
    private static final String MIGRATIONS = "classpath:db/migration/mysql";
    private static final String OWNER = "00000000-0000-0000-0000-000000000002";
    private static final String DOCUMENT = "00000000-0000-0000-0000-000000000003";

    @Test
    void backfillsAllRetainedVersionsWithTheirOriginalTimestamps() throws Exception {
        try (var database = new IntegrationDatabase()) {
            var dataSource = database.start();
            Flyway.configure().dataSource(dataSource).locations(MIGRATIONS)
                    .target(MigrationVersion.fromVersion("3")).load().migrate();
            var jdbc = JdbcClient.create(dataSource);
            jdbc.sql("INSERT INTO app_user (id, username, password_hash) VALUES (:owner, 'owner', 'unused')")
                    .param("owner", OWNER).update();
            jdbc.sql("""
                    INSERT INTO kb_document (id, directory_id, draft_title, draft_markdown, draft_revision, visible_in_read)
                    VALUES (:document, '00000000-0000-0000-0000-000000000001', 'Hidden', 'Second', 3, FALSE),
                           ('00000000-0000-0000-0000-000000000004', '00000000-0000-0000-0000-000000000001', 'Draft', 'Draft', 1, TRUE)
                    """).param("document", DOCUMENT).update();
            var firstPublishedAt = LocalDateTime.parse("2020-02-29T15:59:59.123456");
            var secondPublishedAt = LocalDateTime.parse("2020-03-01T16:00:00.654321");
            jdbc.sql("""
                    INSERT INTO kb_document_version (document_id, version_no, title, markdown, published_by, published_at)
                    VALUES (:document, 1, 'Hidden', 'First', :owner, :first),
                           (:document, 2, 'Hidden', 'Second', :owner, :second)
                    """).param("document", DOCUMENT).param("owner", OWNER)
                    .param("first", firstPublishedAt).param("second", secondPublishedAt).update();
            jdbc.sql("UPDATE kb_document SET published_version_no = 2 WHERE id = :document")
                    .param("document", DOCUMENT).update();

            Flyway.configure().dataSource(dataSource).locations(MIGRATIONS).load().migrate();

            assertThat(jdbc.sql("""
                    SELECT document_id, version_no, published_at
                    FROM kb_document_publication ORDER BY document_id, version_no
                    """).query((row, index) -> new Publication(row.getString("document_id"), row.getInt("version_no"),
                    row.getObject("published_at", LocalDateTime.class))).list()).containsExactly(
                    new Publication(DOCUMENT, 1, firstPublishedAt),
                    new Publication(DOCUMENT, 2, secondPublishedAt));
        }
    }

    private record Publication(String documentId, int versionNo, LocalDateTime publishedAt) {}
}
