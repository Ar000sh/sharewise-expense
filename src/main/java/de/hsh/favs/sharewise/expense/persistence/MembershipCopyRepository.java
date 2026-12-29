package de.hsh.favs.sharewise.expense.persistence;

import de.hsh.favs.sharewise.expense.shared.GroupId;
import de.hsh.favs.sharewise.expense.shared.UserId;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Local read copy of group names and active memberships, fed by group's events
 * (architecture design §3). Used for reads ({@code GET /groups/{groupId}/expenses}) and
 * outgoing event {@code groupName} only — never for authorizing writes.
 * <p>
 * Every write guards on timestamp ({@code excluded.* >= existing.*}) so out-of-order
 * messages never overwrite a newer state while equal timestamps still apply (frozen test
 * clocks).
 */
@Repository
public class MembershipCopyRepository {

	private static final String UPSERT_GROUP = """
			INSERT INTO expense_known_groups (group_id, group_name, updated_at)
			VALUES (?, ?, ?)
			ON CONFLICT (group_id) DO UPDATE
			SET group_name = EXCLUDED.group_name, updated_at = EXCLUDED.updated_at
			WHERE EXCLUDED.updated_at >= expense_known_groups.updated_at""";

	private static final String UPSERT_MEMBER = """
			INSERT INTO expense_known_members (group_id, user_id, active, changed_at)
			VALUES (?, ?, ?, ?)
			ON CONFLICT (group_id, user_id) DO UPDATE
			SET active = EXCLUDED.active, changed_at = EXCLUDED.changed_at
			WHERE EXCLUDED.changed_at >= expense_known_members.changed_at""";

	private final JdbcTemplate jdbc;

	public MembershipCopyRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** Records group existence and name from {@code group.created}. */
	public void recordGroup(GroupId groupId, String groupName, Instant occurredAt) {
		jdbc.update(UPSERT_GROUP, groupId.value(), groupName, Timestamp.from(occurredAt));
	}

	/**
	 * Records a group membership transition ({@code group.member-joined},
	 * {@code group.member-left}, {@code group.member-removed}) and refreshes the group's
	 * known name in the same transaction.
	 */
	public void recordMembership(GroupId groupId, String groupName, UserId userId, boolean active, Instant occurredAt) {
		if (groupName != null && !groupName.isBlank()) {
			recordGroup(groupId, groupName, occurredAt);
		}
		jdbc.update(UPSERT_MEMBER, groupId.value(), userId.value(), active, Timestamp.from(occurredAt));
	}

	public boolean groupExists(GroupId groupId) {
		Integer count = jdbc.queryForObject("SELECT count(*) FROM expense_known_groups WHERE group_id = ?",
				Integer.class, groupId.value());
		return count != null && count > 0;
	}

	public boolean isActiveMember(GroupId groupId, UserId userId) {
		List<Boolean> rows = jdbc.query("SELECT active FROM expense_known_members WHERE group_id = ? AND user_id = ?",
				(rs, rowNum) -> rs.getBoolean(1), groupId.value(), userId.value());
		return !rows.isEmpty() && Boolean.TRUE.equals(rows.getFirst());
	}

	public Optional<String> findGroupName(GroupId groupId) {
		List<String> rows = jdbc.query("SELECT group_name FROM expense_known_groups WHERE group_id = ?",
				(rs, rowNum) -> rs.getString(1), groupId.value());
		return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
	}

}
