package pl.kejlo.zutnik;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.RemoteViews;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Shared refresh, click and clock handling for the countdown, timeline and tiles widgets. */
public abstract class StyledPlanWidgetProvider extends AppWidgetProvider {

    private static final String TAG = "ZUTnik-PlanWidget";
    static final String ACTION_TICK = "pl.kejlo.zutnik.PLAN_WIDGET_TICK";
    /** Countdowns longer than this show a clock time instead of a minute count. */
    static final int COUNTDOWN_LIMIT_MIN = 99;

    private static final ExecutorService executor = Executors.newSingleThreadExecutor();

    protected abstract RemoteViews buildViews(Context context, int appWidgetId, int heightDp,
            PlanWidgetSnapshot snapshot);

    /** Whether the widget shows something that moves every quarter hour outside countdowns. */
    protected boolean tracksQuarterHours() {
        return false;
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        refreshAsync(context, manager, ids, false);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager manager, int id,
            Bundle newOptions) {
        super.onAppWidgetOptionsChanged(context, manager, id, newOptions);
        refreshAsync(context, manager, new int[] { id }, false);
    }

    @Override
    public void onDisabled(Context context) {
        super.onDisabled(context);
        AlarmManager alarms = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (alarms != null) alarms.cancel(tickIntent(context));
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        super.onReceive(context, intent);
        String action = intent.getAction();
        if (PlanDayWidgetProvider.ACTION_REFRESH.equals(action)
                || PlanDayWidgetProvider.ACTION_MANUAL_REFRESH.equals(action)
                || ACTION_TICK.equals(action)) {
            AppWidgetManager manager = AppWidgetManager.getInstance(context);
            int[] ids = intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS);
            if (ids == null || ids.length == 0) ids = allIds(context, manager);
            refreshAsync(context, manager, ids,
                    PlanDayWidgetProvider.ACTION_MANUAL_REFRESH.equals(action));
        }
    }

    private int[] allIds(Context context, AppWidgetManager manager) {
        return manager.getAppWidgetIds(new ComponentName(context, getClass()));
    }

    private void refreshAsync(Context context, AppWidgetManager manager, int[] ids, boolean manual) {
        Context app = context.getApplicationContext();
        String requestedOwner = PlanDayWidgetHelper.owner(app);
        PendingResult pending = goAsync();
        try {
            executor.execute(() -> {
                try {
                    if (manual && ids != null && ids.length > 0
                            && requestedOwner.equals(PlanDayWidgetHelper.owner(app))) {
                        PlanDayWidgetHelper.enqueueManualRefresh(app);
                    }
                    Context localized = LocaleManager.wrap(app);
                    PlanWidgetSnapshot snapshot = PlanWidgetSnapshot.load(localized);
                    if (!snapshot.owner.equals(PlanDayWidgetHelper.owner(app))) {
                        // Never publish a snapshot captured before a logout/account switch.
                        app.sendBroadcast(new Intent(app, getClass())
                                .setAction(PlanDayWidgetProvider.ACTION_REFRESH));
                        return;
                    }
                    if (ids != null) {
                        for (int id : ids) {
                            try {
                                RemoteViews views = buildViews(localized, id, heightDp(manager, id), snapshot);
                                manager.updateAppWidget(id, views);
                            } catch (RuntimeException failure) {
                                Log.w(TAG, "Styled widget update failed", failure);
                            }
                        }
                    }
                    scheduleTick(app, manager, snapshot);
                } catch (RuntimeException failure) {
                    Log.w(TAG, "Styled widget refresh failed", failure);
                } finally {
                    if (pending != null) pending.finish();
                }
            });
        } catch (RuntimeException failure) {
            if (pending != null) pending.finish();
            Log.w(TAG, "Widget executor rejected refresh", failure);
        }
    }

    private static int heightDp(AppWidgetManager manager, int id) {
        Bundle options = manager.getAppWidgetOptions(id);
        if (options == null) return 0;
        // Portrait height is reported as the max height.
        int height = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0);
        return height > 0 ? height : options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0);
    }

    // ---- Clock -------------------------------------------------------------------------------

    private PendingIntent tickIntent(Context context) {
        Intent intent = new Intent(context, getClass()).setAction(ACTION_TICK);
        return PendingIntent.getBroadcast(context, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private void scheduleTick(Context context, AppWidgetManager manager, PlanWidgetSnapshot s) {
        AlarmManager alarms = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (alarms == null) return;
        PendingIntent pending = tickIntent(context);
        if (allIds(context, manager).length == 0) {
            alarms.cancel(pending);
            return;
        }
        ZoneId zone = ZoneId.systemDefault();
        ZonedDateTime now = ZonedDateTime.now(zone);
        ZonedDateTime midnight = s.today.plusDays(1).atStartOfDay(zone).plusMinutes(1);
        ZonedDateTime next = midnight;
        PlanRepository.PlanEventUi event = s.next();
        if (s.state == PlanWidgetSnapshot.State.READY && s.isToday() && event != null) {
            ZonedDateTime minute = now.withSecond(0).withNano(0).plusMinutes(1).plusSeconds(1);
            if (countdown(context, s).minutes) {
                next = minute;
            } else {
                int wakeMin = s.inProgress() ? event.endMin - COUNTDOWN_LIMIT_MIN
                        : event.startMin - COUNTDOWN_LIMIT_MIN;
                ZonedDateTime wake = s.today.atStartOfDay(zone).plusMinutes(wakeMin);
                if (wake.isAfter(now) && wake.isBefore(next)) next = wake;
            }
            if (tracksQuarterHours()) {
                int quarter = (s.nowMin / 15 + 1) * 15;
                ZonedDateTime boundary = s.today.atStartOfDay(zone).plusMinutes(quarter).plusSeconds(1);
                if (boundary.isBefore(next)) next = boundary;
            }
        }
        // Non-wakeup: ticks only run while the screen is on, which is when the widget is visible.
        alarms.setWindow(AlarmManager.RTC, next.toInstant().toEpochMilli(), 20_000L, pending);
    }

    // ---- Shared presentation -----------------------------------------------------------------

    static final class Countdown {
        final String value;
        final boolean minutes;
        final String caption;

        Countdown(String value, boolean minutes, String caption) {
            this.value = value;
            this.minutes = minutes;
            this.caption = caption;
        }
    }

    static Countdown countdown(Context context, PlanWidgetSnapshot s) {
        PlanRepository.PlanEventUi next = s.next();
        if (next == null) return new Countdown("", false, "");
        if (s.inProgress()) {
            int left = next.endMin - s.nowMin;
            return left <= COUNTDOWN_LIMIT_MIN
                    ? new Countdown(Integer.toString(left), true, context.getString(R.string.widget_until_end))
                    : new Countdown(safe(next.endStr), false, context.getString(R.string.widget_ends_at));
        }
        if (s.isToday()) {
            int toStart = next.startMin - s.nowMin;
            return toStart <= COUNTDOWN_LIMIT_MIN
                    ? new Countdown(Integer.toString(toStart), true, context.getString(R.string.widget_until_start))
                    : new Countdown(safe(next.startStr), false, context.getString(R.string.widget_starts_at));
        }
        return new Countdown(safe(next.startStr), false, relativeDay(context, s.today, s.targetDate));
    }

    static String relativeDay(Context context, LocalDate today, LocalDate date) {
        if (date.equals(today)) return context.getString(R.string.widget_today);
        if (date.equals(today.plusDays(1))) return context.getString(R.string.widget_tomorrow);
        return date.format(DateTimeFormatter.ofPattern("EEEE", locale(context)));
    }

    static String dayHeader(Context context, PlanWidgetSnapshot s) {
        return s.targetDate.format(DateTimeFormatter.ofPattern("EEEE, d MMMM", locale(context)));
    }

    static Locale locale(Context context) {
        return context.getResources().getConfiguration().getLocales().get(0);
    }

    static String title(PlanRepository.PlanEventUi event) {
        return PlanDayWidgetHelper.compactTitle(event.title, typeShort(event));
    }

    /** Empty for the app's own events, whose badge already names the type. */
    static String typeShort(PlanRepository.PlanEventUi event) {
        if (event.isCustomEvent) return "";
        return PlanDayWidgetHelper.shortType(event.typeLabel, event.typeClass);
    }

    static String typeLong(PlanRepository.PlanEventUi event) {
        if (event.isCustomEvent) return "";
        String label = safe(event.typeLabel);
        if (label.isEmpty()) return typeShort(event);
        return label.substring(0, 1).toUpperCase(Locale.ROOT) + label.substring(1);
    }

    static String timeRange(PlanRepository.PlanEventUi event) {
        String end = safe(event.endStr);
        return end.isEmpty() ? safe(event.startStr) : safe(event.startStr) + "–" + end;
    }

    static String group(Context context, PlanRepository.PlanEventUi event) {
        String group = safe(event.group);
        return group.isEmpty() ? "" : context.getString(R.string.plan_widget_group_format, group);
    }

    static String place(Context context, PlanRepository.PlanEventUi event) {
        return joinDot(safe(event.room), group(context, event));
    }

    static String joinDot(String... parts) {
        StringBuilder out = new StringBuilder();
        for (String part : parts) {
            if (part == null || part.isEmpty()) continue;
            if (out.length() > 0) out.append(" · ");
            out.append(part);
        }
        return out.toString();
    }

    static String safe(String value) {
        return value == null ? "" : value.trim();
    }

    /** Text for non-ready states, or null when the snapshot has a timetable to show. */
    static String statusMessage(Context context, PlanWidgetSnapshot s) {
        if (s.refreshing && s.state != PlanWidgetSnapshot.State.READY) {
            return context.getString(R.string.plan_sync_preparing);
        }
        switch (s.state) {
            case LOGIN_REQUIRED:
                return safe(context.getString(R.string.plan_widget_subtitle_login_required));
            case SYNC_REQUIRED:
                return context.getString(R.string.plan_widget_sync_required);
            default:
                return null;
        }
    }

    static void bindRefresh(RemoteViews views, PlanWidgetSnapshot s, int refreshId, int loadingId) {
        views.setViewVisibility(refreshId, s.refreshing ? View.GONE : View.VISIBLE);
        views.setViewVisibility(loadingId, s.refreshing ? View.VISIBLE : View.GONE);
    }

    void bindClicks(Context context, RemoteViews views, int appWidgetId, PlanWidgetSnapshot s,
            int rootId, int refreshId, int loadingId) {
        Intent open = new Intent(context, PlanActivity.class)
                .putExtra("currentDate", s.targetDate.toString())
                .putExtra("viewMode", "day")
                .setData(PlanDayWidgetProvider.widgetUri(appWidgetId, "open", s.targetDate));
        views.setOnClickPendingIntent(rootId, PendingIntent.getActivity(context, appWidgetId, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));

        Intent refresh = new Intent(context, getClass())
                .setAction(PlanDayWidgetProvider.ACTION_MANUAL_REFRESH)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, new int[] { appWidgetId });
        PendingIntent piRefresh = PendingIntent.getBroadcast(context, appWidgetId, refresh,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        views.setOnClickPendingIntent(refreshId, piRefresh);
        views.setOnClickPendingIntent(loadingId, piRefresh);
    }
}
