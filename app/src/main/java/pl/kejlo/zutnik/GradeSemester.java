package pl.kejlo.zutnik;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** The dates identify a course's semester independently of when its grades were entered. */
final class GradeSemester {
    final String id;
    final LocalDate start;
    final LocalDate finish;

    GradeSemester(String id, LocalDate start, LocalDate finish) {
        this.id = id;
        this.start = start;
        this.finish = finish;
    }

    boolean contains(LocalDate day) {
        return !day.isBefore(start) && !day.isAfter(finish);
    }

    static Selection select(List<GradeSemester> terms, List<GradeSemester> planTerms, LocalDate today) {
        List<GradeSemester> ordered = new ArrayList<>(terms);
        for (GradeSemester planTerm : planTerms) {
            ordered.removeIf(term -> term.id.equals(planTerm.id));
            ordered.add(planTerm);
        }
        ordered.sort(Comparator.comparing((GradeSemester term) -> term.start)
                .thenComparing(term -> planTerms.stream().anyMatch(plan -> plan.id.equals(term.id)))
                .thenComparing(term -> term.finish, Comparator.reverseOrder())
                .thenComparing(term -> term.id).reversed());

        GradeSemester current = ordered.stream().filter(term -> term.contains(today))
                .findFirst().orElse(null);
        GradeSemester previous = null;
        LocalDate cutoff = current == null ? today : current.start;
        for (GradeSemester term : ordered) {
            if (term.start.isBefore(cutoff) || (current == null && term.start.equals(cutoff))) {
                previous = term;
                break;
            }
        }
        return new Selection(current, previous);
    }

    static final class Selection {
        final GradeSemester current;
        final GradeSemester previous;

        Selection(GradeSemester current, GradeSemester previous) {
            this.current = current;
            this.previous = previous;
        }
    }
}
