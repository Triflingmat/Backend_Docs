package com.knowledgebase.document;

import static com.knowledgebase.directory.DirectoryRepository.READABLE_DIRECTORIES;

import com.knowledgebase.directory.DirectoryRepository;
import com.knowledgebase.document.Documents.Draft;
import com.knowledgebase.document.Documents.Export;
import com.knowledgebase.document.Documents.Published;
import com.knowledgebase.document.Documents.Status;
import com.knowledgebase.document.Documents.TreeDocument;
import com.knowledgebase.document.Documents.VersionDetail;
import com.knowledgebase.document.Documents.VersionSummary;
import com.knowledgebase.document.Documents.WritingDay;
import com.knowledgebase.shared.DatabaseValues;
import com.knowledgebase.shared.Page;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class DocumentRepository {
    private static final String CURRENT_VERSION_JOIN = """
            LEFT JOIN kb_document_version v ON v.document_id = d.id AND v.version_no = d.published_version_no
            """;
    private static final String DRAFT_QUERY = """
            SELECT d.id, d.directory_id, d.draft_title, d.draft_markdown, d.draft_revision,
                   d.published_version_no, d.updated_at, v.title AS published_title, v.markdown AS published_markdown
            FROM kb_document d
            %s
            WHERE d.id = :id
            """.formatted(CURRENT_VERSION_JOIN);
    private final JdbcClient jdbc;

    public DocumentRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    void insert(UUID id, UUID directoryId, String title, String markdown) {
        jdbc.sql("""
                INSERT INTO kb_document (id, directory_id, draft_title, draft_markdown, draft_revision)
                VALUES (:id, :directory, :title, :markdown, 1)
                """).param("id", id.toString()).param("directory", directoryId.toString()).param("title", title)
                .param("markdown", markdown).update();
    }

    boolean exists(UUID id) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM kb_document WHERE id = :id)")
                .param("id", id.toString()).query(Boolean.class).single();
    }

    Optional<Draft> draft(UUID id) {
        return jdbc.sql(DRAFT_QUERY).param("id", id.toString()).query(DocumentRepository::mapDraft).optional();
    }

    Optional<Export> export(UUID id) {
        return jdbc.sql("SELECT draft_title, draft_markdown FROM kb_document WHERE id = :id")
                .param("id", id.toString())
                .query((row, index) -> new Export(row.getString("draft_title"), row.getString("draft_markdown")))
                .optional();
    }

    boolean lock(UUID id) {
        return jdbc.sql("SELECT id FROM kb_document WHERE id = :id FOR UPDATE")
                .param("id", id.toString()).query(String.class).optional().isPresent();
    }

    void updateVisibility(UUID id, boolean visible) {
        jdbc.sql("UPDATE kb_document SET visible_in_read = :visible WHERE id = :id")
                .param("visible", visible).param("id", id.toString()).update();
    }

    void delete(UUID id) {
        String documentId = id.toString();
        jdbc.sql("DELETE FROM kb_search_entry WHERE document_id = :id").param("id", documentId).update();
        // The current-version pointer references a snapshot owned by this document.
        jdbc.sql("UPDATE kb_document SET published_version_no = NULL WHERE id = :id").param("id", documentId).update();
        jdbc.sql("DELETE FROM kb_document_version WHERE document_id = :id").param("id", documentId).update();
        jdbc.sql("DELETE FROM kb_document WHERE id = :id").param("id", documentId).update();
    }

    void updateDraft(UUID id, String title, String markdown) {
        jdbc.sql("""
                UPDATE kb_document SET draft_title = :title, draft_markdown = :markdown,
                    draft_revision = draft_revision + 1, updated_at = UTC_TIMESTAMP(6)
                WHERE id = :id
                """).param("id", id.toString()).param("title", title).param("markdown", markdown).update();
    }

    void insertVersion(Draft draft, int version, UUID accountId, String note) {
        String documentId = draft.id().toString();
        jdbc.sql("""
                INSERT INTO kb_document_version (document_id, version_no, title, markdown, published_by, change_note)
                VALUES (:id, :version, :title, :markdown, :accountId, :note)
                """).param("id", documentId).param("version", version).param("title", draft.title())
                .param("markdown", draft.markdown()).param("accountId", accountId.toString())
                .param("note", note, Types.VARCHAR)
                .update();

        jdbc.sql("""
                INSERT INTO kb_document_publication (document_id, version_no, published_at)
                SELECT document_id, version_no, published_at
                FROM kb_document_version
                WHERE document_id = :id AND version_no = :version
                """).param("id", documentId).param("version", version).update();
    }

    void setPublishedVersion(UUID id, int version) {
        jdbc.sql("""
                UPDATE kb_document SET published_version_no = :version, draft_revision = draft_revision + 1,
                    updated_at = UTC_TIMESTAMP(6)
                WHERE id = :id
                """).param("id", id.toString()).param("version", version).update();
    }

    Optional<Published> published(UUID id) {
        return jdbc.sql(READABLE_DIRECTORIES + """
                SELECT d.id, d.directory_id, v.title, v.markdown, v.version_no, v.published_at
                FROM kb_document d
                JOIN kb_document_version v ON v.document_id = d.id AND v.version_no = d.published_version_no
                JOIN readable_directory r ON r.id = d.directory_id
                WHERE d.id = :id AND d.visible_in_read = TRUE
                """).param("id", id.toString()).query((row, index) -> new Published(id, externalDirectory(row),
                        row.getString("title"), row.getString("markdown"), row.getInt("version_no"),
                        DatabaseValues.utcInstant(row, "published_at"))).optional();
    }

    Optional<VersionDetail> version(UUID id, int version) {
        return jdbc.sql("""
                SELECT d.directory_id, v.title, v.markdown, v.version_no, v.published_at, u.username, v.change_note
                FROM kb_document_version v JOIN app_user u ON u.id = v.published_by
                JOIN kb_document d ON d.id = v.document_id
                WHERE v.document_id = :id AND v.version_no = :version
                """).param("id", id.toString()).param("version", version)
                .query((row, index) -> new VersionDetail(id, externalDirectory(row), row.getString("title"),
                        row.getString("markdown"), version, DatabaseValues.utcInstant(row, "published_at"), row.getString("username"),
                        row.getString("change_note"))).optional();
    }

    Page<VersionSummary> versions(UUID id, Page.Request page) {
        long total = jdbc.sql("SELECT count(*) FROM kb_document_version WHERE document_id = :id")
                .param("id", id.toString()).query(Long.class).single();
        List<VersionSummary> versions = jdbc.sql("""
                SELECT v.version_no, v.title, v.published_at, u.username, v.change_note
                FROM kb_document_version v JOIN app_user u ON u.id = v.published_by
                WHERE v.document_id = :id ORDER BY v.version_no DESC LIMIT :size OFFSET :offset
                """).param("id", id.toString()).param("size", page.size()).param("offset", page.offset())
                .query((row, index) -> new VersionSummary(row.getInt("version_no"), row.getString("title"),
                        DatabaseValues.utcInstant(row, "published_at"), row.getString("username"), row.getString("change_note"))).list();
        return page.result(versions, total);
    }

    List<WritingDay> writingDays(LocalDateTime from, LocalDateTime until, String offset) {
        return jdbc.sql("""
                SELECT DATE(CONVERT_TZ(published_at, '+00:00', :offset)) AS writing_date, COUNT(*) AS document_count
                FROM kb_document_publication
                WHERE published_at >= :from AND published_at < :until
                GROUP BY writing_date
                ORDER BY writing_date
                """).param("from", from).param("until", until).param("offset", offset)
                .query((row, index) -> new WritingDay(row.getObject("writing_date", LocalDate.class),
                        row.getLong("document_count"))).list();
    }

    public List<TreeDocument> treeDocuments(boolean management) {
        String sql = management ? """
                SELECT d.id, d.directory_id, d.draft_title AS title, d.draft_markdown, d.published_version_no,
                       d.visible_in_read,
                       v.title AS published_title, v.markdown AS published_markdown
                FROM kb_document d
                %s
                ORDER BY d.created_at, d.id
                """.formatted(CURRENT_VERSION_JOIN) : READABLE_DIRECTORIES + """
                SELECT d.id, d.directory_id, v.title
                FROM kb_document d
                JOIN kb_document_version v ON v.document_id = d.id AND v.version_no = d.published_version_no
                JOIN readable_directory r ON r.id = d.directory_id
                WHERE d.visible_in_read = TRUE
                ORDER BY d.created_at, d.id
                """;
        return jdbc.sql(sql).query((row, index) -> {
            String title = row.getString("title");
            Status status = management ? status(row, row.getObject("published_version_no", Integer.class),
                    title, row.getString("draft_markdown")) : null;
            return new TreeDocument(DatabaseValues.uuid(row, "id"), DatabaseValues.uuid(row, "directory_id"),
                    title, status, management ? row.getBoolean("visible_in_read") : null);
        }).list();
    }

    private static Draft mapDraft(ResultSet row, int index) throws SQLException {
        String title = row.getString("draft_title");
        String markdown = row.getString("draft_markdown");
        Integer publishedVersion = row.getObject("published_version_no", Integer.class);
        return new Draft(DatabaseValues.uuid(row, "id"), externalDirectory(row), title, markdown,
                row.getInt("draft_revision"), publishedVersion, status(row, publishedVersion, title, markdown),
                DatabaseValues.utcInstant(row, "updated_at"));
    }

    private static Status status(ResultSet row, Integer version, String title, String markdown) throws SQLException {
        return Status.of(version,
                title.equals(row.getString("published_title")) && markdown.equals(row.getString("published_markdown")));
    }

    private static UUID externalDirectory(ResultSet row) throws SQLException {
        return DirectoryRepository.externalId(DatabaseValues.uuid(row, "directory_id"));
    }
}
