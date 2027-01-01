package de.hsh.favs.sharewise.expense;

import static org.assertj.core.api.Assertions.assertThat;

import de.hsh.favs.sharewise.expense.api.ExpenseShare;
import de.hsh.favs.sharewise.expense.domain.Expense;
import de.hsh.favs.sharewise.expense.domain.ExpenseTitle;
import de.hsh.favs.sharewise.expense.domain.SplitStrategy;
import de.hsh.favs.sharewise.expense.persistence.ExpenseRepository;
import de.hsh.favs.sharewise.expense.shared.GroupId;
import de.hsh.favs.sharewise.expense.shared.Money;
import de.hsh.favs.sharewise.expense.shared.UserId;
import de.hsh.favs.sharewise.messaging.Outbox;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The guarantee of the transactional outbox in this service: JPA saves the
 * {@link Expense}, the library writes the outbox row with JDBC, and both land in the same
 * transaction. A rolled-back save leaves no outbox message behind.
 */
@ExpenseIntegrationTest
class OutboxInTheJpaTransactionTest {

	@Autowired
	ExpenseRepository expenses;

	@Autowired
	Outbox outbox;

	@Autowired
	TransactionTemplate tx;

	@Autowired
	JdbcTemplate jdbc;

	@Test
	void aRolledBackSaveLeavesNoMessageBehind() {
		UserId alice = new UserId(UUID.randomUUID());
		Expense staged = Expense.stageNew(new GroupId(UUID.randomUUID()), new ExpenseTitle("Dinner"), alice, alice,
				Money.eur("40.00"), LocalDate.of(2027, 6, 2), List.of(new ExpenseShare(alice, Money.eur("40.00"))),
				SplitStrategy.EQUAL, Instant.parse("2027-06-02T12:00:00Z"));

		UUID messageId = tx.execute(status -> {
			expenses.saveAndFlush(staged);
			UUID added = outbox.event("expense.tx-rollback-check", 1,
					Map.of("expenseId", staged.expenseId().value().toString()));
			status.setRollbackOnly();
			return added;
		});

		assertThat(expenses.findById(staged.expenseId().value())).isEmpty();
		assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE message_id = ?", Integer.class, messageId))
			.isZero();
	}

	@Test
	void aCommittedSaveKeepsItsMessage() {
		UserId alice = new UserId(UUID.randomUUID());
		Expense staged = Expense.stageNew(new GroupId(UUID.randomUUID()), new ExpenseTitle("Hotel"), alice, alice,
				Money.eur("100.00"), LocalDate.of(2027, 6, 2), List.of(new ExpenseShare(alice, Money.eur("100.00"))),
				SplitStrategy.EQUAL, Instant.parse("2027-06-02T12:00:00Z"));

		UUID messageId = tx.execute(status -> {
			expenses.save(staged);
			return outbox.event("expense.tx-commit-check", 1,
					Map.of("expenseId", staged.expenseId().value().toString()));
		});

		try {
			assertThat(expenses.findById(staged.expenseId().value())).isPresent();
			assertThat(
					jdbc.queryForObject("SELECT count(*) FROM outbox WHERE message_id = ?", Integer.class, messageId))
				.isEqualTo(1);
		}
		finally {
			expenses.deleteById(staged.expenseId().value());
			jdbc.update("DELETE FROM outbox WHERE message_id = ?", messageId);
		}
	}

}
