package com.clipflow.studio.ai;

import com.clipflow.studio.config.AppStorageProperties;
import com.clipflow.studio.exception.BusinessException;
import com.clipflow.studio.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 本地媒体静态资产存储服务：负责分镜图片、TTS 音频与成片 MP4 的读写、URL 转换及防目录穿越安全校验。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LocalAssetStorage {

    private final AppStorageProperties properties;

    /**
     * 将相对路径解析为安全的本地绝对路径（拦截 .. 目录穿越攻击并自动创建父目录）。
     */
    public Path resolvePath(String relativePath) {
        Path base = Path.of(properties.baseDir()).toAbsolutePath().normalize();
        Path target = base.resolve(relativePath).normalize();
        if (!target.startsWith(base)) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "非法的静态资产存储路径");
        }
        try {
            Files.createDirectories(target.getParent());
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "创建静态资产目录失败");
        }
        return target;
    }

    /**
     * 将字节数组落盘并返回前端可直接访问的公开 URL（如 /files/projects/...）。
     */
    public String saveBytes(String relativePath, byte[] bytes) {
        Path path = resolvePath(relativePath);
        try {
            Files.write(path, bytes);
            return toPublicUrl(relativePath);
        } catch (IOException e) {
            log.error("写入媒体资产文件失败: {}", path, e);
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "写入媒体资产文件失败");
        }
    }

    /**
     * 将相对文件路径拼接为公开 HTTP 访问路径。
     */
    public String toPublicUrl(String relativePath) {
        String prefix = properties.publicUrlPrefix();
        if (prefix.endsWith("/")) {
            prefix = prefix.substring(0, prefix.length() - 1);
        }
        String clean = relativePath.startsWith("/") ? relativePath.substring(1) : relativePath;
        return prefix + "/" + clean;
    }

    /**
     * 从公开 HTTP 访问路径反解回本地磁盘绝对路径（供 FFmpeg 读取原图与音频合成视频）。
     */
    public Path resolveFromPublicUrl(String publicUrl) {
        if (publicUrl == null || publicUrl.isBlank()) {
            return null;
        }
        String prefix = properties.publicUrlPrefix();
        if (!prefix.endsWith("/")) {
            prefix = prefix + "/";
        }
        if (publicUrl.startsWith(prefix)) {
            String rel = publicUrl.substring(prefix.length());
            return resolvePath(rel);
        }
        return null;
    }
}
