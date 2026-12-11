// Copyright (C) 2026 The branch-review Authors
// SPDX-License-Identifier: Apache-2.0

package io.github.quentinbtd.gerrit.branchreview.api;

import com.google.common.flogger.FluentLogger;
import com.google.gerrit.entities.Change;
import com.google.gerrit.entities.PatchSet;
import com.google.gerrit.entities.Project;
import com.google.gerrit.entities.RefNames;
import com.google.gerrit.extensions.api.GerritApi;
import com.google.gerrit.extensions.api.projects.BranchInput;
import com.google.gerrit.extensions.client.SubmitType;
import com.google.gerrit.extensions.restapi.AuthException;
import com.google.gerrit.extensions.restapi.BadRequestException;
import com.google.gerrit.extensions.restapi.ResourceConflictException;
import com.google.gerrit.extensions.restapi.ResourceNotFoundException;
import com.google.gerrit.extensions.restapi.Response;
import com.google.gerrit.extensions.restapi.RestApiException;
import com.google.gerrit.extensions.restapi.RestModifyView;
import com.google.gerrit.extensions.webui.UiAction;
import com.google.gerrit.server.ChangeMessagesUtil;
import com.google.gerrit.server.IdentifiedUser;
import com.google.gerrit.server.change.ChangeResource;
import com.google.gerrit.server.git.GitRepositoryManager;
import com.google.gerrit.server.notedb.ChangeNotes;
import com.google.gerrit.server.permissions.ChangePermission;
import com.google.gerrit.server.permissions.PermissionBackend;
import com.google.gerrit.server.permissions.RefPermission;
import com.google.gerrit.server.query.change.ChangeData;
import com.google.gerrit.server.update.BatchUpdate;
import com.google.gerrit.server.update.BatchUpdateOp;
import com.google.gerrit.server.update.ChangeContext;
import com.google.gerrit.server.update.context.RefUpdateContext;
import com.google.gerrit.server.update.context.RefUpdateContext.RefUpdateType;
import com.google.gerrit.server.util.time.TimeUtil;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import io.github.quentinbtd.gerrit.branchreview.config.BranchReviewConfig;
import io.github.quentinbtd.gerrit.branchreview.config.ProjectConfigLoader;
import io.github.quentinbtd.gerrit.branchreview.config.ServerSettings;
import io.github.quentinbtd.gerrit.branchreview.squash.SquashPlanner;
import io.github.quentinbtd.gerrit.branchreview.state.ChangeLink;
import io.github.quentinbtd.gerrit.branchreview.state.Lifecycle;
import io.github.quentinbtd.gerrit.branchreview.state.StateStore;
import io.github.quentinbtd.gerrit.branchreview.sync.SyncExecutor;
import io.github.quentinbtd.gerrit.branchreview.sync.SyncService;
import io.github.quentinbtd.gerrit.branchreview.text.TextOwnership;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;

/**
 * {@code POST /changes/{id}/branch-review~create-source-branch}, body {@code {"branch":
 * "feature/x"}}: creates a source branch at the current patch set of an open Change that has none
 * (an ordinary Gerrit Change) and makes it the review of that branch, so that later pushes of the
 * branch add patch sets to this Change. The branch is created by Gerrit's Create Branch (its
 * permissions and validators apply). The commit message stays the user's: pushes never regenerate
 * it.
 */
@Singleton
public class CreateSourceBranch
    implements RestModifyView<ChangeResource, CreateSourceBranch.Input>, UiAction<ChangeResource> {
  private static final FluentLogger log = FluentLogger.forEnclosingClass();

  public static class Input {
    public String branch;
  }

  public static class Output {
    public String ref;
    public String commit;
  }

  private final GitRepositoryManager repoManager;
  private final StateStore store;
  private final SyncService syncService;
  private final PermissionBackend permissionBackend;
  private final ServerSettings settings;
  private final ChangeNotes.Factory notesFactory;
  private final GerritApi gApi;
  private final ProjectConfigLoader configLoader;
  private final ChangeData.Factory changeDataFactory;
  private final SyncExecutor executor;
  private final BatchUpdate.Factory batchUpdateFactory;
  private final ChangeMessagesUtil messages;

  @Inject
  CreateSourceBranch(
      GitRepositoryManager repoManager,
      StateStore store,
      SyncService syncService,
      PermissionBackend permissionBackend,
      ServerSettings settings,
      ChangeNotes.Factory notesFactory,
      GerritApi gApi,
      ProjectConfigLoader configLoader,
      ChangeData.Factory changeDataFactory,
      SyncExecutor executor,
      BatchUpdate.Factory batchUpdateFactory,
      ChangeMessagesUtil messages) {
    this.batchUpdateFactory = batchUpdateFactory;
    this.messages = messages;
    this.changeDataFactory = changeDataFactory;
    this.executor = executor;
    this.repoManager = repoManager;
    this.store = store;
    this.syncService = syncService;
    this.permissionBackend = permissionBackend;
    this.settings = settings;
    this.notesFactory = notesFactory;
    this.gApi = gApi;
    this.configLoader = configLoader;
  }

  @Override
  public Description getDescription(ChangeResource rsrc) {
    Description d = new Description().setLabel("Create source branch").setVisible(false);
    if (!rsrc.getUser().isIdentifiedUser()) {
      return d;
    }
    try (Repository repo = repoManager.openRepository(rsrc.getProject())) {
      check(repo, rsrc, rsrc.getNotes());
      return d.setTitle("Continue this Change from a branch reviewed by branch-review")
          .setVisible(true);
    } catch (RestApiException | RuntimeException e) {
      return d; // Not applicable: no button.
    } catch (Exception e) {
      log.atWarning().withCause(e).log("cannot describe create-source-branch");
      return d;
    }
  }

  @Override
  public Response<Output> apply(ChangeResource rsrc, Input in) throws Exception {
    if (!rsrc.getUser().isIdentifiedUser()) {
      throw new AuthException("Authentication required");
    }
    if (in == null || in.branch == null || in.branch.isBlank()) {
      throw new BadRequestException("branch is required");
    }
    String ref = RefNames.fullName(in.branch.trim());
    // Validated before any lookup: a file-backed ref store resolves names as paths.
    if (!ref.startsWith(RefNames.REFS_HEADS) || !Repository.isValidRefName(ref)) {
      throw new BadRequestException(ref + " is not a branch");
    }
    IdentifiedUser user = rsrc.getUser().asIdentifiedUser();
    Project.NameKey project = rsrc.getProject();
    int number = rsrc.getId().get();
    // Visibility first: no later answer (lock wait included) may reveal a branch, or the past
    // review of a deleted one, that the user cannot read.
    if (!permissionBackend.user(user).project(project).ref(ref).test(RefPermission.READ)) {
      throw new AuthException("not permitted: create on " + ref);
    }
    ObjectId tip;
    PatchSet.Id adopted;
    try (Repository repo = repoManager.openRepository(project);
        RevWalk rw = new RevWalk(repo)) {
      // The lock of the new branch: a push of it waits until the review is recorded.
      Lock lock = syncService.lockFor(project, ref);
      if (!lock.tryLock(settings.pushWaitSeconds(), TimeUnit.SECONDS)) {
        throw new ResourceConflictException(ref + " is being synchronized; try again");
      }
      try {
        ChangeNotes notes = notesFactory.createChecked(project, rsrc.getId());
        BranchReviewConfig cfg = check(repo, rsrc, notes);
        Change change = notes.getChange();
        String target = change.getDest().branch();
        if (!cfg.isEligibleSource(ref)) {
          throw new ResourceConflictException(
              ref + " is not a source branch of branch-review.config (sourceBranchPattern)");
        }
        // shortcut: a name that already had a review is refused, even once that review is over;
        // chain the lifecycles as SyncService.create does if reusing names is needed here.
        StateStore.Loaded<Lifecycle> previous = store.loadLifecycle(repo, ref);
        if (previous.exists() || repo.exactRef(ref) != null) {
          throw new ResourceConflictException(ref + " exists or was already reviewed");
        }
        // Reviewed against the Change's own branch; pinned when the config routes elsewhere.
        boolean pinned = !target.equals(cfg.targetFor(ref).orElseThrow());
        // Also when routed there: a target that once was a source can be deleted by that review.
        if (store.isReviewedSource(repo, cfg, target)) {
          throw new ResourceConflictException(
              "the Change targets a branch that matches sourceBranchPattern or was a source"
                  + " reviewed by branch-review");
        }
        PatchSet current = notes.getCurrentPatchSet();
        RevCommit commit = rw.parseCommit(current.commitId());
        Ref targetRef = repo.exactRef(target);
        // Later pushes are squashed onto the target: anything below this commit that the target
        // lacks (another open Change) would be brought into this one.
        if (commit.getParentCount() != 1
            || targetRef == null
            || !rw.isMergedInto(commit.getParent(0), rw.parseCommit(targetRef.getObjectId()))) {
          throw new ResourceConflictException(
              "the current patch set is a merge or is not based on " + target + "; rebase it");
        }
        // As SubmitGuard: this submit type only fast-forwards a branch review, so a patch set
        // behind the target would be blocked at Submit as soon as it is attached.
        if (changeDataFactory.create(notes).submitTypeRecord().type == SubmitType.MERGE_IF_NECESSARY
            && !commit.getParent(0).equals(targetRef.getObjectId())) {
          throw new ResourceConflictException(
              "the current patch set is not based on the tip of " + target + "; rebase it");
        }
        tip = commit.copy();
        adopted = current.id();
        // The state below says SYNCED: only true if a push of this commit would be accepted too
        // (not empty, no conflict with the target).
        try (ObjectInserter ins = repo.newObjectInserter()) {
          SquashPlanner.Plan plan =
              SquashPlanner.plan(
                  repo,
                  ins,
                  tip,
                  targetRef.getObjectId(),
                  new SquashPlanner.Limits(settings.maxCommits()));
          if (!plan.ok()) {
            throw new ResourceConflictException(
                "the current patch set cannot be reviewed as a branch on "
                    + target
                    + " ("
                    + plan.outcome()
                    + "); rebase it");
          }
        }

        // The Change is not covered by the branch lock: if it changed since it was checked (moved,
        // made private, closed, new patch set), start over rather than attach to stale facts.
        if (!notesFactory
            .createChecked(project, rsrc.getId())
            .getMetaId()
            .equals(notes.getMetaId())) {
          throw new ResourceConflictException("the Change was updated meanwhile; try again");
        }
        BranchInput create = new BranchInput();
        create.revision = tip.name();
        // Gerrit's Create Branch: project state, create permission, ref validators, events.
        gApi.projects().name(project.get()).branch(ref).create(create);

        Lifecycle lc = new Lifecycle();
        lc.id = UUID.randomUUID().toString();
        lc.project = project.get();
        lc.sourceRef = ref;
        lc.createdOn = Instant.now().toString();
        lc.targetRef = target;
        lc.targetPinned = pinned ? true : null;
        lc.changeNumber = number;
        lc.changeKey = change.getKey().get();
        lc.owner = user.getAccountId().get();
        lc.lastActor = lc.owner;
        lc.syncState = Lifecycle.SyncState.SYNCED;
        lc.lastSourceId = tip.name();
        lc.observedSourceId = tip.name();
        lc.lastTargetId = commit.getParent(0).name();
        lc.lastSyntheticCommit = tip.name();
        lc.lastSyntheticPatchSet = current.number();
        lc.text.subjectOwner = TextOwnership.Owner.USER;
        lc.text.bodyOwner = TextOwnership.Owner.USER;
        ChangeLink link = new ChangeLink();
        link.lifecycleId = lc.id;
        link.sourceRef = ref;
        link.changeKey = lc.changeKey;
        // Lifecycle first: a link without its lifecycle would block Submit of the Change for
        // good, while a lifecycle without link can be closed again.
        ObjectId saved;
        try {
          saved =
              store.saveLifecycle(repo, project, lc, previous.refId(), "adopt change " + number);
        } catch (Exception e) {
          throw new ResourceConflictException(
              ref + " was created but not attached to the Change; delete it and try again", e);
        }
        try {
          store.saveLink(repo, project, number, link, ObjectId.zeroId());
        } catch (Exception e) {
          // Never attached (for example another branch was attached to the Change first): the
          // closed lifecycle must not report this branch as in sync with the Change.
          lc.status = Lifecycle.Status.CLOSED;
          lc.syncState = Lifecycle.SyncState.FAILED;
          // No Change number: status shows this error to readers of the branch.
          lc.lastError = "the branch could not be attached to its Change";
          lc.changeNumber = 0;
          lc.lastSyntheticPatchSet = 0;
          try {
            store.saveLifecycle(repo, project, lc, saved, "adoption of " + number + " failed");
          } catch (Exception close) {
            e.addSuppressed(close);
          }
          throw new ResourceConflictException(
              ref + " was created but not attached to the Change; delete it and use another name",
              e);
        }
      } finally {
        lock.unlock();
      }
    }
    // A patch set uploaded while the branch was being attached was not seen by EditListener (no
    // link yet): handle it now as that listener would, as an edit by its uploader.
    PatchSet now = notesFactory.createChecked(project, rsrc.getId()).getCurrentPatchSet();
    if (!now.id().equals(adopted) && configLoader.load(project).syncEditsToBranch(ref)) {
      executor.submit(
          project, ref, now.uploader(), SyncService.Trigger.EDIT, SyncService.Options.NONE);
    }
    log.atInfo().log(
        "branch-review adopt project=%s ref=%s actor=%d change=%d",
        project, ref, user.getAccountId().get(), number);
    String message =
        "Created source branch "
            + ref.substring(RefNames.REFS_HEADS.length())
            + " at "
            + tip.abbreviate(7).name()
            + "; pushes of this branch now update this Change (branch-review).";
    // A plain change message, as DeleteSourceBranch posts: a review reply would also touch the
    // attention set and the CC list.
    try (RefUpdateContext ctx = RefUpdateContext.open(RefUpdateType.CHANGE_MODIFICATION);
        BatchUpdate bu = batchUpdateFactory.create(project, user, TimeUtil.now())) {
      bu.addOp(
          rsrc.getId(),
          new BatchUpdateOp() {
            @Override
            public boolean updateChange(ChangeContext ctx) {
              messages.setChangeMessage(ctx.getUpdate(adopted), message, null);
              return true;
            }
          });
      bu.execute();
    } catch (Exception e) {
      // The branch is attached; only its note on the Change is missing.
      log.atWarning().withCause(e).log("cannot post adoption message on %d", number);
    }
    Output o = new Output();
    o.ref = ref;
    o.commit = tip.name();
    return Response.ok(o);
  }

  /** The enabled configuration of the project, or why this Change cannot get a source branch. */
  private BranchReviewConfig check(Repository repo, ChangeResource rsrc, ChangeNotes notes)
      throws Exception {
    if (settings.emergencyDisabled()) {
      throw new ResourceConflictException("branch-review is disabled");
    }
    // Again on the notes read under the lock: the Change may have moved to a hidden branch.
    if (!permissionBackend.user(rsrc.getUser()).change(notes).test(ChangePermission.READ)) {
      throw new ResourceNotFoundException("Not found: " + rsrc.getId());
    }
    Change change = notes.getChange();
    if (!change.isNew()) {
      throw new ResourceConflictException("the Change is closed");
    }
    // refs/meta/config and the like are never reviewed as branches (Submit checks them apart).
    if (!BranchReviewConfig.isOrdinaryBranch(change.getDest().branch())) {
      throw new ResourceConflictException("the Change does not target an ordinary branch");
    }
    // Submit of a branch review refuses this submit type: the Change could never be submitted.
    if (changeDataFactory.create(notes).submitTypeRecord().type == SubmitType.MERGE_ALWAYS) {
      throw new ResourceConflictException("submit type MERGE_ALWAYS is not supported");
    }
    // The branch is readable by everyone who can read the ref, unlike a private Change.
    if (change.isPrivate()) {
      throw new ResourceConflictException("the Change is private");
    }
    BranchReviewConfig cfg = configLoader.load(rsrc.getProject());
    if (!cfg.isEnabled()) {
      throw new ResourceConflictException("branch-review is not enabled for this project");
    }
    if (store.loadLink(repo, rsrc.getId().get()).exists()) {
      throw new ResourceConflictException("the Change already has a source branch");
    }
    // Pushes of the branch upload patch sets as the pusher: whoever attaches it must be able to.
    permissionBackend.user(rsrc.getUser()).change(notes).check(ChangePermission.ADD_PATCH_SET);
    return cfg;
  }
}
