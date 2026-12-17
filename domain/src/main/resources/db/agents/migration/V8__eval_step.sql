-- qits-4063: qits-ci is retired, so no BuildStatusChanged comes to fill eval_run. A CI run is now
-- a build attempt at qits-release: the steps of one worktree at one generation. Its rows are kept
-- per step, from ReleaseRequestStepChanged, and the report groups them by run_key. eval_run keeps
-- the qits-ci runs recorded before the retirement.
create table eval_step (
  step_run_id bigint primary key,
  project_id uuid,
  request_id text,
  run_key text not null,                  -- <worktreeId>/<generation>, else step/<stepRunId>
  first_at timestamptz not null,          -- the first ReleaseRequestStepChanged seen for the step
  terminal_at timestamptz,                -- its final one (any state but QUEUED, LEASED, STARTING, RUNNING, ENDING)
  terminal_status text
);
create index eval_step_request_ix on eval_step (request_id);
