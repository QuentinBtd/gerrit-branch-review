# Architecture

branch-review mirrors ordinary branch pushes into one Gerrit Change per branch lifecycle. It
adds no client tooling and no external service: everything runs inside Gerrit through the
extension points listed in the [API investigation](https://github.com/QuentinBtd/gerrit-branch-review/blob/main/docs/api-investigation.md). Decisions are
recorded in [docs/adr](https://github.com/QuentinBtd/gerrit-branch-review/tree/main/docs/adr).

## Components

| Component | Gerrit extension point | Responsibility |
| --- | --- | --- |
| `PushHook` | `ReceivePackInitializer`, `PostReceiveHook` | Picks eligible accepted branch updates, schedules their synchronization, prints one result per ref |
| `SyncExecutor` | `LifecycleListener`, `WorkQueue` | Bounded plugin thread pool; runs tasks in a request context of the acting account |
| `SyncService` | internal `BatchUpdate`, `ChangeInserter`, `PatchSetInserter` | Lifecycle state machine, squash planning, reservation, insertion, completion |
| `SquashPlanner` | JGit | Net contribution of a branch as a single tree on top of the target |
| `StateStore` | plain refs | Durable lifecycle and Change link records (compare-and-swap) |
| `ProjectConfigLoader`, `ConfigParser` | project state | Strict `branch-review.config` parsing; merges the files of the parent chain; cached per config revision |
| `ConfigValidator`, `StateRefProtector` | `CommitValidationListener`, `RefOperationValidationListener` | Rejects config changes that make the effective config invalid, and user writes to plugin state |
| `SubmitGuard` | `MergeValidationListener` | Submit type and staleness policy at Submit time |
| `MergeHandler` | `ChangeMergedListener` | Closes lifecycles, optional guarded source deletion |
| `RecoveryService` | `LifecycleListener` | Retries accepted-but-unsynchronized work and pending cleanups |
| `BranchStatus` (REST `branch-review~status` / `~sync`, SSH `branch-review status` / `sync`) | REST and SSH modules | Permission-filtered diagnosis and explicit, idempotent repair |
| `ChangeTarget` | REST change view + `UiAction` | "Change target branch" action on open Changes: moves the Change and pins its review to the new branch ([details](#changing-the-target-from-the-change-page)) |
| `CreateSourceBranch` | REST change view + `UiAction` | "Create source branch" action on open ordinary Changes: creates a branch at the current patch set and makes the Change its review ([details](#creating-a-source-branch-from-the-change-page)) |
| `DeleteSourceBranch`, `SourceBranchDeleter` | REST change view + `UiAction` | "Delete source branch" action on closed Changes; guarded deletion shared with the Submit cleanup ([details](#deleting-the-source-branch-from-the-change-page)) |
| `SourceBranchAttribute`, `static/branch-review.js` | `ChangePluginDefinedInfoFactory`, `BranchWebLink`s, `WebUiPlugin` (`change-metadata-item`) | Adds `source_branch` (read from the Change link, only for users who can read that branch) and, while the branch exists, `source_branch_url` (first branch web link, e.g. gitiles), or `source_branch_deleted` once it is gone, to `ChangeInfo.plugins`; shows a "Source branch" row with that link (struck through when deleted) and Gerrit's copy button |

## Synchronization flow and transaction boundaries

```text
git push origin feature/x
  │
  ├─ Gerrit pre-receive (core): validation, ACLs, BatchUpdate ─► source ref committed ────┐ T1
  │                                                                                        │
  ├─ JGit status report sent ("ok refs/heads/feature/x")                                   │
  │                                                                                        │
  └─ post-receive (plugin, side-band still open)                                           │
       └─ SyncExecutor task as the pushing user, per-branch lock                           │
            1 read lifecycle state ref (CAS token)                                         │
            2 resolve any earlier reservation against NoteDb                               │
            3 read current source and target refs                                          │
            4 plan squash (JGit, in-core) and write tree + commit objects                 │
            5 reserve: link ref + lifecycle {pending: number, ps, commit} (CAS) ─────────── T2
            6 BatchUpdate as the user: patch-set ref + NoteDb + index + events ──────────── T3
            7 complete: lifecycle {synced, last source/target/commit} (CAS) ─────────────── T4
       └─ "remote: branch-review: …created Change N (WIP)" + URL
```

T1–T4 are separate atomic steps; nothing pretends they are one transaction:

| Crash or failure after | State left behind | What happens next |
| --- | --- | --- |
| T1 | Source updated, lifecycle unchanged (or `FAILED` recorded) | Push output says "accepted, NOT synchronized"/"FAILED"; the recovery service (transient failures) or the next push / `branch-review sync` synchronizes |
| T2 | Reservation for Change *N* / patch set *k* | Next run checks NoteDb: *N/k* absent → reservation discarded and work redone (no duplicate possible: *N* was never used) |
| T3 | Change/patch set exists, reservation still recorded | Next run finds *N/k* with the reserved commit → adopts it, no new Change or patch set |
| T4 | Consistent | — |

Delayed or out-of-order events are harmless: a task always synchronizes to the *current*
source ref value, so an older event becomes a no-op. Concurrent tasks for the same branch are
serialized by the lock; the state-ref compare-and-swap catches anything else and the task is
retried from fresh state. A user modifying the Change concurrently (new patch set, message
edit) makes the `BatchUpdate` fail its "current patch set unchanged" precondition and the task
is retried, so the edit is read and preserved.

Supported topology: one primary Gerrit server. Replicas only receive the replicated refs
(including `refs/meta/branch-review/*`); they must not ingest pushes for enabled projects.

## Lifecycle states

| Event | Behaviour |
| --- | --- |
| First non-empty push of an eligible branch | New lifecycle, new WIP Change targeting `targetBranch` |
| Branch updated, Change open | New patch set on the same Change after permission checks |
| Identical retry / equivalent content | No new patch set; association reported. A manual `branch-review sync` still refreshes the Change when the target moved, and `--accept-divergence` always replaces a human patch set |
| Branch has no net change (initial) | No Change created |
| Branch has no net change (existing Change) | State `EMPTY`; current patch set is reported as not representing the branch and Submit is blocked |
| Conflict with target / unrelated history / over limit | State `CONFLICT`/`UNSUPPORTED`; Submit blocked; push explains |
| Change abandoned | Not restored. Restore it and push/sync again, or `sync --new-lifecycle` for a new Change |
| Change merged | Lifecycle closed; never receives patch sets again |
| Source deleted | `SOURCE_DELETED`; Change and history kept; it can still be submitted while the branch is absent |
| Same name pushed again after deletion | Refused until the old Change is abandoned (then a new lifecycle) or `sync --resume` continues it; Submit of the old Change is blocked while the recreated branch exists |
| Rename | Deletion of the old name plus a new lifecycle for the new name |
| Reuse after Submit | Accepted only if the submitted commit is in the new history (branch recreated from or merged with the target); otherwise refused with instructions |
| Change moved to another branch in Gerrit | `BLOCKED`; Submit is refused; moving it back resumes synchronization |
| "Create source branch" action on an ordinary open Change | Branch created at the current patch set; new lifecycle owning that Change (its Change-Id and message are kept); later pushes add patch sets to it |
| Target changed with the "Change target branch" action | Change moved, review pinned to the new branch; a patch set is recomputed against it, later pushes and Submit follow it |
| Routing changed (`targetBranch` or `[target]` sections) so an active branch maps to another target | `BLOCKED` unless the target was pinned from the change page; the Change keeps its original target; abandon + `--new-lifecycle` or revert the config |
| Patterns changed so the branch no longer matches | Not synchronized, reported; nothing moves |
| Mapping inconsistent | `BLOCKED`; automatic mutation stops; diagnose with `status` |
| Patch set not produced by the plugin changes content | With `syncEditsToBranch` (default): the edit is committed onto the branch ([details](#edits-made-in-gerrit)). If that is impossible, or the option is off: `DIVERGED`, paused until the branch contains the edit (or `sync --accept-divergence` when the option is off) |

## Generated text

The Change title is the synthetic commit's subject and the description is its body.

- One non-merge contribution commit: its subject and body (trailers removed).
- Otherwise: subject from the branch name (`refs/heads/` and the wildcard pattern's prefix
  removed, `-`/`_` to spaces, first letter capitalized, at most 72 characters); body
  `Squash of N commits from <ref>:` followed by `* <abbrev> <subject>` lines, oldest first,
  merges omitted (counted), at most 50 entries.
- Control and bidi-override characters are removed; other Unicode is kept.

Ownership is tracked separately for subject and body in the lifecycle state. A field stays
generator-owned while the published text equals the last generated text; as soon as it differs
(UI edit, `Edit commit message`), it becomes user-owned permanently, even if the text later
matches again. `sync --reset-text` (push permission required) returns both to the generator.
Trailers of the published message are preserved; `Change-Id` is always forced to the
lifecycle's synthetic key and placed last.

Published message edits and Gerrit rebases create patch sets that the plugin recognizes as
derived from its own (same tree and parent, or a clean rebase producing exactly the published
tree). Unpublished change edits are not touched; Gerrit keeps them on their base patch set.
WIP/Ready state, reviewers, votes (subject to Gerrit's copy rules), topic, hashtags, attention
set and privacy are never modified by synchronization.

## Source commit discussion messages

Synchronization also publishes a grouped **Change discussion message**, independent of the
synthetic commit description and its subject/body ownership. The first successful creation
includes the non-merge contribution (`target..source`); subsequent synchronizations include
only previously unpublished reachable source commits, in deterministic reverse-topological
(oldest/parents first) order. Each entry shows a 12-digit SHA, subject and complete body,
including trailers. No author or timestamp is invented: Gerrit attributes the discussion
message to the synchronization actor, at publication time. Merge commits are excluded, but
non-merge commits reached through either parent are included.

For new Changes and patch sets, this text extends the existing upload notification, in the
**same BatchUpdate and NoteDb update** as insertion. The message has a stable machine tag
`branch-review:source-commits:v1:<lifecycle-id>:<full-source-SHA>`. Recovery adopts the reserved
insertion with its discussion message; a rejected insertion leaves neither. The existing
WIP/Ready, notification and revision-created behavior is retained.

A fresh source commit with the same effective tree/base (including a message-only amend)
adds a comment-only NoteDb update, not a fake patch set or a description edit. This uses normal
Gerrit attribution, review-email delivery and the comment-added event, without voting, changing
reviewers or publishing drafts. Comment-only updates use Gerrit's ordinary discussion notification
default: silent while WIP if review has never started, normal notifications otherwise.
A source contribution that becomes empty can also publish
messages on its existing Change, but remains `EMPTY` and Submit-blocked. An initially empty
branch still creates no Change, so there is nowhere to post a discussion message. Conflicting,
unrelated, over-limit or permission-blocked work is not published until synchronization is
possible.

Idempotency does not depend on a marker saved *after* posting. Each publication creates an
immutable `refs/meta/branch-review/publications/<change-number>/<lifecycle-id>/<full-source-SHA>`
ref pointing to an independent metadata-only commit: schema `branch-review publication v1`,
Change number, lifecycle id and full source SHA in canonical text. The commit has the empty
Git tree and **zero parents**, not the source tree or any source-history parent. Source OIDs
in text and ref names are identifiers, not Git reachability links. Readers validate the direct
commit type (no tag peeling), exact schema/fields, empty tree, zero parents and name-to-source
binding before using the stored source OID for selection; malformed evidence skips the
discussion for that synchronization (nothing is replayed), never the synchronization itself.
The ref is added through the **same project BatchUpdate** as the discussion message and NoteDb
update. Gerrit combines these commands in one atomic
project BatchRefUpdate; there is no cross-repository transaction or later evidence write.
Insertion rejection leaves neither message nor publication ref. Repositories unable to apply
atomic ref transactions fail rather than partially publish.

Before publishing, selection excludes the histories named by those protected publication refs,
plus the last synchronized source. Public discussion tags are labels only: neither their
contents nor their author are publication evidence. Readers, including the original pusher,
cannot suppress source messages or block synchronization by supplying `ReviewInput.tag`.
A crash after publication but before lifecycle completion is reconciled from the protected
refs, including comment-only operations without a patch-set reservation. Repeated sync/recovery,
the same head, a target-only refresh, and returning to an already published source hash publish
nothing. Amend/rebase/force-push commits with **new hashes** are new identities and may be
published; unchanged ancestors are not repeated. On upgrade, the last synchronized source is
the baseline: old pre-feature history is not replayed. Tags from an earlier untrusted-tag
implementation are not imported as evidence; historical rewritten heads known only to such
tags have no authenticated migration path.

Limits: at most 50 displayed entries, 8,000 UTF-16 characters per commit message and 32,000
for the grouped source text. Oversized messages and omitted entries are explicitly marked;
the batch is considered published, so a retry does not repeatedly emit the truncated portion.
Newlines are normalized, controls and bidi-format overrides removed, other Unicode (including
emoji ZWJ sequences) retained, and Gerrit account-template tokens are neutralized by inserting
a space after `<`. Original source commits are not modified.

Operational boundaries: this is persisted-message idempotency on the supported single primary,
not exactly-once email/event delivery. Publication refs retain only their metadata and empty
Git tree; they **do not retain source objects or histories** across branch rewrites or GC.
Each publication deletes, in the same batch, the refs it makes redundant: heads that are
ancestors of the new source (excluded through it from now on) and heads whose objects GC has
pruned. Only rewritten-away histories keep a ref of their own, so a Change usually holds one
ref per force-push. All the refs of a lifecycle are deleted when it ends (Change merged, or
lifecycle closed with `--new-lifecycle`); an abandoned Change keeps them until then, since it
can be restored. The ended lifecycle is saved first; if the deletion then fails or the server
stops in between, each recovery pass deletes the evidence of every lifecycle that is no longer
active (merged, closed or replaced) in enabled projects. Back up and restore publication refs together with NoteDb and lifecycle state;
a complete recovery backup must separately preserve any source objects required for selection,
under the source repository's existing access controls. Watermarks whose source commit is
missing (a rewritten history pruned by GC) are ignored: commits still reachable from the new
source may then be listed again in the next discussion. Any other failure to select or publish
the messages is logged and skips that discussion; source commit messages are supplementary
and never block or fail a synchronization. Administrators with direct repository access can
still tamper with evidence or source objects. Inconsistent backups, manual removal or
corruption can cause a replayed or skipped discussion; no public-tag fallback is used. Earlier
unreleased source-pointing publication refs are not a supported metadata format and are
rejected, not silently trusted or automatically rewritten. This change does not remove an
already exposed ref or revoke objects previously fetched from such a build.

The project-wide, inherited `publishCommitMessages` switch defaults to `true`. When `false`,
new source discussion and publication refs are skipped before reading any discussion markers
or selecting source messages. Squash/patch-set updates, other Gerrit messages and lifecycle
completion still run; equivalent/no-op and existing-Change `EMPTY` paths also advance the source
baseline. Existing discussion/evidence is kept. Re-enabling publishes only fresh commits beyond
that baseline, never automatic catch-up of already synchronized disabled-period commits.
Skipped source heads are retained as textual exclusion baselines in lifecycle state, independently
of `lastSourceId`, so a later rewrite or return to an old hash cannot forget them. Reservations
retain the publication setting used for insertion: recovery does not reinterpret a disabled
insertion using a subsequently enabled configuration. An older lifecycle's current synchronized
head is preserved as its upgrade baseline before advancing; older rewritten heads already lost
from that state cannot be reconstructed automatically. Adding a skipped head drops the
baselines it makes redundant (its ancestors, and heads pruned by GC), so consecutive pushes
while disabled keep a single entry; only rewritten-away skipped histories add one. Baselines
require the same source-object
backup as publication watermarks; they neither retain source objects nor create publication refs
while disabled.

## Edits made in Gerrit

Reviewers and authors can change files directly in Gerrit (inline edit and publish, or an
upload to the Change). Such a patch set is not produced by the plugin; the branch does not
contain it, so applying the branch again would erase it. With `syncEditsToBranch = true`
(default) the plugin carries the edit back to the branch:

1. A `RevisionCreatedListener` schedules a synchronization as the uploader for every patch set
   the plugin did not create. Message-only edits and Gerrit rebases are recognized and change
   nothing. The same logic also runs when a push finds such a patch set.
2. The human delta is isolated: the difference between the plugin's last patch set (rebased on
   the published patch set's parent if Gerrit rebased it) and the published patch set.
3. That delta is three-way merged onto the current branch tip. The branch never receives target
   changes, only the edit.
4. If the branch already contains the edit, nothing is written. Otherwise one commit
   `Apply review edits from Change N patch set k` is created on top of the tip (fast-forward),
   authored and committed by the uploader, and the branch ref is updated with a
   compare-and-swap on the tip that was read. The commit and ref update go through the same
   validation as a direct push of that branch by the uploader (commit validators, including
   plugin validators, and ref operation validators); a rejection keeps the pause with the
   validator's message. The uploader must hold push permission on the
   branch; the plugin grants nothing.
5. The lifecycle then treats the published patch set as its own. If the branch tip and target
   are unchanged no new patch set appears; after a push the new patch set contains both.

Developers see an ordinary non-fast-forward rejection if they push from the old tip and simply
`git pull` first; a push that triggered the transfer says so ("run git pull before pushing
again").

A force push (the branch no longer descends from the last synchronized state; Gerrit has
already checked the pusher's force permission) is treated as authoritative: the edit is still
re-applied on top of the forced branch when it merges cleanly, but if it conflicts with the
forced content — or `syncEditsToBranch` is `false` — the pushed content wins, a new patch set is
created, and the push output says that the edit remains visible in the earlier patch set. A
lifecycle that is already paused resumes the same way on the next push or `branch-review sync`
once the branch has been force-pushed.

When the edit cannot be transferred to a branch that was not force-pushed (conflict with the branch, uploader without push
permission, a merge commit, an edit combined with a rebase that cannot be separated) the
lifecycle pauses in `DIVERGED`. The next push prints the reason and the commands to apply the
edit by hand (`git fetch` of both patch sets, `git diff … | git apply --3way`); synchronization
resumes automatically as soon as a pushed branch contains the edit; alternatively
`branch-review sync --accept-divergence` keeps the branch as it is (the edit stays visible in its
patch set). Note that `git push -f` that turns out to be a fast-forward is not a force push. With
`syncEditsToBranch = false` the plugin never writes the branch and resumes only after
`branch-review sync --accept-divergence`. Repair commands are quoted for the local shell and for
Gerrit's SSH command parser, so project and branch names are always passed as single arguments.
They show this server's real SSH
address (`sshd.advertisedAddress`, else `sshd.listenAddress` with the canonical web host), or the
REST call when SSH is disabled.

## Submit and cleanup

See [ADR 0004](https://github.com/QuentinBtd/gerrit-branch-review/blob/main/docs/adr/0004-submit-policy.md) for the submit guard. After Gerrit reports the merge,
`MergeHandler` records the merged commit and the submitted source commit. If
`deleteSourceBranchOnSubmit = true` it deletes the source ref only when, at that time:

1. the project still enables the plugin and the option;
2. the ref is still an eligible source of this lifecycle (never the target or protected refs);
3. it still points at exactly the submitted source commit;
4. the submitting user holds `delete` (or force push) on it;
5. Gerrit's ref operation validators (e.g. branch-protection plugins) accept the deletion by that
   user, and the project state permits writes (not read-only).

Deletion is a compare-and-swap on that commit as the server, recorded with the submitter's
account in the ref-updated event. Repeated merge events are idempotent; failures never affect
the Submit and are retried at most `maxAttempts` times by the recovery service. The cleanup
can therefore never exceed what the submitter could have done by hand.

### Deleting the source branch from the change page

`DeleteSourceBranch` (`POST /changes/{id}/branch-review~delete-source-branch`) offers a
"Delete source branch" change action (overflow menu) on closed Changes, independently of
`deleteSourceBranchOnSubmit`. It is shown, and accepted, only when:

1. the Change is merged or abandoned (re-read under the branch lock) and was created by the
   plugin, in a project whose state permits writes;
2. the user can read and delete the branch (`delete` or force push), and Gerrit's ref operation
   validators accept the deletion by that user;
3. the branch still belongs to the Change's lifecycle and points at exactly the source commit
   the Change represents (the submitted source commit after a merge, otherwise the last
   synchronized one). A branch with commits pushed after that is kept, with a 409 that says so.

The deletion uses the same compare-and-swap as the Submit cleanup (`SourceBranchDeleter`), under
the branch lock. It is recorded in the lifecycle (`SOURCE_DELETED` for an abandoned Change,
`cleanup = deleted` after a merge) and as a message on the Change. `static/branch-review.js`
asks for confirmation, calls the endpoint and reloads the Change.

### Creating a source branch from the change page

`CreateSourceBranch` (`POST /changes/{id}/branch-review~create-source-branch`, body
`{"branch": "feature/x"}`) offers a "Create source branch" change action (overflow menu) on open
Changes that have no source branch (pushed to `refs/for/...` or created in Gerrit), in projects
where the plugin is enabled, to users who may add patch sets to the Change.
`static/branch-review.js` asks for the branch name, calls the endpoint and reloads the Change.

Under the lock of the new branch, the endpoint creates the branch at the commit of the current
patch set with Gerrit's own Create Branch (project state, `create` permission and ref validators
apply; their refusal is returned as is), then records a lifecycle in state `SYNCED` whose Change
is the existing one: its Change-Id is kept, and its subject and body are user-owned, so pushes
never regenerate them (only an explicit `sync --reset-text` does). The review targets the Change's own branch; when
`branch-review.config` routes the new branch elsewhere, the target is pinned as after a
[target change](#changing-the-target-from-the-change-page). From then on the Change behaves as
one created by a push: `git fetch`, check the branch out, commit, push.

It refuses (409) a name that is not a source branch of the configuration, that exists or already
had a review; a private Change (the branch would be readable by everyone who can read the ref);
a Change that does not target an ordinary branch (`refs/meta/config`); a project whose submit
type is `MERGE_ALWAYS` (Submit of a branch review refuses it), or `MERGE_IF_NECESSARY` when the
patch set is not based on the tip of its target (Submit would ask for a rebase); a Change whose current
patch set is a merge, is not based on its target branch (for example stacked on another open
Change, which a squash onto the target would include), or would not be synchronized if pushed
(empty, or in conflict with the target); and a target that is currently eligible as a source
branch or has a stored review lifecycle. A name the user cannot read is answered 403 before anything else, whether or not it exists. The lifecycle is
written before the change link; if the link cannot be written the lifecycle is closed again, so
a failure never leaves the Change blocked: the error says so and the branch is left for the user
to delete. The Change itself is not covered by the branch lock: if it was updated between the
checks and the creation of the branch the request is refused (409, try again), and a patch set
uploaded while the state was being written is then handled as an edit by its uploader.

### Changing the target from the change page

`ChangeTarget` (`POST /changes/{id}/branch-review~change-target`, body `{"branch": "stable"}`)
offers a "Change target branch" change action (overflow menu) on open Changes created by the
plugin, to users who can read the source branch and abandon the Change. It is hidden, and the
endpoint answers 409, when `allowTargetChange = false` applies to the route of the source branch
(not of the current target; see
[configuration](configuration.md#changing-the-target-branch-of-a-review)) or when
`change.move = false` in `gerrit.config`. `static/branch-review.js` shows Gerrit's own dialog and
autocomplete (`gr-dialog`, `gr-autocomplete`, as in its Move Change dialog). Its suggestions come
from `GET /changes/{id}/branch-review~change-target`: the branches that pass the plugin's own checks of
the move below; only a listed branch can be confirmed, and Gerrit's Move can still refuse it (for
example a Change with the same Change-Id on that branch), with its error shown. It then calls the endpoint and reloads the Change.

A pinned target wins over the routing of `branch-review.config`: later pushes and Submit use it,
and a routing change no longer blocks the review.

**Refused requests.** Before writing anything, under the source branch lock (at most
`pushWaitSeconds`), the endpoint refuses:

- an invalid branch name (400), or a branch that does not exist or that the user cannot read
  (404, the same answer for both);
- the Change's current destination, the source branch, and any branch that is or was a reviewed
  source (its own review or Submit cleanup could delete it);
- for a branch reused after a Submit, a branch that does not contain that previous Submit;
- a source branch that is deleted, recreated (`SOURCE_DELETED`: continue it with
  `sync --resume` first) or no longer routed, and a pending patch set reservation;
- a user without the permissions Gerrit's Move Change needs (`abandon` on the Change, `push` on
  `refs/for/` of the new branch).

**Steps.**

1. The lifecycle stores the new `targetRef` with `targetPinned = true`,
   `targetUnverified = true`, `syncState = FAILED` and a fresh retry budget. Recovery recomputes
   the patch set if the request stops early, and Submit is refused until a patch set is computed
   or verified against the new target, even if the source branch is deleted meanwhile.
2. Gerrit's Move Change moves the Change. If Gerrit refuses, the lifecycle is restored (a plugin
   write, which needs no user permission). If the Change moved anyway, or its destination cannot
   be read back, the new target is kept.
3. A manual synchronization on the plugin's bounded executor, as for a push, recomputes the
   squash against the new branch as a new patch set. If the executor is full or slow, recovery
   finishes it as the user who changed the target. The endpoint answers `superseded` if another
   target change came in before this sync ran.

**Failures.**

- A conflict or another sync failure leaves the lifecycle unsynchronized, so Submit stays
  blocked; the dialog says the patch set was not recomputed and why.
- If the user who changed the target may not update the Change (no `READ` or no patch set
  upload), the review becomes `BLOCKED` instead of being retried, until someone who can runs
  `branch-review sync`. A denied push of another user leaves that recovery alone. Recovery skips
  an abandoned Change or a source branch no longer routed until it is restored.
- If the server stops between steps 1 and 2, the lifecycle targets the new branch while the
  Change is still on the old one: synchronization reports the mismatch (`BLOCKED`) until the
  Change is moved to the new branch, natively or with this action.
- Sync and Submit refuse a pinned target that has since become a reviewed source, and a target
  rewound so that it no longer contains the previous Submit of a reused branch.

**Visibility.** A pinned target is named only to users who can read it: in `branch-review status`
(target and stored error), in mismatch messages and in Submit errors.

**Branch reuse.** After a review pinned to another branch is submitted, reusing the source branch
name starts a review against the configured target. When that target does not contain the
submitted commit, the push suggests a new branch from it with only the new commits, never a base
that would bring another branch's changes into the review.

## Configuration caching

Each parsed file is cached by (project, `refs/meta/config` revision), and each effective
configuration by the list of (project, revision) pairs of the parent chain, All-Projects first.
Gerrit evicts the project state on every `refs/meta/config` update and resolves parents
through its project cache, so the next lookup sees the new revision of the project or of any
ancestor.
A push that updates `refs/meta/config` and source branches together does not synchronize the
branches (ambiguous configuration); the output says so and `branch-review sync` resolves it.

## Logs and metrics

Each synchronization logs one `INFO` line with project, ref, actor account id, trigger, result
and Change/patch set; cleanups log outcome and reason. Commit messages and tokens are not
logged. Metrics (`plugins/branch-review/...`):

| Metric | Type | Field |
| --- | --- | --- |
| `sync_results` | counter | `result`: created, updated, noop, not_synchronized, source_deleted, failed, in_progress |
| `cleanup_results` | counter | `result`: deleted, skipped, failed |
| `retry_backlog` | gauge | lifecycles awaiting retry or cleanup at the last recovery pass |

## Recovery

A recovery pass (shortly after start, then every `recoveryIntervalSeconds`) looks at every
lifecycle of enabled projects. Active lifecycles whose Change was merged without the plugin
noticing (missed event, full queue, restart during Submit) are reconciled; the submitter is then
taken from Gerrit's stored submit record so that cleanup keeps working. Failed synchronizations
are retried as the last pushing user, and pending cleanups are retried. Healthy lifecycles are
checked in the pass itself and cost no queue capacity. Work is admitted as background work
(at most half of `maxQueued`) in a stable order that resumes after the last admitted item, so
every lifecycle is eventually reached even when capacity is short. A published content edit that
was never carried over (its event was dropped) is detected the same way and retried as its
uploader.

## Plugin reload and restart

The JAR declares `Gerrit-ReloadMode: restart`: on `gerrit plugin reload` the old instance is
stopped first and only then is the new instance started. Stopping lets queued work run for
`stopGraceSeconds` (30 s), then interrupts running work, and **returns only when every worker
has finished**. All synchronizations run on that executor, including manual `branch-review sync`
requests (the request thread only waits for the result), so none can outlive the stop. Two instances therefore never run concurrently with separate in-process locks,
so a replacement can never mistake an in-flight reservation for an abandoned one. A worker stuck
in non-interruptible work (e.g. a slow validator) delays the reload or shutdown instead; this is
logged every 30 s. Pushes that land in the short window while
the plugin is not running are accepted without synchronization or output; push again or run
`branch-review sync`. After a server restart the recovery service resolves reservations and
retries failed synchronizations about 30 s after start.

## State backup, migration and removal

All state lives in the project repositories (`refs/meta/branch-review/*`) and NoteDb; back up
and restore repositories as usual. After restoring an older backup, run
`branch-review status` for affected branches: reservations are resolved automatically against
NoteDb on the next push, sync or recovery pass. The state format carries a `format` number for
future migrations.

Disabling (`enabled = false` in the project's own file, or `[plugin "branch-review"] disabled =
true`) stops all synchronization, guards and cleanups; Changes stay open and branches are kept.
Removing the project's file is not a way to disable: the project then inherits its parents'
configuration (see [inheritance](configuration.md#inheritance)).
Uninstalling the JAR has the same effect; the state refs remain and can be deleted by an
administrator with `git push origin :refs/meta/branch-review/...` only after uninstalling
(the plugin rejects such pushes while loaded).
