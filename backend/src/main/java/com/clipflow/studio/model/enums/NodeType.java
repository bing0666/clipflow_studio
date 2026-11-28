package com.clipflow.studio.model.enums;

/**
 * 无限节点画布支持的可插拔工作流节点类型枚举（支持自由增删连线与多分支编排）。
 */
public enum NodeType {
    /** 原始长文本与全局画风输入节点 */
    TEXT_INPUT,
    /** 段落索引无损分片与滚动压缩节点 */
    CHUNK,
    /** L2 角色记忆卡（外貌锁脸词与绑定音色）节点 */
    CHARACTER_BIBLE,
    /** 多角色口播与对话脚本生成节点 */
    SCRIPT,
    /** 分镜导演微 Agent 质检与外貌注入节点 */
    STORYBOARD,
    /** 首帧 9:16 分镜生图与多角色 TTS 配音对齐节点 */
    MEDIA_BATCH,
    /** 独立动态视频生成（百炼/智谱 I2V）与本机双帧口型同步驱动节点 */
    VIDEO_MOTION,
    /** 情绪氛围 BGM 配乐生成与人声自动闪避（Ducking）混音节点 */
    BGM_MIX,
    /** 9:16 竖屏爆款海报封面合成与短视频标题话题生成节点 */
    COVER_GEN,
    /** FFmpeg 1080x1920 动态画面 + 配音 + BGM + 逐句硬烧录字幕成片导出节点 */
    COMPOSE
}
