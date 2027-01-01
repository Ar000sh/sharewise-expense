package de.hsh.favs.sharewise.expense.persistence;

import de.hsh.favs.sharewise.expense.domain.Expense;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Repository for the {@link Expense} aggregate root (including its revisions and staged
 * pending change).
 */
public interface ExpenseRepository extends JpaRepository<Expense, UUID> {

	/**
	 * Confirmed expenses of a group, newest first (by date, then creation time). Internal
	 * {@code PENDING} and {@code REJECTED} expenses are excluded (architecture design
	 * §4).
	 */
	@Query("""
			select e from Expense e
			where e.groupId = :groupId
			  and e.status in (
			    de.hsh.favs.sharewise.expense.domain.ExpenseStatus.ACTIVE,
			    de.hsh.favs.sharewise.expense.domain.ExpenseStatus.CORRECTED,
			    de.hsh.favs.sharewise.expense.domain.ExpenseStatus.REMOVED
			  )
			order by e.date desc, e.createdAt desc""")
	List<Expense> findConfirmedByGroupId(@Param("groupId") UUID groupId);

	/**
	 * Locks the expense row for the rest of the transaction so concurrent corrections,
	 * removals, group-fact replies and timeout sweeps are strictly serialized.
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select e from Expense e where e.id = :id and e.groupId = :groupId")
	Optional<Expense> findInGroupForUpdate(@Param("groupId") UUID groupId, @Param("id") UUID id);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select e from Expense e where e.id = :id")
	Optional<Expense> findByIdForUpdate(@Param("id") UUID id);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("""
			select e from Expense e
			where e.id = (select p.expense.id from PendingExpenseChange p where p.id = :bookingReference)""")
	Optional<Expense> findByPendingChangeIdForUpdate(@Param("bookingReference") UUID bookingReference);

	@Query("""
			select e.id from Expense e
			where e.status = de.hsh.favs.sharewise.expense.domain.ExpenseStatus.PENDING
			  and e.createdAt <= :cutoff""")
	List<UUID> findTimedOutPendingExpenseIds(@Param("cutoff") Instant cutoff);

	@Query("select p.id from PendingExpenseChange p where p.createdAt <= :cutoff")
	List<UUID> findTimedOutPendingChangeIds(@Param("cutoff") Instant cutoff);

}
