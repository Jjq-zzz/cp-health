-- 档案库表结构（H2 与 MySQL 通用写法）
--
-- 注意：不要把 INDEX 写在 CREATE TABLE 里。那是 MySQL 专有语法，H2 会直接报
-- "Unknown data type"，导致整张表建不出来；而档案写入是旁路，失败只打 WARN，
-- 表面现象是"聊天正常、档案永远为空"，很难往建表上想。索引一律单独建。

CREATE TABLE IF NOT EXISTS cp_archive_event (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    session_id VARCHAR(64) NOT NULL,
    kind VARCHAR(16) NOT NULL,
    created_at TIMESTAMP NOT NULL
);

CREATE TABLE IF NOT EXISTS cp_risk_record (
    id BIGINT PRIMARY KEY,
    session_id VARCHAR(64) NOT NULL,
    dust_type VARCHAR(16),
    free_silica_percent DECIMAL(6,2),
    measured_ctwa DECIMAL(8,3),
    labor_intensity VARCHAR(8),
    grade VARCHAR(8) NOT NULL,
    exam_interval VARCHAR(32),
    created_at TIMESTAMP NOT NULL,
    CONSTRAINT fk_risk_event FOREIGN KEY (id) REFERENCES cp_archive_event(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS cp_selfcheck_record (
    id BIGINT PRIMARY KEY,
    session_id VARCHAR(64) NOT NULL,
    answers_json CLOB NOT NULL,
    advice_level VARCHAR(16) NOT NULL,
    positive_count INT NOT NULL,
    created_at TIMESTAMP NOT NULL,
    CONSTRAINT fk_selfcheck_event FOREIGN KEY (id) REFERENCES cp_archive_event(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS cp_exam_record (
    id BIGINT PRIMARY KEY,
    session_id VARCHAR(64) NOT NULL,
    score INT NOT NULL,
    total INT NOT NULL,
    passed BOOLEAN NOT NULL,
    wrong_ids VARCHAR(255) NOT NULL,
    created_at TIMESTAMP NOT NULL,
    CONSTRAINT fk_exam_event FOREIGN KEY (id) REFERENCES cp_archive_event(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS cp_material_record (
    id BIGINT PRIMARY KEY,
    session_id VARCHAR(64) NOT NULL,
    template_id VARCHAR(32) NOT NULL,
    audience VARCHAR(64) NOT NULL,
    tone VARCHAR(16) NOT NULL,
    content CLOB NOT NULL,
    truncated BOOLEAN NOT NULL,
    created_at TIMESTAMP NOT NULL,
    CONSTRAINT fk_material_event FOREIGN KEY (id) REFERENCES cp_archive_event(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS ix_archive_session_time ON cp_archive_event (session_id, created_at);
CREATE INDEX IF NOT EXISTS ix_risk_session_time ON cp_risk_record (session_id, created_at);
CREATE INDEX IF NOT EXISTS ix_selfcheck_session_time ON cp_selfcheck_record (session_id, created_at);
CREATE INDEX IF NOT EXISTS ix_exam_session_time ON cp_exam_record (session_id, created_at);
CREATE INDEX IF NOT EXISTS ix_material_session_time ON cp_material_record (session_id, created_at);
