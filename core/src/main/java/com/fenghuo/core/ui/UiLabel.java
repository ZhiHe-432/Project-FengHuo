package com.fenghuo.core.ui;

import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.GlyphLayout;

/**
 * 文本元素：单行、按矩形居中、超宽缩字号。
 * 所有"必须待在框里"的文字都走这里，不再各处手算基线。
 */
public class UiLabel extends UiNode {

    public String text = "";
    public int color = UiTheme.TEXT;
    public boolean alignCenter = true;
    public boolean verticalCenter = true;
    public float padX = 4f;
    public float minScale = 0.72f;

    public UiLabel() {
    }

    public UiLabel(String text, float x, float y, float w, float h) {
        super(x, y, w, h);
        this.text = text;
    }

    public UiLabel text(String value) {
        this.text = value;
        return this;
    }

    public UiLabel color(int argb) {
        this.color = argb;
        return this;
    }

    @Override
    protected void draw(UiSkin skin) {
        if (text == null || text.isEmpty()) return;
        skin.text();
        BitmapFont f = skin.font();
        GlyphLayout g = skin.measure();
        float avail = Math.max(8f, w - padX * 2f);

        g.setText(f, text);
        float sc = 1f;
        if (g.width > avail && g.width > 0f) {
            sc = Math.max(minScale, avail / g.width);
            f.getData().setScale(sc);
            g.setText(f, text);
        }

        float lx = alignCenter ? x + (w - g.width) * 0.5f : x + padX;
        float ly = verticalCenter ? y + (h - g.height) * 0.5f : y + g.height;
        int a = color >>> 24;
        f.setColor(skin.color(color & 0xFFFFFF, (a == 0 ? 1f : a / 255f) * alpha));
        f.draw(skin.batch(), text, lx, ly);
        if (sc != 1f) f.getData().setScale(1f);
    }
}