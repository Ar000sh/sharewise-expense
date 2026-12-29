package de.hsh.favs.sharewise.expense.shared;

/**
 * Stable error codes of the API contract ({@code docs/api/openapi.yaml} in
 * {@code sharewise}) used by the expense service, with their HTTP status.
 */
public enum ErrorCode {

	BAD_REQUEST(400), UNAUTHENTICATED(401), NOT_A_MEMBER(403), GROUP_NOT_FOUND(404), AMOUNT_NOT_POSITIVE(422),
	PAYER_NOT_IN_GROUP(422), PARTICIPANT_NOT_IN_GROUP(422), NO_PARTICIPANTS(422), RECORDER_NOT_PARTICIPANT(422),
	GROUP_NOT_OPEN(422), SHARES_NOT_TOTAL(422), PERCENTAGES_NOT_100(422), EXPENSE_NOT_FOUND(404),
	NOT_ALLOWED_TO_CHANGE_EXPENSE(403), EXPENSE_REMOVED(409), FORMER_MEMBER_INVOLVED(409), CHANGE_PENDING(409);

	private final int status;

	ErrorCode(int status) {
		this.status = status;
	}

	public int status() {
		return status;
	}

}
