-- H2 (MySQL compatibility mode) dev schema with idempotent column upgrades
CREATE TABLE IF NOT EXISTS t_project (
    id               BIGINT PRIMARY KEY,
    title            VARCHAR(128) NOT NULL,
    category         VARCHAR(32)  NOT NULL DEFAULT 'COMIC_DRAMA',
    style_preset     VARCHAR(64)  NOT NULL DEFAULT 'anime_cel',
    style_prompt_en  CLOB,
    aspect_ratio     VARCHAR(16)  NOT NULL DEFAULT '9:16',
    source_text      CLOB,
    graph_json       CLOB,
    node_states_json CLOB,
    final_video_url  VARCHAR(512),
    version          INT          NOT NULL DEFAULT 0,
    deleted          TINYINT      NOT NULL DEFAULT 0,
    create_time      TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time      TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);
ALTER TABLE t_project ADD COLUMN IF NOT EXISTS node_states_json CLOB;

CREATE TABLE IF NOT EXISTS t_character_bible (
    id              BIGINT PRIMARY KEY,
    project_id      BIGINT       NOT NULL,
    char_key        VARCHAR(64)  NOT NULL,
    name            VARCHAR(64)  NOT NULL,
    aliases_json    CLOB,
    appearance_en   CLOB         NOT NULL,
    voice_id        VARCHAR(64)  NOT NULL,
    speech_rate     DECIMAL(3,2) NOT NULL DEFAULT 1.15,
    state_notes     CLOB,
    ref_image_url   VARCHAR(512),
    deleted         TINYINT      NOT NULL DEFAULT 0,
    create_time     TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time     TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_char_project ON t_character_bible(project_id);

CREATE TABLE IF NOT EXISTS t_story_chunk (
    id              BIGINT PRIMARY KEY,
    project_id      BIGINT       NOT NULL,
    seq             INT          NOT NULL,
    title           VARCHAR(128),
    raw_text        CLOB         NOT NULL,
    rolling_summary CLOB,
    tail_excerpt    VARCHAR(300),
    deleted         TINYINT      NOT NULL DEFAULT 0,
    create_time     TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time     TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_chunk_proj_seq ON t_story_chunk(project_id, seq);

CREATE TABLE IF NOT EXISTS t_scene_asset (
    id                  BIGINT PRIMARY KEY,
    project_id          BIGINT       NOT NULL,
    chunk_id            BIGINT       NOT NULL,
    seq                 INT          NOT NULL,
    speaker_key         VARCHAR(64)  NOT NULL DEFAULT 'narrator',
    character_keys_json CLOB,
    narration           CLOB         NOT NULL,
    emotion             VARCHAR(32)  NOT NULL DEFAULT 'calm',
    visual_prompt_en    CLOB         NOT NULL,
    camera_motion       VARCHAR(32)  NOT NULL DEFAULT 'zoom_in',
    image_url           VARCHAR(512),
    image_seed          BIGINT,
    image_prompt_hash   VARCHAR(64),
    audio_url           VARCHAR(512),
    duration_ms         INT          NOT NULL DEFAULT 3000,
    tts_hash            VARCHAR(64),
    subtitle_json       CLOB,
    status              VARCHAR(32)  NOT NULL DEFAULT 'DRAFT',
    error_message       CLOB,
    version             INT          NOT NULL DEFAULT 0,
    deleted             TINYINT      NOT NULL DEFAULT 0,
    create_time         TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time         TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);
ALTER TABLE t_scene_asset ADD COLUMN IF NOT EXISTS character_keys_json CLOB;
ALTER TABLE t_scene_asset ADD COLUMN IF NOT EXISTS image_prompt_hash VARCHAR(64);
ALTER TABLE t_scene_asset ADD COLUMN IF NOT EXISTS tts_hash VARCHAR(64);
ALTER TABLE t_scene_asset ADD COLUMN IF NOT EXISTS error_message CLOB;
CREATE INDEX IF NOT EXISTS idx_scene_chunk ON t_scene_asset(chunk_id, seq);
CREATE INDEX IF NOT EXISTS idx_scene_proj ON t_scene_asset(project_id);

CREATE TABLE IF NOT EXISTS t_workflow_run (
    id              BIGINT PRIMARY KEY,
    project_id      BIGINT       NOT NULL,
    trigger_node_id VARCHAR(64),
    status          VARCHAR(32)  NOT NULL,
    node_cache_json CLOB,
    token_usage     INT          NOT NULL DEFAULT 0,
    error_message   CLOB,
    start_time      TIMESTAMP,
    end_time        TIMESTAMP,
    deleted         TINYINT      NOT NULL DEFAULT 0,
    create_time     TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time     TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_run_proj ON t_workflow_run(project_id);
