package com.clipflow.studio.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.BlockAttackInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.OptimisticLockerInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * MyBatis-Plus 持久层配置与强类型配置属性激活：
 * 按推荐顺序依次注册乐观锁拦截器、防全表更新/删除拦截器、分页拦截器（放最后）。
 */
@Configuration
@MapperScan("com.clipflow.studio.mapper")
@EnableConfigurationProperties({AppStorageProperties.class, FfmpegProperties.class, AiProperties.class})
public class MybatisPlusConfig {

    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        // 1. 乐观锁插件（配合实体 @Version 保护画布并发保存）
        interceptor.addInnerInterceptor(new OptimisticLockerInnerInterceptor());
        // 2. 防全表误更新/误删拦截器
        interceptor.addInnerInterceptor(new BlockAttackInnerInterceptor());
        // 3. 分页插件（固定放在最后，限制单页最大条数防止大查询拖垮内存）
        PaginationInnerInterceptor pagination = new PaginationInnerInterceptor(DbType.MYSQL);
        pagination.setMaxLimit(500L);
        interceptor.addInnerInterceptor(pagination);
        return interceptor;
    }
}
