package pl.kejlo.zutnik;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.widget.TextView;

import androidx.fragment.app.Fragment;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.viewpager2.widget.ViewPager2;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Field;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;

import static org.junit.Assert.assertTrue;

@RunWith(AndroidJUnit4.class)
public class AcademicCalendarIntegrationTest {
    private static final String CACHE_JSON = "session_dates_cache_json_v4";
    private static final String CACHE_TIMESTAMP = "session_dates_cache_ts_v4";
    private static final DateTimeFormatter CALENDAR_DATE = DateTimeFormatter.ofPattern("dd.MM.uuuu");

    @Test
    public void showsCalendarMarkersInAllViewsAndDuringTheEntirePeriod() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        SharedPreferences preferences = context.getSharedPreferences("zutnik_plan", Context.MODE_PRIVATE);
        String previousCalendar = preferences.getString(CACHE_JSON, null);
        long previousTimestamp = preferences.getLong(CACHE_TIMESTAMP, 0L);
        Field calendarCache = PlanRepository.class.getDeclaredField("sessionDateCache");
        calendarCache.setAccessible(true);
        Object previousMemoryCache = calendarCache.get(null);
        Field clientField = ZutnikNetwork.class.getDeclaredField("sClient");
        clientField.setAccessible(true);
        OkHttpClient original = ZutnikNetwork.getClient();
        LocalDate today = LocalDate.now();
        String[] sourceLabels = {
                "wakacje zimowe", "sesja zimowa", "przerwa od zajęć dydaktycznych",
                "wakacje wiosenne", "sesja letnia", "sesja poprawkowa", "wakacje letnie"
        };
        int[] markerLabels = {
                R.string.period_holiday_winter, R.string.session_winter, R.string.period_break_generic,
                R.string.period_holiday_spring, R.string.session_summer, R.string.session_retake,
                R.string.period_holiday_summer, R.string.period_rector_day
        };
        StringBuilder html = new StringBuilder("<ul>");
        html.append("<li>").append(sourceLabels[0]).append(" - ")
                .append(today.minusDays(8).format(CALENDAR_DATE)).append(" – ")
                .append(today.plusDays(8).format(CALENDAR_DATE)).append("</li>");
        for (int i = 1; i < sourceLabels.length; i++) {
            LocalDate midpoint = today.plusDays(15L * i);
            html.append("<li>").append(sourceLabels[i]).append(" - ")
                    .append(midpoint.minusDays(2).format(CALENDAR_DATE)).append(" – ")
                    .append(midpoint.plusDays(2).format(CALENDAR_DATE)).append("</li>");
        }
        html.append("<li>dni wolne od zajęć dydaktycznych [rektorskie]: ")
                .append(today.plusDays(15L * sourceLabels.length).format(CALENDAR_DATE)).append("</li></ul>");

        AtomicBoolean requestedCalendar = new AtomicBoolean();
        try {
            preferences.edit().remove(CACHE_JSON).remove(CACHE_TIMESTAMP).commit();
            calendarCache.set(null, null);
            ZutnikSession.getInstance(context).updateUsosUser("calendar-" + System.nanoTime(),
                    "Calendar test", "test-token", "test-secret", null, "98765");
            clientField.set(null, original.newBuilder().addInterceptor(chain -> {
                String urlPath = chain.request().url().encodedPath();
                boolean calendar = urlPath.contains("/organizacja-roku-akademickiego-");
                if (calendar) requestedCalendar.set(true);
                String body = calendar ? html.toString() : urlPath.endsWith("/groups/participant")
                        ? "{\"terms\":[],\"groups\":{}}" : "[]";
                return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                        .code(200).message("OK")
                        .body(ResponseBody.create(MediaType.get(calendar ? "text/html" : "application/json"), body))
                        .build();
            }).build());

            try (ActivityScenario<MainShellActivity> scenario = ActivityScenario.launch(
                    MainShellActivity.createIntent(context, MainNavHelper.Screen.PLAN))) {
                awaitMarker(scenario, markerLabels[0]);
                assertTrue(requestedCalendar.get());
                scenario.onActivity(activity -> activity.findViewById(R.id.btnViewMonth).performClick());
                awaitMarker(scenario, markerLabels[0]);
                scenario.onActivity(activity -> activity.findViewById(R.id.btnViewDay).performClick());
                for (int i = 0; i < markerLabels.length; i++) {
                    LocalDate day = today.plusDays(15L * i);
                    scenario.onActivity(activity -> jumpToDay(activity, day));
                    awaitMarker(scenario, markerLabels[i]);
                }
            }
        } finally {
            clientField.set(null, original);
            calendarCache.set(null, previousMemoryCache);
            preferences.edit().putString(CACHE_JSON, previousCalendar)
                    .putLong(CACHE_TIMESTAMP, previousTimestamp).commit();
            ZutnikSession.clear(context);
        }
    }

    private static void jumpToDay(MainShellActivity activity, LocalDate day) {
        try {
            Fragment plan = activity.getSupportFragmentManager().getFragments().stream()
                    .filter(PlanTabFragment.class::isInstance).findFirst().orElseThrow();
            Field date = PlanTabFragment.class.getDeclaredField("currentDate");
            date.setAccessible(true);
            ViewPager2 pager = activity.findViewById(R.id.planViewPager);
            int offset = (int) ChronoUnit.DAYS.between((LocalDate) date.get(plan), day);
            pager.setCurrentItem(pager.getCurrentItem() + offset, false);
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }

    private static void awaitMarker(ActivityScenario<MainShellActivity> scenario, int label) {
        long deadline = SystemClock.elapsedRealtime() + 8_000L;
        AtomicBoolean shown = new AtomicBoolean();
        do {
            scenario.onActivity(activity -> {
                TextView marker = activity.findViewById(R.id.planCalendarPeriodLabel);
                shown.set(marker != null && marker.isShown()
                        && marker.getText().toString().contains(marker.getContext().getString(label)));
            });
            if (shown.get()) return;
            SystemClock.sleep(25L);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("Calendar marker is missing for resource " + label);
    }
}
