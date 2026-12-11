package dev.ix1ax.main.model;

import jakarta.persistence.*;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;

/** Группы, которым в опубликованных изменениях на эту дату поставили практику. */
@Entity
@Table(name = "practice_changes_day")
public class PracticeChangesDay {
    @Id
    @Column(name = "practice_on")
    private LocalDate date;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "practice_changes_group", joinColumns = @JoinColumn(name = "practice_on"))
    @Column(name = "group_name", nullable = false)
    private Set<String> groups = new HashSet<>();

    protected PracticeChangesDay() {}

    public PracticeChangesDay(LocalDate date, Set<String> groups) {
        this.date = date;
        this.groups.addAll(groups);
    }

    public LocalDate getDate() { return date; }
    public Set<String> getGroups() { return Set.copyOf(groups); }
}
