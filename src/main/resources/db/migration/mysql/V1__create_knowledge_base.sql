CREATE TABLE app_user (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    username VARCHAR(255) COLLATE utf8mb4_0900_bin NOT NULL UNIQUE,
    password_hash VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    account_guard TINYINT GENERATED ALWAYS AS (1) STORED,
    CONSTRAINT app_user_single_account UNIQUE (account_guard)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE kb_directory (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    parent_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin,
    name VARCHAR(80) NOT NULL,
    name_key VARBINARY(1024) NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    root_guard TINYINT GENERATED ALWAYS AS (CASE WHEN parent_id IS NULL THEN 1 ELSE NULL END) STORED,
    CONSTRAINT kb_directory_parent_fk FOREIGN KEY (parent_id) REFERENCES kb_directory (id),
    CONSTRAINT kb_directory_single_root UNIQUE (root_guard),
    CONSTRAINT kb_directory_parent_name_key UNIQUE (parent_id, name_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT INTO kb_directory (id, name, name_key, created_at)
VALUES ('00000000-0000-0000-0000-000000000001', '', X'', UTC_TIMESTAMP(6));

CREATE TABLE kb_document (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    directory_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    draft_title VARCHAR(120) NOT NULL,
    draft_markdown MEDIUMTEXT NOT NULL,
    draft_revision INT NOT NULL CHECK (draft_revision > 0),
    published_version_no INT,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    INDEX kb_document_directory_idx (directory_id),
    CONSTRAINT kb_document_directory_fk FOREIGN KEY (directory_id) REFERENCES kb_directory (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE kb_document_version (
    document_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    version_no INT NOT NULL CHECK (version_no > 0),
    title VARCHAR(120) NOT NULL,
    markdown MEDIUMTEXT NOT NULL,
    published_by CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    change_note VARCHAR(300),
    published_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (document_id, version_no),
    CONSTRAINT kb_document_version_document_fk FOREIGN KEY (document_id) REFERENCES kb_document (id),
    CONSTRAINT kb_document_version_user_fk FOREIGN KEY (published_by) REFERENCES app_user (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

ALTER TABLE kb_document ADD CONSTRAINT kb_document_current_version_fk
    FOREIGN KEY (id, published_version_no) REFERENCES kb_document_version (document_id, version_no);

CREATE TABLE kb_search_entry (
    document_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    version_no INT NOT NULL,
    title VARCHAR(120) NOT NULL,
    body_text MEDIUMTEXT NOT NULL,
    title_search VARCHAR(120) NOT NULL,
    body_search MEDIUMTEXT NOT NULL,
    published_at DATETIME(6) NOT NULL,
    INDEX kb_search_entry_sort_idx (published_at DESC, document_id ASC),
    CONSTRAINT kb_search_entry_version_fk FOREIGN KEY (document_id, version_no)
        REFERENCES kb_document_version (document_id, version_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
