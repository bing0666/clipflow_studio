package com.clipflow.studio.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.clipflow.studio.model.entity.Project;
import org.apache.ibatis.annotations.Mapper;

/**
 * 短视频工作流项目主表（t_project）持久层 Mapper。
 */
@Mapper
public interface ProjectMapper extends BaseMapper<Project> {
}
