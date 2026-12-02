package pl.kejlo.zutnik;

import static org.junit.Assert.*;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.ViewGroup;
import android.widget.ImageView;

import androidx.core.widget.ImageViewCompat;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.work.ListenableWorker;
import androidx.work.testing.TestWorkerBuilder;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.IOException;
import java.lang.reflect.Field;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;

@RunWith(AndroidJUnit4.class)
public class NotificationAndArchiveIntegrationTest {
    private final LocalDate today = LocalDate.now();
    private final LocalDate currentStart = today.minusDays(today.getDayOfWeek().getValue() + 4L);
    private final LocalDate oldDate = currentStart.minusDays(1);
    private final List<String> timetableRequests = Collections.synchronizedList(new ArrayList<>());
    private Context context;
    private SharedPreferences settings;
    private Field clientField;
    private OkHttpClient originalClient;
    private String user;
    private volatile int gradeError;
    private volatile boolean changes;
    private volatile boolean archive;
    private volatile boolean switchedSemester;

    @Before
    public void setUp() throws Exception {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        InstrumentationRegistry.getInstrumentation().getUiAutomation()
                .grantRuntimePermission(context.getPackageName(), Manifest.permission.POST_NOTIFICATIONS);
        user = "test-sync-" + System.nanoTime();
        setSession("test-token");
        settings = context.getSharedPreferences(SettingsPrefs.PREFS_SETTINGS, Context.MODE_PRIVATE);
        settings.edit().putBoolean(SettingsPrefs.KEY_NOTIFICATIONS_MASTER_ENABLED, true)
                .putBoolean(SettingsPrefs.KEY_NOTIFICATIONS_GRADES_ENABLED, true)
                .putBoolean(SettingsPrefs.KEY_NOTIFICATIONS_PLAN_ENABLED, true)
                .putBoolean(SettingsPrefs.KEY_NOTIFICATIONS_PLAN_MOVED_ENABLED, true)
                .putBoolean(SettingsPrefs.KEY_NOTIFICATIONS_PLAN_ADDED_ENABLED, true)
                .putBoolean(SettingsPrefs.KEY_NOTIFICATIONS_PLAN_REMOVED_ENABLED, true)
                .putBoolean(SettingsPrefs.KEY_NOTIFICATIONS_FINANCE_ENABLED, true)
                .putBoolean(SettingsPrefs.KEY_NOTIFICATIONS_FINANCE_DUE_ENABLED, true)
                .putBoolean(SettingsPrefs.KEY_NOTIFICATIONS_FINANCE_BOOKED_ENABLED, true).commit();
        notifications().cancelAll();

        clientField = ZutnikNetwork.class.getDeclaredField("sClient");
        clientField.setAccessible(true);
        originalClient = ZutnikNetwork.getClient();
        clientField.set(null, originalClient.newBuilder().addInterceptor(chain -> {
            HttpUrl url = chain.request().url();
            String path = url.encodedPath();
            int status = path.endsWith("/courses/user") && gradeError != 0 ? gradeError : 200;
            try {
                String body = status == 200 ? responseFor(path, url) : "{}";
                return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                        .code(status).message("mock USOS")
                        .body(ResponseBody.create(MediaType.get("application/json"), body)).build();
            } catch (JSONException failure) {
                throw new IOException(failure);
            }
        }).build());
    }

    @After
    public void tearDown() throws Exception {
        clientField.set(null, originalClient);
        ZutnikSession.clear(context);
        settings.edit().putBoolean(SettingsPrefs.KEY_NOTIFICATIONS_MASTER_ENABLED, false).commit();
        notifications().cancelAll();
    }

    @Test
    public void gradePlanAndFinanceNotificationsReportVerifiedChanges() throws Exception {
        assertEquals(ListenableWorker.Result.success(), runWorker());
        assertNull(notification(GradesNotificationStateStore.NOTIFICATION_ID));
        assertNull(notification(9102));
        Notification due = notification(9103);
        assertNotNull(due);
        assertTrue(due.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("140"));
        assertNull(notification(9104));

        changes = true;
        UsosTimetableStore.get(context).loadRange(today, today.plusDays(13), true, true, false, null);
        clearSyncTiming();
        assertEquals(ListenableWorker.Result.success(), runWorker());
        Notification grades = notification(GradesNotificationStateStore.NOTIFICATION_ID);
        assertNotNull(grades);
        assertTrue(grades.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("5"));
        assertEquals(NotificationSyncManager.CHANNEL_GRADES, grades.getChannelId());
        Notification plan = notification(9102);
        assertNotNull(plan);
        String planLines = java.util.Arrays.toString(plan.extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES));
        assertTrue(planLines.contains("Egzamin przeniesiony"));
        assertTrue(planLines.contains("Egzamin usunięty"));
        assertTrue(planLines.contains("Nowy egzamin"));
        assertEquals(NotificationSyncManager.CHANNEL_PLAN, plan.getChannelId());
        Notification booked = notification(9104);
        assertNotNull(booked);
        assertTrue(booked.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("140"));
        assertEquals(NotificationSyncManager.CHANNEL_FINANCE, booked.getChannelId());
        assertEquals(due.when, notification(9103).when);
    }

    @Test
    public void financeStillReportsWhenGradesFailAndExpiredSessionHasItsOwnAlert() {
        gradeError = 500;
        assertEquals(ListenableWorker.Result.retry(), runWorker());
        assertNotNull(notification(9103));
        assertNull(notification(BackgroundSyncWorker.NOTIF_ID_SESSION_EXPIRED));

        gradeError = 401;
        assertEquals(ListenableWorker.Result.success(), runWorker());
        Notification auth = notification(BackgroundSyncWorker.NOTIF_ID_SESSION_EXPIRED);
        assertNotNull(auth);
        assertEquals(NotificationSyncManager.CHANNEL_AUTH, auth.getChannelId());
        assertTrue(BackgroundSyncWorker.hasExpiredToken(context));
        setSession("new-token");
        assertFalse(BackgroundSyncWorker.hasExpiredToken(context));
    }

    @Test
    public void fullSyncKeepsArchivedDaysAndUsesOnlyCurrentWeeksAndGroups() throws Exception {
        archive = true;
        UsosTimetableStore store = UsosTimetableStore.get(context);
        store.loadNotificationRange(today, today.plusDays(13), null);
        assertEquals("Zapisane zajęcia", store.loadRange(oldDate, oldDate, true, false, false, null)
                .get(oldDate).get(0).title);

        timetableRequests.clear();
        switchedSemester = true;
        assertEquals("started", store.requestFullSync());
        long deadline = android.os.SystemClock.elapsedRealtime() + 20_000L;
        while (store.getSyncState().running && android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(25L);
        assertFalse(store.getSyncState().running);
        assertEquals("", store.getSyncState().error);
        assertTrue(store.getFullRefreshRemainingMs() > 0L);
        assertTrue(timetableRequests.contains("group:new"));
        assertTrue(timetableRequests.contains("week:" + currentStart));
        assertFalse(timetableRequests.contains("group:old"));
        for (String request : timetableRequests) {
            if (request.startsWith("week:")) assertFalse(LocalDate.parse(request.substring(5)).isBefore(currentStart));
        }

        timetableRequests.clear();
        setSession("replacement-token");
        store = UsosTimetableStore.get(context);
        assertEquals("Zapisane zajęcia", store.loadRange(oldDate, oldDate, true, true, true, null)
                .get(oldDate).get(0).title);
        assertTrue(timetableRequests.isEmpty());
    }

    @Test
    public void notificationBellUsesReadableTintInLightTheme() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            ContextThemeWrapper light = new ContextThemeWrapper(context, R.style.Theme_ZUTnik_DeepBlue);
            ViewGroup action = (ViewGroup) LayoutInflater.from(light)
                    .inflate(R.layout.menu_action_change_center, null);
            ImageView bell = (ImageView) action.getChildAt(0);
            ColorStateList tint = ImageViewCompat.getImageTintList(bell);
            assertNotNull(tint);
            assertEquals(ThemeManager.resolveColor(light, R.attr.mzText), tint.getDefaultColor());
            assertTrue(android.graphics.Color.luminance(tint.getDefaultColor()) < 0.3);
        });
    }

    private ListenableWorker.Result runWorker() {
        return TestWorkerBuilder.from(context, BackgroundSyncWorker.class, Runnable::run).build().doWork();
    }

    private void setSession(String token) {
        ZutnikSession.getInstance(context).updateUsosUser(user, "Sync test", token, "test-secret", null, null);
    }

    private void clearSyncTiming() {
        SharedPreferences ledger = context.getSharedPreferences("zutnik_network_refresh_ledger", Context.MODE_PRIVATE);
        SharedPreferences.Editor edit = ledger.edit();
        String scope = NotificationSyncManager.buildCurrentSyncScope(context);
        for (String module : new String[]{"grades", "plan", "finance"}) {
            String suffix = Integer.toHexString((module + "_" + scope).hashCode());
            edit.remove("last_success_" + suffix).remove("last_attempt_" + suffix);
        }
        edit.commit();
    }

    private NotificationManager notifications() {
        return context.getSystemService(NotificationManager.class);
    }

    private Notification notification(int id) {
        for (android.service.notification.StatusBarNotification entry : notifications().getActiveNotifications()) {
            if (entry.getId() == id) return entry.getNotification();
        }
        return null;
    }

    private String responseFor(String path, HttpUrl url) throws JSONException {
        if (path.endsWith("/courses/user")) {
            JSONObject course = new JSONObject().put("course_id", "cs").put("course_name", "Algorytmy");
            return new JSONObject().put("terms", new JSONArray().put(term("current", currentStart, today.plusDays(20))))
                    .put("course_editions", new JSONObject().put("current", new JSONArray().put(course))).toString();
        }
        if (path.endsWith("/grades/terms2")) {
            JSONObject grades = new JSONObject();
            if (changes) grades.put("cs", new JSONObject().put("course_grades",
                    new JSONArray().put(new JSONObject().put("value_symbol", "5")
                            .put("date_modified", today + " 10:00:00"))));
            return new JSONObject().put("current", grades).toString();
        }
        if (path.endsWith("/payments/user_payments")) {
            return new JSONArray().put(new JSONObject().put("id", "charge").put("description", "Rata za powtarzanie")
                    .put("total_amount", "1").put("saldo_amount", "-139").put("currency", "PLN")
                    .put("payment_deadline", today.plusDays(2).toString())).toString();
        }
        if (path.endsWith("/payments/user_remittances")) {
            return changes ? new JSONArray().put(new JSONObject().put("id", "payment")
                    .put("description", "Wpłata").put("amount", "140").put("remaining", "0")
                    .put("currency", "PLN")).toString() : "[]";
        }
        if (path.endsWith("/groups/participant")) {
            String id = archive && !switchedSemester ? "old" : "current";
            LocalDate start = archive && !switchedSemester ? today.minusDays(50) : currentStart;
            JSONObject groups = new JSONObject();
            if (archive) groups.put(id, new JSONArray().put(new JSONObject()
                    .put("course_unit_id", switchedSemester ? "new" : "old").put("group_number", "1")));
            return new JSONObject().put("terms", new JSONArray().put(term(id, start, today.plusDays(15))))
                    .put("groups", groups).toString();
        }
        if (path.endsWith("/classgroup_dates2")) {
            timetableRequests.add("group:" + url.queryParameter("unit_id"));
            return "[]";
        }
        if (path.endsWith("/tt/student")) {
            LocalDate from = LocalDate.parse(url.queryParameter("start"));
            LocalDate end = from.plusDays(Long.parseLong(url.queryParameter("days")));
            timetableRequests.add("week:" + from);
            JSONArray events = new JSONArray();
            if (archive && !switchedSemester && contains(from, end, oldDate)) {
                events.put(event("Zapisane zajęcia", oldDate, "09"));
            }
            if (!archive && contains(from, end, today.plusDays(1))) {
                events.put(event("Egzamin przeniesiony", today.plusDays(1), changes ? "11" : "09"));
                events.put(event(changes ? "Nowy egzamin" : "Egzamin usunięty", today.plusDays(1), "14"));
            }
            return events.toString();
        }
        return "{}";
    }

    private boolean contains(LocalDate start, LocalDate end, LocalDate date) {
        return !date.isBefore(start) && date.isBefore(end);
    }

    private JSONObject term(String id, LocalDate start, LocalDate end) throws JSONException {
        return new JSONObject().put("id", id).put("start_date", start.toString()).put("finish_date", end.toString());
    }

    private JSONObject event(String name, LocalDate date, String hour) throws JSONException {
        return new JSONObject().put("type", "exam").put("name", name)
                .put("start_time", date + " " + hour + ":00:00").put("end_time", date + " " + hour + ":45:00");
    }
}
