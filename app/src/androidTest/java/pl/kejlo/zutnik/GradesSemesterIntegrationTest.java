package pl.kejlo.zutnik;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.TextView;

import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONArray;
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

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class GradesSemesterIntegrationTest {
    private Context context;
    private final LocalDate today = LocalDate.now();
    private final List<String> queries = Collections.synchronizedList(new ArrayList<>());
    private Field clientField;
    private OkHttpClient originalClient;
    private volatile boolean failGrades;
    private boolean emptyCurrent;

    @Before
    public void setUp() throws Exception {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        ZutnikSession.getInstance(context).updateUsosUser("test-grades-" + System.nanoTime(),
                "Grades test", "mock-token", "mock-secret", null, null);
        SharedPreferences settings = context.getSharedPreferences(SettingsPrefs.PREFS_SETTINGS, Context.MODE_PRIVATE);
        settings.edit().putBoolean(SettingsPrefs.KEY_NOTIFICATIONS_MASTER_ENABLED, false)
                .putBoolean("grades_grouping_enabled", true).commit();
        clientField = ZutnikNetwork.class.getDeclaredField("sClient");
        clientField.setAccessible(true);
        originalClient = ZutnikNetwork.getClient();
        clientField.set(null, originalClient.newBuilder().addInterceptor(chain -> {
            String path = chain.request().url().encodedPath();
            String body = "{}";
            try {
                if (path.endsWith("/courses/user")) body = courses().toString();
                if (path.endsWith("/grades/terms2")) {
                    if (failGrades) throw new IOException("test connection unavailable");
                    queries.add(chain.request().url().queryParameter("term_ids"));
                    body = grades().toString();
                }
                if (path.endsWith("/progs/student")) body = "[]";
            } catch (org.json.JSONException error) {
                throw new IOException(error);
            }
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK")
                    .body(ResponseBody.create(MediaType.get("application/json"), body)).build();
        }).build());
    }

    @After
    public void tearDown() throws Exception {
        clientField.set(null, originalClient);
        ZutnikSession.clear(context);
    }

    @Test
    public void lateGradeStaysWithItsCourseEditionAndBothSemestersAreCached() throws Exception {
        GradesRepository repository = new GradesRepository();
        GradesRepository.SemesterGrades fresh = repository.refreshSemesterGrades(context);
        assertEquals(Collections.singletonList("current|previous"), queries);
        assertSemesters(fresh);

        failGrades = true;
        try {
            repository.refreshSemesterGrades(context);
            fail("Expected the refresh to fail");
        } catch (IOException expected) {
            assertSemesters(new GradesRepository().readSemesterGrades(context));
        }

        ZutnikSession.getInstance(context).updateUsosUser("other-grades-account", "Other",
                "other-token", "other-secret", null, null);
        assertNull(repository.readSemesterGrades(context));
    }

    @Test
    public void previousGradesAreAfterTheButtonAndStayAvailableFromCache() throws Exception {
        new GradesRepository().refreshSemesterGrades(context);
        failGrades = true;
        try (ActivityScenario<MainShellActivity> scenario = ActivityScenario.launch(
                MainShellActivity.createIntent(context, MainNavHelper.Screen.GRADES))) {
            awaitRowCount(scenario, 2);
            scenario.onActivity(activity -> {
                RecyclerView list = activity.findViewById(R.id.listGrades);
                assertNull(list.findViewHolderForAdapterPosition(0).itemView.findViewById(R.id.btnPreviousSemesterGrades));
                View button = list.findViewHolderForAdapterPosition(1).itemView.findViewById(R.id.btnPreviousSemesterGrades);
                assertEquals(activity.getString(R.string.grades_show_previous), ((TextView) button).getText().toString());
                assertEquals(String.format(java.util.Locale.getDefault(), "%.2f", 4.5),
                        ((TextView) activity.findViewById(R.id.tvAverageValue)).getText().toString());
                button.performClick();
            });
            awaitRowCount(scenario, 4);
            scenario.onActivity(activity -> {
                RecyclerView list = activity.findViewById(R.id.listGrades);
                View button = list.findViewHolderForAdapterPosition(1).itemView.findViewById(R.id.btnPreviousSemesterGrades);
                assertEquals(activity.getString(R.string.grades_hide_previous), ((TextView) button).getText().toString());
                button.performClick();
            });
            awaitRowCount(scenario, 2);
            assertEquals(1, queries.size());
        }
    }

    @Test
    public void ungradedCurrentCourseAndArchiveAreAvailableFromCacheInFlatMode() throws Exception {
        emptyCurrent = true;
        GradesRepository repository = new GradesRepository();
        assertTrue(repository.refreshSemesterGrades(context).current.isEmpty());
        assertEquals("Przedmiot powtarzany", repository.readSemesterGrades(context).currentCourses.get("repeat"));
        failGrades = true;
        context.getSharedPreferences(SettingsPrefs.PREFS_SETTINGS, Context.MODE_PRIVATE).edit()
                .putBoolean("grades_grouping_enabled", false).commit();
        try (ActivityScenario<MainShellActivity> scenario = ActivityScenario.launch(
                MainShellActivity.createIntent(context, MainNavHelper.Screen.GRADES))) {
            awaitRowCount(scenario, 2);
            scenario.onActivity(activity -> {
                RecyclerView list = activity.findViewById(R.id.listGrades);
                View row = list.findViewHolderForAdapterPosition(0).itemView;
                assertEquals("Przedmiot powtarzany", ((TextView) row.findViewById(R.id.colSubject)).getText().toString());
                android.widget.LinearLayout pills = row.findViewById(R.id.gradesContainer);
                assertEquals(activity.getString(R.string.common_dash), ((TextView) pills.getChildAt(0)).getText().toString());
                View footer = list.findViewHolderForAdapterPosition(1).itemView;
                assertEquals(View.GONE, footer.findViewById(R.id.gradesCurrentEmpty).getVisibility());
                footer.findViewById(R.id.btnPreviousSemesterGrades).performClick();
            });
            awaitRowCount(scenario, 4);
            assertEquals(1, queries.size());
        }
    }

    private void assertSemesters(GradesRepository.SemesterGrades grades) {
        assertNotNull(grades);
        assertEquals("current", grades.selection.current.id);
        assertEquals("previous", grades.selection.previous.id);
        assertEquals(1, grades.current.size());
        assertEquals(2, grades.previous.size());
        assertEquals("4.5", grades.current.get(0).grade);
        Grade lateGrade = grades.previous.stream().filter(grade -> "repeat".equals(grade.courseId))
                .findFirst().orElseThrow(AssertionError::new);
        assertEquals("2", lateGrade.grade);
        assertEquals(today.toString(), lateGrade.date);
        assertEquals(grades.current.get(0).courseId, lateGrade.courseId);
    }

    private void awaitRowCount(ActivityScenario<MainShellActivity> scenario, int count) throws Exception {
        long deadline = android.os.SystemClock.elapsedRealtime() + 8_000;
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            boolean[] ready = {false};
            scenario.onActivity(activity -> {
                RecyclerView list = activity.findViewById(R.id.listGrades);
                ready[0] = list != null && list.isShown() && list.getAdapter().getItemCount() == count
                        && list.findViewHolderForAdapterPosition(Math.min(1, count - 1)) != null;
            });
            if (ready[0]) return;
            Thread.sleep(25L);
        }
        fail("Expected " + count + " grade rows");
    }

    private JSONObject courses() throws org.json.JSONException {
        JSONArray terms = new JSONArray()
                .put(term("future", today.plusMonths(3), today.plusMonths(8)))
                .put(term("current", today.minusMonths(2), today.plusMonths(3).minusDays(1)))
                .put(term("previous", today.minusMonths(8), today.minusDays(1)))
                .put(term("older", today.minusMonths(14), today.minusMonths(8).minusDays(1)));
        JSONObject editions = new JSONObject()
                .put("current", new JSONArray().put(course("repeat", "Przedmiot powtarzany")))
                .put("previous", new JSONArray().put(course("repeat", "Przedmiot powtarzany"))
                        .put(course("finished", "Przedmiot zakończony")));
        return new JSONObject().put("terms", terms).put("course_editions", editions);
    }

    private JSONObject grades() throws org.json.JSONException {
        return new JSONObject()
                .put("current", emptyCurrent ? new JSONObject() : new JSONObject().put("repeat", grade("4.5")))
                .put("previous", new JSONObject().put("repeat", grade("2")).put("finished", grade("3")))
                .put("older", new JSONObject().put("expired", grade("5")));
    }

    private JSONObject term(String id, LocalDate start, LocalDate finish) throws org.json.JSONException {
        return new JSONObject().put("id", id).put("is_active", true)
                .put("start_date", start.toString()).put("finish_date", finish.toString());
    }

    private JSONObject course(String id, String label) throws org.json.JSONException {
        return new JSONObject().put("course_id", id).put("course_name", new JSONObject().put("pl", label));
    }

    private JSONObject grade(String value) throws org.json.JSONException {
        return new JSONObject().put("course_grades", new JSONArray().put(new JSONObject()
                .put("value_symbol", value).put("date_modified", today + " 12:00:00")));
    }
}
