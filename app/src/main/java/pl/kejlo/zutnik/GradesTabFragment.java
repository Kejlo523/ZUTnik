package pl.kejlo.zutnik;

import android.content.Context;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.format.DateUtils;
import android.text.style.RelativeSizeSpan;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.Toolbar;
import androidx.core.view.MenuProvider;
import androidx.recyclerview.widget.ConcatAdapter;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class GradesTabFragment extends ZutnikTabFragment {

    private static final String KEY_GRADES_GROUPING = "grades_grouping_enabled";
    private static final String STATE_PREVIOUS_EXPANDED = "previous_grades_expanded";
    private static final String STATE_PREVIOUS_TERM = "previous_grades_term";

    private RecyclerView listGrades;
    private View gradesProgress;
    private TextView tvEmpty;

    // Summary tiles
    private TextView tvAverageValue;
    private TextView tvEctsValue;
    private TextView tvEctsTotalValue;
    private TextView tvEctsBreakdown;
    private Toolbar toolbar;
    private View gradesRefreshAction;
    private View gradesRefreshIcon;
    private boolean gradesDataLoading;
    private boolean creditSummaryLoading;

    private GradesAdapter flatAdapter;
    private GroupedGradesAdapter groupedAdapter;
    private boolean groupingEnabled = true;
    private final List<Grade> currentGradesRaw = new ArrayList<>();
    private final List<PlanRepository.SubjectFilterItem> planFilterItems = new ArrayList<>();
    private Map<String, String> currentCourses = Collections.emptyMap();

    private GradesAdapter previousFlatAdapter;
    private GroupedGradesAdapter previousGroupedAdapter;
    private PreviousSemesterAdapter previousSection;
    private ConcatAdapter gradeSections;
    private RecyclerView.Adapter<?> visibleCurrentAdapter;
    private RecyclerView.Adapter<?> visiblePreviousAdapter;
    private String previousTermId;
    private boolean previousExpanded;
    private boolean currentSectionEmpty;
    private boolean gradesUnavailable;
    private List<Grade> previousGrades;

    private java.util.concurrent.ExecutorService executor;
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    private java.util.concurrent.Future<?> currentGradesFuture;
    private java.util.concurrent.Future<?> currentCreditSummaryFuture;
    private int gradesRequestId;
    private int creditSummaryRequestId;

    @Override
    @Nullable
    protected Toolbar getTabToolbar() {
        return toolbar;
    }

    @Nullable
    @Override
    protected MainNavHelper.Screen getTabScreen() {
        return MainNavHelper.Screen.GRADES;
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return ShellLayoutInflater.inflateTabContent(inflater, R.layout.activity_grades, container);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        toolbar = view.findViewById(R.id.toolbar);

        view.findViewById(R.id.spinnerStudies).setVisibility(View.GONE);
        view.findViewById(R.id.spinnerSemesters).setVisibility(View.GONE);
        executor = java.util.concurrent.Executors.newFixedThreadPool(2);
        if (savedInstanceState != null) {
            previousExpanded = savedInstanceState.getBoolean(STATE_PREVIOUS_EXPANDED);
            previousTermId = savedInstanceState.getString(STATE_PREVIOUS_TERM);
        }
        listGrades = view.findViewById(R.id.listGrades);
        gradesProgress = view.findViewById(R.id.gradesProgress);
        tvEmpty = view.findViewById(R.id.tvEmpty);

        tvAverageValue = view.findViewById(R.id.tvAverageValue);
        tvEctsValue = view.findViewById(R.id.tvEctsValue);
        tvEctsTotalValue = view.findViewById(R.id.tvEctsTotalValue);
        tvEctsBreakdown = view.findViewById(R.id.tvEctsBreakdown);
        updateGradesDataFreshness(0L);

        listGrades.setLayoutManager(new LinearLayoutManager(requireContext()));
        groupingEnabled = requireContext()
                .getSharedPreferences(SettingsPrefs.PREFS_SETTINGS, Context.MODE_PRIVATE)
                .getBoolean(KEY_GRADES_GROUPING, true);
        flatAdapter = new GradesAdapter(currentGradesRaw);
        groupedAdapter = new GroupedGradesAdapter();
        previousFlatAdapter = new GradesAdapter(Collections.emptyList());
        previousGroupedAdapter = new GroupedGradesAdapter();
        previousSection = new PreviousSemesterAdapter();
        visibleCurrentAdapter = groupingEnabled ? groupedAdapter : flatAdapter;
        gradeSections = new ConcatAdapter(visibleCurrentAdapter, previousSection);
        listGrades.setAdapter(gradeSections);
        super.onTabActivated();

        requireActivity().addMenuProvider(new MenuProvider() {
            @Override
            public void onCreateMenu(@NonNull Menu menu, @NonNull MenuInflater inflater) {
                if (!isTabCurrentlyVisible()) {
                    return;
                }
                inflater.inflate(R.menu.grades_menu, menu);
                MenuItem refreshItem = menu.findItem(R.id.action_refresh_grades);
                if (refreshItem != null && refreshItem.getActionView() != null) {
                    View actionView = refreshItem.getActionView();
                    gradesRefreshAction = actionView;
                    gradesRefreshIcon = actionView.findViewById(R.id.menuRefreshIcon);
                    actionView.setOnClickListener(ignored -> requestManualRefresh());
                    updateGradesRefreshMotion();
                }
                MenuItem optionsItem = menu.findItem(R.id.action_toggle_grouping);
                if (optionsItem != null && optionsItem.getActionView() != null) {
                    optionsItem.getActionView().setOnClickListener(
                            GradesTabFragment.this::showGradesOptionsMenu);
                }
            }

            @Override
            public void onPrepareMenu(@NonNull Menu menu) {
            }

            @Override
            public boolean onMenuItemSelected(@NonNull MenuItem item) {
                if (!isTabCurrentlyVisible()) {
                    return false;
                }
                if (item.getItemId() == R.id.action_toggle_grouping) {
                    toggleGradesGrouping();
                    return true;
                }
                if (item.getItemId() == R.id.action_refresh_grades) {
                    requestManualRefresh();
                    return true;
                }
                return false;
            }
        }, getViewLifecycleOwner());

        reloadCurrentGrades(false);
        refreshCreditSummaryForActiveStudyAsync();
    }

    private void showGradesOptionsMenu(@NonNull View anchor) {
        PopupMenu popup = ZutnikPopupMenu.create(requireContext(), anchor);
        MenuItem grouping = popup.getMenu().add(
                0,
                R.id.action_toggle_grouping,
                0,
                R.string.grades_grouping_toggle);
        grouping.setCheckable(true);
        grouping.setChecked(groupingEnabled);
        popup.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == R.id.action_toggle_grouping) {
                toggleGradesGrouping();
                return true;
            }
            return false;
        });
        popup.show();
    }

    private void requestManualRefresh() {
        if (!isAdded()) {
            return;
        }
        NetworkRefreshPolicy.Decision decision = NetworkRefreshPolicy.evaluate(
                requireContext(),
                NetworkRefreshPolicy.Module.GRADES,
                NetworkRefreshPolicy.Mode.MANUAL,
                null,
                0L);
        if (!decision.allowNetwork) {
            Toast.makeText(
                    requireContext(),
                    NetworkRefreshPolicy.describeForUser(requireContext(), decision),
                    Toast.LENGTH_SHORT).show();
            showCachedCreditSummaryOnly();
            return;
        }
        NetworkRefreshPolicy.recordAttempt(
                requireContext(),
                NetworkRefreshPolicy.Module.GRADES,
                NetworkRefreshPolicy.Mode.MANUAL,
                null);
        updateGradesDataFreshnessText(getString(R.string.data_status_syncing));
        Toast.makeText(
                requireContext(),
                R.string.grades_refresh_toast,
                Toast.LENGTH_SHORT).show();
        reloadCurrentGrades(true);
        refreshCreditSummaryForActiveStudyAsync(true);
    }

    private void showCachedCreditSummaryOnly() {
        Study activeStudy = getActiveStudySnapshot();
        GradesRepository.CreditSummary cached = CreditSummaryStore.load(
                requireContext(),
                activeStudy,
                CachePolicy.INFO_TTL_MS,
                true);
        if (cached != null) {
            setEctsSummary(cached);
        }
    }

    private void toggleGradesGrouping() {
        groupingEnabled = !groupingEnabled;
        requireContext()
                .getSharedPreferences(SettingsPrefs.PREFS_SETTINGS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_GRADES_GROUPING, groupingEnabled)
                .apply();
        applyGradesView();
        invalidateActivityMenu();
    }

    @Override
    protected void onTabActivated() {
        super.onTabActivated();
        if (listGrades == null || !isTabCurrentlyVisible()) return;
        applyGradesView();
        markCurrentGradesAsSeenIfVisible();
        if (!gradesDataLoading) reloadCurrentGrades(false);
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean(STATE_PREVIOUS_EXPANDED, previousExpanded);
        outState.putString(STATE_PREVIOUS_TERM, previousTermId);
    }

    @Override
    public void onDestroyView() {
        if (currentGradesFuture != null) currentGradesFuture.cancel(true);
        if (currentCreditSummaryFuture != null) currentCreditSummaryFuture.cancel(true);
        gradesRequestId++;
        creditSummaryRequestId++;
        handler.removeCallbacksAndMessages(null);
        executor.shutdownNow();
        LoadingMotionController.setRefreshing(gradesRefreshIcon, false);
        gradesRefreshAction = null;
        gradesRefreshIcon = null;
        gradesDataLoading = false;
        creditSummaryLoading = false;
        listGrades = null;
        currentGradesRaw.clear();
        previousGrades = null;
        planFilterItems.clear();
        currentCourses = Collections.emptyMap();
        visiblePreviousAdapter = null;
        super.onDestroyView();
    }

    private List<PlanRepository.SubjectFilterItem> getHiddenPlanFilterItems() {
        Set<String> hidden = PlanSubjectFilterHelper.loadHiddenSubjectKeys(requireContext());
        if (hidden.isEmpty() || planFilterItems.isEmpty()) {
            return Collections.emptyList();
        }

        List<PlanRepository.SubjectFilterItem> hiddenItems = new ArrayList<>();
        for (PlanRepository.SubjectFilterItem item : planFilterItems) {
            if (item == null || item.filterKey == null || item.filterKey.isEmpty()) {
                continue;
            }
            if (hidden.contains(item.filterKey)) {
                hiddenItems.add(item);
            }
        }
        return hiddenItems;
    }

    private List<GroupedGradesAdapter.GradeGroup> buildGradeGroups(List<Grade> grades, List<Grade> ungraded) {
        Map<String, GroupedGradesAdapter.GradeGroup> grouped = buildGradeGroupMap(grades);
        for (Grade row : ungraded) {
            String subject = GradesTextUtils.extractBaseSubject(row.subjectName);
            GroupedGradesAdapter.GradeGroup group = new GroupedGradesAdapter.GradeGroup(subject);
            group.ungraded = true;
            grouped.putIfAbsent(subject, group);
        }
        return finishGradeGroups(grouped);
    }

    private List<GroupedGradesAdapter.GradeGroup> finishGradeGroups(
            Map<String, GroupedGradesAdapter.GradeGroup> grouped) {
        List<GroupedGradesAdapter.GradeGroup> result = new ArrayList<>();
        for (GroupedGradesAdapter.GradeGroup group : grouped.values()) {
            finalizeGradeGroup(group);
            if (!group.others.isEmpty() || group.finalGrade != null || group.ungraded) {
                result.add(group);
            }
        }
        return result;
    }

    private List<Grade> buildUngradedRows(List<Grade> grades,
            List<PlanRepository.SubjectFilterItem> hiddenItems) {
        Set<String> gradedCourseIds = new HashSet<>();
        Set<String> coveredSubjects = new HashSet<>();
        for (Grade grade : grades) {
            gradedCourseIds.add(grade.courseId);
            coveredSubjects.add(gradeSubjectKey(grade.subjectName));
        }
        List<Grade> rows = new ArrayList<>();
        for (Map.Entry<String, String> course : currentCourses.entrySet()) {
            String subject = gradeSubjectKey(course.getValue());
            if (subject.isEmpty() || gradedCourseIds.contains(course.getKey()) || coveredSubjects.contains(subject)) continue;
            Grade row = new Grade();
            row.subjectName = course.getValue();
            row.courseId = course.getKey();
            if (!isGradeHiddenByPlanFilter(row, hiddenItems)) {
                coveredSubjects.add(subject);
                rows.add(row);
            }
        }
        for (PlanRepository.SubjectFilterItem item : planFilterItems) {
            if (item == null || hiddenItems.contains(item)) continue;
            String subject = gradeSubjectKey(item.label);
            if (!subject.isEmpty() && coveredSubjects.add(subject)) {
                Grade row = new Grade();
                row.subjectName = item.label;
                rows.add(row);
            }
        }
        return rows;
    }

    private String gradeSubjectKey(String subject) {
        return PlanSubjectFilterHelper.normalizeFilterString(GradesTextUtils.extractBaseSubject(subject));
    }

    private Map<String, GroupedGradesAdapter.GradeGroup> buildGradeGroupMap(List<Grade> source) {
        Map<String, GroupedGradesAdapter.GradeGroup> map = new LinkedHashMap<>();
        if (source == null || source.isEmpty()) {
            return map;
        }

        for (Grade g : source) {
            String subject = GradesTextUtils.extractBaseSubject(g.subjectName);
            if (subject.trim().isEmpty()) {
                continue;
            }

            GroupedGradesAdapter.GradeGroup group = map.get(subject);
            if (group == null) {
                group = new GroupedGradesAdapter.GradeGroup(subject);
                map.put(subject, group);
            }
            if (g.isNew) {
                group.hasNew = true;
            }

            if (isFinalGrade(g)) {
                if (group.finalGrade == null) {
                    group.finalGrade = g;
                } else {
                    group.others.add(g);
                }
            } else {
                group.others.add(g);
            }
        }
        return map;
    }

    private void finalizeGradeGroup(GroupedGradesAdapter.GradeGroup group) {
        boolean hasFinal = group.finalGrade != null;
        boolean finalHasValue = hasFinal
                && group.finalGrade.grade != null
                && !group.finalGrade.grade.trim().isEmpty();
        group.finalMissing = hasFinal && !finalHasValue;
    }

    private List<Grade> filterGradesForDisplay(
            List<Grade> source,
            List<PlanRepository.SubjectFilterItem> hiddenItems) {
        if (source == null || source.isEmpty()) {
            return new ArrayList<>();
        }
        if (hiddenItems == null || hiddenItems.isEmpty()) {
            return new ArrayList<>(source);
        }

        List<Grade> filtered = new ArrayList<>();
        for (Grade grade : source) {
            if (!isGradeHiddenByPlanFilter(grade, hiddenItems)) {
                filtered.add(grade);
            }
        }
        return filtered;
    }

    private boolean isGradeHiddenByPlanFilter(
            Grade grade,
            List<PlanRepository.SubjectFilterItem> hiddenItems) {
        if (grade == null || hiddenItems == null || hiddenItems.isEmpty()) {
            return false;
        }
        for (PlanRepository.SubjectFilterItem hiddenItem : hiddenItems) {
            if (PlanSubjectFilterHelper.gradeMatchesHiddenFilterItem(grade, hiddenItem)) {
                return true;
            }
        }
        return false;
    }

    private void applyGradesView() {
        if (listGrades == null || gradeSections == null) return;
        List<PlanRepository.SubjectFilterItem> hiddenItems = getHiddenPlanFilterItems();
        List<Grade> grades = filterGradesForDisplay(
                GradesCorrectionHelper.collapseCorrectedGrades(currentGradesRaw), hiddenItems);
        List<Grade> ungraded = buildUngradedRows(grades, hiddenItems);
        RecyclerView.Adapter<?> activeAdapter;
        if (groupingEnabled) {
            List<GroupedGradesAdapter.GradeGroup> groups = buildGradeGroups(grades, ungraded);
            groupedAdapter.setGroups(groups);
            currentSectionEmpty = groups.isEmpty();
            activeAdapter = groupedAdapter;
        } else {
            grades.addAll(ungraded);
            flatAdapter.setGrades(grades);
            currentSectionEmpty = grades.isEmpty();
            activeAdapter = flatAdapter;
        }
        if (activeAdapter != visibleCurrentAdapter) {
            gradeSections.removeAdapter(visibleCurrentAdapter);
            gradeSections.addAdapter(0, activeAdapter);
            visibleCurrentAdapter = activeAdapter;
        }
        updatePreviousSection();
        showEmptyState(currentSectionEmpty);
    }

    private void updatePreviousSection() {
        List<Grade> archive = previousExpanded && previousGrades != null
                ? GradesCorrectionHelper.collapseCorrectedGrades(previousGrades) : Collections.emptyList();
        RecyclerView.Adapter<?> adapter = null;
        if (!archive.isEmpty()) {
            if (groupingEnabled) {
                previousGroupedAdapter.setGroups(finishGradeGroups(buildGradeGroupMap(archive)));
                adapter = previousGroupedAdapter;
            } else {
                previousFlatAdapter.setGrades(archive);
                adapter = previousFlatAdapter;
            }
        }
        if (adapter != visiblePreviousAdapter) {
            if (visiblePreviousAdapter != null) gradeSections.removeAdapter(visiblePreviousAdapter);
            if (adapter != null) gradeSections.addAdapter(adapter);
            visiblePreviousAdapter = adapter;
        }
        previousSection.setVisible(hasPreviousSection());
    }

    private boolean hasPreviousSection() {
        return previousTermId != null && (previousGrades == null || !previousGrades.isEmpty());
    }

    private final class PreviousSemesterAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private boolean visible;

        void setVisible(boolean show) {
            if (show == visible) {
                if (visible) notifyItemChanged(0);
                return;
            }
            visible = show;
            if (show) notifyItemInserted(0);
            else notifyItemRemoved(0);
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View row = LayoutInflater.from(parent.getContext()).inflate(R.layout.grades_previous_semester, parent, false);
            return new RecyclerView.ViewHolder(row) { };
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            TextView currentEmpty = holder.itemView.findViewById(R.id.gradesCurrentEmpty);
            currentEmpty.setText(gradesUnavailable ? R.string.grades_current_unavailable : R.string.grades_empty_state);
            currentEmpty.setVisibility(currentSectionEmpty ? View.VISIBLE : View.GONE);
            TextView button = holder.itemView.findViewById(R.id.btnPreviousSemesterGrades);
            button.setText(previousExpanded ? R.string.grades_hide_previous : R.string.grades_show_previous);
            button.setOnClickListener(v -> {
                previousExpanded = !previousExpanded;
                updatePreviousSection();
                markCurrentGradesAsSeenIfVisible();
            });
            TextView empty = holder.itemView.findViewById(R.id.gradesPreviousEmpty);
            empty.setVisibility(previousExpanded && previousGrades == null ? View.VISIBLE : View.GONE);
        }

        @Override
        public int getItemCount() {
            return visible ? 1 : 0;
        }
    }

    private boolean isFinalGrade(Grade g) {
        if (g == null) {
            return false;
        }
        String type = GradesTextUtils.normalizeKey(g.type);
        if (GradesTextUtils.hasFinalGradeMarker(type)) {
            return true;
        }
        if (type.isEmpty()) {
            return GradesTextUtils.isFinalGradeLabel(g.subjectName);
        }
        return false;
    }

    private void reloadCurrentGrades(boolean forceNetwork) {
        if (listGrades == null) return;
        if (currentGradesFuture != null) currentGradesFuture.cancel(true);
        int requestId = ++gradesRequestId;
        Context context = requireContext().getApplicationContext();
        ZutnikSession session = ZutnikSession.getInstance(context);
        String userId = session.getUserId();
        showLoading(true);
        currentGradesFuture = executor.submit(() -> {
            GradesRepository repository = new GradesRepository();
            GradesRepository.SemesterGrades cached = repository.readSemesterGrades(context);
            boolean online = NetworkStatusHelper.isNetworkAvailable(context);
            boolean refresh = online && (forceNetwork || cached == null || !cached.isFresh());
            if (cached != null && refresh) {
                handler.post(() -> {
                    if (isActiveGradesRequest(requestId, session, userId)) {
                        displaySemesterGrades(cached);
                    }
                });
            }
            GradesRepository.SemesterGrades result = cached;
            boolean failed = false;
            try {
                if (refresh) {
                    result = repository.refreshSemesterGrades(context);
                    if (cached != null && sameTerm(cached.selection.current, result.selection.current)) {
                        markNewGrades(cached.current, result.current);
                    }
                }
            } catch (Exception ignored) {
                failed = true;
            }
            GradesRepository.SemesterGrades loaded = result;
            boolean failedRefresh = failed;
            handler.post(() -> {
                if (!isActiveGradesRequest(requestId, session, userId)) return;
                showLoading(false);
                displaySemesterGrades(loaded);
                if (failedRefresh && loaded != null && loaded.fetchedAt > 0) {
                    Toast.makeText(requireContext(), forceNetwork ? R.string.grades_refresh_network_failed_using_cache
                            : R.string.grades_load_network_failed_using_cache, Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    private boolean isActiveGradesRequest(int requestId, ZutnikSession session, String userId) {
        return requestId == gradesRequestId && listGrades != null && isAdded()
                && session == ZutnikSession.getInstance() && java.util.Objects.equals(userId, session.getUserId());
    }

    private static boolean sameTerm(GradeSemester first, GradeSemester second) {
        return first != null && second != null && first.id.equals(second.id);
    }

    private void displaySemesterGrades(GradesRepository.SemesterGrades grades) {
        GradeSemester current = grades != null ? grades.selection.current : null;
        GradeSemester previous = grades != null ? grades.selection.previous : null;
        String termId = previous != null ? previous.id : null;
        if (!java.util.Objects.equals(termId, previousTermId)) previousExpanded = false;
        previousTermId = termId;
        previousGrades = grades != null ? grades.previous : null;
        gradesUnavailable = grades == null || grades.current == null;
        currentGradesRaw.clear();
        if (grades != null && grades.current != null) currentGradesRaw.addAll(grades.current);
        currentCourses = grades != null && grades.currentCourses != null
                ? grades.currentCourses : Collections.emptyMap();
        planFilterItems.clear();
        if (current != null && ZutnikSession.getInstance().isUsosLogin()) {
            planFilterItems.addAll(new PlanRepository(requireContext()).loadCachedSubjectsForGradeSemester(current));
        }
        applyGradesView();
        markCurrentGradesAsSeenIfVisible();
        updateSummaryCards();
        updateGradesDataFreshness(grades != null ? grades.fetchedAt : 0L);
    }

    private void markNewGrades(List<Grade> previous, List<Grade> current) {
        if (current == null || current.isEmpty()) {
            return;
        }
        if (previous == null || previous.isEmpty()) {
            for (Grade grade : current) {
                if (grade != null) {
                    grade.isNew = false;
                }
            }
            return;
        }

        Set<String> previousKeys = new HashSet<>();
        for (Grade grade : previous) {
            String key = buildGradeStableKey(grade);
            if (!key.isEmpty()) {
                previousKeys.add(key);
            }
        }
        for (Grade grade : current) {
            String key = buildGradeStableKey(grade);
            grade.isNew = !key.isEmpty() && !previousKeys.contains(key);
        }
    }

    private void markCurrentGradesAsSeenIfVisible() {
        if (!isTabCurrentlyVisible()) return;
        List<Grade> visible = new ArrayList<>(currentGradesRaw);
        if (previousExpanded && previousGrades != null) visible.addAll(previousGrades);
        if (!visible.isEmpty()) NotificationSyncManager.markGradesAsSeen(requireContext(), visible);
    }

    private String buildGradeStableKey(Grade grade) {
        if (grade == null) {
            return "";
        }
        return (
                GradesTextUtils.clean(grade.courseId) + "|" +
                GradesTextUtils.clean(grade.subjectName) + "|" +
                GradesTextUtils.clean(grade.type) + "|" +
                GradesTextUtils.clean(grade.grade) + "|" +
                GradesTextUtils.clean(grade.date) + "|" +
                GradesTextUtils.clean(grade.gradeDescription)
        ).toLowerCase(Locale.ROOT);
    }

    // Summary calculations
    private void updateSummaryCards() {
        double sumWeighted = 0.0;
        double sumWeights = 0.0;
        boolean usedFinal = false;
        List<Grade> summaryGrades = GradesCorrectionHelper.collapseCorrectedGrades(currentGradesRaw);

        for (Grade g : summaryGrades) {
            if (!isFinalGrade(g)) {
                continue;
            }
            usedFinal = true;
            // ECTS points are stored in the weight field (double)
            double ects = g.weight;
            if (ects < 0) {
                ects = 0;
            }

            // Grade value as string, e.g. "4.5", "5", "zal", "2.0"
            String raw = g.grade;
            if (raw == null) {
                continue;
            }

            raw = raw.trim();
            if (raw.isEmpty()) {
                continue;
            }

            String normalized = raw.replace(",", ".");

            double value;
            try {
                value = Double.parseDouble(normalized);
            } catch (NumberFormatException nfe) {
                // e.g. "ZAL", "NZAL" - excluded from the average
                continue;
            }

            if (ects <= 0.0) {
                sumWeighted += value;
                sumWeights += 1.0;
            } else {
                sumWeighted += value * ects;
                sumWeights += ects;
            }
        }

        if (!usedFinal) {
            sumWeighted = 0.0;
            sumWeights = 0.0;
            for (Grade g : summaryGrades) {
                double ects = g.weight;
                if (ects < 0) {
                    ects = 0;
                }

                String raw = g.grade;
                if (raw == null) {
                    continue;
                }
                raw = raw.trim();
                if (raw.isEmpty()) {
                    continue;
                }

                String normalized = raw.replace(",", ".");
                double value;
                try {
                    value = Double.parseDouble(normalized);
                } catch (NumberFormatException nfe) {
                    continue;
                }

                if (ects <= 0.0) {
                    sumWeighted += value;
                    sumWeights += 1.0;
                } else {
                    sumWeighted += value * ects;
                    sumWeights += ects;
                }
            }
        }

        double avg = 0.0;
        if (sumWeights > 0.0) {
            avg = sumWeighted / sumWeights;
        }

        if (tvAverageValue != null) {
            if (sumWeights > 0.0) {
                tvAverageValue.setText(String.format(Locale.getDefault(), "%.2f", avg));
            } else {
                tvAverageValue.setText(R.string.grades_average_placeholder);
            }
        }
    }

    private void updateGradesDataFreshness(long fetchedAt) {
        long now = System.currentTimeMillis();
        if (fetchedAt <= 0L) {
            updateGradesDataFreshnessText(getString(R.string.data_status_cache));
        } else if (now - fetchedAt < DateUtils.MINUTE_IN_MILLIS) {
            updateGradesDataFreshnessText(getString(R.string.data_status_online_now));
        } else {
            CharSequence rel = DateUtils.getRelativeTimeSpanString(fetchedAt, now,
                    DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE);
            updateGradesDataFreshnessText(getString(R.string.data_status_cache_since, rel));
        }
    }

    private void updateGradesDataFreshnessText(String text) {
        if (toolbar != null) {
            String safe = text != null ? text : "";
            SpannableString subtitle = new SpannableString(safe);
            if (!safe.isEmpty()) {
                subtitle.setSpan(
                        new RelativeSizeSpan(0.78f),
                        0,
                        safe.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            toolbar.setSubtitle(subtitle);
        }
    }

    private GradesRepository.CreditSummary loadCreditSummaryFromCache(Study study) {
        boolean allowExpired = !NetworkStatusHelper.isNetworkAvailable(requireContext());
        return CreditSummaryStore.load(
                requireContext(),
                study,
                CachePolicy.INFO_TTL_MS,
                allowExpired);
    }

    private void saveCreditSummaryToCache(Study study, GradesRepository.CreditSummary summary) {
        CreditSummaryStore.save(requireContext(), study, summary);
    }

    private void refreshCreditSummaryForActiveStudyAsync() {
        refreshCreditSummaryForActiveStudyAsync(false);
    }

    private void refreshCreditSummaryForActiveStudyAsync(boolean forceNetwork) {
        final Study activeStudy = getActiveStudySnapshot();
        final ZutnikSession session = ZutnikSession.getInstance();
        final String userId = session.getUserId();
        final int expectedStudyIndex = session.getActiveStudyIndex();
        final String expectedStudyId = activeStudy != null ? normalizeStudyId(activeStudy.przynaleznoscId) : null;
        GradesRepository.CreditSummary cached = activeStudy == null ? null : loadCreditSummaryFromCache(activeStudy);
        if (cached != null) {
            setEctsSummary(cached);
            if (!forceNetwork) {
                setCreditSummaryLoading(false);
                return;
            }
        } else {
            setEctsSummary(null);
        }
        if (!session.isDemoLogin() && !NetworkStatusHelper.isNetworkAvailable(requireContext())) return;

        if (currentCreditSummaryFuture != null) {
            currentCreditSummaryFuture.cancel(true);
        }

        final int requestId = ++creditSummaryRequestId;
        setCreditSummaryLoading(true);
        currentCreditSummaryFuture = executor.submit(() -> {
            GradesRepository.CreditSummary summary = null;
            try {
                summary = new GradesRepository().loadCreditSummary();
            } catch (Exception ignored) {
            }

            final GradesRepository.CreditSummary finalSummary = summary;
            handler.post(() -> {
                if (requestId != creditSummaryRequestId) {
                    return;
                }
                setCreditSummaryLoading(false);
                if (session != ZutnikSession.getInstance() || !java.util.Objects.equals(userId, session.getUserId())
                        || (expectedStudyId != null && !isExpectedStudyContext(expectedStudyIndex, expectedStudyId))) {
                    return;
                }
                if (finalSummary == null) {
                    return;
                }
                setEctsSummary(finalSummary);
                saveCreditSummaryToCache(getActiveStudySnapshot(), finalSummary);
            });
        });
    }

    private void setEctsSummary(GradesRepository.CreditSummary summary) {
        Double programmeUsed = summary != null ? summary.programmeUsed : null;
        Double overallUsed = summary != null ? summary.overallUsed : null;
        if (tvEctsValue != null) {
            tvEctsValue.setText(formatSummaryNumber(programmeUsed));
        }
        if (tvEctsTotalValue != null) {
            tvEctsTotalValue.setText(formatSummaryNumber(overallUsed));
        }
        updateEctsBreakdown(summary);
    }

    private void updateEctsBreakdown(GradesRepository.CreditSummary summary) {
        if (tvEctsBreakdown == null) {
            return;
        }
        if (summary == null || summary.programmeCredits == null || summary.programmeCredits.size() <= 1) {
            tvEctsBreakdown.setVisibility(View.GONE);
            tvEctsBreakdown.setText("");
            return;
        }

        List<String> parts = new ArrayList<>();
        double programmeSum = 0.0;
        boolean hasProgrammeSum = false;
        for (GradesRepository.ProgrammeCredit credit : summary.programmeCredits) {
            if (credit == null) {
                continue;
            }
            String label = shortenStudyLabel(credit.label);
            if (label.isEmpty()) {
                label = getString(R.string.grades_ects_programme_fallback);
            }
            parts.add(getString(
                    R.string.grades_ects_breakdown_item,
                    label,
                    formatSummaryNumber(credit.used)));
            if (credit.used != null && credit.used >= 0.0 && !Double.isNaN(credit.used)) {
                programmeSum += credit.used;
                hasProgrammeSum = true;
            }
        }

        if (summary.overallUsed != null && hasProgrammeSum) {
            double remaining = summary.overallUsed - programmeSum;
            if (remaining > 0.05) {
                parts.add(getString(
                        R.string.grades_ects_breakdown_remaining,
                        formatSummaryNumber(remaining)));
            }
        }

        if (parts.isEmpty()) {
            tvEctsBreakdown.setVisibility(View.GONE);
            tvEctsBreakdown.setText("");
            return;
        }
        tvEctsBreakdown.setVisibility(View.VISIBLE);
        tvEctsBreakdown.setText(String.join("  •  ", parts));
    }

    private String shortenStudyLabel(String value) {
        String clean = GradesTextUtils.clean(value);
        int paren = clean.indexOf('(');
        if (paren > 0) {
            clean = clean.substring(0, paren).trim();
        }
        int comma = clean.indexOf(',');
        if (comma > 0) {
            clean = clean.substring(0, comma).trim();
        }
        if (clean.length() <= 18) {
            return clean;
        }
        return clean.substring(0, 17).trim() + "…";
    }

    private String formatSummaryNumber(Double value) {
        if (value == null || value < 0.0 || Double.isNaN(value)) {
            return getString(R.string.grades_average_placeholder);
        }
        if (Math.abs(value - Math.rint(value)) < 0.0001) {
            return String.format(Locale.getDefault(), "%.0f", value);
        }
        return String.format(Locale.getDefault(), "%.1f", value);
    }

    private String normalizeStudyId(String rawId) {
        if (rawId == null) {
            return null;
        }
        String normalized = rawId.trim();
        return normalized.isEmpty() ? null : normalized;
    }

    private boolean isExpectedStudyContext(int expectedStudyIndex, String expectedStudyId) {
        ZutnikSession session = ZutnikSession.getInstance();
        int currentStudyIndex = session.getActiveStudyIndex();
        if (expectedStudyIndex != currentStudyIndex) {
            return false;
        }

        Study currentStudy = session.getActiveStudy();
        String currentStudyId = currentStudy != null ? normalizeStudyId(currentStudy.przynaleznoscId) : null;
        String expectedId = normalizeStudyId(expectedStudyId);

        if (expectedId != null && currentStudyId != null) {
            return expectedId.equals(currentStudyId);
        }
        return true;
    }

    private Study getActiveStudySnapshot() {
        return ZutnikSession.getInstance().getActiveStudy();
    }

    // UI helpers
    private void showLoading(boolean loading) {
        gradesDataLoading = loading;
        updateGradesRefreshMotion();
        if (gradesProgress == null) {
            return;
        }
        boolean coldLoad = loading && currentGradesRaw.isEmpty() && !hasPreviousSection();
        if (coldLoad) {
            gradesProgress.setVisibility(View.VISIBLE);
            LoadingMotionController.startSkeleton(gradesProgress);
            if (listGrades != null) {
                listGrades.setVisibility(View.GONE);
            }
            if (tvEmpty != null) {
                tvEmpty.setVisibility(View.GONE);
            }
        } else {
            LoadingMotionController.stopSkeleton(gradesProgress);
            gradesProgress.setVisibility(View.GONE);
        }
    }

    private void setCreditSummaryLoading(boolean loading) {
        creditSummaryLoading = loading;
        updateGradesRefreshMotion();
    }

    private void updateGradesRefreshMotion() {
        boolean refreshing = gradesDataLoading || creditSummaryLoading;
        if (gradesRefreshAction != null) {
            gradesRefreshAction.setEnabled(!refreshing);
        }
        LoadingMotionController.setRefreshing(
                gradesRefreshIcon,
                refreshing);
    }

    private void showEmptyState(boolean empty) {
        boolean hasPrevious = hasPreviousSection();
        boolean coldLoad = gradesDataLoading && currentGradesRaw.isEmpty() && !hasPrevious;
        boolean showEmpty = empty && !coldLoad && !hasPrevious;
        if (tvEmpty != null) {
            tvEmpty.setText(gradesUnavailable ? R.string.grades_current_unavailable : R.string.grades_empty_state);
            tvEmpty.setVisibility(showEmpty ? View.VISIBLE : View.GONE);
        }
        if (listGrades != null) {
            listGrades.setVisibility(showEmpty || coldLoad ? View.GONE : View.VISIBLE);
        }
    }
}
