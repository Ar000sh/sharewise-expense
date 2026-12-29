package de.hsh.favs.sharewise.expense.api;

import java.util.Objects;
import java.util.UUID;

/** Identity of an expense. */
public record ExpenseId(UUID value) {

	public ExpenseId {
		Objects.requireNonNull(value, "expenseId");
	}

}
