package pl.kejlo.zutnik;

import android.content.Context;
import android.util.Log;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Cache-only view of the timetable shared by the styled plan widgets. */
final class PlanWidgetSnapshot {

    enum State { LOGIN_REQUIRED, SYNC_REQUIRED, READY }

    private static final String TAG = "ZUTnik-PlanWidget";

    State state = State.SYNC_REQUIRED;
    boolean refreshing;
    String owner = "";
    LocalDate today;
    LocalDate targetDate;
    int nowMin;
    List<PlanRepository.PlanEventUi> dayEvents = Collections.emptyList();
    List<PlanRepository.PlanEventUi> upcoming = Collections.emptyList();
    LocalDate followingDate;
    List<PlanRepository.PlanEventUi> following = Collections.emptyList();

    private PlanWidgetSnapshot() {}

    static PlanWidgetSnapshot load(Context context) {
        PlanWidgetSnapshot s = new PlanWidgetSnapshot();
        LocalTime now = LocalTime.now();
        s.today = LocalDate.now();
        s.targetDate = s.today;
        s.nowMin = now.getHour() * 60 + now.getMinute();
        s.refreshing = PlanDayWidgetHelper.isRefreshing(context);
        s.owner = PlanDayWidgetHelper.owner(context);
        if (s.owner.isEmpty()) {
            s.state = State.LOGIN_REQUIRED;
            return s;
        }
        try {
            Set<String> hidden = PlanDayWidgetHelper.hiddenKeys(context);
            PlanRepository.PlanResult week = PlanDayWidgetHelper.loadVisibleCache(context, s.today);
            s.targetDate = PlanDayWidgetHelper.bestDate(week, s.today, s.nowMin, hidden);
            s.dayEvents = PlanDayWidgetHelper.eventsForDate(week, s.targetDate, hidden);
            s.upcoming = PlanDayWidgetHelper.upcomingEvents(week, s.targetDate, s.today, s.nowMin, hidden);
            if (s.upcoming.isEmpty()
                    && !PlanDayWidgetHelper.verifiedRange(context, s.today, s.today.plusDays(7))) {
                s.state = State.SYNC_REQUIRED;
                return s;
            }
            for (int offset = 1; offset <= 7; offset++) {
                LocalDate date = s.targetDate.plusDays(offset);
                List<PlanRepository.PlanEventUi> events = PlanDayWidgetHelper.eventsForDate(week, date, hidden);
                if (!events.isEmpty()) {
                    s.followingDate = date;
                    s.following = events;
                    break;
                }
            }
            s.state = State.READY;
        } catch (Exception e) {
            Log.w(TAG, "Styled widget snapshot failed", e);
            s.state = State.SYNC_REQUIRED;
        }
        return s;
    }

    PlanRepository.PlanEventUi next() {
        return upcoming.isEmpty() ? null : upcoming.get(0);
    }

    boolean isToday() {
        return targetDate.equals(today);
    }

    boolean inProgress() {
        PlanRepository.PlanEventUi next = next();
        return next != null && isToday() && next.startMin <= nowMin;
    }

    int doneCount() {
        if (!isToday()) return 0;
        int done = 0;
        for (PlanRepository.PlanEventUi event : dayEvents) {
            if (event.endMin <= nowMin) done++;
        }
        return done;
    }

    PlanRepository.PlanEventUi firstBadged(Context context) {
        for (PlanRepository.PlanEventUi event : upcoming) {
            if (!badge(context, event).isEmpty()) return event;
        }
        return null;
    }

    static String badge(Context context, PlanRepository.PlanEventUi event) {
        if (event == null) return "";
        if ((event.hasCustomOverlay || event.isCustomEvent) && event.customEventType != null) {
            switch (event.customEventType) {
                case CustomPlanEvent.TYPE_EXAM:
                    return context.getString(R.string.plan_custom_type_exam_short);
                case CustomPlanEvent.TYPE_PASS:
                    return context.getString(R.string.plan_custom_type_pass_short);
                case CustomPlanEvent.TYPE_TEST:
                    return context.getString(R.string.plan_custom_type_test_short);
                default:
                    break;
            }
        }
        if (event.hasCustomOverlay && event.customOverlayLabel != null
                && !event.customOverlayLabel.trim().isEmpty()) {
            return event.customOverlayLabel.trim();
        }
        if (event.isCustomEvent && event.typeLabel != null && !event.typeLabel.trim().isEmpty()) {
            return event.typeLabel.trim().toUpperCase(Locale.getDefault());
        }
        if (event.typeClass != null && event.typeClass.startsWith("week-event-type-exam")) {
            return context.getString(R.string.plan_custom_type_exam_short);
        }
        return "";
    }
}
