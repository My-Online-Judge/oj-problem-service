-- Private contests: a user joins with the contest's password, or is invited. Every existing contest keeps its kind.
ALTER TABLE t_contests DROP CONSTRAINT t_contests_enrollment_check;
ALTER TABLE t_contests ADD CONSTRAINT t_contests_enrollment_check
    CHECK (enrollment IN ('OPEN', 'REQUIRED', 'PASSWORD', 'INVITE'));
ALTER TABLE t_contests ADD COLUMN password_hash varchar(100),
    ADD CONSTRAINT ck_contests_password CHECK ((enrollment = 'PASSWORD') = (password_hash IS NOT NULL));

-- Wrong passwords, counted per user and contest over a window that starts with the first one.
CREATE TABLE t_contest_password_tries (
    contest_id   uuid NOT NULL REFERENCES t_contests (id) ON DELETE CASCADE,
    user_id      uuid NOT NULL,
    window_start timestamp(6) with time zone NOT NULL,
    tries        integer NOT NULL,
    PRIMARY KEY (contest_id, user_id)
);

-- From freeze_at on, contestants see the scoreboard as it stood then, until an admin reveals it (unfrozen_at).
ALTER TABLE t_contests ADD COLUMN freeze_at timestamp(6) with time zone,
    ADD COLUMN unfrozen_at timestamp(6) with time zone;

-- t_problem_stats without the verdicts a frozen scoreboard hides: what a problem's public statistics may show.
CREATE VIEW v_public_problem_stats AS
SELECT problem_id, verdict, SUM(n)::integer AS submission_count
FROM (
    SELECT problem_id, verdict, submission_count AS n FROM t_problem_stats
    UNION ALL
    SELECT v.problem_id, v.last_status, -1
    FROM t_contests c JOIN t_processed_verdicts v ON v.contest_id = c.id AND v.submitted_at >= c.freeze_at
    WHERE c.freeze_at <= now() AND c.unfrozen_at IS NULL AND v.last_status IS NOT NULL
) counted
GROUP BY problem_id, verdict;

CREATE TABLE t_contest_announcements (
    id         uuid PRIMARY KEY,
    contest_id uuid NOT NULL REFERENCES t_contests (id) ON DELETE CASCADE,
    body       varchar(4000) NOT NULL,
    created_at timestamp(6) with time zone NOT NULL,
    created_by uuid NOT NULL
);
CREATE INDEX ix_contest_announcements ON t_contest_announcements (contest_id, created_at DESC);

-- A question is the asker's own until an answer is published; a published one never names the asker.
CREATE TABLE t_contest_questions (
    id            uuid PRIMARY KEY,
    contest_id    uuid NOT NULL REFERENCES t_contests (id) ON DELETE CASCADE,
    user_id       uuid NOT NULL,
    problem_label char(1),
    body          varchar(2000) NOT NULL,
    asked_at      timestamp(6) with time zone NOT NULL,
    answer        varchar(4000),
    answered_at   timestamp(6) with time zone,
    answered_by   uuid,
    published     boolean NOT NULL DEFAULT false
);
CREATE INDEX ix_contest_questions ON t_contest_questions (contest_id, asked_at DESC);
