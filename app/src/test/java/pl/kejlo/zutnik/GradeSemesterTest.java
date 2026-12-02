package pl.kejlo.zutnik;

import org.junit.Test;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class GradeSemesterTest {
    @Test
    public void picksNewestStartedSemesterEvenIfAnOlderOneOverlaps() {
        GradeSemester summer = term("summer", "2026-03-01", "2026-10-15");
        GradeSemester winter = term("winter", "2026-10-01", "2027-02-28");
        GradeSemester future = term("future", "2027-03-01", "2027-09-30");

        GradeSemester.Selection selection = GradeSemester.select(
                Arrays.asList(summer, future, winter), Collections.singletonList(summer),
                LocalDate.parse("2026-10-05"));

        assertEquals("winter", selection.current.id);
        assertEquals("summer", selection.previous.id);
    }

    @Test
    public void semesterFromPlanTakesPrecedenceWhenTwoPeriodsStartTogether() {
        GradeSemester year = term("year", "2026-10-01", "2027-09-30");
        GradeSemester winter = term("winter", "2026-10-01", "2027-02-28");
        GradeSemester summer = term("summer", "2026-03-01", "2026-09-30");

        GradeSemester.Selection selection = GradeSemester.select(
                Arrays.asList(year, summer), Collections.singletonList(winter), LocalDate.parse("2026-12-02"));

        assertEquals("winter", selection.current.id);
        assertEquals("summer", selection.previous.id);
    }

    @Test
    public void finishedSemesterCanMoveToArchiveOffline() {
        GradeSemester winter = term("winter", "2026-10-01", "2027-02-28");
        GradeSemester next = term("next", "2027-03-08", "2027-09-30");
        GradeSemester.Selection breakSelection = GradeSemester.select(
                Arrays.asList(next, winter), Collections.emptyList(), LocalDate.parse("2027-03-01"));
        assertNull(breakSelection.current);
        assertEquals("winter", breakSelection.previous.id);

        GradeSemester.Selection afterStart = GradeSemester.select(
                Arrays.asList(next, winter), Collections.emptyList(), LocalDate.parse("2027-03-08"));
        assertEquals("next", afterStart.current.id);
        assertEquals("winter", afterStart.previous.id);
    }

    private GradeSemester term(String id, String start, String finish) {
        return new GradeSemester(id, LocalDate.parse(start), LocalDate.parse(finish));
    }
}
