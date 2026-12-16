package pl.kejlo.zutnik;

import android.content.Context;
import android.util.TypedValue;
import android.view.View;
import android.widget.RemoteViews;

import java.util.List;

/** Big countdown to the next class. */
public class PlanCountdownWidgetProvider extends StyledPlanWidgetProvider {

    @Override
    protected RemoteViews buildViews(Context context, int appWidgetId, int heightDp,
            PlanWidgetSnapshot s) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_plan_countdown);
        bindRefresh(views, s, R.id.countdownRefresh, R.id.countdownLoading);
        bindClicks(context, views, appWidgetId, s, R.id.countdownRoot, R.id.countdownRefresh,
                R.id.countdownLoading);
        views.setTextViewText(R.id.countdownHeader, dayHeader(context, s));
        views.setTextViewText(R.id.countdownUnit, context.getString(R.string.widget_unit_minutes));

        String message = statusMessage(context, s);
        PlanRepository.PlanEventUi next = s.next();
        if (message != null || next == null) {
            views.setViewVisibility(R.id.countdownHero, View.GONE);
            views.setViewVisibility(R.id.countdownChips, View.GONE);
            views.setViewVisibility(R.id.countdownQueue, View.GONE);
            if (message == null) {
                views.setTextViewText(R.id.countdownHeader, context.getString(R.string.widget_free_subtitle));
                message = context.getString(R.string.widget_free_title);
            }
            views.setTextViewText(R.id.countdownTitle, message);
            views.setTextViewTextSize(R.id.countdownTitle, TypedValue.COMPLEX_UNIT_SP,
                    message.length() > 24 ? 16f : 26f);
            return views;
        }

        Countdown countdown = countdown(context, s);
        views.setViewVisibility(R.id.countdownHero, View.VISIBLE);
        views.setTextViewText(R.id.countdownValue, countdown.value);
        views.setTextViewTextSize(R.id.countdownValue, TypedValue.COMPLEX_UNIT_SP,
                countdown.minutes ? 64f : 46f);
        views.setViewVisibility(R.id.countdownUnit, countdown.minutes ? View.VISIBLE : View.GONE);
        views.setTextViewText(R.id.countdownCaption, countdown.caption);
        views.setTextViewText(R.id.countdownTitle, title(next));
        views.setTextViewTextSize(R.id.countdownTitle, TypedValue.COMPLEX_UNIT_SP, 20f);

        boolean roomy = heightDp == 0 || heightDp >= 150;
        views.setViewVisibility(R.id.countdownChips, roomy ? View.VISIBLE : View.GONE);
        String room = safe(next.room);
        views.setTextViewText(R.id.countdownRoom, room);
        views.setViewVisibility(R.id.countdownRoom, room.isEmpty() ? View.GONE : View.VISIBLE);
        String type = typeLong(next);
        views.setTextViewText(R.id.countdownType, type);
        views.setViewVisibility(R.id.countdownType, type.isEmpty() ? View.GONE : View.VISIBLE);
        String badge = PlanWidgetSnapshot.badge(context, next);
        views.setTextViewText(R.id.countdownBadge, badge);
        views.setViewVisibility(R.id.countdownBadge, badge.isEmpty() ? View.GONE : View.VISIBLE);

        List<PlanRepository.PlanEventUi> upcoming = s.upcoming;
        boolean showQueue = upcoming.size() > 1 && (heightDp == 0 || heightDp >= 250);
        views.setViewVisibility(R.id.countdownQueue, showQueue ? View.VISIBLE : View.GONE);
        bindQueueCard(views, upcoming, 1, R.id.countdownQueue1, R.id.countdownQueue1Time,
                R.id.countdownQueue1Title);
        bindQueueCard(views, upcoming, 2, R.id.countdownQueue2, R.id.countdownQueue2Time,
                R.id.countdownQueue2Title);
        return views;
    }

    private static void bindQueueCard(RemoteViews views, List<PlanRepository.PlanEventUi> events,
            int index, int cardId, int timeId, int titleId) {
        if (index >= events.size()) {
            views.setViewVisibility(cardId, View.INVISIBLE);
            return;
        }
        PlanRepository.PlanEventUi event = events.get(index);
        views.setViewVisibility(cardId, View.VISIBLE);
        views.setTextViewText(timeId, safe(event.startStr));
        views.setTextViewText(titleId, title(event));
    }
}
