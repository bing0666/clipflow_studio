package com.clipflow.studio.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.clipflow.studio.model.entity.SceneAsset;
import org.apache.ibatis.annotations.Mapper;

/**
 * 分镜脚本与音画资产表（t_scene_asset）持久层 Mapper。
 */
@Mapper
public interface SceneAssetMapper extends BaseMapper<SceneAsset> {
}
