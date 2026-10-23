-- Platform a game was played on (GLOSSARY: Platform; ADR-0004). app_version is
-- the shared semver; build is the per-platform build number. Existing rows and
-- iOS builds that omit the field get 'ios'. Idempotent: safe to re-run.
-- Applied by hand in the SQL Editor (docs/cloud-game-history-runbook.md §4).

alter table public.games
  add column if not exists platform text not null default 'ios';

alter table public.games drop constraint if exists games_platform_check;
alter table public.games
  add constraint games_platform_check check (platform in ('ios','android'));
