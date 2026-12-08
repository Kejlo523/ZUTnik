package pl.kejlo.zutnik;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.action.ViewActions.closeSoftKeyboard;
import static androidx.test.espresso.action.ViewActions.replaceText;
import static androidx.test.espresso.matcher.ViewMatchers.withId;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.widget.EditText;
import android.widget.Spinner;

import androidx.appcompat.app.AlertDialog;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Field;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

@RunWith(AndroidJUnit4.class)
public class AlbumPlanSearchIntegrationTest {
    private static final String ALBUM = "0012345";
    private static final String SCHEDULE = "/schedule_student.php";
    private static final String PLAN_HOST = "plan.zut.edu.pl";

    private final List<Request> requests = Collections.synchronizedList(new ArrayList<>());
    private Context context;
    private Field clientField;
    private OkHttpClient originalClient;
    private String testUser;

    @Before
    public void setUp() throws Exception {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        testUser = "test-album-plan-" + System.nanoTime();
        setSession("test-token");
        context.getSharedPreferences(SettingsPrefs.PREFS_SETTINGS, Context.MODE_PRIVATE).edit()
                .putBoolean(SettingsPrefs.KEY_NOTIFICATIONS_MASTER_ENABLED, false).commit();
        clientField = ZutnikNetwork.class.getDeclaredField("sClient");
        clientField.setAccessible(true);
        originalClient = ZutnikNetwork.getClient();
        clientField.set(null, originalClient.newBuilder().addInterceptor(chain -> {
            Request request = chain.request();
            requests.add(request);
            HttpUrl url = request.url();
            String body;
            if (PLAN_HOST.equals(url.host()) && SCHEDULE.equals(url.encodedPath())) {
                String start = url.queryParameter("start");
                body = "[[],{\"id\":1,\"title\":\"Zajęcia testowe\",\"subject\":\"Zajęcia testowe\","
                        + "\"start\":\"" + start + "T10:00:00\",\"end\":\"" + start + "T11:00:00\","
                        + "\"nazwisko\":\"Przykładowy prowadzący\",\"room\":\"101\"}]";
            } else if (url.encodedPath().endsWith("/groups/participant")) {
                body = "{\"terms\":[],\"groups\":{}}";
            } else {
                body = "[]";
            }
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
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
    public void usesEnteredNumberOnPlanZutAndKeepsVerifiedWeekInTheSearchCache() {
        PlanRepository repository = new PlanRepository(context);
        LocalDate monday = LocalDate.of(2026, 12, 7);
        PlanRepository.SearchParams search = new PlanRepository.SearchParams();
        search.category = "album";
        search.query = " " + ALBUM + " ";
        PlanRepository.PlanResult result = repository.searchPlan("day", monday, search);
        assertNull(result.searchError);
        assertTrue(result.verifiedRange);
        assertEquals(1, result.dayColumns.get(0).events.size());
        assertEquals("Zajęcia testowe", result.dayColumns.get(0).events.get(0).title);
        assertEquals(1, requests.size());

        Request request = requests.get(0);
        assertEquals(PLAN_HOST, request.url().host());
        assertEquals(SCHEDULE, request.url().encodedPath());
        assertEquals("apiwi", request.url().queryParameter("kind"));
        assertEquals(ALBUM, request.url().queryParameter("album"));
        assertEquals(monday.toString(), request.url().queryParameter("start"));
        assertEquals(monday.plusDays(7).toString(), request.url().queryParameter("end"));
        assertNull(request.url().queryParameter("number"));
        assertNull(request.url().queryParameter("oauth_token"));
        assertNull(request.header("Authorization"));
        assertFalse(result.debug.requests.get(0).url.contains(ALBUM));

        // Recreate the search cache instance while retaining the same user's verified data.
        setSession("renewed-token");
        search.category = "number";
        result = repository.searchPlan("week", monday, search, true);
        assertTrue(result.verifiedRange);
        assertTrue(result.hasAnyEventsInRange);
        assertEquals(1, requests.size());

        search.query = "123&album=other";
        assertNotNull(repository.searchPlan("day", monday, search).searchError);
        assertEquals(1, requests.size());
    }

    @Test
    public void defaultAlbumCategoryLooksUpTheTypedNumber() throws Exception {
        try (ActivityScenario<MainShellActivity> ignored = ActivityScenario.launch(
                MainShellActivity.createIntent(context, MainNavHelper.Screen.PLAN))) {
            onView(withId(R.id.btnSearch)).perform(click());
            onView(withId(R.id.editCategory)).check(matches(withText(R.string.plan_search_cat_album)));
            onView(withId(R.id.editQuery)).perform(replaceText(ALBUM), closeSoftKeyboard());
            onView(withText(R.string.plan_search_button)).perform(click());

            long deadline = android.os.SystemClock.elapsedRealtime() + 8_000L;
            while (android.os.SystemClock.elapsedRealtime() < deadline) {
                synchronized (requests) {
                    if (requests.stream().anyMatch(request -> PLAN_HOST.equals(request.url().host())
                            && ALBUM.equals(request.url().queryParameter("album")))) return;
                }
                Thread.sleep(25L);
            }
            throw new AssertionError("The plan dialog did not request the entered album from Plan ZUT");
        }
    }

    @Test
    public void savesTypedAlbumDirectlyFromThePlanDialog() {
        List<PlanRepository.SavedSearch> original = PlanRepository.loadSavedSearches(context);
        try (ActivityScenario<MainShellActivity> ignored = ActivityScenario.launch(
                MainShellActivity.createIntent(context, MainNavHelper.Screen.PLAN))) {
            onView(withId(R.id.btnSearch)).perform(click());
            onView(withId(R.id.editQuery)).perform(replaceText(ALBUM), closeSoftKeyboard());
            onView(withId(R.id.btnSaveQuery)).perform(click());

            List<PlanRepository.SavedSearch> saved = PlanRepository.loadSavedSearches(context);
            assertEquals(original.size() + 1, saved.size());
            PlanRepository.SavedSearch last = saved.get(saved.size() - 1);
            assertEquals("album", last.catKey);
            assertEquals(ALBUM, last.query);
            assertEquals(ALBUM, last.label);
        } finally {
            PlanRepository.saveSavedSearches(context, original);
        }
    }

    @Test
    public void savesAndEditsAnAlbumTileWithoutSavedSearches() throws Exception {
        List<PlanRepository.SavedSearch> original = PlanRepository.loadSavedSearches(context);
        PlanRepository.saveSavedSearches(context, Collections.emptyList());
        AtomicReference<Tile> result = new AtomicReference<>();
        AtomicReference<AlertDialog> editor = new AtomicReference<>();
        try (ActivityScenario<MainShellActivity> scenario = ActivityScenario.launch(
                MainShellActivity.createIntent(context, MainNavHelper.Screen.HOME))) {
            scenario.onActivity(activity -> {
                AddEditTileDialog dialog = AddEditTileDialog.newInstance(null);
                dialog.setListener(result::set);
                dialog.showNow(activity.getSupportFragmentManager(), "new-album-tile");
                AlertDialog window = (AlertDialog) dialog.requireDialog();
                editor.set(window);
                Spinner actions = window.findViewById(R.id.spinnerAction);
                String albumAction = window.getContext().getString(R.string.tile_action_plan_album);
                int position = 0;
                while (position < actions.getCount() && !albumAction.equals(String.valueOf(actions.getItemAtPosition(position)))) {
                    position++;
                }
                assertTrue("Student ID action is missing from the tile editor", position < actions.getCount());
                actions.setSelection(position);
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity -> {
                AlertDialog window = editor.get();
                EditText album = window.findViewById(R.id.etAlbumNumber);
                assertTrue(album.isShown());
                assertFalse(window.findViewById(R.id.spinnerSavedParams).isShown());
                window.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                assertNull(result.get());
                assertTrue(window.isShowing());
                album.setText(ALBUM);
                window.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            });

            Tile saved = result.get();
            assertNotNull(saved);
            assertEquals(editor.get().getContext().getString(R.string.tile_action_plan_album), saved.title);
            assertEquals(Tile.ACTION_PLAN_SEARCH, saved.actionType);
            org.json.JSONObject search = new org.json.JSONObject(saved.actionData);
            assertEquals("album", search.getString("ck"));
            assertEquals(ALBUM, search.getString("q"));

            scenario.onActivity(activity -> {
                AddEditTileDialog dialog = AddEditTileDialog.newInstance(saved);
                dialog.showNow(activity.getSupportFragmentManager(), "edit-album-tile");
                EditText album = dialog.requireDialog().findViewById(R.id.etAlbumNumber);
                assertEquals(ALBUM, album.getText().toString());
            });
        } finally {
            PlanRepository.saveSavedSearches(context, original);
        }
    }

    private void setSession(String token) {
        ZutnikSession.getInstance(context).updateUsosUser(testUser, "Plan search test", token,
                "test-secret", null, "98765");
    }
}
