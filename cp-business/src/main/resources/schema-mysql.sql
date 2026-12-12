-- 档案库结构，MySQL 专用。
CREATE TABLE IF NOT EXISTS cp_archive_event (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    session_id VARCHAR(64) NOT NULL,
    kind VARCHAR(16) NOT NULL,
    created_at TIMESTAMP NOT NULL,
    INDEX ix_archive_session_time (session_id, created_at)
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
    CONSTRAINT fk_risk_event FOREIGN KEY (id) REFERENCES cp_archive_event(id) ON DELETE CASCADE,
    INDEX ix_risk_session_time (session_id, created_at)
);

CREATE TABLE IF NOT EXISTS cp_selfcheck_record (
    id BIGINT PRIMARY KEY,
    session_id VARCHAR(64) NOT NULL,
    answers_json TEXT NOT NULL,
    advice_level VARCHAR(16) NOT NULL,
    positive_count INT NOT NULL,
    created_at TIMESTAMP NOT NULL,
    CONSTRAINT fk_selfcheck_event FOREIGN KEY (id) REFERENCES cp_archive_event(id) ON DELETE CASCADE,
    INDEX ix_selfcheck_session_time (session_id, created_at)
);

CREATE TABLE IF NOT EXISTS cp_exam_record (
    id BIGINT PRIMARY KEY,
    session_id VARCHAR(64) NOT NULL,
    score INT NOT NULL,
    total INT NOT NULL,
    passed BOOLEAN NOT NULL,
    wrong_ids VARCHAR(255) NOT NULL,
    created_at TIMESTAMP NOT NULL,
    CONSTRAINT fk_exam_event FOREIGN KEY (id) REFERENCES cp_archive_event(id) ON DELETE CASCADE,
    INDEX ix_exam_session_time (session_id, created_at)
);

CREATE TABLE IF NOT EXISTS cp_material_record (
    id BIGINT PRIMARY KEY,
    session_id VARCHAR(64) NOT NULL,
    template_id VARCHAR(32) NOT NULL,
    audience VARCHAR(64) NOT NULL,
    tone VARCHAR(16) NOT NULL,
    content TEXT NOT NULL,
    truncated BOOLEAN NOT NULL,
    created_at TIMESTAMP NOT NULL,
    CONSTRAINT fk_material_event FOREIGN KEY (id) REFERENCES cp_archive_event(id) ON DELETE CASCADE,
    INDEX ix_material_session_time (session_id, created_at)
);
