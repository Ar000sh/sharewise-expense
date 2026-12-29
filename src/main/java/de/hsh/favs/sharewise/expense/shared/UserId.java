package de.hsh.favs.sharewise.expense.shared;

import java.util.Objects;
import java.util.UUID;

/** Identity of a person (the Keycloak subject). */
public record UserId(UUID value) {

	public UserId {
		Objects.requireNonNull(value, "userId");
	}

}
