package pl.kejlo.zutnik;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Binder;
import android.util.Log;
import android.view.View;
import android.widget.RemoteViews;
import android.widget.RemoteViewsService;

import androidx.core.graphics.ColorUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

public class PlanDayWidgetService extends RemoteViewsService {

    private static final String TAG = "ZUTnik-PlanWidgetSvc";
    public static final String EXTRA_DATE_ISO = PlanDayWidgetProvider.EXTRA_DATE_ISO;

    @Override
    public RemoteViewsFactory onGetViewFactory(Intent intent) {
        return new PlanDayFactory(LocaleManager.wrap(getApplicationContext()), intent);
    }

    static class PlanDayFactory implements RemoteViewsFactory {

        private final Context context;
        private volatile List<PlanRepository.PlanEventUi> events = Collections.emptyList();
        private final String owner;
        private final PlanWidgetStyle style;
        private LocalDate targetDate;

        PlanDayFactory(Context context, Intent intent) {
            this.context = context;
            String requestedOwner = intent != null ? intent.getStringExtra(PlanDayWidgetHelper.EXTRA_OWNER) : null;
            owner = requestedOwner != null ? requestedOwner : PlanDayWidgetHelper.owner(context);
            style = PlanWidgetStyle.from(intent != null ? intent.getStringExtra(PlanDayWidgetProvider.EXTRA_STYLE) : null);
            updateDateFromIntent(intent);
        }

        private void updateDateFromIntent(Intent intent) {
            try {
                String dateStr = intent != null ? intent.getStringExtra(EXTRA_DATE_ISO) : null;
                if (dateStr != null) {
                    targetDate = LocalDate.parse(dateStr);
                } else {
                    targetDate = LocalDate.now();
                }
            } catch (Exception e) {
                targetDate = LocalDate.now();
            }
        }

        @Override
        public void onCreate() {
        }

        @Override
        public void onDataSetChanged() {
            final long token = Binder.clearCallingIdentity();
            try {
                if (!isCurrentOwner()) {
                    events = Collections.emptyList();
                    return;
                }
                Set<String> hiddenSubjectKeys = PlanDayWidgetHelper.hiddenKeys(context);

                PlanRepository repo = new PlanRepository(context.getApplicationContext());

                PlanRepository.PlanResult result = repo.loadPlanFromCache("day", targetDate);

                if (result == null) return;
                LocalDate today = LocalDate.now();
                LocalTime now = LocalTime.now();
                List<PlanRepository.PlanEventUi> next = PlanDayWidgetHelper.upcomingEvents(
                        result, targetDate, today, now.getHour() * 60 + now.getMinute(), hiddenSubjectKeys);
                if (next.isEmpty() && !result.cachedRangeAvailable
                        && ZutnikSession.getInstance(context).isUsosLogin() && !events.isEmpty()) {
                    // A missing/corrupt cache is not a successful empty USOS response.
                    next = new ArrayList<>(events);
                    next.removeIf(event -> hiddenSubjectKeys.contains(event.subjectKey)
                            || (targetDate.equals(today) && event.endMin <= now.getHour() * 60 + now.getMinute()));
                }
                if (isCurrentOwner()) events = Collections.unmodifiableList(new ArrayList<>(next));
                else events = Collections.emptyList();

            } catch (Exception e) {
                if (!isCurrentOwner()) events = Collections.emptyList();
                Log.w(TAG, "Widget list refresh failed", e);
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public void onDestroy() {
            events = Collections.emptyList();
        }

        private boolean isCurrentOwner() {
            return !owner.isEmpty() && owner.equals(PlanDayWidgetHelper.owner(context));
        }

        @Override
        public int getCount() {
            return isCurrentOwner() ? events.size() : 0;
        }

        @Override
        public RemoteViews getViewAt(int position) {
            List<PlanRepository.PlanEventUi> snapshot = events;
            if (!isCurrentOwner() || position < 0 || position >= snapshot.size())
                return null;

            return buildRow(context, style, snapshot.get(position), targetDate, LocalDateTime.now(),
                    position == 0, position == snapshot.size() - 1);
        }

        @Override
        public RemoteViews getLoadingView() {
            return null;
        }

        @Override
        public int getViewTypeCount() {
            return 1;
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public boolean hasStableIds() {
            return false;
        }
    }

    static RemoteViews buildRow(Context context, PlanWidgetStyle style, PlanRepository.PlanEventUi event,
            LocalDate date, LocalDateTime now, boolean first, boolean last) {
        RemoteViews row = new RemoteViews(context.getPackageName(), style.itemLayout);
        int minutes = now.getHour() * 60 + now.getMinute();
        boolean current = date.equals(now.toLocalDate()) && event.startMin <= minutes && minutes < event.endMin;
        int color = ThemeManager.resolveEventColor(context, event.typeClass);
        String room = trimmed(event.room);
        String group = trimmed(event.group);
        String place = joinDot(
                room.isEmpty() ? "" : context.getString(R.string.plan_widget_room_format, room),
                group.isEmpty() ? "" : context.getString(R.string.plan_widget_group_format, group));
        String type = event.isCustomEvent ? "" : PlanDayWidgetHelper.shortType(event.typeLabel, event.typeClass);

        row.setTextViewText(R.id.itemTitle, PlanDayWidgetHelper.compactTitle(event.title, type));
        if (style != PlanWidgetStyle.RAIL) {
            row.setTextViewText(R.id.itemType, type);
        }
        String start = trimmed(event.startStr);
        String end = trimmed(event.endStr);
        if (style == PlanWidgetStyle.LIVE || style == PlanWidgetStyle.GRAPHITE) {
            row.setTextViewText(R.id.itemTime, end.isEmpty() ? start : start + "–" + end);
        } else {
            row.setTextViewText(R.id.itemTime, start);
            row.setTextViewText(R.id.itemTimeEnd, end);
        }
        if (style == PlanWidgetStyle.RAIL && current) {
            place = joinDot(place, context.getString(R.string.plan_widget_now_lower));
        }
        row.setTextViewText(R.id.itemRoom, place);
        row.setViewVisibility(R.id.itemRoom, place.isEmpty() ? View.GONE : View.VISIBLE);

        switch (style) {
            case LIVE:
                row.setInt(R.id.itemRoot, "setBackgroundResource",
                        current ? R.drawable.bg_widget_live_row_now : R.drawable.bg_widget_live_row);
                row.setInt(R.id.itemStrip, "setColorFilter", color);
                bindPill(context, row, event, current, true);
                row.setViewVisibility(R.id.itemProgress, current ? View.VISIBLE : View.GONE);
                if (current) row.setProgressBar(R.id.itemProgress, event.endMin - event.startMin,
                        minutes - event.startMin, false);
                break;
            case GRAPHITE:
                row.setInt(R.id.itemRoot, "setBackgroundResource",
                        current ? R.drawable.bg_widget_graphite_row_now : R.drawable.bg_widget_graphite_row);
                row.setInt(R.id.itemStrip, "setColorFilter", color);
                bindPill(context, row, event, current, false);
                break;
            case BAND:
                row.setInt(R.id.itemRoot, "setBackgroundResource",
                        current ? R.drawable.bg_widget_band_row_now : R.drawable.bg_widget_band_row);
                tintType(row, color);
                break;
            case RAIL:
                row.setInt(R.id.itemNodeRing, "setColorFilter", color);
                row.setInt(R.id.itemNode, "setColorFilter", context.getColor(
                        current ? R.color.widget_teal_accent : R.color.glass_bg_start));
                row.setViewVisibility(R.id.itemHalo, current ? View.VISIBLE : View.GONE);
                row.setViewVisibility(R.id.itemRailTop, first ? View.INVISIBLE : View.VISIBLE);
                row.setViewVisibility(R.id.itemRailBottom, last ? View.INVISIBLE : View.VISIBLE);
                row.setViewVisibility(R.id.itemDivider, last ? View.INVISIBLE : View.VISIBLE);
                break;
            case PASTEL:
                int background = context.getColor(R.color.glass_bg_start) | 0xFF000000;
                row.setInt(R.id.itemBg, "setColorFilter",
                        ColorUtils.blendARGB(background, color, current ? 0.38f : 0.22f));
                tintType(row, color);
                bindPill(context, row, event, current, false);
                break;
        }

        Intent fill = new Intent().putExtra("currentDate", date.toString()).putExtra("viewMode", "day");
        row.setOnClickFillInIntent(R.id.itemRoot, fill);
        return row;
    }

    private static String trimmed(String value) {
        return value == null ? "" : value.trim();
    }

    private static String joinDot(String first, String second) {
        if (first.isEmpty()) return second;
        if (second.isEmpty()) return first;
        return first + " · " + second;
    }

    private static void tintType(RemoteViews row, int color) {
        row.setInt(R.id.itemTypeBg, "setColorFilter", color);
        row.setTextColor(R.id.itemType, ColorUtils.calculateLuminance(color) > 0.18
                ? Color.rgb(23, 32, 38) : Color.WHITE);
    }

    private static void bindPill(Context context, RemoteViews row, PlanRepository.PlanEventUi event,
            boolean current, boolean teal) {
        String badge = PlanWidgetSnapshot.badge(context, event);
        boolean showCurrent = badge.isEmpty() && current;
        if (showCurrent) badge = context.getString(R.string.plan_widget_now);
        row.setViewVisibility(R.id.itemPill, badge.isEmpty() ? View.GONE : View.VISIBLE);
        if (!badge.isEmpty()) {
            row.setTextViewText(R.id.itemPill, badge);
            row.setInt(R.id.itemPill, "setBackgroundResource", showCurrent && teal
                    ? R.drawable.bg_widget_pill_teal : R.drawable.bg_widget_pill_coral);
        }
    }
}
