package com.fenghuo.core.ui;

/** 页签：选中态用亮金描边 + 选中底色，未选中用暗描边，其余逻辑继承按钮。 */
public class UiTabButton extends UiButton {

    public boolean selected;
    /** 竖窄页签（如局内左侧三个字标签）需要更小的内边距与缩字号下限。 */
    public boolean narrow;

    public UiTabButton() {
    }

    public UiTabButton(float x, float y, float w, float h) {
        super(x, y, w, h);
        textPad = 4f;
        minFontScale = 0.72f;
        cornerMark = false;
    }

    @Override
    protected int resolveFill() {
        if (selected) return UiTheme.SELECT_FILL;
        return hovered ? UiTheme.BTN_FILL_SECONDARY_HOVER : UiTheme.BTN_FILL_SECONDARY;
    }

    @Override
    protected int resolveBorder() {
        return selected ? UiTheme.GOLD : UiTheme.GOLD_LINE;
    }

    @Override
    protected int resolveTextColor() {
        return selected ? UiTheme.TEXT_GOLD : UiTheme.TEXT;
    }

    @Override
    protected void drawLabel(UiSkin skin) {
        super.drawLabel(skin);
    }
}