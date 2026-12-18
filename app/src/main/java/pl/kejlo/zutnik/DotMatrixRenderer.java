package pl.kejlo.zutnik;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;

/** Draws digits as a 5×7 dot-matrix bitmap for widgets, which cannot use custom fonts reliably. */
final class DotMatrixRenderer {

    private static final int ROWS = 7;
    private static final String[][] DIGITS = {
            { "01110", "10001", "10011", "10101", "11001", "10001", "01110" },
            { "00100", "01100", "00100", "00100", "00100", "00100", "01110" },
            { "01110", "10001", "00001", "00010", "00100", "01000", "11111" },
            { "11111", "00010", "00100", "00010", "00001", "10001", "01110" },
            { "00010", "00110", "01010", "10010", "11111", "00010", "00010" },
            { "11111", "10000", "11110", "00001", "00001", "10001", "01110" },
            { "00110", "01000", "10000", "11110", "10001", "10001", "01110" },
            { "11111", "00001", "00010", "00100", "01000", "01000", "01000" },
            { "01110", "10001", "10001", "01110", "10001", "10001", "01110" },
            { "01110", "10001", "10001", "01111", "00001", "00010", "01100" },
    };
    private static final String[] COLON = { "0", "0", "1", "0", "1", "0", "0" };

    private DotMatrixRenderer() {}

    /** Renders digits and colons; other characters are skipped. Dot diameter is in pixels. */
    static Bitmap render(String text, int color, float dotPx) {
        float pitch = dotPx * 1.35f;
        int columns = 0;
        for (int i = 0; i < text.length(); i++) {
            String[] glyph = glyph(text.charAt(i));
            if (glyph == null) continue;
            if (columns > 0) columns++;
            columns += glyph[0].length();
        }
        int width = Math.max(1, Math.round(Math.max(columns, 1) * pitch));
        int height = Math.round(ROWS * pitch);
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(color);
        float radius = dotPx / 2f;
        int column = 0;
        for (int i = 0; i < text.length(); i++) {
            String[] glyph = glyph(text.charAt(i));
            if (glyph == null) continue;
            if (column > 0) column++;
            for (int row = 0; row < ROWS; row++) {
                for (int col = 0; col < glyph[row].length(); col++) {
                    if (glyph[row].charAt(col) != '1') continue;
                    canvas.drawCircle((column + col) * pitch + pitch / 2f, row * pitch + pitch / 2f,
                            radius, paint);
                }
            }
            column += glyph[0].length();
        }
        return bitmap;
    }

    private static String[] glyph(char c) {
        if (c >= '0' && c <= '9') return DIGITS[c - '0'];
        if (c == ':') return COLON;
        return null;
    }
}
