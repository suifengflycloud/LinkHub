-- LinkHub Local Embedded Metadata & Encrypted Vault Schema (SQLite 3 + WAL + FTS5)

CREATE TABLE IF NOT EXISTS vault_meta (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    salt_b64 TEXT NOT NULL,
    verify_ciphertext_b64 TEXT NOT NULL,
    verify_iv_b64 TEXT NOT NULL,
    custom_passphrase INTEGER NOT NULL DEFAULT 0,
    auto_lock_minutes INTEGER NOT NULL DEFAULT 30,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS connections (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    group_name TEXT NOT NULL DEFAULT 'Default',
    category TEXT NOT NULL,
    type TEXT NOT NULL,
    environment TEXT NOT NULL DEFAULT 'DEV',
    host TEXT NOT NULL DEFAULT '',
    port INTEGER NOT NULL DEFAULT 0,
    database_name TEXT NOT NULL DEFAULT '',
    username TEXT NOT NULL DEFAULT '',
    ssl_enabled INTEGER NOT NULL DEFAULT 0,
    read_only INTEGER NOT NULL DEFAULT 0,
    ssh_tunnel_id TEXT,
    color_tag TEXT,
    notes TEXT,
    extra_options_json TEXT NOT NULL DEFAULT '{}',
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    last_connected_at TEXT
);

CREATE INDEX IF NOT EXISTS idx_connections_category ON connections(category);
CREATE INDEX IF NOT EXISTS idx_connections_group ON connections(group_name);

CREATE TABLE IF NOT EXISTS credential_vault (
    connection_id TEXT NOT NULL,
    field_name TEXT NOT NULL,
    ciphertext_b64 TEXT NOT NULL,
    iv_b64 TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    PRIMARY KEY (connection_id, field_name),
    FOREIGN KEY (connection_id) REFERENCES connections(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS saved_scripts (
    id TEXT PRIMARY KEY,
    title TEXT NOT NULL,
    folder TEXT NOT NULL DEFAULT 'General',
    connection_id TEXT,
    dialect TEXT NOT NULL DEFAULT 'sql',
    content TEXT NOT NULL,
    description TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE VIRTUAL TABLE IF NOT EXISTS saved_scripts_fts USING fts5(
    id UNINDEXED,
    title,
    folder,
    content,
    description,
    content='saved_scripts',
    content_rowid='rowid'
);

CREATE TRIGGER IF NOT EXISTS saved_scripts_ai AFTER INSERT ON saved_scripts BEGIN
    INSERT INTO saved_scripts_fts(rowid, id, title, folder, content, description)
    VALUES (new.rowid, new.id, new.title, new.folder, new.content, coalesce(new.description, ''));
END;

CREATE TRIGGER IF NOT EXISTS saved_scripts_ad AFTER DELETE ON saved_scripts BEGIN
    INSERT INTO saved_scripts_fts(saved_scripts_fts, rowid, id, title, folder, content, description)
    VALUES ('delete', old.rowid, old.id, old.title, old.folder, old.content, coalesce(old.description, ''));
END;

CREATE TRIGGER IF NOT EXISTS saved_scripts_au AFTER UPDATE ON saved_scripts BEGIN
    INSERT INTO saved_scripts_fts(saved_scripts_fts, rowid, id, title, folder, content, description)
    VALUES ('delete', old.rowid, old.id, old.title, old.folder, old.content, coalesce(old.description, ''));
    INSERT INTO saved_scripts_fts(rowid, id, title, folder, content, description)
    VALUES (new.rowid, new.id, new.title, new.folder, new.content, coalesce(new.description, ''));
END;

CREATE TABLE IF NOT EXISTS query_history (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    connection_id TEXT NOT NULL,
    connection_name TEXT NOT NULL,
    database_name TEXT,
    sql_text TEXT NOT NULL,
    statement_type TEXT NOT NULL,
    success INTEGER NOT NULL,
    row_count INTEGER NOT NULL DEFAULT 0,
    execution_time_ms INTEGER NOT NULL DEFAULT 0,
    error_message TEXT,
    executed_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_query_history_executed_at ON query_history(executed_at DESC);

CREATE VIRTUAL TABLE IF NOT EXISTS query_history_fts USING fts5(
    sql_text,
    connection_name,
    content='query_history',
    content_rowid='id'
);

CREATE TRIGGER IF NOT EXISTS query_history_ai AFTER INSERT ON query_history BEGIN
    INSERT INTO query_history_fts(rowid, sql_text, connection_name)
    VALUES (new.id, new.sql_text, new.connection_name);
END;

CREATE TABLE IF NOT EXISTS audit_logs (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    action TEXT NOT NULL,
    connection_id TEXT,
    connection_name TEXT,
    environment TEXT,
    risk_level TEXT NOT NULL DEFAULT 'SAFE',
    summary TEXT NOT NULL,
    detail TEXT,
    success INTEGER NOT NULL DEFAULT 1,
    duration_ms INTEGER NOT NULL DEFAULT 0,
    prev_hash TEXT NOT NULL,
    entry_hash TEXT NOT NULL,
    created_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_audit_logs_created_at ON audit_logs(created_at DESC);
