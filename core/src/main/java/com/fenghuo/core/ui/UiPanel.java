package com.fenghuo.core.ui;

import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.GlyphLayout;

/**
 * 面板：底板 + 鎏金描边 + 顶部标题条 + 标题底纹云纹。
 *
 * 设置页、图鉴、结算、退出确认这些"大框"都复用本类，
 * 标题条高度、云纹透明度、描边粗细全部是字段，改一处即可统一风格。
 */
public class UiPanel extends UiSurface {

    public String title;
    public int titleFill = 0x8C2E2318;
    public int titleColor = UiTheme.TEXT_GOLD;
    public float titleH = 36f;
    public boolean cloudTitle = true;
    public String cloudTexture = "gold_cloud";
    public float cloudAlpha = 0.16f;
    public float titlePad = 18f;
    public float titleMinScale = 0.8f;

    public UiPanel() {
        fill = UiTheme.PANEL_FILL;
        border = UiTheme.GOLD;
        cornerMark = true;
        cornerLen = 12f;
    }

    public UiPanel(float x, float y, float w, float h) {
        super(x, y, w, h);
        fill = UiTheme.PANEL_FILL;
        border = UiTheme.GOLD;
        cornerMark = true;
        cornerLen = 12f;
    }

    public UiPanel title(String value) {
        this.title = value;
        return this;
    }

    @Override
    protected void draw(UiSkin skin) {
        paintBox(skin, resolveFill(), resolveBorder());
        if (title == null || title.isEmpty()) return;
        paintTitle(skin);
    }

    protected void paintTitle(UiSkin skin) {
        float th = Math.min(titleH, h * 0.3f);
        skin.fill();
        tintSelf(skin, titleFill);
        skin.shapes().rect(x, y, w, th);

        if (cloudTitle) {
            Texture tex = skin.texture(cloudTexture);
            if (tex != null && w > 40f) {
                skin.text();
                skin.batch().setColor(1f, 1f, 1f, cloudAlpha * alpha);
                skin.batch().draw(tex, x + 6f, y - th * 0.18f, w - 12f, th * 1.36f);
                skin.batch().setColor(1f, 1f, 1f, 1f);
            }
        }

        skin.line();
        tintSelf(skin, UiTheme.GOLD_LINE);
        skin.shapes().line(x, y + th, x + w, y + th);

        skin.text();
        BitmapFont f = skin.font();
        GlyphLayout g = skin.measure();
        g.setText(f, title);
        float avail = Math.max(8f, w - titlePad * 2f);
        float sc = 1f;
        if (g.width > avail && g.width > 0f) {
            sc = Math.max(titleMinScale, avail / g.width);
            f.getData().setScale(sc);
            g.setText(f, title);
        }
        float lx = x + titlePad;
        float ly = y + th * 0.5f - g.height * 0.5f;
        int a = titleColor >>> 24;
        f.setColor(skin.color(titleColor & 0xFFFFFF, (a == 0 ? 1f : a / 255f) * alpha));
        f.draw(skin.batch(), title, lx, ly);
        if (sc != 1f) f.getData().setScale(1f);
    }
}