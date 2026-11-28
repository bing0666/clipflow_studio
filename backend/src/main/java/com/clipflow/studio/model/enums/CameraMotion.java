package com.clipflow.studio.model.enums;

/**
 * 静态分镜图 2.5D（Ken Burns）镜头运动预设枚举。
 */
public enum CameraMotion {
    /** 缓慢推近聚焦主体 */
    ZOOM_IN("zoom_in"),
    /** 缓慢拉远展现全景 */
    ZOOM_OUT("zoom_out"),
    /** 水平向左摇移 */
    PAN_LEFT("pan_left"),
    /** 水平向右摇移 */
    PAN_RIGHT("pan_right"),
    /** 固定静止镜头 */
    STATIC("static");

    private final String code;

    CameraMotion(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }

    /**
     * 将字符串安全解析为镜头运动枚举，未知值默认回退为 ZOOM_IN。
     */
    public static CameraMotion fromCode(String value) {
        if (value == null) {
            return ZOOM_IN;
        }
        for (CameraMotion motion : values()) {
            if (motion.code.equalsIgnoreCase(value) || motion.name().equalsIgnoreCase(value)) {
                return motion;
            }
        }
        return ZOOM_IN;
    }
}
