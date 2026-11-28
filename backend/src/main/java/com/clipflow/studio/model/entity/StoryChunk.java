package com.clipflow.studio.model.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 文本分片与 L3 跨片滚动摘要表实体（对应表 t_story_chunk）。
 */
@Data
@TableName("t_story_chunk")
public class StoryChunk {

    /** 雪花主键 ID */
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 所属项目 ID */
    private Long projectId;
    /** 分片顺序号（从 1 开始连续递增） */
    private Integer seq;
    /** 分片幕标题 */
    private String title;
    /** 后端按段落索引无损截取的分片原文 */
    private String rawText;
    /** 截至当前分片结束时的全局滚动剧情摘要（<=300字） */
    private String rollingSummary;
    /** 当前分片末尾原文摘录（供下一分片 L1 短期记忆做台词自然衔接） */
    private String tailExcerpt;

    /** 逻辑删除标志 */
    @TableLogic
    private Integer deleted;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
