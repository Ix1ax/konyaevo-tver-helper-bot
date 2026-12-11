package dev.ix1ax.main.repository;

import dev.ix1ax.main.model.PracticeChangesDay;
import org.springframework.data.jpa.repository.JpaRepository;
import java.time.LocalDate;

public interface PracticeChangesDayRepository extends JpaRepository<PracticeChangesDay, LocalDate> {}
