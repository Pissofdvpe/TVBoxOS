package com.github.tvbox.osc.storage.preview;

import android.content.Context;
import android.graphics.Matrix;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.widget.ImageView;

public class ZoomableImageView extends ImageView {
    private final Matrix matrix = new Matrix();
    private final float[] values = new float[9];
    private final ScaleGestureDetector scaleDetector;
    private float lastX;
    private float lastY;
    private boolean scaling;
    private long lastTap;
    private float baseScale = 1f;

    public ZoomableImageView(Context context, AttributeSet attrs) {
        super(context, attrs);
        setScaleType(ScaleType.MATRIX);
        scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector detector) {
                matrix.getValues(values);
                float currentScale = values[Matrix.MSCALE_X];
                float targetScale = Math.max(baseScale, Math.min(baseScale * 5f, currentScale * detector.getScaleFactor()));
                float factor = targetScale / currentScale;
                matrix.postScale(factor, factor, detector.getFocusX(), detector.getFocusY());
                setImageMatrix(matrix);
                return true;
            }

            @Override
            public boolean onScaleBegin(ScaleGestureDetector detector) {
                scaling = true;
                return true;
            }

            @Override
            public void onScaleEnd(ScaleGestureDetector detector) {
                scaling = false;
            }
        });
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        scaleDetector.onTouchEvent(event);
        if (event.getAction() == MotionEvent.ACTION_DOWN) {
            lastX = event.getX();
            lastY = event.getY();
            if (System.currentTimeMillis() - lastTap < 300) {
                matrix.getValues(values);
                float currentScale = values[Matrix.MSCALE_X];
                float factor = currentScale > baseScale * 1.2f ? baseScale / currentScale : 2f;
                matrix.postScale(factor, factor,
                        event.getX(), event.getY());
                setImageMatrix(matrix);
            }
            lastTap = System.currentTimeMillis();
            return true;
        }
        if (event.getAction() == MotionEvent.ACTION_MOVE && !scaling) {
            matrix.getValues(values);
            if (values[Matrix.MSCALE_X] > baseScale * 1.02f) {
                matrix.postTranslate(event.getX() - lastX, event.getY() - lastY);
                setImageMatrix(matrix);
            }
            lastX = event.getX();
            lastY = event.getY();
            return true;
        }
        return true;
    }

    public void displayBitmap(android.graphics.Bitmap bitmap) {
        setImageBitmap(bitmap);
        if (bitmap == null || getWidth() <= 0 || getHeight() <= 0) return;
        float scale = Math.min((float) getWidth() / bitmap.getWidth(), (float) getHeight() / bitmap.getHeight());
        baseScale = scale;
        float left = (getWidth() - bitmap.getWidth() * scale) / 2f;
        float top = (getHeight() - bitmap.getHeight() * scale) / 2f;
        matrix.setScale(scale, scale);
        matrix.postTranslate(left, top);
        setImageMatrix(matrix);
    }
}
