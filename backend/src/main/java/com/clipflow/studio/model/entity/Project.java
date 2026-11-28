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
 * 短视频工作流项目主表实体（对应表 t_project）。
 */
@Data
@TableName("t_project")
public class Project {

    /** 雪花算法生成主键 ID */
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 项目标题 */
    private String title;
    /** 内容赛道分类：COMIC_DRAMA / NOVEL_PROMO / SCIENCE */
    private String category;
    /** 全局画风预设编码 */
    private String stylePreset;
    /** 全局画风英文提示词后缀 */
    private String stylePromptEn;
    /** 画幅比例（默认 9:16） */
    private String aspectRatio;
    /** 小说章节或科普原始长文本 */
    private String sourceText;
    /** Vue Flow 静态画布拓扑与配置 JSON（受 version 乐观锁保护） */
    private String graphJson;
    /** 后台工作流各节点运行状态与缓存 Hash JSON（与静态画布解耦，避免运行期拖拽冲突） */
    private String nodeStatesJson;
    /** 最新合成的 1080x1920 成片视频 URL */
    private String finalVideoUrl;

    /** 画布并发保存乐观锁版本号 */
    @Version
    private Integer version;

    /** 逻辑删除标志（0 未删，1 已删） */
    @TableLogic
    private Integer deleted;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    /** 最后更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
