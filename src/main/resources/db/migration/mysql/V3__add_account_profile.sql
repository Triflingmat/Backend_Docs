ALTER TABLE app_user
    ADD COLUMN display_name VARCHAR(80),
    ADD COLUMN credential_revision BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN avatar_revision CHAR(36) CHARACTER SET ascii COLLATE ascii_bin,
    ADD COLUMN avatar_type VARCHAR(10) CHARACTER SET ascii COLLATE ascii_bin,
    ADD COLUMN avatar_data MEDIUMBLOB;
