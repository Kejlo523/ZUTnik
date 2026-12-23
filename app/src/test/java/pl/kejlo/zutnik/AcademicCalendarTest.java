package pl.kejlo.zutnik;

import org.junit.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AcademicCalendarTest {
    @Test
    public void parsesHolidaysSessionsAndTeachingBreaksFromTheAcademicCalendar() {
        List<PlanRepository.SessionPeriod> periods = PlanRepository.parseSessionHtml(
                "<ul><li>wakacje zimowe&nbsp; - 22.12.2026 r. &ndash; 6.01.2027 r.</li>"
                        + "<li>sesja zimowa - 5.02.2027 r. – 18.02.2027 r.</li>"
                        + "<li>przerwa od zajęć dydaktycznych - 19.02.2026 r. - 28.02.2027 r.</li>"
                        + "<li>wakacje wiosenne - 26.03.2027 – 30.03.2027</li>"
                        + "<li>sesja letnia - 23.06.2027 – 07.07.2027</li>"
                        + "<li>sesja poprawkowa - 08.07.2027 do 18.07.2027</li>"
                        + "<li>wakacje letnie - 08.07.2027 &#8211; 30.09.2027</li></ul>");
        assertEquals(7, periods.size());
        assertPeriod(periods.get(0), "wakacje_zimowe", "2026-12-22", "2027-01-06");
        assertPeriod(periods.get(1), "sesja_zimowa", "2027-02-05", "2027-02-18");
        assertPeriod(periods.get(2), "przerwa_dydaktyczna", "2027-02-19", "2027-02-28");
        assertPeriod(periods.get(3), "wakacje_wiosenne", "2027-03-26", "2027-03-30");
        assertPeriod(periods.get(4), "sesja_letnia", "2027-06-23", "2027-07-07");
        assertPeriod(periods.get(5), "sesja_poprawkowa", "2027-07-08", "2027-07-18");
        assertPeriod(periods.get(6), "wakacje_letnie", "2027-07-08", "2027-09-30");

        PlanRepository.SessionPeriod winter = periods.get(0);
        assertTrue(winter.overlaps(LocalDate.parse("2026-12-28"), LocalDate.parse("2027-01-03")));
        assertTrue(winter.contains(LocalDate.parse("2027-01-06")));
        assertFalse(winter.contains(LocalDate.parse("2027-01-07")));
    }

    @Test
    public void keepsNamedAndGenericBreaksDistinctAndParsesIndividualRectorDays() {
        List<PlanRepository.SessionPeriod> periods = PlanRepository.parseSessionHtml(
                "<ul><li>Przerwa od zajęć dydaktycznych w semestrze zimowym - 19.02.2027 - 28.02.2027</li>"
                        + "<li>wakacje zimowe ogłosimy później</li>"
                        + "<li>Przerwa od zajęć dydaktycznych - 04.05.2027 - 06.05.2027</li>"
                        + "<li>dni wolne od zajęć dydaktycznych [rektorskie]: 20.05.2027 r., 28.05.2027 r.</li>"
                        + "<li>przerwa od zajęć dydaktycznych w semestrze letnim - 01.08.2027 - 05.08.2027</li></ul>");
        assertEquals(5, periods.size());
        assertPeriod(periods.get(0), "przerwa_dydaktyczna_zimowa", "2027-02-19", "2027-02-28");
        assertPeriod(periods.get(1), "przerwa_dydaktyczna", "2027-05-04", "2027-05-06");
        assertPeriod(periods.get(2), "dzien_rektorski", "2027-05-20", "2027-05-20");
        assertPeriod(periods.get(3), "dzien_rektorski", "2027-05-28", "2027-05-28");
        assertPeriod(periods.get(4), "przerwa_dydaktyczna_letnia", "2027-08-01", "2027-08-05");
        assertFalse(PlanRepository.isCalendarExportBoundary(periods.get(2).name));
    }

    @Test
    public void prefersTheCurrentAcademicYearInJanuaryAndAfterTheAutumnRollover() {
        assertTrue(PlanRepository.buildCandidateCalendarUrls(LocalDate.of(2027, 1, 5))
                .get(0).endsWith("-20262027.html"));
        assertTrue(PlanRepository.buildCandidateCalendarUrls(LocalDate.of(2027, 10, 1))
                .get(0).endsWith("-20272028.html"));
    }

    private static void assertPeriod(PlanRepository.SessionPeriod period, String name, String start, String end) {
        assertEquals(name, period.name);
        assertEquals(LocalDate.parse(start), period.startDate);
        assertEquals(LocalDate.parse(end), period.endDate);
    }
}
