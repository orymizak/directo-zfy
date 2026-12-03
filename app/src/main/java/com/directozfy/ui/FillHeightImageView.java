package com.directozfy.ui;

import android.content.Context;
import android.graphics.Matrix;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;

import androidx.annotation.Nullable;
import androidx.appcompat.widget.AppCompatImageView;

/**
 * Imagen que siempre cubre el alto de la vista: se escala para que su alto coincida con el
 * de la vista y se centra en horizontal. Si es más ancha que la vista, se recortan los lados;
 * si es más estrecha, quedan bandas (el reproductor pone detrás la carátula desenfocada).
 */
public class FillHeightImageView extends AppCompatImageView {

    private final Matrix matrix = new Matrix();

    public FillHeightImageView(Context context) {
        this(context, null);
    }

    public FillHeightImageView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        setScaleType(ScaleType.MATRIX);
    }

    @Override
    protected boolean setFrame(int l, int t, int r, int b) {
        boolean changed = super.setFrame(l, t, r, b);
        updateMatrix();
        return changed;
    }

    @Override
    public void setImageDrawable(@Nullable Drawable drawable) {
        super.setImageDrawable(drawable);
        updateMatrix();
    }

    @Override
    public void setImageResource(int resId) {
        super.setImageResource(resId);
        updateMatrix();
    }

    private void updateMatrix() {
        Drawable d = getDrawable();
        int vw = getWidth() - getPaddingLeft() - getPaddingRight();
        int vh = getHeight() - getPaddingTop() - getPaddingBottom();
        if (d == null || vw <= 0 || vh <= 0) return;
        int dw = d.getIntrinsicWidth();
        int dh = d.getIntrinsicHeight();
        if (dw <= 0 || dh <= 0) return;
        float scale = vh / (float) dh;
        float dx = (vw - dw * scale) / 2f;
        matrix.reset();
        matrix.setScale(scale, scale);
        matrix.postTranslate(Math.round(dx), 0);
        setImageMatrix(matrix);
    }
}
