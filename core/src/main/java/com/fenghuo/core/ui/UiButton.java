package com.fenghuo.core.ui;

import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.GlyphLayout;

/**
 * 按钮基类：底板 + 描边 + 居中文案 + 可选图标。
 *
 * 文字永远按矩形做双轴居中（水平按可用宽度、垂直按字墨高度），
 * 超宽时统一缩字号而不是溢出压框——这正是之前散落各处、
 * 反复出错的「文字不在按钮中间」问题的统一解法。
 */
public class UiButton extends UiSurface {

    public String label;
    public String icon;
    public boolean primary;
    public boolean pressed;

    public int textColor = UiTheme.TEXT;
    public int textColorPrimary = UiTheme.TEXT_GOLD;
    public float minFontScale = 0.7f;
    public float textPad = UiTheme.TEXT_PAD;
    public float iconSize = 22f;
    public float iconPad = 12f;

    public UiButton() {
        fillHover = UiTheme.BTN_FILL_HOVER;
    }

    public UiButton(float x, float y, float w, float h) {
        super(x, y, w, h);
        fillHover = UiTheme.BTN_FILL_HOVER;
    }

    public UiButton text(String value) {
        this.label = value;
        return this;
    }

    public UiButton primary(boolean flag) {
        this.primary = flag;
        return this;
    }

    @Override
    protected int resolveBorder() {
        if (hovered) return UiTheme.GOLD_BRIGHT;
        return primary ? UiTheme.GOLD : UiTheme.GOLD_LINE;
    }

    /** 子类可覆盖以表达选中态文字色。 */
    protected int resolveTextColor() {
        return primary ? textColorPrimary : textColor;
    }

    @Override
    protected void draw(UiSkin skin) {
        paintBox(skin, resolveFill(), resolveBorder());
        drawLabel(skin);
    }

    protected void drawLabel(UiSkin skin) {
        if (label == null || label.isEmpty()) return;
        skin.text();
        BitmapFont f = skin.font();
        GlyphLayout g = skin.measure();
        float iconSpan = icon != null ? iconSize + iconPad + 6f : 0f;
        float avail = Math.max(8f, w - textPad * 2f - iconSpan);

        g.setText(f, label);
        float sc = 1f;
        if (g.width > avail && g.width > 0f) {
            sc = Math.max(minFontScale, avail / g.width);
            f.getData().setScale(sc);
            g.setText(f, label);
        }

        float lx;
        if (icon != null) {
            lx = x + iconPad + iconSize + 6f;
        } else {
            lx = x + textPad + (avail - g.width) * 0.5f;
        }
        float ly = y + h * 0.5f - g.height * 0.5f;

        if (icon != null) {
            Texture tex = skin.texture(icon);
            if (tex != null) {
                skin.batch().setColor(1f, 1f, 1f, 0.9f * alpha);
                skin.batch().draw(tex, x + iconPad, y + (h - iconSize) * 0.5f, iconSize, iconSize);
            }
        }

        int c = resolveTextColor();
        int a = c >>> 24;
        f.setColor(skin.color(c & 0xFFFFFF, (a == 0 ? 1f : a / 255f) * alpha));
        f.draw(skin.batch(), label, lx, ly);
        if (sc != 1f) f.getData().setScale(1f);
    }
}