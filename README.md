# oj-problem-service

Problems for My Online Judge: problems, their test cases (contents in MinIO under `sources/`, judged as
bundles `<slug>/<hash>.zip` with a `<slug>/CURRENT` pointer) and per-problem statistics. Split out of
judge-api in sub-project 2b; the code kept its packages (`problem`, `testcase`).

| Port | Purpose |
|---|---|
| 8000 | API — the api-gateway routes `/api/v1/problems/**`, `/api/v1/contests/**`, `/api/v1/leaderboard` and `/api/v1/audit/problem` (the log of admin writes, `audit:read`) here; reads are public, changes need `problem:*` (a caller with none is refused before the body is read) |
| 9090 | internal gRPC `oj.problem.v1.ProblemInternal` (oj-common's `problem_internal.proto`) — oj-net only |
| 8081 | actuator: `/actuator/health`, `/actuator/prometheus` (dev/prod profiles) |

Configuration comes from `judge-deployment/.env.problem` (see `.env.problem.example` there): its own
Postgres (`problem-db`, schema by Flyway `V1` = the live tables, `V2` = statistics), plus Kafka and MinIO
through the compose file; the JWKS URI is fixed in the `tls` profile (`https://identity-service:8000/.well-known/jwks.json`,
fetched over mutual TLS with the `oj` bundle), and so is identity's base URL for public profiles, the contest
scoreboard's usernames (`oj.identity.base-url`, read through oj-common's `PublicUserClient` and cached 5 minutes; while
identity is down, users not in that cache are listed by id only). MinIO gets the service's own key (test-case bucket only); under the `tls` profile
it is reached over https and its certificate is verified against the `oj` bundle's CA (`minio.ssl-bundle`).

Internal API: `GetJudgeSpec` (NOT_FOUND for an unknown or deleted slug, FAILED_PRECONDITION when no
bundle is published, UNAVAILABLE when MinIO cannot be read; with a `contest_slug`, a spec with `contest_id` only
while that PUBLISHED contest runs and contains the problem, INACTIVE included, else FAILED_PRECONDITION with the
trailer `oj-reason: CONTEST_NOT_RUNNING`; a finished contest is taken as running, with an empty `contest_id`, while
`user_id` has a virtual contest of it going on), `GetSampleTestCases` (sample cases only; deleted problems included;
unknown id → empty), `ListVisibleSlugs` (which of at most 100 slugs are ACTIVE; more → INVALID_ARGUMENT) and
`ListFrozenContests` (the contests whose scoreboard is frozen now; oj-common 0.13.0).
Under the `tls` profile callers authenticate by client
certificate: 9090 serves TLS, requires a CA-signed certificate and answers only the CNs in
`oj.tls.grpc-allowed-clients` (submission-service; PERMISSION_DENIED otherwise). A set `oj.rpc.token`
(`PROBLEM_RPC_TOKEN`, 32+ characters) additionally requires `x-oj-service-token` on every call. With neither,
the service does not start.

Contests: `GET /api/v1/contests` is the public phase list. `GET /api/v1/contests/all?page=0&size=20&q=` lists every
contest, DRAFT included, for contest managers (any of `contest:create`, `contest:update`, `contest:delete`): newest
start first, then slug; `size` defaults to 20 and is capped at 100; `q` is literal text matched against the slug or
title, ignoring case; the reply carries `data` plus `pagination`. The slug `all` is reserved (400 on create).

Contest registration (design `docs/superpowers/specs/2026-10-25-contest-enrollment-and-redesign-design.md`): a contest
is `OPEN` (anyone signed in may solve it while it runs) or `REQUIRED` (`t_contests.enrollment`, V9): users register
first. `POST /api/v1/contests/{slug}/enroll` registers the caller (idempotent; from publish until the end; 409
`ENROLLMENT_NOT_REQUIRED` on an OPEN contest, `ENROLLMENT_CLOSED` for a DRAFT or after the end), `DELETE …/enroll`
withdraws before the start, `GET …/enrollments?page&size&q` lists the registered users newest first and
`DELETE …/enrollments/{userId}` removes one (both `contest:update`). While a REQUIRED contest runs only registered users
(and editors) see its problems through the contest page, every user does once it has ended, and its scoreboard lists
every registered user (those without a counted submission after the ranked rows). The list and detail carry
`enrollment`, `enrolledCount` and the caller's `enrolled`; the kind cannot change once the contest has started
(409 `CONTEST_STARTED`). `GetJudgeSpec` takes the submitter in `user_id` and refuses a submitter who is not registered
for a REQUIRED contest with FAILED_PRECONDITION and the trailer `oj-reason: NOT_ENROLLED` (oj-common 0.9.0).

Private contests (V12): two more kinds register like `REQUIRED`, but only registered users and holders of
`contest:update` read the description, problems, scoreboard, announcements and questions, after the end too.
- `PASSWORD`: strangers see the title and times (`membersOnly: true`; the rest answers 403 `CONTEST_MEMBERS_ONLY`).
  `POST …/enroll` takes `{"password"}`: a wrong one is a 403 `CONTEST_PASSWORD_WRONG`, and after 10 wrong ones in 15
  minutes the user waits (429 `CONTEST_PASSWORD_LOCKED` with `Retry-After`). Only its BCrypt hash is stored, and no
  answer or log line holds either.
- `INVITE`: strangers get a 404 and do not see it listed. `POST …/enrollments {"usernames": [1 to 100]}`
  (`contest:update`) registers users; one unknown name is a 400 that adds nobody. An invited user cannot withdraw.
- A problem that is ACTIVE stays readable at `/problems`, whichever contest holds it.

Announcements and questions: `GET …/messages` answers what the caller may read, newest first. `POST/DELETE
…/announcements` and `PUT …/questions/{id}/answer {"answer", "published"}` need `contest:update`. `POST …/questions` is
for contestants while the contest runs, up to 5 unanswered ones each. A question is private to its asker and the
managers until its answer is published, and then shows without the asker. All of it is plain text.

Scoreboard freeze: `freezeMinutes` on create or update hides later results that long before the end, and can change until
it begins (then 409 `CONTEST_FREEZE_LOCKED`). Contestants then see the board as of submissions sent before the freeze,
with a `pending` count of later tries; managers see the real one. It stays so after the end until
`POST …/unfreeze` (`contest:update`, 409 before the end), which cannot be undone. While a contest is frozen, the verdicts
the board hides are also left out of the problems' public statistics (`v_public_problem_stats`), for managers too.

Virtual contests (V13): `POST …/virtual` starts a finished contest against the caller's own clock, for as long as the
contest lasted, or answers the run still going; after a finished run it starts a new one in its place (no history). It
needs a PUBLISHED contest that is over and not frozen (409 `VIRTUAL_CONTEST_CLOSED`) and, in a private one, a
registered user, managers included (403 `CONTEST_MEMBERS_ONLY`; an INVITE contest is a 404 to strangers). The
submissions are practice: they carry no contest, so the official board, the freeze and the contestants' progress never
see them. `GET …/virtual/scoreboard` is the official board as it stood the same time into the contest, plus the
caller's own row with `virtual: true`: the official ranks do not move, and nobody else sees that row. The contest
detail carries the caller's `virtualRun`. Practice submissions from before V13 name no user, so they never score.

Leaderboard: `GET /api/v1/leaderboard?page&size` (public) ranks users by ACTIVE problems solved, each counted once, in
practice and in contests; equal counts share a rank. Results a freeze hides count once they are revealed. It is read at
most once a minute per instance. Practice submissions judged before V13 are not counted, until a rejudge names their user.

Problem list: `GET /problems?page&size&search&…` leaves out the statement, samples and hint, which only
`GET /problems/{slug}` returns: a statement can hold images as `data:` URIs. The search reads the description without
that image data.

Points (V14): `PUT /problems/{slug}/test-cases/points {"testCases": {"<id>": {"points", "subtask"}}}` (`problem:update`)
sets whole points from 0 to 1000 and a subtask from 1 to 100 (null: none) for the tests named, in one save; the others
keep theirs. The tests of one subtask earn their points only when all of them pass. The save takes the problem row lock
and republishes the bundle: `info` carries `points` and `subtask` per test when any test has points, and is unchanged
byte for byte when none has. The worker does the scoring. A package's `problem.json` carries the same values under
`points`, by test name; one without it imports with no points. Changing points does not touch submissions already
judged: rejudge the problem for that. In contests, the leaderboard and "solved", Partially accepted counts as a wrong try.

Checkers: `PUT/GET/DELETE /problems/{slug}/checker` (`problem:update`) store a C++ checker under its version, at
`sources/<slug>/spj-<sha256 hex>.cpp`, and republish the bundle with `"spj": true`; the row's `spj` and `spj_version`
(sha256 of the source) travel in the judge spec. Upload, removal, test-case changes and problem edits all take the
problem row lock, so they run one at a time. Every reader (the judge spec, `GET /checker`, export) reads the key the
row's `spj_version` names, so it always gets the source its row names: a replacement upload whose publish fails rolls
the row back to the old version, whose key is untouched. A checker stored before versioned keys, at
`sources/<slug>/spj.cpp`, is still served while its sha256 equals the row's `spj_version` (logged at DEBUG). Known
limits, all recovered by uploading or removing the checker again:

- The publish moves `CURRENT` before the row commits. For a few milliseconds on a first upload the bundle says
  `spj` while the row does not, so a submit in that window ends as SYSTEM_ERROR and can be rejudged. If the commit
  itself then fails, the mismatch lasts until the next publish of that problem.
- Neither removing nor replacing a checker deletes a source key: it is never read unless a row names its version, and
  a later upload of the same source shares it (sources are not garbage-collected).

Statistics: `t_problem_stats` holds, per problem, how many submissions ended with each verdict. Only
terminal verdicts count; a problem's total and accepted numbers are sums over it. The consumer group
`problem-service-stats` keeps it from `oj.submission.events` (`SubmissionVerdictRecorded`, published by
submission-service's outbox): one transaction per event, counted once per submission (`t_processed_verdicts`),
verdicts of unknown problems skipped. The same transaction keeps contest scores (`t_contest_scores`): a
verdict that names its contest, submitter and submit time is noted on its `t_processed_verdicts` row, and the
submitter's score on that problem is recomputed from all such rows (`accepted_at` = the first accepted submit
time; compile and system errors never count). A record it cannot read goes straight to
`oj.submission.events.dlq`; any other failure (the database restarting, a lock) is retried with a growing
pause, 1 s doubling to 30 s, for about 5.5 minutes before it is dead-lettered too. Each dead-lettered record
increments `oj_stats_dead_lettered_total` (alert `ProblemStatsDeadLettered`).

Replaying the dead letters once the cause is fixed — from the `judge-deployment` repo:

    scripts/replay-dlq.sh oj.submission.events.dlq oj.submission.events [--max N]

The script copies the records, keys included, through the broker's loopback listener; its consumer group
`dlq-replay` commits offsets, so a second run copies only records not copied before. It is safe for first
verdicts: a submission is counted once however often its event arrives.

Rejudge order: two verdicts of one submission can arrive in either order (two outbox relay passes send disjoint
batches at once; a dead letter is replayed after a newer rejudge). From oj-common 0.10.0 each verdict carries its
generation (`rejudgeCount`: 0 for the first verdict, n after the n-th rejudge), and `t_processed_verdicts.last_generation`
(V10) keeps the newest generation counted. A rejudge of an older generation is ignored, statistics and contest score
both, and logged as "generation … is older than the counted generation …"; a rejudge of a newer one moves the count as
before, and the same verdict of the counted generation is a duplicate. A different verdict of the counted generation
cannot come from a working submission-service (it lands one verdict per generation): the counted verdict stays and an
ERROR "Conflicting verdict … in generation …" asks for `scripts/stats-check.sh`. A verdict without a generation (from a submission-service older than oj-common 0.10.0, or
dead-lettered before that deploy) cannot be ordered and is applied as it arrives: replay such rejudge events only when
no newer rejudge happened for those submissions, or run `scripts/stats-check.sh` afterwards (it checks the counts, not
contest scores). Deploy problem-service before submission-service: it reads verdicts with and without a generation.

## Build and test

`oj-common` must be installed first (`./mvnw install` in the sibling `oj-common` repo). Use `./mvnw`
(Maven 3.9.9): oj-common's protobuf plugin needs Maven 3.9.6 or later.

    ./mvnw verify

Tests that run native SQL use a real Postgres through Testcontainers (`support/PostgresTest`); the MinIO
tests use `ghcr.io/my-online-judge/minio:RELEASE.2025-09-07T16-13-09Z`.

Docker builds compile `oj-common` from the named build context:
`docker build --build-context oj-common=../oj-common .`
