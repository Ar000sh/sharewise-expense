package de.hsh.favs.sharewise.expense.domain;

import de.hsh.favs.sharewise.expense.shared.GroupId;
import de.hsh.favs.sharewise.expense.shared.UserId;
import java.util.Objects;
import java.util.Set;

/**
 * Facts reported by the group service in response to {@code group.check-expense}
 * (messages.md: {@code expense.group-facts}). Group reports facts only; the expense
 * aggregate applies its own rules to them.
 */
public record GroupFacts(GroupId groupId, GroupStatus groupStatus, Set<UserId> activeMembers, boolean actorIsAdmin) {

	public enum GroupStatus {

		OPEN, CLOSED_FOR_SETTLEMENT, ARCHIVED, NOT_FOUND

	}

	public GroupFacts {
		Objects.requireNonNull(groupId, "groupId");
		Objects.requireNonNull(groupStatus, "groupStatus");
		activeMembers = Set.copyOf(activeMembers);
	}

	public boolean isNotFound() {
		return groupStatus == GroupStatus.NOT_FOUND;
	}

	public boolean isOpen() {
		return groupStatus == GroupStatus.OPEN;
	}

	public boolean isActiveMember(UserId user) {
		return activeMembers.contains(user);
	}

}
