package de.hsh.favs.sharewise.expense.shared;

import java.util.Objects;
import java.util.UUID;

/** Identity of a group. */
public record GroupId(UUID value) {

	public GroupId {
		Objects.requireNonNull(value, "groupId");
	}

}
