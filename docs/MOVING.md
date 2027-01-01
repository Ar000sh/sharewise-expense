# Moving the expense module into this repository

The full guide with the reasons: `../sharewise/docs/moving/README.md`. This is the checklist for **expense**.

- [x] Set up once: both repositories side by side, `git config core.hooksPath .githooks`, `docker compose up -d db keycloak rabbitmq` in `sharewise`.
- [x] The messages of this service read in `../sharewise/docs/specs/2026-12-20-microservices-tooling/messages.md` (agreed 21.12); a change goes there by pull request, with the other side's yes.
  - publishes: ExpenseRecorded, ExpenseCorrected, ExpenseRemoved, ExpenseRejected; CheckExpense (to group)
  - consumes: GroupFacts (reply); group.created, member-joined, member-left, member-removed (read copy)
- [x] The module's packages copied from `../sharewise/backend/src/main/java/de/hsh/favs/sharewise/expense/` into `src/main/java/de/hsh/favs/sharewise/expense/`, the tests likewise, what it uses from `shared` copied in.
- [x] Its migrations from `../sharewise/backend/src/main/resources/db/migration/expense/` into `src/main/resources/db/migration/` (after `V1`, numbers kept, plus `V305` pending changes and `V306` membership read copy).
- [x] Every call across the module border replaced (command + reply for writes, local read copy for reads); every event for others sent with `Outbox`; every listener for others' events a `MessageHandler`, its type under `sharewise.messaging.consumes`.
- [x] HTTP paths updated contract-first in `../sharewise/docs/api/openapi.yaml` (`202 AcceptedExpense`, `409 CHANGE_PENDING`).
- [x] The ping example removed (`PingService`, `PingHandler`, `PingRoundTripTest`, `expense.pinged`).
- [ ] `./mvnw verify` green, pull request, merged.
- [ ] In `sharewise`, one pull request: the modulith side (`CheckExpenseHandler`, `GroupCommandsConfig`, `group.created`, `expense` shell keeping migrations `V301`–`V304`), `EXPENSE_TAG` in `deploy/services/services.env`, compose entries, gateway route & look-again; the e2e run green.
- [ ] After that merge: the `production-reset` workflow (app data reset, logins kept).

record, correct and remove answer 202 and wait for group's facts (architecture design, section 4). The read copy is for reads only, never for a write.
