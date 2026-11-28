package com.clipflow.studio.model.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 分镜脚本与音画资产表实体（对应表 t_scene_asset，“以音定画”与单镜级缓存核心表）。
 */
@Data
@TableName("t_scene_asset")
public class SceneAsset {

    /** 雪花主键 ID */
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 所属项目 ID */
    private Long projectId;
    /** 所属文本分片 ID */
    private Long chunkId;
    /** 全局分镜顺序号（从 1 开始） */
    private Integer seq;
    /** 本镜配音说话人 charKey（如 narrator 或角色键，决定 TTS 音色） */
    private String speakerKey;
    /** 本镜画面实际出场角色 charKey 数组 JSON（决定生图注入哪些角色外貌词，解决旁白镜头换脸问题） */
    private String characterKeysJson;
    /** 口播旁白或角色对话文本 */
    private String narration;
    /** 情绪标签（calm / tense / angry / sad / excited / whisper） */
    private String emotion;
    /** 注入角色外貌与全局画风后的分镜英文生图提示词 */
    private String visualPromptEn;
    /** 2.5D 运镜方式（zoom_in / zoom_out / pan_left / pan_right / static） */
    private String cameraMotion;
    /** 分镜图访问 URL */
    private String imageUrl;
    /** 生图随机种子 */
    private Long imageSeed;
    /** 单镜生图输入 Hash 指纹（未变则增量重跑时直接复用原图；手动上传图片以 manual: 开头保护） */
    private String imagePromptHash;
    /** TTS 音频访问 URL */
    private String audioUrl;
    /** TTS 音频真实毫秒时长（以音定画核心字段，决定画面时长与字幕时间轴） */
    private Integer durationMs;
    /** 单镜 TTS 输入 Hash 指纹（台词/音色/语速未变则跳过重新配音） */
    private String ttsHash;
    /** 可选的分镜字幕附加样式 JSON */
    private String subtitleJson;
    /** 资产状态：DRAFT / PLANNED / READY / FAILED */
    private String status;
    /** 单镜生成失败或触发内容安全审核时的详细原因（实现单镜级失败隔离） */
    private String errorMessage;

    /** 乐观锁版本号 */
    @Version
    private Integer version;

    /** 逻辑删除标志 */
    @TableLogic
    private Integer deleted;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
