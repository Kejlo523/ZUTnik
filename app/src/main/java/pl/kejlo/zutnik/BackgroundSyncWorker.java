package pl.kejlo.zutnik;

import android.Manifest;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import org.json.JSONArray;
import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class BackgroundSyncWorker extends Worker {

    private static final String TAG = "ZUTnik-BgSync";
    private static final java.util.concurrent.locks.ReentrantLock SYNC_LOCK =
            new java.util.concurrent.locks.ReentrantLock();

    private static final String PREFS_BG = "zutnik_background_sync_cache";
    private static final String PREFS_PLAN = "zutnik_plan";
    private static final String KEY_PLAN_BASELINE_READY = "plan_baseline_ready_v3";
    private static final String KEY_PLAN_BASELINE_JSON = "plan_baseline_json_v3";
    private static final String KEY_FINANCE_BASELINE_READY = "finance_baseline_ready_v1";
    private static final String KEY_FINANCE_BASELINE_JSON = "finance_baseline_json_v1";
    private static final String KEY_FINANCE_DUE_SENT_JSON = "finance_due_sent_json_v1";
    private static final String KEY_FILTER_CACHE_FORCE_REFRESH = "plan_filters_force_refresh_v1";
    private static final String FILTER_CACHE_JSON_PREFIX = "plan_filters_cache_json_";
    private static final String FILTER_CACHE_TS_PREFIX = "plan_filters_cache_ts_";
    private static final String KEY_LAST_GRADES_ALERT_HASH = "grades_last_alert_hash_v1";
    private static final String KEY_LAST_GRADES_ALERT_TS = "grades_last_alert_ts_v1";
    private static final String KEY_LAST_PLAN_ALERT_HASH = "plan_last_alert_hash_v1";
    private static final String KEY_LAST_PLAN_ALERT_TS = "plan_last_alert_ts_v1";
    private static final String KEY_EXPIRED_TOKEN = "notification_expired_token";

    private static final int NOTIF_ID_PLAN = 9102;
    private static final int NOTIF_ID_FINANCE_DUE = 9103;
    private static final int NOTIF_ID_FINANCE_BOOKED = 9104;
    static final int NOTIF_ID_SESSION_EXPIRED = 9105;
    private static final String NOTIFICATION_GROUP_GRADES = "zutnik.notifications.grades";
    private static final String NOTIFICATION_GROUP_PLAN = "zutnik.notifications.plan";
    private static final String NOTIFICATION_GROUP_FINANCE = "zutnik.notifications.finance";
    private static final int PLAN_REFRESH_THRESHOLD = 35; // 36+ changes trigger the bulk refresh alert.
    private static final long ALERT_DEDUP_WINDOW_MS = 24L * 60L * 60L * 1000L;

    private static final String DATE_SHORT_PATTERN = "dd.MM";

    private static DateTimeFormatter dateShortFormatter() {
        return DateTimeFormatter.ofPattern(DATE_SHORT_PATTERN, Locale.getDefault());
    }

    public BackgroundSyncWorker(@NonNull Context context, @NonNull WorkerParameters workerParams) {
        super(context, workerParams);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context context = getApplicationContext();
        ZutnikSession.initializeFromPreferences(context);

        if (!SYNC_LOCK.tryLock()) return Result.retry();
        try {
            if (!canRunChecks(context)) return Result.success();
            String scope = NotificationSyncManager.buildCurrentSyncScope(context);
            String token = ZutnikSession.getInstance().getUsosAccessToken();
            List<NetworkRefreshPolicy.Module> modules = new ArrayList<>();
            if (NotificationSyncManager.isGradesEnabled(context)) modules.add(NetworkRefreshPolicy.Module.GRADES);
            if (NotificationSyncManager.isPlanEnabled(context) && NotificationSyncManager.isAnyPlanCategoryEnabled(context)) {
                modules.add(NetworkRefreshPolicy.Module.PLAN);
            }
            if (NotificationSyncManager.isFinanceEnabled(context) && NotificationSyncManager.isAnyFinanceCategoryEnabled(context)) {
                modules.add(NetworkRefreshPolicy.Module.FINANCE);
            }

            boolean retry = false;
            for (NetworkRefreshPolicy.Module module : modules) {
                if (isStopped() || !isSameSession(context, scope, token)) break;
                NetworkRefreshPolicy.Decision decision = module == NetworkRefreshPolicy.Module.FINANCE
                        ? NetworkRefreshPolicy.evaluate(context, module, NetworkRefreshPolicy.Mode.BACKGROUND,
                                scope, 0L, resolveFinanceBackgroundIntervalMs(context))
                        : NetworkRefreshPolicy.evaluate(context, module, NetworkRefreshPolicy.Mode.BACKGROUND, scope, 0L);
                if (!decision.allowNetwork) continue;
                try {
                    switch (module) {
                        case GRADES:
                            checkGrades(context, scope, token);
                            break;
                        case PLAN:
                            if (!checkPlanChanges(context, scope, token)) continue;
                            break;
                        case FINANCE:
                            checkFinanceChanges(context, scope, token);
                            break;
                        default:
                            throw new IllegalStateException("Unsupported notification module");
                    }
                    if (isSameSession(context, scope, token)) NetworkRefreshPolicy.recordSuccess(context, module, scope);
                } catch (Exception failure) {
                    boolean auth = UsosTimetableStore.isAuthenticationFailure(failure)
                            || failure instanceof UsosApi.HttpException && ((UsosApi.HttpException) failure).statusCode == 401;
                    if (auth && token != null && isSameSession(context, scope, token)) {
                        notifySessionExpired(context, scope, token);
                        return Result.success();
                    }
                    if (failure instanceof UsosApi.HttpException && ((UsosApi.HttpException) failure).statusCode == 429) {
                        NetworkRefreshPolicy.recordAttempt(context, module, NetworkRefreshPolicy.Mode.BACKGROUND, scope);
                    } else {
                        retry = true;
                    }
                    Log.w(TAG, "Could not check " + module + " (" + failure.getClass().getSimpleName() + ")");
                }
            }
            return retry ? Result.retry() : Result.success();
        } finally {
            SYNC_LOCK.unlock();
        }
    }

    private boolean isSameSession(Context context, String scope, String token) {
        return scope.equals(NotificationSyncManager.buildCurrentSyncScope(context))
                && java.util.Objects.equals(token, ZutnikSession.getInstance().getUsosAccessToken());
    }

    private boolean canRunChecks(Context context) {
        ZutnikSession session = ZutnikSession.getInstance();
        boolean hasSession = session.isLoggedIn() && !session.isDemoLogin();
        if (!hasSession) {
            NotificationSyncManager.cancelWorker(context);
            return false;
        }
        if (!NotificationSyncManager.hasNotificationPermission(context)) {
            return false;
        }
        return NotificationSyncManager.isAnyFeatureEnabled(context);
    }

    private long resolveFinanceBackgroundIntervalMs(Context context) {
        try {
            return new FinanceRepository(context).hasCachedOutstandingDueSoon(FinanceNotificationPlanner.DUE_REMINDER_DAYS)
                    ? CachePolicy.BACKGROUND_SYNC_INTERVAL_MS
                    : CachePolicy.FINANCE_TTL_MS;
        } catch (Exception ignored) {
            return CachePolicy.FINANCE_TTL_MS;
        }
    }

    private void checkGrades(Context context, String scope, String token) throws IOException, org.json.JSONException {
        GradesRepository repo = new GradesRepository();
        List<Grade> grades;
        if (ZutnikSession.getInstance().isUsosLogin()) {
            GradesRepository.SemesterGrades snapshot = repo.refreshSemesterGrades(context);
            grades = new ArrayList<>(snapshot.current);
            grades.addAll(snapshot.previous);
        } else {
            grades = repo.loadCurrentGradesFromNetwork();
        }
        if (!isSameSession(context, scope, token)) return;
        SharedPreferences prefs = context.getSharedPreferences(PREFS_BG, Context.MODE_PRIVATE);
        String gradesAlertHashKey = NotificationSyncManager.scopedPrefKey(KEY_LAST_GRADES_ALERT_HASH, scope);
        String gradesAlertTsKey = NotificationSyncManager.scopedPrefKey(KEY_LAST_GRADES_ALERT_TS, scope);

        GradesNotificationStateStore.processBackgroundSnapshot(context, scope, grades, (current, addedKeys) -> {
            if (addedKeys.isEmpty()) {
                return;
            }
            List<String> lines = new ArrayList<>();
            for (String key : addedKeys) {
                String label = current.get(key);
                if (label != null && !label.isEmpty()) {
                    lines.add(label);
                }
            }
            Collections.sort(lines);

            String signature = buildAlertSignatureFromList(addedKeys);
            if (shouldNotifyForSignature(prefs, gradesAlertHashKey, gradesAlertTsKey, signature)) {
                notifyGrades(context, addedKeys.size(), lines);
                rememberAlertSignature(prefs, gradesAlertHashKey, gradesAlertTsKey, signature);
            }
        });
    }

    static boolean hasExpiredToken(Context context) {
        String scope = NotificationSyncManager.buildCurrentSyncScope(context);
        String token = ZutnikSession.getInstance().getUsosAccessToken();
        return token != null && context.getSharedPreferences(PREFS_BG, Context.MODE_PRIVATE)
                .getBoolean(expiredTokenKey(scope, token), false);
    }

    private static String expiredTokenKey(String scope, String token) {
        return NotificationSyncManager.scopedPrefKey(KEY_EXPIRED_TOKEN, scope + "|" + token);
    }

    @android.annotation.SuppressLint("MissingPermission")
    private void notifySessionExpired(Context context, String scope, String token) {
        if (!NotificationSyncManager.hasNotificationPermission(context)) return;
        SharedPreferences prefs = context.getSharedPreferences(PREFS_BG, Context.MODE_PRIVATE);
        String key = expiredTokenKey(scope, token);
        if (prefs.getBoolean(key, false)) return;
        NotificationSyncManager.ensureChannels(context);
        Intent login = new Intent(context, LoginActivity.class)
                .putExtra(LoginActivity.EXTRA_SESSION_EXPIRED, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent action = PendingIntent.getActivity(context, NOTIF_ID_SESSION_EXPIRED, login,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        prefs.edit().putBoolean(key, true).apply();
        NotificationManagerCompat.from(context).notify(NOTIF_ID_SESSION_EXPIRED,
                new NotificationCompat.Builder(context, NotificationSyncManager.CHANNEL_AUTH)
                        .setSmallIcon(R.drawable.ic_info)
                        .setContentTitle(context.getString(R.string.session_expired_notification_title))
                        .setContentText(context.getString(R.string.session_expired_notification_text))
                        .setContentIntent(action)
                        .setAutoCancel(true)
                        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                        .build());
    }

    private void notifyGrades(Context context, int count, List<String> lines) {
        String summary = context.getString(R.string.notif_grades_summary, count);
        String title = count == 1 && lines != null && !lines.isEmpty()
                ? context.getString(R.string.notif_grades_single_title)
                : context.getString(R.string.notif_grades_title);
        String content = lines != null && !lines.isEmpty() ? lines.get(0) : summary;
        ChangeCenterStore.append(
                context,
                ChangeCenterStore.CATEGORY_GRADES,
                "new",
                title,
                summary,
                lines);

        if (!NotificationSyncManager.hasNotificationPermission(context)) {
            return;
        }

        NotificationSyncManager.ensureChannels(context);

        NotificationCompat.InboxStyle style = new NotificationCompat.InboxStyle()
                .setBigContentTitle(title)
                .setSummaryText(summary);
        if (lines != null) {
            int limit = Math.min(6, lines.size());
            for (int i = 0; i < limit; i++) {
                style.addLine(lines.get(i));
            }
            if (lines.size() > limit) {
                style.addLine(context.getString(R.string.notif_more_items, lines.size() - limit));
            }
        }

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, NotificationSyncManager.CHANNEL_GRADES)
                .setSmallIcon(R.drawable.ic_school)
                .setContentTitle(title)
                .setContentText(content)
                .setStyle(style)
                .setAutoCancel(true)
                .setContentIntent(buildGradesPendingIntent(context))
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setGroup(NOTIFICATION_GROUP_GRADES)
                .setNumber(count)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        NotificationManagerCompat.from(context).notify(GradesNotificationStateStore.NOTIFICATION_ID, builder.build());
    }

    private void checkFinanceChanges(Context context, String scope, String token) throws Exception {
        boolean dueEnabled = NotificationSyncManager.isFinanceDueEnabled(context);
        boolean bookedEnabled = NotificationSyncManager.isFinanceBookedEnabled(context);
        if (!dueEnabled && !bookedEnabled) {
            return;
        }

        FinanceRepository repository = new FinanceRepository(context);
        FinanceRepository.FinanceSnapshot snapshot = repository.loadPaymentsForActiveStudyFromNetwork();
        if (!isSameSession(context, scope, token)) return;
        List<FinanceRecord> currentRecords = snapshot != null && snapshot.records != null
                ? snapshot.records
                : Collections.emptyList();

        SharedPreferences prefs = context.getSharedPreferences(PREFS_BG, Context.MODE_PRIVATE);
        String financeBaselineReadyKey = NotificationSyncManager.scopedPrefKey(KEY_FINANCE_BASELINE_READY, scope);
        String financeBaselineJsonKey = NotificationSyncManager.scopedPrefKey(KEY_FINANCE_BASELINE_JSON, scope);
        boolean baselineReady = prefs.getBoolean(financeBaselineReadyKey, false);
        List<FinanceRecord> previousRecords = readFinanceBaselineSnapshot(prefs, financeBaselineJsonKey);

        if (dueEnabled) {
            notifyFinanceDueReminders(context, prefs, scope, currentRecords);
        }

        if (!baselineReady) {
            saveFinanceBaselineSnapshot(prefs, financeBaselineJsonKey, currentRecords);
            prefs.edit().putBoolean(financeBaselineReadyKey, true).apply();
            return;
        }

        if (bookedEnabled) {
            List<FinanceRecord> newlyBooked = FinanceNotificationPlanner.findNewlyBooked(previousRecords, currentRecords);
            if (!newlyBooked.isEmpty()) {
                notifyFinanceBooked(context, newlyBooked);
            }
        }

        saveFinanceBaselineSnapshot(prefs, financeBaselineJsonKey, currentRecords);
    }

    private void notifyFinanceDueReminders(
            Context context,
            SharedPreferences prefs,
            String scope,
            List<FinanceRecord> currentRecords) {
        List<FinanceRecord> candidates = FinanceNotificationPlanner.findDueReminders(currentRecords, LocalDate.now());
        String dueSentKey = NotificationSyncManager.scopedPrefKey(KEY_FINANCE_DUE_SENT_JSON, scope);
        Set<String> sentKeys = pruneFinanceDueReminderKeys(
                readStringSetJson(SecureLocalData.readString(
                        context, prefs, dueSentKey, "[]")),
                LocalDate.now());

        List<FinanceRecord> freshReminders = new ArrayList<>();
        for (FinanceRecord record : candidates) {
            String reminderKey = buildFinanceDueReminderKey(record);
            if (reminderKey.isEmpty() || !sentKeys.add(reminderKey)) {
                continue;
            }
            freshReminders.add(record);
        }

        saveStringSetJson(prefs, dueSentKey, sentKeys);
        if (!freshReminders.isEmpty()) {
            notifyFinanceDue(context, freshReminders);
        }
    }

    private void notifyFinanceDue(Context context, List<FinanceRecord> records) {
        List<String> lines = new ArrayList<>();
        for (FinanceRecord record : records) {
            lines.add(buildFinanceDueLine(context, record));
        }

        String title = context.getString(R.string.notif_finance_due_title);
        String summary = context.getString(R.string.notif_finance_due_summary, records.size());
        ChangeCenterStore.append(
                context,
                ChangeCenterStore.CATEGORY_FINANCE,
                "due",
                title,
                summary,
                lines);

        if (!NotificationSyncManager.hasNotificationPermission(context)) {
            return;
        }

        NotificationSyncManager.ensureChannels(context);
        NotificationCompat.InboxStyle style = buildInboxStyle(title, summary, lines, 6);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, NotificationSyncManager.CHANNEL_FINANCE)
                .setSmallIcon(R.drawable.ic_info)
                .setContentTitle(title)
                .setContentText(!lines.isEmpty() ? lines.get(0) : summary)
                .setStyle(style)
                .setAutoCancel(true)
                .setContentIntent(buildFinancePendingIntent(context))
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setGroup(NOTIFICATION_GROUP_FINANCE)
                .setNumber(records.size())
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        NotificationManagerCompat.from(context).notify(NOTIF_ID_FINANCE_DUE, builder.build());
    }

    private void notifyFinanceBooked(Context context, List<FinanceRecord> records) {
        List<String> lines = new ArrayList<>();
        for (FinanceRecord record : records) {
            lines.add(buildFinanceBookedLine(context, record));
        }

        String title = context.getString(R.string.notif_finance_booked_title);
        String summary = context.getString(R.string.notif_finance_booked_summary, records.size());
        ChangeCenterStore.append(
                context,
                ChangeCenterStore.CATEGORY_FINANCE,
                "booked",
                title,
                summary,
                lines);

        if (!NotificationSyncManager.hasNotificationPermission(context)) {
            return;
        }

        NotificationSyncManager.ensureChannels(context);
        NotificationCompat.InboxStyle style = buildInboxStyle(title, summary, lines, 6);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, NotificationSyncManager.CHANNEL_FINANCE)
                .setSmallIcon(R.drawable.ic_check)
                .setContentTitle(title)
                .setContentText(!lines.isEmpty() ? lines.get(0) : summary)
                .setStyle(style)
                .setAutoCancel(true)
                .setContentIntent(buildFinancePendingIntent(context))
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setGroup(NOTIFICATION_GROUP_FINANCE)
                .setNumber(records.size())
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        NotificationManagerCompat.from(context).notify(NOTIF_ID_FINANCE_BOOKED, builder.build());
    }

    private boolean checkPlanChanges(Context context, String scope, String token) throws IOException, org.json.JSONException {
        boolean movedEnabled = NotificationSyncManager.isPlanMovedEnabled(context);
        boolean cancelledEnabled = NotificationSyncManager.isPlanCancelledEnabled(context);
        boolean addedEnabled = NotificationSyncManager.isPlanAddedEnabled(context);
        boolean removedEnabled = NotificationSyncManager.isPlanRemovedEnabled(context);
        if (!movedEnabled && !cancelledEnabled && !addedEnabled && !removedEnabled) {
            return true;
        }

        PlanNotificationDiffEngine.Snapshot current = collectPlanNotificationSnapshot(context);
        if (current == null || !isSameSession(context, scope, token)) return false;

        SharedPreferences prefs = context.getSharedPreferences(PREFS_BG, Context.MODE_PRIVATE);
        scope = NotificationSyncManager.planScope(scope);
        String planBaselineReadyKey = NotificationSyncManager.scopedPrefKey(KEY_PLAN_BASELINE_READY, scope);
        String planBaselineJsonKey = NotificationSyncManager.scopedPrefKey(KEY_PLAN_BASELINE_JSON, scope);
        String planAlertHashKey = NotificationSyncManager.scopedPrefKey(KEY_LAST_PLAN_ALERT_HASH, scope);
        String planAlertTsKey = NotificationSyncManager.scopedPrefKey(KEY_LAST_PLAN_ALERT_TS, scope);
        boolean baselineReady = prefs.getBoolean(planBaselineReadyKey, false);
        PlanNotificationDiffEngine.Snapshot previous = readPlanBaselineSnapshot(prefs, planBaselineJsonKey);

        if (!baselineReady) {
            savePlanBaselineSnapshot(prefs, planBaselineJsonKey, current);
            prefs.edit().putBoolean(planBaselineReadyKey, true).apply();
            return true;
        }

        PlanNotificationDiffEngine.Diff diff = PlanNotificationDiffEngine.diff(previous, current);
        int totalChanges = (movedEnabled ? diff.moved.size() + diff.updated.size() : 0)
                + (cancelledEnabled ? diff.cancelled.size() : 0)
                + (removedEnabled ? diff.removed.size() : 0)
                + (addedEnabled ? diff.added.size() : 0);

        if (totalChanges > PLAN_REFRESH_THRESHOLD) {
            markFilterCacheRefreshNeeded(context);
            savePlanBaselineSnapshot(prefs, planBaselineJsonKey, current);
            String signature = "refresh_" + totalChanges + "_" + buildPlanSnapshotSignature(current);
            if (shouldNotifyForSignature(prefs, planAlertHashKey, planAlertTsKey, signature)) {
                notifyPlanRefreshed(
                        context,
                        new PlanChangeHistoryStore.ChangeRecord(
                                PlanChangeHistoryStore.TYPE_REFRESHED,
                                context.getString(R.string.notif_plan_title),
                                context.getString(R.string.notif_plan_refreshed_text),
                                System.currentTimeMillis(),
                                "",
                                0,
                                0,
                                "",
                                "",
                                "",
                                "",
                                "",
                                0,
                                0,
                                "",
                                "",
                                "",
                                ""));
                rememberAlertSignature(prefs, planAlertHashKey, planAlertTsKey, signature);
            }
            return true;
        }

        List<String> lines = new ArrayList<>();
        List<PlanChangeHistoryStore.ChangeRecord> historyEntries = new ArrayList<>();
        long notifiedAt = System.currentTimeMillis();
        if (movedEnabled) {
            for (PlanNotificationDiffEngine.Move move : diff.moved) {
                lines.add(context.getString(
                        R.string.notif_plan_line_moved,
                        move.from.title,
                        formatDate(move.from.date),
                        formatTimeRange(move.from.startMin, move.from.endMin),
                        formatDate(move.to.date),
                        formatTimeRange(move.to.startMin, move.to.endMin)));
                historyEntries.add(buildHistoryRecord(PlanChangeHistoryStore.TYPE_MOVED, move.from, move.to, "", notifiedAt));
            }
        }
        if (movedEnabled) {
            for (PlanNotificationDiffEngine.Update update : diff.updated) {
                String summary = buildUpdateSummary(context, update.from, update.to);
                lines.add(context.getString(
                        R.string.notif_plan_line_updated,
                        update.to.title,
                        formatDate(update.to.date),
                        formatTimeRange(update.to.startMin, update.to.endMin),
                        summary));
                historyEntries.add(buildHistoryRecord(
                        PlanChangeHistoryStore.TYPE_UPDATED,
                        update.from,
                        update.to,
                        summary,
                        notifiedAt));
            }
        }
        if (cancelledEnabled) {
            for (PlanNotificationDiffEngine.Event event : diff.cancelled) {
                lines.add(context.getString(
                        R.string.notif_plan_line_cancelled,
                        event.title,
                        formatDate(event.date),
                        formatTimeRange(event.startMin, event.endMin)));
                historyEntries.add(buildHistoryRecord(PlanChangeHistoryStore.TYPE_CANCELLED, null, event, "", notifiedAt));
            }
        }
        if (removedEnabled) {
            for (PlanNotificationDiffEngine.Event event : diff.removed) {
                lines.add(context.getString(
                        R.string.notif_plan_line_removed,
                        event.title,
                        formatDate(event.date),
                        formatTimeRange(event.startMin, event.endMin)));
                historyEntries.add(buildHistoryRecord(PlanChangeHistoryStore.TYPE_REMOVED, event, null, "", notifiedAt));
            }
        }
        if (addedEnabled) {
            for (PlanNotificationDiffEngine.Event event : diff.added) {
                lines.add(context.getString(
                        R.string.notif_plan_line_added,
                        event.title,
                        formatDate(event.date),
                        formatTimeRange(event.startMin, event.endMin)));
                historyEntries.add(buildHistoryRecord(PlanChangeHistoryStore.TYPE_ADDED, null, event, "", notifiedAt));
            }
        }

        savePlanBaselineSnapshot(prefs, planBaselineJsonKey, current);
        if (!lines.isEmpty()) {
            String signature = buildAlertSignatureFromList(lines);
            if (shouldNotifyForSignature(prefs, planAlertHashKey, planAlertTsKey, signature)) {
                notifyPlanChanges(context, lines, historyEntries);
                rememberAlertSignature(prefs, planAlertHashKey, planAlertTsKey, signature);
            }
        }
        return true;
    }

    private void notifyPlanChanges(
            Context context,
            List<String> lines,
            List<PlanChangeHistoryStore.ChangeRecord> historyEntries) {
        String title = context.getString(R.string.notif_plan_title);
        String summary = context.getString(R.string.notif_plan_summary, lines.size());
        ChangeCenterStore.append(
                context,
                ChangeCenterStore.CATEGORY_PLAN,
                "changed",
                title,
                summary,
                lines);
        PlanChangeHistoryStore.append(context, historyEntries);

        if (!NotificationSyncManager.hasNotificationPermission(context)) {
            return;
        }

        NotificationSyncManager.ensureChannels(context);
        NotificationCompat.InboxStyle style = buildInboxStyle(title, summary, lines, 7);
        PendingIntent pi = buildPlanPendingIntent(context);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, NotificationSyncManager.CHANNEL_PLAN)
                .setSmallIcon(R.drawable.ic_calendar)
                .setContentTitle(title)
                .setContentText(!lines.isEmpty() ? lines.get(0) : summary)
                .setStyle(style)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .setCategory(NotificationCompat.CATEGORY_EVENT)
                .setGroup(NOTIFICATION_GROUP_PLAN)
                .setNumber(lines.size())
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        NotificationManagerCompat.from(context).notify(NOTIF_ID_PLAN, builder.build());
    }

    private void notifyPlanRefreshed(Context context, PlanChangeHistoryStore.ChangeRecord historyEntry) {
        String title = context.getString(R.string.notif_plan_refreshed_title);
        String message = context.getString(R.string.notif_plan_refreshed_text);
        ChangeCenterStore.append(
                context,
                ChangeCenterStore.CATEGORY_PLAN,
                PlanChangeHistoryStore.TYPE_REFRESHED,
                title,
                message,
                Collections.emptyList());
        List<PlanChangeHistoryStore.ChangeRecord> entries = new ArrayList<>();
        entries.add(historyEntry);
        PlanChangeHistoryStore.append(context, entries);

        if (!NotificationSyncManager.hasNotificationPermission(context)) {
            return;
        }

        NotificationSyncManager.ensureChannels(context);

        PendingIntent pi = buildPlanPendingIntent(context);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, NotificationSyncManager.CHANNEL_PLAN)
                .setSmallIcon(R.drawable.ic_calendar)
                .setContentTitle(title)
                .setContentText(message)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(message))
                .setAutoCancel(true)
                .setContentIntent(pi)
                .setCategory(NotificationCompat.CATEGORY_EVENT)
                .setGroup(NOTIFICATION_GROUP_PLAN)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        NotificationManagerCompat.from(context).notify(NOTIF_ID_PLAN, builder.build());
    }

    private PendingIntent buildPlanPendingIntent(Context context) {
        Intent openIntent = MainShellActivity.createIntent(context, MainNavHelper.Screen.PLAN);
        openIntent.putExtra("viewMode", "week");
        openIntent.putExtra("currentDate", LocalDate.now().toString());
        openIntent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);

        return PendingIntent.getActivity(
                context,
                91020,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private PendingIntent buildGradesPendingIntent(Context context) {
        Intent openIntent = MainShellActivity.createIntent(context, MainNavHelper.Screen.GRADES);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(
                context,
                91010,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private PendingIntent buildFinancePendingIntent(Context context) {
        Intent openIntent = new Intent(context, FinanceActivity.class);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(
                context,
                91030,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private PlanNotificationDiffEngine.Snapshot collectPlanNotificationSnapshot(Context context)
            throws IOException, org.json.JSONException {
        PlanRepository repo = new PlanRepository(context);
        LocalDate start = LocalDate.now();
        LocalDate end = start.plusDays(13);
        Map<LocalDate, List<PlanRepository.PlanEventRaw>> rawRange = repo.loadRawPlanRange(start, end, "notifications");
        if (!repo.hasVerifiedRange(start, end)) {
            return null;
        }
        if (ZutnikSession.getInstance(context).isUsosLogin()) {
            Set<String> knownGroups = new HashSet<>();
            for (org.json.JSONObject group : UsosTimetableStore.get(context).getCachedGroups(start, end)) {
                knownGroups.add(group.optString("course_unit_id") + ":" + group.optString("group_number"));
            }
            // Catalog hydration supplies lecturers; it must not look like a real teacher change.
            for (List<PlanRepository.PlanEventRaw> events : rawRange.values()) {
                for (PlanRepository.PlanEventRaw event : events) {
                    if (("classgroup".equals(event.sourceType) || "classgroup2".equals(event.sourceType))
                            && !knownGroups.contains(event.sourceUnitId + ":" + event.sourceGroupNumber)) {
                        return null;
                    }
                }
            }
        }
        return PlanNotificationDiffEngine.buildSnapshot(start, end, rawRange);
    }

    private PlanNotificationDiffEngine.Snapshot readPlanBaselineSnapshot(SharedPreferences prefs, String storageKey) {
        return PlanNotificationDiffEngine.Snapshot.fromJsonString(SecureLocalData.readString(
                getApplicationContext(), prefs, storageKey, ""));
    }

    private void savePlanBaselineSnapshot(
            SharedPreferences prefs,
            String storageKey,
            PlanNotificationDiffEngine.Snapshot snapshot) {
        SecureLocalData.putString(
                getApplicationContext(),
                prefs,
                storageKey,
                snapshot != null ? snapshot.toJsonString() : "");
    }

    private List<FinanceRecord> readFinanceBaselineSnapshot(SharedPreferences prefs, String storageKey) {
        List<FinanceRecord> records = new ArrayList<>();
        String raw = SecureLocalData.readString(
                getApplicationContext(), prefs, storageKey, "[]");
        if (raw == null || raw.isEmpty()) {
            return records;
        }
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject item = arr.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                records.add(FinanceRecord.fromJson(item));
            }
        } catch (Exception ignored) {
        }
        return records;
    }

    private void saveFinanceBaselineSnapshot(
            SharedPreferences prefs,
            String storageKey,
            List<FinanceRecord> records) {
        JSONArray arr = new JSONArray();
        if (records != null) {
            for (FinanceRecord record : records) {
                if (record == null) {
                    continue;
                }
                try {
                    arr.put(record.toJson());
                } catch (Exception ignored) {
                }
            }
        }
        SecureLocalData.putString(
                getApplicationContext(), prefs, storageKey, arr.toString());
    }

    private NotificationCompat.InboxStyle buildInboxStyle(
            String title,
            String summary,
            List<String> lines,
            int maxLines) {
        NotificationCompat.InboxStyle style = new NotificationCompat.InboxStyle()
                .setBigContentTitle(title)
                .setSummaryText(summary);
        if (lines == null || lines.isEmpty()) {
            style.addLine(summary);
            return style;
        }

        int limit = Math.min(maxLines, lines.size());
        for (int i = 0; i < limit; i++) {
            style.addLine(lines.get(i));
        }
        if (lines.size() > limit) {
            style.addLine("+" + (lines.size() - limit));
        }
        return style;
    }

    private String formatDate(LocalDate date) {
        return date != null ? date.format(dateShortFormatter()) : "--.--";
    }

    private String formatTime(int minutes) {
        int h = Math.max(0, minutes) / 60;
        int m = Math.max(0, minutes) % 60;
        return String.format(Locale.getDefault(), "%02d:%02d", h, m);
    }

    private String formatTimeRange(int startMinutes, int endMinutes) {
        String start = formatTime(startMinutes);
        if (endMinutes <= startMinutes) {
            return start;
        }
        return start + "-" + formatTime(endMinutes);
    }

    private PlanChangeHistoryStore.ChangeRecord buildHistoryRecord(
            String type,
            PlanNotificationDiffEngine.Event from,
            PlanNotificationDiffEngine.Event to,
            String summary,
            long notifiedAt) {
        String title = to != null && !safe(to.title).isEmpty() ? to.title : (from != null ? from.title : "");
        return new PlanChangeHistoryStore.ChangeRecord(
                type,
                title,
                summary,
                notifiedAt,
                from != null && from.date != null ? from.date.toString() : "",
                from != null ? from.startMin : 0,
                from != null ? from.endMin : 0,
                from != null ? from.room : "",
                from != null ? from.group : "",
                from != null ? from.teacher : "",
                from != null ? from.typeLabel : "",
                to != null && to.date != null ? to.date.toString() : "",
                to != null ? to.startMin : 0,
                to != null ? to.endMin : 0,
                to != null ? to.room : "",
                to != null ? to.group : "",
                to != null ? to.teacher : "",
                to != null ? to.typeLabel : "");
    }

    private String buildUpdateSummary(
            Context context,
            PlanNotificationDiffEngine.Event from,
            PlanNotificationDiffEngine.Event to) {
        List<String> changes = new ArrayList<>();
        addUpdateFieldChange(changes, context.getString(R.string.plan_change_field_room), from.room, to.room);
        addUpdateFieldChange(changes, context.getString(R.string.plan_change_field_group), from.group, to.group);
        addUpdateFieldChange(changes, context.getString(R.string.plan_change_field_teacher), from.teacher, to.teacher);
        addUpdateFieldChange(changes, context.getString(R.string.plan_change_field_type), from.typeLabel, to.typeLabel);

        if (changes.isEmpty()) {
            return context.getString(R.string.plan_change_update_generic);
        }

        StringBuilder sb = new StringBuilder();
        int limit = Math.min(2, changes.size());
        for (int i = 0; i < limit; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(changes.get(i));
        }
        if (changes.size() > limit) {
            sb.append(", ...");
        }
        return sb.toString();
    }

    private String buildFinanceDueLine(Context context, FinanceRecord record) {
        String title = safe(record != null ? record.getSafeTitle() : null);
        if (title.isEmpty()) {
            title = context.getString(R.string.notif_finance_item_fallback);
        }

        String dueDate = formatDate(record != null ? record.getDueDate() : null);
        String amount = record != null ? record.formatMoney(record.amountText) : null;
        if (amount == null || amount.isEmpty()) {
            return context.getString(R.string.notif_finance_due_line, title, dueDate);
        }
        return context.getString(R.string.notif_finance_due_line_with_amount, title, dueDate, amount);
    }

    private String buildFinanceBookedLine(Context context, FinanceRecord record) {
        String title = safe(record != null ? record.getSafeTitle() : null);
        if (title.isEmpty()) {
            title = context.getString(R.string.notif_finance_item_fallback);
        }

        String amount = record != null ? record.formatMoney(record.paidText) : null;
        if (amount == null || amount.isEmpty()) {
            amount = record != null ? record.formatMoney(record.amountText) : null;
        }
        if (amount == null || amount.isEmpty()) {
            return context.getString(R.string.notif_finance_booked_line, title);
        }
        return context.getString(R.string.notif_finance_booked_line_with_amount, title, amount);
    }

    private void addUpdateFieldChange(List<String> out, String label, String before, String after) {
        String oldValue = safe(before);
        String newValue = safe(after);
        if (oldValue.equals(newValue)) {
            return;
        }
        if (oldValue.isEmpty()) {
            oldValue = "-";
        }
        if (newValue.isEmpty()) {
            newValue = "-";
        }
        out.add(label + " " + oldValue + " -> " + newValue);
    }

    private String normalize(String value) {
        if (value == null) {
            return "";
        }
        return value.trim().toLowerCase(Locale.ROOT);
    }

    private String safe(String value) {
        return value == null ? "" : value.trim();
    }

    private Set<String> readStringSetJson(String json) {
        Set<String> out = new HashSet<>();
        if (json == null || json.isEmpty()) {
            return out;
        }
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                String item = arr.optString(i, null);
                if (item != null && !item.isEmpty()) {
                    out.add(item);
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private void saveStringSetJson(SharedPreferences prefs, String storageKey, Set<String> values) {
        JSONArray arr = new JSONArray();
        for (String value : values) {
            arr.put(value);
        }
        SecureLocalData.putString(
                getApplicationContext(), prefs, storageKey, arr.toString());
    }

    private Set<String> pruneFinanceDueReminderKeys(Set<String> values, LocalDate today) {
        Set<String> pruned = new HashSet<>();
        if (values == null || values.isEmpty()) {
            return pruned;
        }
        for (String value : values) {
            if (value == null || value.length() < 10) {
                continue;
            }
            try {
                LocalDate dueDate = LocalDate.parse(value.substring(0, 10));
                if (!dueDate.isBefore(today)) {
                    pruned.add(value);
                }
            } catch (Exception ignored) {
            }
        }
        return pruned;
    }

    private String buildFinanceDueReminderKey(FinanceRecord record) {
        if (record == null || record.getDueDate() == null) {
            return "";
        }
        return record.getDueDate() + "|" + record.getStableKey();
    }

    private String buildPlanSnapshotSignature(PlanNotificationDiffEngine.Snapshot snapshot) {
        if (snapshot == null || snapshot.events == null || snapshot.events.isEmpty()) {
            return "empty";
        }
        List<String> ids = new ArrayList<>(snapshot.events.size());
        for (PlanNotificationDiffEngine.Event event : snapshot.events) {
            if (event != null) {
                ids.add(event.signature());
            }
        }
        return buildAlertSignatureFromList(ids);
    }

    private String buildAlertSignatureFromList(List<String> values) {
        if (values == null || values.isEmpty()) {
            return "";
        }
        List<String> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        StringBuilder sb = new StringBuilder();
        for (String value : sorted) {
            if (value == null) {
                continue;
            }
            sb.append(value.trim().toLowerCase(Locale.ROOT)).append('\n');
        }
        return Integer.toHexString(sb.toString().hashCode());
    }

    private boolean shouldNotifyForSignature(SharedPreferences prefs, String hashKey, String tsKey, String signature) {
        if (signature == null || signature.isEmpty()) {
            return false;
        }
        String prev = prefs.getString(hashKey, "");
        if (!signature.equals(prev)) {
            return true;
        }
        long lastTs = prefs.getLong(tsKey, 0L);
        return (System.currentTimeMillis() - lastTs) >= ALERT_DEDUP_WINDOW_MS;
    }

    private void rememberAlertSignature(SharedPreferences prefs, String hashKey, String tsKey, String signature) {
        if (signature == null || signature.isEmpty()) {
            return;
        }
        prefs.edit()
                .putString(hashKey, signature)
                .putLong(tsKey, System.currentTimeMillis())
                .apply();
    }

    private void markFilterCacheRefreshNeeded(Context context) {
        SharedPreferences planPrefs = context.getSharedPreferences(PREFS_PLAN, Context.MODE_PRIVATE);
        Map<String, ?> all = planPrefs.getAll();
        SharedPreferences.Editor editor = planPrefs.edit();

        for (String key : all.keySet()) {
            if (key.startsWith(FILTER_CACHE_JSON_PREFIX) || key.startsWith(FILTER_CACHE_TS_PREFIX)) {
                editor.remove(key);
            }
        }
        editor.putBoolean(KEY_FILTER_CACHE_FORCE_REFRESH, true);
        editor.apply();
    }
}

