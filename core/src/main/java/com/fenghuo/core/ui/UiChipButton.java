package com.fenghuo.core.ui;

/** 小尺寸档位按钮：画质/帧率三档这类并排选项。选中态整块提亮，不做角饰以免过碎。 */
public class UiChipButton extends UiButton {

    public boolean selected;

    public UiChipButton() {
        textPad = 10f;
        minFontScale = 0.78f;
        cornerMark = false;
    }

    public UiChipButton(float x, float y, float w, float h) {
        super(x, y, w, h);
        textPad = 10f;
        minFontScale = 0.78f;
        cornerMark = false;
    }

    @Override
    protected int resolveFill() {
        if (selected) return UiTheme.SELECT_FILL;
        return hovered ? UiTheme.BTN_FILL_HOVER : UiTheme.BTN_FILL;
    }

    @Override
    protected int resolveBorder() {
        return selected || hovered ? UiTheme.GOLD : UiTheme.GOLD_LINE;
    }

    @Override
    protected int resolveTextColor() {
        return selected ? UiTheme.TEXT_GOLD : UiTheme.TEXT_BODY;
    }
}