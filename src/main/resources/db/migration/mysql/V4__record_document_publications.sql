-- Publication activity survives removal of the document and its version snapshots.
CREATE TABLE kb_document_publication (
    document_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    version_no INT NOT NULL CHECK (version_no > 0),
    published_at DATETIME(6) NOT NULL,
    PRIMARY KEY (document_id, version_no),
    INDEX kb_document_publication_date_idx (published_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT INTO kb_document_publication (document_id, version_no, published_at)
SELECT document_id, version_no, published_at FROM kb_document_version;
