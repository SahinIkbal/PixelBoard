package com.akshaykadam.pixelboard.extension.rambler;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.View;

final class DeepgramWave extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private final DeepgramAudio audio;
    private final float[] bars = new float[64];
    private long last;

    DeepgramWave(Context context, DeepgramAudio audio, int color) {
        super(context);
        this.audio = audio;
        density = getResources().getDisplayMetrics().density;
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(2.4f * density);
        paint.setColor(color);
        setContentDescription("Listening");
    }

    @Override protected void onDraw(Canvas canvas) {
        long now = SystemClock.uptimeMillis();
        if (now - last >= 48) {
            System.arraycopy(bars, 1, bars, 0, bars.length - 1);
            bars[bars.length - 1] = audio.level();
            last = now;
        }
        float middle = getHeight() / 2f;
        float spacing = Math.max(5.5f * density, getWidth() / (float) bars.length);
        for (int i = 0; i < bars.length; i++) {
            float x = getWidth() - (i + 0.5f) * spacing;
            if (x < 0) break;
            float height = density * 0.6f + bars[bars.length - 1 - i] * middle * 0.84f;
            canvas.drawLine(x, middle - height, x, middle + height, paint);
        }
        postInvalidateDelayed(50);
    }
}
