package com.knowledgebase.search;

import static com.knowledgebase.directory.DirectoryRepository.READABLE_DIRECTORIES;

import com.knowledgebase.document.Documents.VersionDetail;
import com.knowledgebase.shared.ApiText;
import com.knowledgebase.shared.DatabaseValues;
import com.knowledgebase.shared.Page;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class SearchRepository {
    private static final String TITLE_MATCH = "LOCATE(CAST(:q AS BINARY), CAST(s.title_search AS BINARY)) > 0";
    private static final String BODY_MATCH = "LOCATE(CAST(:q AS BINARY), CAST(s.body_search AS BINARY)) > 0";
    private static final String READABLE_MATCHES = """
            FROM kb_search_entry s
            JOIN kb_document d ON d.id = s.document_id AND d.published_version_no = s.version_no
            JOIN readable_directory r ON r.id = d.directory_id
            WHERE d.visible_in_read = TRUE AND (%s OR %s)
            """.formatted(TITLE_MATCH, BODY_MATCH);
    private final JdbcClient jdbc;

    public SearchRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    void upsert(VersionDetail version, String text) {
        upsert(new Snapshot(version.id(), version.versionNo(), version.title(), version.markdown(),
                version.publishedAt()), text);
    }

    void upsert(Snapshot version, String text) {
        jdbc.sql("""
                INSERT INTO kb_search_entry
                    (document_id, version_no, title, body_text, title_search, body_search, published_at)
                VALUES (:id, :version, :title, :text, :titleSearch, :bodySearch, :publishedAt) AS incoming
                ON DUPLICATE KEY UPDATE version_no = incoming.version_no, title = incoming.title,
                    body_text = incoming.body_text, title_search = incoming.title_search,
                    body_search = incoming.body_search, published_at = incoming.published_at
                """).param("id", version.id().toString()).param("version", version.versionNo()).param("title", version.title())
                .param("text", text).param("titleSearch", ApiText.asciiFold(version.title()))
                .param("bodySearch", ApiText.asciiFold(text))
                .param("publishedAt", DatabaseValues.utcDateTime(version.publishedAt()))
                .update();
    }

    Page<Match> find(String query, Page.Request page) {
        long total = jdbc.sql(READABLE_DIRECTORIES + "SELECT count(*) " + READABLE_MATCHES)
                .param("q", query).query(Long.class).single();
        if (total <= page.offset()) {
            return page.result(List.of(), total);
        }
        List<Match> matches = jdbc.sql(READABLE_DIRECTORIES + """
                SELECT s.document_id, d.directory_id, s.title, s.version_no, s.published_at, s.body_text
                %s
                ORDER BY (%s) DESC, s.published_at DESC, s.document_id ASC LIMIT :size OFFSET :offset
                """.formatted(READABLE_MATCHES, TITLE_MATCH))
                .param("q", query).param("size", page.size()).param("offset", page.offset())
                .query((row, index) -> new Match(DatabaseValues.uuid(row, "document_id"),
                        DatabaseValues.uuid(row, "directory_id"), row.getString("title"), row.getString("body_text"),
                        row.getInt("version_no"), DatabaseValues.utcInstant(row, "published_at"))).list();
        return page.result(matches, total);
    }

    void clearForRebuild() {
        // InnoDB locks the primary-key range, including gaps, until the rebuild commits.
        jdbc.sql("SELECT id FROM kb_document FORCE INDEX (PRIMARY) ORDER BY id FOR UPDATE").query(String.class).list();
        jdbc.sql("DELETE FROM kb_search_entry").update();
    }

    List<Snapshot> currentSnapshots(UUID after) {
        String cursor = after == null ? "" : " WHERE d.id > :after";
        var statement = jdbc.sql("""
                SELECT v.document_id, v.version_no, v.title, v.markdown, v.published_at
                FROM kb_document d JOIN kb_document_version v
                    ON v.document_id = d.id AND v.version_no = d.published_version_no
                """ + cursor + " ORDER BY d.id LIMIT 32");
        if (after != null) {
            statement.param("after", after.toString());
        }
        return statement.query((row, index) -> new Snapshot(DatabaseValues.uuid(row, "document_id"),
                row.getInt("version_no"), row.getString("title"), row.getString("markdown"),
                DatabaseValues.utcInstant(row, "published_at"))).list();
    }

    record Match(UUID id, UUID directoryId, String title, String bodyText, int versionNo, Instant publishedAt) {}
    record Snapshot(UUID id, int versionNo, String title, String markdown, Instant publishedAt) {}
}
