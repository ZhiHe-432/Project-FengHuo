package com.fenghuo.core;

/**
 * 地面材质细节层（草 / 干草 / 路面 / 岩石 / 水）的强度开关。
 *
 * 原来这五个数是 BattlefieldView 里的 static final 常量，强度为 0 时整片地面
 * 只剩烘焙底色 —— 而且改一次要重编译。现在做成实例，能挂到画质档上：
 * 关 / 低 / 中 / 高 四档对应 0 / 35% / 65% / 100%。
 */
public final class DetailLayerSettings {

    public static final int TIER_OFF = 0, TIER_LOW = 1, TIER_MID = 2, TIER_HIGH = 3;

    /** 高档基准强度，顺序与 BattlefieldView 的 L_* 常量一致。 */
    private static final float[] BASE = {.13f, .11f, .17f, .13f, .88f};
    /** 每档的缩放。0 档直接关掉，省掉五片网格。 */
    private static final float[] TIER_SCALE = {0f, .35f, .65f, 1f};
    /** 低于这个值的顶点直接不建四边形。 */
    public static final float CULL = .004f;

    private final float[] current = new float[BASE.length];
    private int tier = TIER_HIGH;

    public DetailLayerSettings() { apply(); }

    public int tier() { return tier; }

    public void setTier(int t) {
        int next = t < TIER_OFF ? TIER_OFF : (t > TIER_HIGH ? TIER_HIGH : t);
        if (next == tier) return;
        tier = next;
        apply();
    }

    public float strength(int layer) {
        return layer < 0 || layer >= current.length ? 0f : current[layer];
    }

    /** 全关时可以直接跳过五层网格的构建。 */
    public boolean anyVisible() {
        for (float v : current) if (v > CULL) return true;
        return false;
    }

    private void apply() {
        float k = TIER_SCALE[tier];
        for (int i = 0; i < BASE.length; i++) current[i] = BASE[i] * k;
    }
}