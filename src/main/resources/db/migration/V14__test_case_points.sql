-- Points per test case. The tests of one subtask earn theirs only when every one of them passes; a test without a subtask
-- earns its own. A problem whose tests have no points is judged as before: every test must pass.
ALTER TABLE t_test_cases ADD COLUMN points integer NOT NULL DEFAULT 0;
ALTER TABLE t_test_cases ADD COLUMN subtask integer;
