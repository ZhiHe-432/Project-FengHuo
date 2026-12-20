package com.fenghuo.core;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.utils.Disposable;
import java.util.HashMap;
import java.util.Map;

/**
 * 纹理仓库。
 *
 * 全工程只有这一张实例表：命中即复用，退出时 dispose() 一次放干净。
 * 贴图加载也集中在这里，包括按画质档压缩最长边 —— 精模自带的涂装是 2048² 甚至 4096²，
 * 92 个资产全量常驻会吃掉几百 MB 显存，而顶视角下缩到 1280 肉眼几乎看不出。
 */
public final class AssetStore implements Disposable {

    private final Map<String, Texture> textures = new HashMap<String, Texture>();
    /** 所有已发出的贴图（含换档前的旧尺寸）：材质里还握着引用，只能在退出时统一释放。 */
    private final java.util.ArrayList<Texture> retained = new java.util.ArrayList<Texture>();

    /** 模型贴图最长边上限，0 表示按原尺寸加载。 */
    private int maxEdge;

    /**
     * 设置贴图上限（像素）。换档时【绝不销毁已发出的贴图】：
     * 已经解析好的 Model 材质里仍持有旧 Texture 引用，dispose 后 GL 采样返回全黑，
     * 表现为低模/高模/图鉴整批模型变成黑剪影。旧贴图保留到退出时释放；
     * 新档位只影响之后新加载的贴图（缓存键带 @maxEdge，互不冲突）。
     */
    public void setMaxEdge(int px) {
        int v = Math.max(0, px);
        if (v == maxEdge) return;
        maxEdge = v;
    }

    public int maxEdge() { return maxEdge; }

    /** 按路径取贴图；不存在或解码失败返回 null，调用方按无贴图降级。 */
    public Texture texture(FileHandle f) {
        if (f == null || !f.exists()) return null;
        String key = f.path() + "@" + maxEdge;
        Texture hit = textures.get(key);
        if (hit != null) return hit;
        try {
            Texture t = loadScaled(f);
            textures.put(key, t);
            retained.add(t);
            return t;
        } catch (Throwable e) {
            Gdx.app.error("AssetStore", "texture " + key, e);
            return null;
        }
    }

    /** 读 Pixmap → 按上限双线性缩小 → 上传。上限为 0 时走原生路径，不做额外拷贝。 */
    private Texture loadScaled(FileHandle f) {
        if (maxEdge <= 0) return new Texture(f);
        Pixmap src = new Pixmap(f);
        Pixmap dst = null;
        try {
            int w = src.getWidth(), h = src.getHeight();
            int longEdge = Math.max(w, h);
            if (longEdge <= maxEdge) return new Texture(src, true);
            float k = maxEdge / (float) longEdge;
            int nw = Math.max(1, Math.round(w * k));
            int nh = Math.max(1, Math.round(h * k));
            dst = new Pixmap(nw, nh, src.getFormat());
            dst.setFilter(Pixmap.Filter.BiLinear);
            dst.drawPixmap(src, 0, 0, w, h, 0, 0, nw, nh);
            return new Texture(dst, true);
        } finally {
            src.dispose();
            if (dst != null) dst.dispose();
        }
    }

    public int textureCount() { return textures.size(); }

    @Override
    public void dispose() {
        for (Texture t : retained) {
            try { t.dispose(); } catch (Throwable ignored) { /* 重复释放不致命 */ }
        }
        retained.clear();
        textures.clear();
    }
}