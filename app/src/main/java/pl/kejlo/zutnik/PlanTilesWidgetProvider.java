package pl.kejlo.zutnik;

import android.content.Context;
import android.util.TypedValue;
import android.view.View;
import android.widget.RemoteViews;

import java.util.List;

/** Bento-style tiles: next class, countdown, room, day progress, tests and the following day. */
public class PlanTilesWidgetProvider extends StyledPlanWidgetProvider {

    @Override
    protected RemoteViews buildViews(Context context, int appWidgetId, int heightDp,
            PlanWidgetSnapshot s) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_plan_tiles);
        bindRefresh(views, s, R.id.tilesRefresh, R.id.tilesLoading);
        bindClicks(context, views, appWidgetId, s, R.id.tilesRoot, R.id.tilesRefresh, R.id.tilesLoading);

        String message = statusMessage(context, s);
        PlanRepository.PlanEventUi next = s.next();
        if (message != null || next == null) {
            views.setViewVisibility(R.id.tilesRow1, View.GONE);
            views.setViewVisibility(R.id.tilesRow2, View.GONE);
            views.setViewVisibility(R.id.tilesFollowing, View.GONE);
            views.setViewVisibility(R.id.tilesMessage, View.VISIBLE);
            views.setTextViewText(R.id.tilesMessage, message != null ? message
                    : context.getString(R.string.widget_free_title) + "\n"
                            + context.getString(R.string.widget_free_subtitle));
            return views;
        }
        views.setViewVisibility(R.id.tilesMessage, View.GONE);
        views.setViewVisibility(R.id.tilesRow1, View.VISIBLE);
        views.setTextViewText(R.id.tilesCountdownUnit, context.getString(R.string.widget_unit_minutes));
        views.setTextViewText(R.id.tilesRoomLabel, context.getString(R.string.widget_room));

        // Next class
        boolean inProgress = s.inProgress();
        views.setTextViewText(R.id.tilesNextLabel, inProgress ? context.getString(R.string.widget_now)
                : s.isToday() ? context.getString(R.string.widget_next)
                : relativeDay(context, s.today, s.targetDate));
        String type = typeLong(next);
        views.setTextViewText(R.id.tilesNextType, type);
        views.setViewVisibility(R.id.tilesNextType, type.isEmpty() ? View.GONE : View.VISIBLE);
        views.setTextViewText(R.id.tilesNextTitle, title(next));
        views.setTextViewText(R.id.tilesNextMeta, joinDot(timeRange(next), safe(next.teacher)));

        // Countdown
        Countdown countdown = countdown(context, s);
        views.setTextViewText(R.id.tilesCountdownLabel, countdown.minutes
                ? context.getString(inProgress ? R.string.widget_ends_in : R.string.widget_starts_in)
                : countdown.caption);
        views.setTextViewText(R.id.tilesCountdownValue, countdown.value);
        views.setTextViewTextSize(R.id.tilesCountdownValue, TypedValue.COMPLEX_UNIT_SP,
                countdown.minutes ? 36f : 26f);
        views.setViewVisibility(R.id.tilesCountdownUnit, countdown.minutes ? View.VISIBLE : View.GONE);

        boolean showRow2 = heightDp == 0 || heightDp >= 150;
        views.setViewVisibility(R.id.tilesRow2, showRow2 ? View.VISIBLE : View.GONE);

        // Room
        String room = safe(next.room);
        views.setTextViewText(R.id.tilesRoom, room.isEmpty() ? "—" : room);
        views.setTextViewText(R.id.tilesGroup, group(context, next));

        // Day progress
        int total = s.dayEvents.size();
        int done = s.doneCount();
        views.setTextViewText(R.id.tilesProgressValue, done + "/" + total);
        views.setTextViewText(R.id.tilesProgressLabel, relativeDay(context, s.today, s.targetDate));
        views.setProgressBar(R.id.tilesProgress, 100, total == 0 ? 0 : done * 100 / total, false);

        // Test or end of day
        PlanRepository.PlanEventUi badged = s.firstBadged(context);
        if (badged != null) {
            views.setTextViewText(R.id.tilesExtraLabel, PlanWidgetSnapshot.badge(context, badged));
            views.setTextColor(R.id.tilesExtraLabel, context.getColor(R.color.widget_accent));
            views.setTextViewText(R.id.tilesExtraValue, safe(badged.startStr));
            views.setTextViewText(R.id.tilesExtraSub, title(badged));
        } else {
            PlanRepository.PlanEventUi last = s.dayEvents.isEmpty() ? next
                    : s.dayEvents.get(s.dayEvents.size() - 1);
            views.setTextViewText(R.id.tilesExtraLabel, context.getString(R.string.widget_day_end));
            views.setTextColor(R.id.tilesExtraLabel, context.getColor(R.color.widget_on_light_muted));
            views.setTextViewText(R.id.tilesExtraValue, safe(last.endStr));
            views.setTextViewText(R.id.tilesExtraSub,
                    context.getString(R.string.widget_classes_count, total));
        }

        // Following day
        List<PlanRepository.PlanEventUi> following = s.following;
        boolean showFollowing = !following.isEmpty() && s.followingDate != null
                && (heightDp == 0 || heightDp >= 200);
        views.setViewVisibility(R.id.tilesFollowing, showFollowing ? View.VISIBLE : View.GONE);
        if (showFollowing) {
            PlanRepository.PlanEventUi first = following.get(0);
            PlanRepository.PlanEventUi last = following.get(following.size() - 1);
            views.setTextViewText(R.id.tilesFollowingLabel, relativeDay(context, s.today, s.followingDate));
            views.setTextViewText(R.id.tilesFollowingValue, joinDot(
                    context.getString(R.string.widget_classes_count, following.size()),
                    safe(first.startStr) + "–" + safe(last.endStr)));
        }
        return views;
    }
}
