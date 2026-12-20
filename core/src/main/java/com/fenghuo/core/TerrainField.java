package com.fenghuo.core;

/**
 * 地形高程场。
 *
 * 以前这张 (MAP+1)^2 的浮点数组挂成 Battlefield 的静态字段，任何类都能直接
 * 读写，换一张地图会悄悄改掉所有读到它的东西。现在收成实例：Sim 建一份，
 * BattlefieldView 拿同一份，谁读谁写一目了然。
 */
public final class TerrainField {

    /** 山峰：{格 x, 格 y, 半径(格), 峰高(世界单位)} */
    private static final float[][] HILLS = {
        {24f, 30f, 12f, 96f},
        {56f, 26f, 12f, 74f},
        {30f, 58f, 13f, 88f},
        {60f, 58f, 11f, 62f},
        {13f, 46f, 10f, 48f},
    };
    private static final float SPAWN_R = 13f;

    /** 真地形开关：顶点位移版在正交俯视相机下会把斜面贴图拉成竖条纹，
     *  且需要网格细分 + 物件跟随才能立起来，先关掉，等专项改造。 */
    public static final boolean ENABLED = false;

    private final int cells;
    private final int stride;
    private final float[] height;

    public TerrainField() {
        this.cells = Model.MAP;
        this.stride = cells + 1;
        this.height = new float[stride * stride];
    }

    public int cells() { return cells; }
    public int stride() { return stride; }
    public float[] raw() { return height; }
    public boolean enabled() { return ENABLED; }

    /** 顶点高程，越界自动夹边，调用方不必自己 clamp。 */
    public float at(int vx, int vy) {
        int x = vx < 0 ? 0 : (vx > cells ? cells : vx);
        int y = vy < 0 ? 0 : (vy > cells ? cells : vy);
        return height[y * stride + x];
    }

    /** 由地形码重建高程场。整张图重算，进场时调一次。 */
    public void build(int[] terrain) {
        if (!ENABLED) { java.util.Arrays.fill(height, 0f); return; }
        int n = cells;
        float[] raw = new float[stride * stride];
        boolean[] wet = new boolean[stride * stride];
        for (int vy = 0; vy <= n; vy++) for (int vx = 0; vx <= n; vx++) {
            int vi = vy * stride + vx;
            int c = 0; float e = 0f; boolean w = false;
            for (int oy = -1; oy <= 0; oy++) for (int ox = -1; ox <= 0; ox++) {
                int tx = vx + ox, ty = vy + oy;
                if (tx < 0 || ty < 0 || tx >= n || ty >= n) continue;
                int tp = terrain[ty * n + tx];
                e += Battlefield.elevation(tp); c++;
                if (tp == 5) w = true;
            }
            wet[vi] = w;
            float hgt = 0f;
            if (!w) {
                for (float[] hl : HILLS) {
                    float dx = (vx - hl[0]) / hl[2], dy = (vy - hl[1]) / hl[2];
                    float d2 = dx * dx + dy * dy;
                    if (d2 < 1f) { float t = 1f - d2; hgt += hl[3] * t * t * (.62f + .38f * t); }
                }
                hgt += (vn(vx * .21f, vy * .21f) - .5f) * 20f
                     + (vn(vx * .47f + 13f, vy * .47f + 7f) - .5f) * 8f;
                if (c > 0) hgt += e / c * 20f;   // CANYON 的阶梯石台
                float bank = 0f;
                for (int oy = -2; oy <= 2; oy++) for (int ox = -2; ox <= 2; ox++) {
                    int tx = vx + ox, ty = vy + oy;
                    if (tx < 0 || ty < 0 || tx >= n || ty >= n) continue;
                    if (terrain[ty * n + tx] == 5)
                        bank = Math.max(bank, 1f - (Math.abs(ox) + Math.abs(oy)) / 4.2f);
                }
                hgt *= 1f - bank;
                float ds = (float) Math.min(Math.hypot(vx - 7, vy - (n - 9)),
                                            Math.hypot(vx - (n - 9), vy - 7));
                hgt *= smoothstep(SPAWN_R, SPAWN_R + 9f, ds);
            }
            raw[vi] = hgt;
        }
        for (int pass = 0; pass < 2; pass++) {
            float[] tmp = new float[stride * stride];
            for (int vy = 0; vy <= n; vy++) for (int vx = 0; vx <= n; vx++) {
                float s = 0f; int c = 0;
                for (int oy = -1; oy <= 1; oy++) for (int ox = -1; ox <= 1; ox++) {
                    int tx = vx + ox, ty = vy + oy;
                    if (tx < 0 || ty < 0 || tx > n || ty > n) continue;
                    s += raw[ty * stride + tx]; c++;
                }
                tmp[vy * stride + vx] = s / c;
            }
            raw = tmp;
        }
        for (int i = 0; i < height.length; i++) height[i] = wet[i] ? 0f : Math.max(0f, raw[i]);
    }

    /** 世界坐标处的地面高度。渲染与单位落脚点共用这一个入口。 */
    public float hWorld(float wx, float wz) {
        int n = cells;
        float gx = wx / (float) Model.TILE, gz = wz / (float) Model.TILE;
        if (gx < 0f) gx = 0f; else if (gx > n - .001f) gx = n - .001f;
        if (gz < 0f) gz = 0f; else if (gz > n - .001f) gz = n - .001f;
        int ix = (int) gx, iz = (int) gz;
        float fx = gx - ix, fz = gz - iz;
        int ix1 = ix + 1, iz1 = iz + 1;
        float h00 = height[iz * stride + ix], h10 = height[iz * stride + ix1];
        float h01 = height[iz1 * stride + ix], h11 = height[iz1 * stride + ix1];
        return lerpf(lerpf(h00, h10, fx), lerpf(h01, h11, fx), fz);
    }

    /** 格心高度：烘焙逐像素光照用。 */
    public float hCell(int tx, int ty) {
        int n = cells;
        int x0 = tx < 0 ? 0 : (tx > n ? n : tx);
        int y0 = ty < 0 ? 0 : (ty > n ? n : ty);
        int x1 = Math.min(n, x0 + 1), y1 = Math.min(n, y0 + 1);
        return .25f * (height[y0 * stride + x0] + height[y0 * stride + x1]
                     + height[y1 * stride + x0] + height[y1 * stride + x1]);
    }

    private static float lerpf(float a, float b, float t) { return a + (b - a) * t; }

    private static float smoothstep(float e0, float e1, float x) {
        float t = (x - e0) / (e1 - e0);
        t = t < 0f ? 0f : (t > 1f ? 1f : t);
        return t * t * (3f - 2f * t);
    }

    private static float vn(float x, float y) {
        int ix = (int) Math.floor(x), iy = (int) Math.floor(y);
        float fx = x - ix, fy = y - iy;
        float u = fx * fx * (3f - 2f * fx), v = fy * fy * (3f - 2f * fy);
        float a = hash2(ix, iy), b = hash2(ix + 1, iy);
        float c = hash2(ix, iy + 1), d = hash2(ix + 1, iy + 1);
        return lerpf(lerpf(a, b, u), lerpf(c, d, u), v);
    }

    private static float hash2(int x, int y) {
        int h = x * 374761393 + y * 668265263;
        h = (h ^ (h >>> 13)) * 1274126177;
        h ^= h >>> 16;
        return (h & 0x7FFFFFFF) / (float) 0x7FFFFFFF;
    }
}