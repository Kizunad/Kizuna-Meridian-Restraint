package dev.kizuna.meridian.restraint;

/**
 * 手铐、脚铐。各自比哪一组肌肉，按组织标签找：标签由身体内容声明（人体、尸修、猪灵都用同一对标签），
 * 本附属不按物种或组织名写死。
 */
public enum CuffKind {
    HANDS("hands", "human:arm_muscle"),
    LEGS("legs", "human:leg_muscle");

    private final String id;
    private final String muscleTag;

    CuffKind(String id, String muscleTag) {
        this.id = id;
        this.muscleTag = muscleTag;
    }

    public String id() {
        return id;
    }

    public String muscleTag() {
        return muscleTag;
    }
}
