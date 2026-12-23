package pl.kejlo.zutnik;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.RemoteViews;

import java.time.LocalDate;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;


public class PlanDayWidgetProvider extends AppWidgetProvider {

    private static final String TAG = "ZUTnik-PlanWidget";
    public static final String ACTION_REFRESH = "pl.kejlo.zutnik.PLAN_WIDGET_REFRESH";
    public static final String ACTION_MANUAL_REFRESH = "pl.kejlo.zutnik.PLAN_WIDGET_MANUAL_REFRESH";
    public static final String EXTRA_DATE_ISO = "pl.kejlo.zutnik.PLAN_WIDGET_DATE_ISO";

    static final String EXTRA_STYLE = "pl.kejlo.zutnik.PLAN_WIDGET_STYLE";
    private static final ExecutorService executor = Executors.newSingleThreadExecutor();

    protected PlanWidgetStyle style() {
        return PlanWidgetStyle.LIVE;
    }

    @Override
    public void onEnabled(Context context) {
        super.onEnabled(context);
        schedulePeriodicRefresh(context, getClass());
    }

    @Override
    public void onDisabled(Context context) {
        super.onDisabled(context);
        cancelPeriodicRefresh(context, getClass());
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        refreshAsync(context, appWidgetManager, appWidgetIds, false);
    }

    @Override
    public void onAppWidgetOptionsChanged(
            Context context,
            AppWidgetManager appWidgetManager,
            int appWidgetId,
            Bundle newOptions) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions);
        refreshAsync(context, appWidgetManager, new int[] { appWidgetId }, false);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        super.onReceive(context, intent);
        if (ACTION_REFRESH.equals(intent.getAction()) || ACTION_MANUAL_REFRESH.equals(intent.getAction())) {
            AppWidgetManager mgr = AppWidgetManager.getInstance(context);
            int[] ids = intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS);
            if (ids == null || ids.length == 0) {
                ids = mgr.getAppWidgetIds(new ComponentName(context, getClass()));
            }

            refreshAsync(context, mgr, ids, ACTION_MANUAL_REFRESH.equals(intent.getAction()));
        }
    }

    private void refreshAsync(Context context, AppWidgetManager manager, int[] ids, boolean manual) {
        if (ids == null || ids.length == 0) return;
        Context app = context.getApplicationContext();
        String requestedOwner = PlanDayWidgetHelper.owner(app);
        PendingResult pending = goAsync();
        try {
            executor.execute(() -> {
                try {
                    if (manual && requestedOwner.equals(PlanDayWidgetHelper.owner(app))) {
                        PlanDayWidgetHelper.enqueueManualRefresh(app);
                    }
                    Context localized = LocaleManager.wrap(app);
                    PlanWidgetSnapshot snapshot = PlanWidgetSnapshot.load(localized);
                    for (int id : ids) {
                        try {
                            Bundle options = manager.getAppWidgetOptions(id);
                            int minHeight = options != null
                                    ? options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0) : 0;
                            RemoteViews views = buildViews(localized, id, minHeight, snapshot);
                            if (!snapshot.owner.equals(PlanDayWidgetHelper.owner(app))) {
                                // A redraw after an account switch must use the new owner's cache.
                                app.sendBroadcast(new Intent(app, getClass()).setAction(ACTION_REFRESH));
                                break;
                            }
                            manager.updateAppWidget(id, views);
                            manager.notifyAppWidgetViewDataChanged(id, R.id.widgetList);
                        } catch (RuntimeException failure) {
                            Log.w(TAG, "Widget update failed", failure);
                        }
                    }
                    schedulePeriodicRefresh(app, getClass());
                } catch (RuntimeException failure) {
                    Log.w(TAG, "Widget refresh dispatch failed", failure);
                } finally {
                    if (pending != null) pending.finish();
                }
            });
        } catch (RuntimeException failure) {
            if (pending != null) pending.finish();
            Log.w(TAG, "Widget executor rejected refresh", failure);
        }
    }

    RemoteViews buildViews(Context context, int appWidgetId, int minHeight, PlanWidgetSnapshot snapshot) {
        PlanWidgetStyle style = style();
        RemoteViews views = new RemoteViews(context.getPackageName(), style.layout);
        Locale locale = PlanDayWidgetHelper.locale(context);
        LocalDate date = snapshot.state == PlanWidgetSnapshot.State.READY ? snapshot.targetDate : snapshot.today;
        String datePattern = style == PlanWidgetStyle.LIVE || style == PlanWidgetStyle.PASTEL
                ? "d MMMM" : "d MMMM yyyy";
        views.setTextViewText(R.id.widgetDate, date.format(DateTimeFormatter.ofPattern(datePattern, locale)));
        if (style == PlanWidgetStyle.LIVE) {
            views.setTextViewText(R.id.widgetDay, date.format(DateTimeFormatter.ofPattern("EEEE", locale)));
        }

        String emptyState = emptyStateText(context, snapshot);
        String subtitle = subtitleText(context, snapshot, emptyState);
        boolean hasEvents = snapshot.state == PlanWidgetSnapshot.State.READY && !snapshot.upcoming.isEmpty();
        views.setTextViewText(R.id.widgetSubtitle, subtitle);
        views.setTextViewText(R.id.widgetEmptyState, emptyState);
        views.setViewVisibility(R.id.widgetStatusRow, subtitle.equals(emptyState) ? View.GONE : View.VISIBLE);
        views.setViewVisibility(R.id.widgetRefresh, snapshot.refreshing ? View.GONE : View.VISIBLE);
        views.setViewVisibility(R.id.widgetLoading, snapshot.refreshing ? View.VISIBLE : View.GONE);
        if (style == PlanWidgetStyle.PASTEL || style == PlanWidgetStyle.RAIL) {
            views.setTextViewText(R.id.widgetCount,
                    context.getString(R.string.widget_classes_count, snapshot.dayEvents.size()));
            views.setViewVisibility(R.id.widgetCount, hasEvents ? View.VISIBLE : View.GONE);
        }
        if (style == PlanWidgetStyle.RAIL) {
            views.setViewVisibility(R.id.widgetDayBar, hasEvents ? View.VISIBLE : View.GONE);
            if (hasEvents) views.setImageViewBitmap(R.id.widgetDayBar, buildDayBar(context, snapshot));
        }

        long cacheTimestamp = snapshot.state == PlanWidgetSnapshot.State.READY
                ? PlanDayWidgetHelper.cacheTimestamp(context, date) : 0L;
        String refreshedLabel = cacheTimestamp > 0L ? context.getString(R.string.plan_widget_cached_at,
                Instant.ofEpochMilli(cacheTimestamp).atZone(ZoneId.systemDefault())
                        .format(DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm", locale))) : "";
        views.setTextViewText(R.id.widgetLastRefresh, refreshedLabel);
        views.setViewVisibility(R.id.widgetLastRefresh,
                minHeight >= 230 && cacheTimestamp > 0L ? View.VISIBLE : View.GONE);

        Intent service = new Intent(context, PlanDayWidgetService.class);
        service.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId);
        service.putExtra(EXTRA_DATE_ISO, date.toString());
        service.putExtra(EXTRA_STYLE, style.name());
        service.putExtra(PlanDayWidgetHelper.EXTRA_OWNER, snapshot.owner);
        service.setData(Uri.parse(service.toUri(Intent.URI_INTENT_SCHEME)));
        views.setRemoteAdapter(R.id.widgetList, service);
        views.setEmptyView(R.id.widgetList, R.id.widgetEmptyState);
        // Setting the empty view can hide the list before the launcher binds its adapter.
        views.setViewVisibility(R.id.widgetList, hasEvents ? View.VISIBLE : View.GONE);
        views.setViewVisibility(R.id.widgetEmptyState, hasEvents ? View.GONE : View.VISIBLE);

        Intent openIntent = new Intent(context, PlanActivity.class);
        openIntent.putExtra("currentDate", date.toString());
        openIntent.putExtra("viewMode", "day");
        openIntent.setData(widgetUri(appWidgetId, "open", date));
        PendingIntent open = PendingIntent.getActivity(context, appWidgetId, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        views.setOnClickPendingIntent(R.id.widgetRoot, open);

        Intent refreshIntent = new Intent(context, getClass()).setAction(ACTION_MANUAL_REFRESH);
        refreshIntent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, new int[] { appWidgetId });
        PendingIntent refresh = PendingIntent.getBroadcast(context, appWidgetId, refreshIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        views.setOnClickPendingIntent(R.id.widgetRefresh, refresh);
        views.setOnClickPendingIntent(R.id.widgetLoading, refresh);
        views.setPendingIntentTemplate(R.id.widgetList, rowTemplate(context, appWidgetId, date));
        return views;
    }

    private static String emptyStateText(Context context, PlanWidgetSnapshot snapshot) {
        if (snapshot.state == PlanWidgetSnapshot.State.LOGIN_REQUIRED) {
            return context.getString(R.string.plan_widget_subtitle_login_required);
        }
        if (snapshot.state == PlanWidgetSnapshot.State.SYNC_REQUIRED) {
            return context.getString(snapshot.refreshing
                    ? R.string.plan_sync_preparing : R.string.plan_widget_sync_required);
        }
        return context.getString(R.string.plan_widget_empty_state);
    }

    private String subtitleText(Context context, PlanWidgetSnapshot snapshot, String emptyState) {
        if (snapshot.state != PlanWidgetSnapshot.State.READY) return emptyState;
        if (snapshot.refreshing) return context.getString(R.string.plan_sync_preparing);
        if (snapshot.isToday()) {
            PlanRepository.PlanEventUi next = snapshot.next();
            if (next == null) return context.getString(R.string.plan_widget_subtitle_today);
            if (snapshot.inProgress()) {
                if (style() == PlanWidgetStyle.LIVE) {
                    return context.getString(R.string.plan_widget_in_progress_remaining,
                            formatDuration(context, next.endMin - snapshot.nowMin));
                }
                return context.getString(R.string.plan_widget_subtitle_in_progress);
            }
            return context.getString(R.string.plan_widget_subtitle_next_in_format,
                    formatDuration(context, next.startMin - snapshot.nowMin));
        }

        LocalDate tomorrow = snapshot.today.plusDays(1);
        boolean tomorrowHasEvents = tomorrow.equals(snapshot.targetDate) && !snapshot.upcoming.isEmpty();
        if (!tomorrowHasEvents && PlanDayWidgetHelper.verifiedRange(context, tomorrow, tomorrow)) {
            return context.getString(R.string.plan_widget_subtitle_no_classes_tomorrow);
        }
        if (tomorrow.equals(snapshot.targetDate)) {
            return context.getString(R.string.plan_widget_subtitle_tomorrow);
        }
        String dayName = snapshot.targetDate.format(
                DateTimeFormatter.ofPattern("EEEE", PlanDayWidgetHelper.locale(context)));
        return Character.toUpperCase(dayName.charAt(0)) + dayName.substring(1);
    }

    private static String formatDuration(Context context, int durationMin) {
        int hours = durationMin / 60;
        int minutes = durationMin % 60;
        if (hours == 0) return context.getString(R.string.plan_widget_time_minutes, minutes);
        if (minutes == 0) return context.getString(R.string.plan_widget_time_hours, hours);
        return context.getString(R.string.plan_widget_time_hours_minutes, hours, minutes);
    }

    private static Bitmap buildDayBar(Context context, PlanWidgetSnapshot snapshot) {
        int count = snapshot.dayEvents.size();
        int width = Math.max(240, count * 5);
        Bitmap bitmap = Bitmap.createBitmap(width, 4, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        float segment = width / (float) count;
        int track = context.getColor(R.color.widget_track);
        int accent = context.getColor(R.color.widget_teal_accent);
        for (int index = 0; index < count; index++) {
            PlanRepository.PlanEventUi event = snapshot.dayEvents.get(index);
            float left = index * segment;
            float right = left + segment - 2;
            paint.setColor(track);
            canvas.drawRoundRect(left, 0, right, 4, 2, 2, paint);
            if (!snapshot.isToday() || snapshot.nowMin <= event.startMin) continue;
            int duration = Math.max(1, event.endMin - event.startMin);
            float progress = Math.min(1f, (snapshot.nowMin - event.startMin) / (float) duration);
            paint.setColor(accent);
            canvas.drawRoundRect(left, 0, left + (right - left) * progress, 4, 2, 2, paint);
        }
        return bitmap;
    }

    static Uri widgetUri(int widgetId, String action, LocalDate date) {
        return new Uri.Builder().scheme("zutnik").authority("plan-widget")
                .appendPath(Integer.toString(widgetId)).appendPath(action)
                .appendPath(date.toString()).build();
    }

    static PendingIntent rowTemplate(Context context, int widgetId, LocalDate date) {
        Intent intent = new Intent(context, PlanActivity.class);
        intent.putExtra("currentDate", date.toString());
        intent.putExtra("viewMode", "day");
        intent.setData(widgetUri(widgetId, "row", date));
        return PendingIntent.getActivity(context, widgetId, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
    }

    private static void schedulePeriodicRefresh(Context context, Class<?> provider) {
        AlarmManager alarms = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (alarms == null) return;
        PendingIntent refresh = periodicRefreshIntent(context, provider);
        alarms.cancel(refresh);
        if (AppWidgetManager.getInstance(context).getAppWidgetIds(
                new ComponentName(context, provider)).length == 0) return;

        long minutes;
        try {
            minutes = Long.parseLong(SettingsPrefs.getWidgetRefreshInterval(context));
        } catch (NumberFormatException ignored) {
            minutes = Long.parseLong(SettingsPrefs.DEFAULT_WIDGET_REFRESH_INTERVAL);
        }
        if (minutes <= 0) return;
        long intervalMs = minutes * 60L * 1000L;
        alarms.setInexactRepeating(AlarmManager.RTC, System.currentTimeMillis() + intervalMs, intervalMs, refresh);
    }

    public static void rescheduleRefresh(Context context) {
        for (Class<?> provider : PlanDayWidgetHelper.PROVIDERS) {
            schedulePeriodicRefresh(context, provider);
        }
    }

    private static void cancelPeriodicRefresh(Context context, Class<?> provider) {
        AlarmManager alarms = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (alarms != null) alarms.cancel(periodicRefreshIntent(context, provider));
    }

    private static PendingIntent periodicRefreshIntent(Context context, Class<?> provider) {
        Intent refresh = new Intent(context, provider).setAction(ACTION_REFRESH);
        return PendingIntent.getBroadcast(context, 0, refresh,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
