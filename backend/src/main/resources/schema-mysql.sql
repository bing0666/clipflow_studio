-- MySQL 8.0 Production Schema for ClipFlow Studio MVP
CREATE DATABASE IF NOT EXISTS clipflow_studio DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE clipflow_studio;

-- 1. 项目与画布主表（静态拓扑 graph_json 与动态运行态 node_states_json 解耦，避免运行期拖拽触发乐观锁冲突）
CREATE TABLE IF NOT EXISTS t_project (
    id               BIGINT PRIMARY KEY COMMENT '雪花ID',
    title            VARCHAR(128) NOT NULL COMMENT '项目标题',
    category         VARCHAR(32)  NOT NULL DEFAULT 'COMIC_DRAMA' COMMENT 'COMIC_DRAMA/NOVEL_PROMO/SCIENCE',
    style_preset     VARCHAR(64)  NOT NULL DEFAULT 'anime_cel' COMMENT '全局画风预设',
    style_prompt_en  TEXT         COMMENT '全局画风英文后缀',
    aspect_ratio     VARCHAR(16)  NOT NULL DEFAULT '9:16' COMMENT '画幅比例',
    source_text      LONGTEXT     COMMENT '原始长文本',
    graph_json       LONGTEXT     COMMENT 'Vue Flow 画布静态拓扑与节点配置JSON',
    node_states_json LONGTEXT     COMMENT '各节点最新运行状态与inputHash缓存JSON(与画布拖拽乐观锁解耦)',
    final_video_url  VARCHAR(512) COMMENT '最新成片URL',
    version          INT          NOT NULL DEFAULT 0 COMMENT '画布编辑乐观锁版本号',
    deleted          TINYINT      NOT NULL DEFAULT 0 COMMENT '逻辑删除 0否1是',
    create_time      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='短视频工作流项目表';

-- 2. L2 角色与世界观记忆表（通过虚拟生成列 active_char_key 解决逻辑删除 deleted=0/1 与唯一索引冲突）
CREATE TABLE IF NOT EXISTS t_character_bible (
    id               BIGINT PRIMARY KEY COMMENT '雪花ID',
    project_id       BIGINT       NOT NULL,
    char_key         VARCHAR(64)  NOT NULL COMMENT '程序引用唯一键 如 char_linfeng',
    name             VARCHAR(64)  NOT NULL COMMENT '角色名称',
    aliases_json     TEXT         COMMENT '别名数组JSON ["少年","黑衣人"]',
    appearance_en    TEXT         NOT NULL COMMENT '锁定外貌英文Prompt',
    voice_id         VARCHAR(64)  NOT NULL COMMENT '绑定的TTS音色ID',
    speech_rate      DECIMAL(3,2) NOT NULL DEFAULT 1.15 COMMENT '语速倍率',
    state_notes      TEXT         COMMENT '动态状态增量记忆(如受伤/换装)',
    ref_image_url    VARCHAR(512) COMMENT '角色参考定妆照URL(可选)',
    deleted          TINYINT      NOT NULL DEFAULT 0 COMMENT '逻辑删除 0否1是',
    active_char_key  VARCHAR(64)  GENERATED ALWAYS AS (IF(deleted = 0, char_key, NULL)) VIRTUAL COMMENT '仅未删除记录参与唯一约束',
    create_time      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_proj_active_char (project_id, active_char_key),
    KEY idx_char_project (project_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='L2角色记忆设定表';

-- 3. 文本分片与滚动压缩摘要表
CREATE TABLE IF NOT EXISTS t_story_chunk (
    id              BIGINT PRIMARY KEY COMMENT '雪花ID',
    project_id      BIGINT       NOT NULL,
    seq             INT          NOT NULL COMMENT '分片顺序号(从1开始)',
    title           VARCHAR(128) COMMENT '分片小标题',
    raw_text        TEXT         NOT NULL COMMENT '后端按段落边界无损截取的分片原文',
    rolling_summary TEXT         COMMENT '截至本片的全局滚动摘要(<=300字)',
    tail_excerpt    VARCHAR(300) COMMENT '本片末尾原文(供下一片L1衔接)',
    deleted         TINYINT      NOT NULL DEFAULT 0,
    create_time     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    KEY idx_chunk_proj_seq (project_id, seq)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='文本分片与压缩记忆表';

-- 4. 分镜与媒体资产表（拆分说话人 speaker_key 与画面出场角色 character_keys_json，支持单镜级 Hash 缓存与失败隔离）
CREATE TABLE IF NOT EXISTS t_scene_asset (
    id                   BIGINT PRIMARY KEY COMMENT '雪花ID',
    project_id           BIGINT       NOT NULL,
    chunk_id             BIGINT       NOT NULL,
    seq                  INT          NOT NULL COMMENT '全局分镜顺序号',
    speaker_key          VARCHAR(64)  NOT NULL DEFAULT 'narrator' COMMENT '说话人Key(驱动TTS音色)',
    character_keys_json  TEXT         COMMENT '本镜画面出场角色Key数组JSON(驱动生图外貌锁脸)',
    narration            TEXT         NOT NULL COMMENT '口播/对话文本',
    emotion              VARCHAR(32)  NOT NULL DEFAULT 'calm',
    visual_prompt_en     TEXT         NOT NULL COMMENT '分镜主体英文Prompt',
    camera_motion        VARCHAR(32)  NOT NULL DEFAULT 'zoom_in',
    image_url            VARCHAR(512) COMMENT '生成的分镜图URL',
    image_seed           BIGINT       COMMENT '生图随机种子',
    image_prompt_hash    VARCHAR(64)  COMMENT '单镜生图输入指纹(命中则跳过重绘)',
    audio_url            VARCHAR(512) COMMENT 'TTS音频URL',
    duration_ms          INT          NOT NULL DEFAULT 3000 COMMENT '音频真实时长(ms)，决定画面时长',
    tts_hash             VARCHAR(64)  COMMENT '单镜TTS输入指纹(命中则跳过重配)',
    subtitle_json        TEXT         COMMENT '字幕时间戳与样式JSON',
    status               VARCHAR(32)  NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT/PLANNED/GENERATING/READY/FAILED',
    error_message        TEXT         COMMENT '单镜生成失败或敏感词拦截原因',
    version              INT          NOT NULL DEFAULT 0,
    deleted              TINYINT      NOT NULL DEFAULT 0,
    create_time          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    KEY idx_scene_chunk (chunk_id, seq),
    KEY idx_scene_proj (project_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='分镜脚本与音画资产表';

-- 5. 工作流运行批次与节点缓存快照表
CREATE TABLE IF NOT EXISTS t_workflow_run (
    id              BIGINT PRIMARY KEY COMMENT '雪花ID',
    project_id      BIGINT       NOT NULL,
    trigger_node_id VARCHAR(64)  COMMENT '触发起点节点ID(空代表全图)',
    status          VARCHAR(32)  NOT NULL COMMENT 'PENDING/RUNNING/SUCCESS/FAILED/CANCELED',
    node_cache_json LONGTEXT     COMMENT '各节点本次执行的inputHash与摘要快照',
    token_usage     INT          NOT NULL DEFAULT 0 COMMENT '本次消耗总Token数',
    error_message   TEXT         COMMENT '失败或取消原因',
    start_time      DATETIME,
    end_time        DATETIME,
    deleted         TINYINT      NOT NULL DEFAULT 0,
    create_time     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    KEY idx_run_proj (project_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='工作流运行记录表';
