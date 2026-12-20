package com.fenghuo.core.ui;

import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.GlyphLayout;

/** 卡片：面板的可选中变体，顶部图 + 标题 + 副标题，用于地图卡、阵营卡这类条目。 */
public class UiCard extends UiPanel {

    public String subtitle;
    public boolean selected;
    public String imageId;
    public float imageH = 92f;
    public float imagePad = 10f;
    public int subtitleColor = UiTheme.TEXT_DIM;

    public UiCard() {
        super();
        titleH = 30f;
        cloudTitle = false;
        cornerLen = 10f;
    }

    public UiCard(float x, float y, float w, float h) {
        super(x, y, w, h);
        titleH = 30f;
        cloudTitle = false;
        cornerLen = 10f;
    }

    @Override
    protected int resolveBorder() {
        return selected ? UiTheme.GOLD_BRIGHT : UiTheme.GOLD_LINE;
    }

    @Override
    protected int resolveFill() {
        if (selected) return UiTheme.SELECT_FILL;
        return hovered ? UiTheme.BTN_FILL_HOVER : UiTheme.PANEL_FILL;
    }

    @Override
    protected void draw(UiSkin skin) {
        super.draw(skin);
        paintImage(skin);
        paintSubtitle(skin);
    }

    protected void paintImage(UiSkin skin) {
        if (imageId == null) return;
        Texture tex = skin.texture(imageId);
        if (tex == null) return;
        float top = y + Math.min(titleH, h * 0.3f) + imagePad * 0.5f;
        float iw = w - imagePad * 2f;
        float ih = Math.min(imageH, h - (top - y) - 40f);
        if (iw <= 0f || ih <= 0f) return;
        skin.text();
        skin.batch().setColor(1f, 1f, 1f, alpha);
        skin.batch().draw(tex, x + imagePad, top, iw, ih);
        skin.batch().setColor(1f, 1f, 1f, 1f);
    }

    protected void paintSubtitle(UiSkin skin) {
        if (subtitle == null || subtitle.isEmpty()) return;
        skin.text();
        BitmapFont f = skin.font();
        GlyphLayout g = skin.measure();
        g.setText(f, subtitle);
        float avail = Math.max(8f, w - imagePad * 2f);
        float sc = 1f;
        if (g.width > avail && g.width > 0f) {
            sc = Math.max(0.7f, avail / g.width);
            f.getData().setScale(sc);
            g.setText(f, subtitle);
        }
        float lx = x + imagePad;
        float ly = y + h - imagePad - g.height;
        int a = subtitleColor >>> 24;
        f.setColor(skin.color(subtitleColor & 0xFFFFFF, (a == 0 ? 1f : a / 255f) * alpha));
        f.draw(skin.batch(), subtitle, lx, ly);
        if (sc != 1f) f.getData().setScale(1f);
    }
}