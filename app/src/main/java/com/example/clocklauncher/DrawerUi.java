package com.example.clocklauncher;

import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.View;
import android.view.Window;

import androidx.core.graphics.PathParser;

/** Shared drawing primitives for the app drawer and its settings. */
final class DrawerUi {
    static final int BG = 0xFF0C1015, PANEL = 0xFF171E26, MINT = 0xFF7BE1C3;
    static final int TEXT = 0xFFF0F5F7, DIM = 0xFFA0AFBA;

    enum Icon {
        BACK("M20 12H4M11 5L4 12L11 19"),
        NEXT("M9 6L15 12L9 18"),
        CLEAR("M6 6L18 18M18 6L6 18"),
        SEARCH("M17 10.5a6.5 6.5 0 1 1 -13 0a6.5 6.5 0 1 1 13 0M15 15L21 21"),
        CONTROLS("M3 7H7M11 7H21M3 17H13M17 17H21M11 7a2 2 0 1 1 -4 0a2 2 0 1 1 4 0M17 17a2 2 0 1 1 -4 0a2 2 0 1 1 4 0"),
        CLOCK("M21 12a9 9 0 1 1 -18 0a9 9 0 1 1 18 0M12 7V12L15.5 14"),
        STATUS("M3 17V13M9 17V6M15 17V10M21 17V4M3 21H21"),
        CPU("M5 5H19V19H5ZM9 9H15V15H9ZM9 2V5M15 2V5M9 19V22M15 19V22M2 9H5M2 15H5M19 9H22M19 15H22"),
        CLOUD("M7 19a5 5 0 0 1 -1 -9.9a6.5 6.5 0 0 1 12.5 1.9a4 4 0 0 1 -.5 8Z"),
        NIGHT("M21 14A9 9 0 1 1 10 3A8 8 0 0 0 21 14Z"),
        SUN("M16 12a4 4 0 1 1 -8 0a4 4 0 1 1 8 0M12 2V4M12 20V22M2 12H4M20 12H22M5 5L6.5 6.5M17.5 17.5L19 19M5 19L6.5 17.5M17.5 6.5L19 5"),
        ROTATE("M2 9V3H8M2 3L7 8M16 3L21 8L10 19L5 14ZM16 21H22V15M22 21L17 16"),
        LAYOUT("M3 4H21V20H3ZM3 10H21M11 10V20"),
        HOME("M3 10L12 3L21 10V20H15V14H9V20H3Z");

        final Path path;
        Icon(String data) { path = PathParser.createPathFromPathData(data); }
    }

    static View icon(Context context, Icon icon, int color, int sizeDp) {
        Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
        pen.setStyle(Paint.Style.STROKE);
        pen.setStrokeJoin(Paint.Join.ROUND);
        pen.setStrokeCap(Paint.Cap.ROUND);
        pen.setStrokeWidth(1.8f);
        pen.setColor(color);
        float size = sizeDp * context.getResources().getDisplayMetrics().density;
        return new View(context) {
            @Override protected void onDraw(Canvas canvas) {
                canvas.save();
                canvas.translate((getWidth() - size) / 2, (getHeight() - size) / 2);
                canvas.scale(size / 24, size / 24);
                canvas.drawPath(icon.path, pen);
                canvas.restore();
            }
        };
    }

    static GradientDrawable rounded(int color, int radiusPx) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(radiusPx);
        return bg;
    }

    static RippleDrawable feedback(int color, int radiusPx) {
        return new RippleDrawable(ColorStateList.valueOf(color == MINT ? 0x33000000 : 0x267BE1C3),
                rounded(color, radiusPx), rounded(Color.WHITE, radiusPx));
    }

    static AlertDialog.Builder dialog(Context context) {
        return new AlertDialog.Builder(context, android.R.style.Theme_Material_Dialog_Alert);
    }

    static void show(AlertDialog dialog, int color) {
        Window window = dialog.getWindow();
        int radius = Math.round(22 * dialog.getContext().getResources().getDisplayMetrics().density);
        if (window != null) {
            window.setBackgroundDrawable(rounded(color, radius));
            window.setDimAmount(.58f);
        }
        dialog.show();
        for (int id : new int[]{AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_POSITIVE}) {
            if (dialog.getButton(id) != null) dialog.getButton(id).setTextColor(MINT);
        }
    }
}
