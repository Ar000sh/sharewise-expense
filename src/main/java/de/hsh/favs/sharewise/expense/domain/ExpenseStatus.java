package de.hsh.favs.sharewise.expense.domain;

/**
 * Lifecycle state of an expense. {@code PENDING} and {@code REJECTED} are internal states
 * used while waiting for {@code group.check-expense} (architecture design §4) and are
 * never exposed in {@code GET /groups/{groupId}/expenses}.
 */
public enum ExpenseStatus {

	PENDING, ACTIVE, CORRECTED, REMOVED, REJECTED

}
