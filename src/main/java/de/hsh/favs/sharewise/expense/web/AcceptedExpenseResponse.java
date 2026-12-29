package de.hsh.favs.sharewise.expense.web;

import java.util.UUID;

/** Response body for {@code 202 Accepted} on expense writes ({@code AcceptedExpense}). */
record AcceptedExpenseResponse(UUID id) {

}
