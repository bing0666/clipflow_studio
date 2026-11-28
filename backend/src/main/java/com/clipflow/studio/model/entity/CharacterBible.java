package com.clipflow.studio.model.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * L2 结构化角色记忆设定表实体（对应表 t_character_bible）。
 */
@Data
@TableName("t_character_bible")
public class CharacterBible {

    /** 雪花主键 ID */
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 所属项目 ID */
    private Long projectId;
    /** 程序内部引用唯一键（如 narrator、char_linfeng） */
    private String charKey;
    /** 角色展示名称 */
    private String name;
    /** 角色别名 JSON 数组（用于长文中实体召回匹配，如 ["少年","黑衣少年"]） */
    private String aliasesJson;
    /** 锁定的角色英文外貌描述词（生图时自动注入以保持跨镜人物一致） */
    private String appearanceEn;
    /** 绑定的专属 TTS 音色 ID */
    private String voiceId;
    /** 专属配音语速倍率（如 1.15） */
    private BigDecimal speechRate;
    /** 随剧情推进提取的角色动态状态增量（如受伤、获得宝物） */
    private String stateNotes;
    /** 可选的角色参考定妆照 URL */
    private String refImageUrl;

    /** 逻辑删除标志 */
    @TableLogic
    private Integer deleted;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
