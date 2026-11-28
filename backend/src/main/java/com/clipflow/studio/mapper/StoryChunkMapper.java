package com.clipflow.studio.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.clipflow.studio.model.entity.StoryChunk;
import org.apache.ibatis.annotations.Mapper;

/**
 * 文本分片与 L3 滚动摘要压缩表（t_story_chunk）持久层 Mapper。
 */
@Mapper
public interface StoryChunkMapper extends BaseMapper<StoryChunk> {
}
