package pl.kejlo.zutnik;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.View;
import android.widget.RemoteViews;

import java.time.format.DateTimeFormatter;
import java.util.List;

/** Minimal day timeline: dot-matrix countdown, a dot per quarter hour and a short list. */
public class PlanTimelineWidgetProvider extends StyledPlanWidgetProvider {

    private static final int[][] ROWS = {
            { R.id.timelineRow1, R.id.timelineRow1Time, R.id.timelineRow1Title, R.id.timelineRow1Sub,
                    R.id.timelineRow1Badge, R.id.timelineRow1Type, 0 },
            { R.id.timelineRow2, R.id.timelineRow2Time, R.id.timelineRow2Title, R.id.timelineRow2Sub,
                    R.id.timelineRow2Badge, R.id.timelineRow2Type, R.id.timelineDivider2 },
            { R.id.timelineRow3, R.id.timelineRow3Time, R.id.timelineRow3Title, R.id.timelineRow3Sub,
                    R.id.timelineRow3Badge, R.id.timelineRow3Type, R.id.timelineDivider3 },
    };

    @Override
    protected boolean tracksQuarterHours() {
        return true;
    }

    @Override
    protected RemoteViews buildViews(Context context, int appWidgetId, int heightDp,
            PlanWidgetSnapshot s) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_plan_timeline);
        bindRefresh(views, s, R.id.timelineRefresh, R.id.timelineLoading);
        bindClicks(context, views, appWidgetId, s, R.id.timelineRoot, R.id.timelineRefresh,
                R.id.timelineLoading);

        String day = s.targetDate.format(DateTimeFormatter.ofPattern("EEE d.MM", locale(context)));
        views.setTextViewText(R.id.timelineUnit, context.getString(R.string.widget_unit_minutes));
        String message = statusMessage(context, s);
        PlanRepository.PlanEventUi next = s.next();
        if (message != null || next == null) {
            views.setTextViewText(R.id.timelineHeader, day);
            views.setViewVisibility(R.id.timelineHero, View.GONE);
            views.setViewVisibility(R.id.timelineTrack, View.GONE);
            views.setViewVisibility(R.id.timelineList, View.GONE);
            views.setViewVisibility(R.id.timelineMessage, View.VISIBLE);
            views.setTextViewText(R.id.timelineMessage, message != null ? message
                    : context.getString(R.string.widget_free_title) + "\n"
                            + context.getString(R.string.widget_free_subtitle));
            return views;
        }

        views.setTextViewText(R.id.timelineHeader, joinDot(day,
                context.getString(R.string.widget_classes_count, s.dayEvents.size())));
        views.setViewVisibility(R.id.timelineMessage, View.GONE);
        views.setViewVisibility(R.id.timelineHero, View.VISIBLE);
        views.setViewVisibility(R.id.timelineTrack, View.VISIBLE);

        float scale = Math.min(context.getResources().getDisplayMetrics().density, 2.5f);
        int text = context.getColor(R.color.mz_text);
        int accent = context.getColor(R.color.mz_accent);

        Countdown countdown = countdown(context, s);
        views.setImageViewBitmap(R.id.timelineValue,
                DotMatrixRenderer.render(countdown.value, text, 4.2f * scale));
        views.setContentDescription(R.id.timelineValue, countdown.value);
        views.setViewVisibility(R.id.timelineUnit, countdown.minutes ? View.VISIBLE : View.GONE);
        views.setTextViewText(R.id.timelineCaption, countdown.caption);
        views.setTextViewText(R.id.timelineTitle, title(next));
        views.setTextViewText(R.id.timelinePlace, place(context, next));
        views.setImageViewBitmap(R.id.timelineTrack, renderTrack(context, s, scale));

        int rows = heightDp == 0 ? ROWS.length
                : Math.max(0, Math.min(ROWS.length, (heightDp - 140) / 44));
        List<PlanRepository.PlanEventUi> upcoming = s.upcoming;
        views.setViewVisibility(R.id.timelineList, rows > 0 ? View.VISIBLE : View.GONE);
        for (int i = 0; i < ROWS.length; i++) {
            int[] ids = ROWS[i];
            boolean visible = i < rows && i < upcoming.size();
            views.setViewVisibility(ids[0], visible ? View.VISIBLE : View.GONE);
            if (ids[6] != 0) views.setViewVisibility(ids[6], visible ? View.VISIBLE : View.GONE);
            if (!visible) continue;
            PlanRepository.PlanEventUi event = upcoming.get(i);
            String start = safe(event.startStr);
            views.setImageViewBitmap(ids[1],
                    DotMatrixRenderer.render(start, i == 0 ? accent : text, 1.6f * scale));
            views.setContentDescription(ids[1], start);
            views.setTextViewText(ids[2], title(event));
            views.setTextViewText(ids[3], joinDot(place(context, event), safe(event.teacher)));
            String badge = PlanWidgetSnapshot.badge(context, event);
            views.setTextViewText(ids[4], badge);
            views.setViewVisibility(ids[4], badge.isEmpty() ? View.GONE : View.VISIBLE);
            String type = typeShort(event);
            views.setTextViewText(ids[5], type);
            views.setViewVisibility(ids[5], type.isEmpty() ? View.GONE : View.VISIBLE);
        }
        return views;
    }

    private static Bitmap renderTrack(Context context, PlanWidgetSnapshot s, float scale) {
        int startMin = 8 * 60;
        int endMin = 16 * 60;
        for (PlanRepository.PlanEventUi event : s.dayEvents) {
            startMin = Math.min(startMin, event.startMin / 60 * 60);
            endMin = Math.max(endMin, (event.endMin + 59) / 60 * 60);
        }
        int dots = Math.max(1, (endMin - startMin) / 15);
        float dot = 6f * scale;
        float gap = 3f * scale;
        float pitch = dot + gap;
        float pad = 2.5f * scale;
        float labelSize = 9f * scale;
        int width = Math.round(dots * pitch - gap + pad * 2);
        int height = Math.round(pad * 2 + dot + 4f * scale + labelSize);
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        int off = context.getColor(R.color.mz_border_soft);
        int busy = context.getColor(R.color.mz_primary);
        int done = context.getColor(R.color.mz_border_strong);
        int now = context.getColor(R.color.mz_accent);
        float cy = pad + dot / 2f;
        for (int i = 0; i < dots; i++) {
            int t = startMin + i * 15;
            float cx = pad + i * pitch + dot / 2f;
            boolean isBusy = false;
            for (PlanRepository.PlanEventUi event : s.dayEvents) {
                if (t + 7 >= event.startMin && t + 7 < event.endMin) {
                    isBusy = true;
                    break;
                }
            }
            boolean isNow = s.isToday() && s.nowMin >= t && s.nowMin < t + 15;
            boolean isPast = s.isToday() && t + 15 <= s.nowMin;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(isNow ? now : isBusy ? (isPast ? done : busy) : off);
            canvas.drawCircle(cx, cy, dot / 2f, paint);
            if (isNow) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(1.2f * scale);
                canvas.drawCircle(cx, cy, dot / 2f + 1.6f * scale, paint);
            }
        }

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(context.getColor(R.color.mz_muted));
        paint.setTextSize(labelSize);
        paint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        paint.setTextAlign(Paint.Align.CENTER);
        int step = endMin - startMin > 10 * 60 ? 180 : 120;
        float baseline = height - 1f * scale;
        for (int t = startMin; t <= endMin; t += step) {
            String label = Integer.toString(t / 60);
            float half = paint.measureText(label) / 2f;
            float x = pad + (t - startMin) / 15f * pitch - gap / 2f;
            x = Math.max(half, Math.min(width - half, x));
            canvas.drawText(label, x, baseline, paint);
        }
        return bitmap;
    }
}
