package pl.kejlo.zutnik;

import java.time.LocalDate;

final class PlanSyncPolicy {
    private PlanSyncPolicy() { }

    static long remainingMs(long lastSuccess, long now, long interval) {
        if (lastSuccess <= 0L || now < lastSuccess) return 0L;
        return Math.max(0L, interval - (now - lastSuccess));
    }

    static LocalDate defaultSemesterStart(LocalDate date) {
        int month = date.getMonthValue();
        if (month >= 10) return LocalDate.of(date.getYear(), 10, 1);
        if (month >= 3) return LocalDate.of(date.getYear(), 3, 1);
        return LocalDate.of(date.getYear() - 1, 10, 1);
    }
}
