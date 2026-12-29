-- A user's own run of a finished contest, for as long as the contest took. One per user and contest: a new run replaces
-- the finished one. Its submissions are practice, so the official scoreboard never sees them.
CREATE TABLE t_virtual_runs (
    contest_id uuid NOT NULL REFERENCES t_contests (id) ON DELETE CASCADE,
    user_id    uuid NOT NULL,
    started_at timestamp(6) with time zone NOT NULL,
    ends_at    timestamp(6) with time zone NOT NULL,
    PRIMARY KEY (contest_id, user_id),
    CONSTRAINT ck_virtual_runs_window CHECK (ends_at > started_at)
);

-- Practice verdicts name their submitter too from now on: the leaderboard counts them, a virtual run is scored by them.
CREATE INDEX ix_processed_verdicts_user ON t_processed_verdicts (user_id, problem_id, submitted_at)
    WHERE user_id IS NOT NULL;
