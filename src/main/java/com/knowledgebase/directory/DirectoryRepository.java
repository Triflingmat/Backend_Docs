package com.knowledgebase.directory;

import com.knowledgebase.shared.DatabaseValues;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class DirectoryRepository {
    public static final String READABLE_DIRECTORIES = """
            WITH RECURSIVE readable_directory (id) AS (
                SELECT id FROM kb_directory WHERE parent_id IS NULL
                UNION ALL
                SELECT child.id FROM kb_directory child
                JOIN readable_directory parent ON parent.id = child.parent_id
                WHERE child.visible_in_read = TRUE
            )
            """;
    private static final UUID ROOT = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final int MYSQL_REFERENCED_ROW = 1451;
    private final JdbcClient jdbc;

    public DirectoryRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public static UUID storedId(UUID externalId) {
        return externalId == null ? ROOT : externalId;
    }

    public static UUID externalId(UUID storedId) {
        return ROOT.equals(storedId) ? null : storedId;
    }

    boolean insert(UUID id, UUID parentId, String name, byte[] key) {
        try {
            jdbc.sql("""
                    INSERT INTO kb_directory (id, parent_id, name, name_key)
                    VALUES (:id, :parentId, :name, :key)
                    """).param("id", id.toString()).param("parentId", parentId.toString())
                    .param("name", name).param("key", key).update();
            return true;
        } catch (DuplicateKeyException conflict) {
            boolean siblingExists = jdbc.sql("""
                    SELECT id FROM kb_directory WHERE parent_id = :parentId AND name_key = :key FOR SHARE
                    """).param("parentId", parentId.toString()).param("key", key)
                    .query(String.class).optional().isPresent();
            if (siblingExists) {
                return false;
            }
            throw conflict;
        }
    }

    boolean lockParent(UUID id) {
        return jdbc.sql("SELECT id FROM kb_directory WHERE id = :id FOR SHARE")
                .param("id", id.toString()).query(String.class).optional().isPresent();
    }

    Optional<Directory> lock(UUID id) {
        return jdbc.sql("""
                SELECT id, parent_id, name, visible_in_read FROM kb_directory WHERE id = :id FOR UPDATE
                """).param("id", id.toString()).query(DirectoryRepository::mapDirectory).optional();
    }

    boolean rename(UUID id, String name, byte[] key) {
        try {
            jdbc.sql("UPDATE kb_directory SET name = :name, name_key = :key WHERE id = :id")
                    .param("name", name).param("key", key).param("id", id.toString()).update();
            return true;
        } catch (DuplicateKeyException conflict) {
            return false;
        }
    }

    boolean hasAncestor(UUID directoryId, UUID ancestorId) {
        return jdbc.sql("""
                WITH RECURSIVE ancestors (id, parent_id) AS (
                    SELECT id, parent_id FROM kb_directory WHERE id = :directoryId
                    UNION ALL
                    SELECT d.id, d.parent_id FROM kb_directory d JOIN ancestors a ON d.id = a.parent_id
                )
                SELECT EXISTS (SELECT 1 FROM ancestors WHERE id = :ancestorId)
                """).param("directoryId", directoryId.toString()).param("ancestorId", ancestorId.toString())
                .query(Boolean.class).single();
    }

    boolean move(UUID id, UUID parentId, String name, byte[] key) {
        try {
            jdbc.sql("""
                    UPDATE kb_directory SET parent_id = :parentId, name = :name, name_key = :key WHERE id = :id
                    """).param("id", id.toString()).param("parentId", parentId.toString())
                    .param("name", name).param("key", key).update();
            return true;
        } catch (DuplicateKeyException conflict) {
            return false;
        }
    }

    void updateVisibility(UUID id, boolean visible) {
        jdbc.sql("UPDATE kb_directory SET visible_in_read = :visible WHERE id = :id")
                .param("visible", visible).param("id", id.toString()).update();
    }

    boolean deleteIfEmpty(UUID id) {
        try {
            jdbc.sql("DELETE FROM kb_directory WHERE id = :id").param("id", id.toString()).update();
            return true;
        } catch (DataIntegrityViolationException failure) {
            if (failure.getMostSpecificCause() instanceof SQLException sql
                    && sql.getErrorCode() == MYSQL_REFERENCED_ROW && "23000".equals(sql.getSQLState())) {
                return false;
            }
            throw failure;
        }
    }

    public List<Directory> list() {
        return jdbc.sql("""
                SELECT id, parent_id, name, visible_in_read FROM kb_directory
                WHERE parent_id IS NOT NULL ORDER BY created_at, id
                """).query(DirectoryRepository::mapDirectory).list();
    }

    private static Directory mapDirectory(ResultSet row, int index) throws SQLException {
        return new Directory(DatabaseValues.uuid(row, "id"), DatabaseValues.uuid(row, "parent_id"),
                row.getString("name"), row.getBoolean("visible_in_read"));
    }

    public record Directory(UUID id, UUID parentId, String name, boolean visibleInRead) {}
}
