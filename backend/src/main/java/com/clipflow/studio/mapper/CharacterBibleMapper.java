package com.clipflow.studio.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.clipflow.studio.model.entity.CharacterBible;
import org.apache.ibatis.annotations.Mapper;

/**
 * L2 角色与世界观记忆设定表（t_character_bible）持久层 Mapper。
 */
@Mapper
public interface CharacterBibleMapper extends BaseMapper<CharacterBible> {
}
