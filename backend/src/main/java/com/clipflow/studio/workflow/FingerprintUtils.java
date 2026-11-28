package com.clipflow.studio.workflow;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

/**
 * 工作流节点与单镜媒体资产 SHA-256 短指纹计算工具类。
 */
public final class FingerprintUtils {

    private FingerprintUtils() {}

    /**
     * 计算输入字符串的 SHA-256 前 16 位十六进制短指纹（用于节点级与单镜级缓存比对）。
     */
    public static String sha256Short(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest((input == null ? "" : input).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 16);
        } catch (Exception e) {
            return Integer.toHexString(input == null ? 0 : input.hashCode());
        }
    }
}
