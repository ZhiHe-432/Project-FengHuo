package com.fenghuo.core.ui;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.GlyphLayout;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;
import com.badlogic.gdx.graphics.glutils.ShapeRenderer;

/**
 * UI 绘制上下文。
 *
 * 把 ShapeRenderer / SpriteBatch / 字体 / 纹理表收在一处，并统一管理批次状态：
 * 组件只声明「我要画填充 / 描边 / 文字」，由本类决定是否真的 begin。
 * 同一页面上连续画几十个控件时，批次只切换模式，不重复 begin/end。
 *
 * 颜色与 GlyphLayout 全部复用实例：本类返回的 Color 是临时量，
 * 只可用于「立刻交给 setColor / draw」的场景，不得长期持有或改字段后串用。
 *
 * 约定：任何直接调用 shapes.begin/end 的旧代码，进入前本类必须处于关闭状态
 * （即上一次页面绘制已调用 close()）。
 */
public class UiSkin {

    /** 纹理查表：由宿主提供 id -> Texture 的映射。 */
    public interface TextureProvider {
        Texture find(String id);
    }

    private static final int CLOSED = 0;
    private static final int FILL = 1;
    private static final int LINE = 2;
    private static final int TEXT = 3;

    private final ShapeRenderer shapes;
    private final SpriteBatch batch;
    private final BitmapFont font;
    private final TextureProvider textures;

    private final Color tmpColor = new Color();
    private final GlyphLayout measure = new GlyphLayout();

    private int state = CLOSED;
    private int beginCount;

    public UiSkin(ShapeRenderer shapes, SpriteBatch batch, BitmapFont font, TextureProvider textures) {
        this.shapes = shapes;
        this.batch = batch;
        this.font = font;
        this.textures = textures;
    }

    public ShapeRenderer shapes() {
        return shapes;
    }

    public SpriteBatch batch() {
        return batch;
    }

    public BitmapFont font() {
        return font;
    }

    public Texture texture(String id) {
        return id == null || textures == null ? null : textures.find(id);
    }

    public GlyphLayout measure() {
        return measure;
    }

    /** 可复用的临时颜色，只在立即消费时使用。 */
    /** 取色：0xRRGGBB 视为不透明；0xAARRGGBB 按 alpha 位生效。 */
    public Color color(int argb) {
        int a = argb >>> 24;
        return color(argb & 0xFFFFFF, a == 0 ? 1f : a / 255f);
    }

    public Color color(int rgb, float a) {
        tmpColor.set((rgb >> 16 & 0xFF) / 255f, (rgb >> 8 & 0xFF) / 255f, (rgb & 0xFF) / 255f, a);
        return tmpColor;
    }

    /** 确保处于填充模式。 */
    public void fill() {
        if (state == FILL) return;
        close();
        shapes.begin(ShapeRenderer.ShapeType.Filled);
        state = FILL;
        beginCount++;
    }

    /** 确保处于描边模式。 */
    public void line() {
        if (state == LINE) return;
        close();
        shapes.begin(ShapeRenderer.ShapeType.Line);
        state = LINE;
        beginCount++;
    }

    /** 确保处于文字模式。 */
    public void text() {
        if (state == TEXT) return;
        close();
        batch.begin();
        state = TEXT;
        beginCount++;
    }

    /** 关闭当前批次。页面绘制结束时必须调用。 */
    public void close() {
        if (state == FILL || state == LINE) {
            shapes.end();
        } else if (state == TEXT) {
            batch.end();
        }
        state = CLOSED;
    }

    public boolean isOpen() {
        return state != CLOSED;
    }

    public int beginCount() {
        return beginCount;
    }

    public void resetStats() {
        beginCount = 0;
    }
}