package com.fenghuo.core.ui;

import com.badlogic.gdx.graphics.Texture;

/**
 * 鎏金云纹按钮：双线描金 + 四角云头。
 *
 * 云头取自 gold_corner 裁出的 cloud_head.png，四角按等比翻转复用同一张贴图，
 * 尺寸随按钮高度自适应（小按钮收小、大按钮放开），不会糊成一片。
 * 描边与云头统一压暗到暖金并去掉外圈浅色光晕，避免像贴纸。
 */
public class UiGoldButton extends UiButton {

    public String cloudTexture = "cloud_head";
    /** 云头尺寸 = 高度 × 该系数，再按上下限夹取。 */
    public float cloudScale = 0.52f;
    public float cloudMin = 14f;
    public float cloudMax = 44f;
    /** 云头着色（暖金，略暗于描边，避免抢主体）。 */
    public int cloudTint = 0xCCAA6E;
    public float cloudAlpha = 0.92f;
    /** 外框与内框的间距。 */
    public float doubleLineGap = 3f;
    public boolean cloudCorners = true;
    /** 低于该高度的扁按钮只画左右两枚云头，避免上下叠成一团。 */
    public float flatHeight = 52f;

    public UiGoldButton() {
        super();
    }

    public UiGoldButton(float x, float y, float w, float h) {
        super(x, y, w, h);
    }

    @Override
    protected void paintBox(UiSkin skin, int f, int b) {
        if (f != 0) {
            skin.fill();
            tintSelf(skin, f);
            skin.shapes().rect(x, y, w, h);
        }
        if (b == 0) return;
        skin.line();
        tintSelf(skin, b);
        skin.shapes().rect(x, y, w, h);
        if (doubleLineGap > 0f && w > doubleLineGap * 4f && h > doubleLineGap * 4f) {
            int inner = darker(b, 0.72f);
            tintSelf(skin, inner);
            skin.shapes().rect(x + doubleLineGap, y + doubleLineGap, w - doubleLineGap * 2f, h - doubleLineGap * 2f);
        }
        if (cloudCorners) {
            paintClouds(skin);
        }
    }

    protected void paintClouds(UiSkin skin) {
        Texture tex = skin.texture(cloudTexture);
        if (System.getenv("FH_UI_DBG") != null) {
            System.out.println("[CLOUD] id=" + cloudTexture + " tex=" + (tex != null)
                + " x=" + x + " y=" + y + " w=" + w + " h=" + h);
        }
        if (tex == null) return;
        float s = Math.max(cloudMin, Math.min(cloudMax, h * cloudScale));
        if (s >= w * 0.34f) return;
        float in = 1f;
        int a = cloudTint >>> 24;
        float av = (a == 0 ? 1f : a / 255f) * cloudAlpha * alpha;
        float r = ((cloudTint >> 16) & 0xFF) / 255f;
        float g = ((cloudTint >> 8) & 0xFF) / 255f;
        float bl = (cloudTint & 0xFF) / 255f;

        skin.text();
        skin.batch().setColor(r, g, bl, av);
        int tw = tex.getWidth();
        int th = tex.getHeight();
        float xl = x + in;
        float xr = x + w - in - s;

        if (h < flatHeight) {
            // 扁按钮：四角云头会上下叠在一起，改为左右各一枚、垂直居中
            float cy = y + (h - s) * 0.5f;
            skin.batch().draw(tex, xl, cy, s, s, 0, 0, tw, th, false, false);
            skin.batch().draw(tex, xr, cy, s, s, 0, 0, tw, th, true, false);
        } else {
            float yt = y + in;
            float yb = y + h - in - s;
            skin.batch().draw(tex, xl, yt, s, s, 0, 0, tw, th, false, false);
            skin.batch().draw(tex, xr, yt, s, s, 0, 0, tw, th, true, false);
            skin.batch().draw(tex, xl, yb, s, s, 0, 0, tw, th, false, true);
            skin.batch().draw(tex, xr, yb, s, s, 0, 0, tw, th, true, true);
        }
        skin.batch().setColor(1f, 1f, 1f, 1f);
    }

    /** 按比例压暗一个颜色。 */
    protected static int darker(int argb, float k) {
        int a = argb >>> 24;
        int r = (int) (((argb >> 16) & 0xFF) * k);
        int g = (int) (((argb >> 8) & 0xFF) * k);
        int b = (int) ((argb & 0xFF) * k);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }
}