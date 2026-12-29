package de.hsh.favs.sharewise.expense.application;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Periodically expires staged new expenses and pending corrections/removals that have not
 * received {@code expense.group-facts} within the 60 s deadline (architecture design §4).
 */
@Component
@ConditionalOnProperty(name = "sharewise.expense.timeout-enabled", matchIfMissing = true)
class ExpenseCheckTimeoutScheduler {

	private final ExpenseService expenses;

	ExpenseCheckTimeoutScheduler(ExpenseService expenses) {
		this.expenses = expenses;
	}

	@Scheduled(fixedDelayString = "${sharewise.expense.timeout-sweep-interval:5s}")
	void expireTimedOut() {
		expenses.expireTimedOutChecks();
	}

}
