// Copyright (C) 2026 The branch-review Authors
// SPDX-License-Identifier: Apache-2.0

package io.github.quentinbtd.gerrit.branchreview.api;

import com.google.common.flogger.FluentLogger;
import com.google.gerrit.entities.Change;
import com.google.gerrit.entities.Project;
import com.google.gerrit.entities.RefNames;
import com.google.gerrit.extensions.api.GerritApi;
import com.google.gerrit.extensions.restapi.AuthException;
import com.google.gerrit.extensions.restapi.BadRequestException;
import com.google.gerrit.extensions.restapi.ResourceConflictException;
import com.google.gerrit.extensions.restapi.ResourceNotFoundException;
import com.google.gerrit.extensions.restapi.Response;
import com.google.gerrit.extensions.restapi.RestApiException;
import com.google.gerrit.extensions.restapi.RestModifyView;
import com.google.gerrit.extensions.restapi.RestReadView;
import com.google.gerrit.extensions.webui.UiAction;
import com.google.gerrit.server.CurrentUser;
import com.google.gerrit.server.IdentifiedUser;
import com.google.gerrit.server.change.ChangeResource;
import com.google.gerrit.server.config.GerritServerConfig;
import com.google.gerrit.server.git.GitRepositoryManager;
import com.google.gerrit.server.notedb.ChangeNotes;
import com.google.gerrit.server.permissions.ChangePermission;
import com.google.gerrit.server.permissions.PermissionBackend;
import com.google.gerrit.server.permissions.PermissionBackendException;
import com.google.gerrit.server.permissions.RefPermission;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import io.github.quentinbtd.gerrit.branchreview.config.BranchReviewConfig;
import io.github.quentinbtd.gerrit.branchreview.config.ProjectConfigLoader;
import io.github.quentinbtd.gerrit.branchreview.config.ServerSettings;
import io.github.quentinbtd.gerrit.branchreview.state.ChangeLink;
import io.github.quentinbtd.gerrit.branchreview.state.Lifecycle;
import io.github.quentinbtd.gerrit.branchreview.state.StateStore;
import io.github.quentinbtd.gerrit.branchreview.sync.SyncResult;
import io.github.quentinbtd.gerrit.branchreview.sync.SyncService;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;
import java.util.function.Supplier;
import org.eclipse.jgit.errors.MissingObjectException;
import org.eclipse.jgit.lib.Config;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevWalk;

/**
 * {@code POST /changes/{id}/branch-review~change-target}: moves an open branch-review Change to
 * another existing branch and pins the review to it, so that later pushes of the source branch are
 * squashed onto that branch whatever branch-review.config routes it to. The move itself is Gerrit's
 * Move Change (its permissions apply); a new patch set is then computed against the new target.
 */
@Singleton
public class ChangeTarget
    implements RestModifyView<ChangeResource, ChangeTarget.Input>, UiAction<ChangeResource> {
  private static final FluentLogger log = FluentLogger.forEnclosingClass();

  public static class Input {
    public String branch;
  }

  public static class Output {
    public String sourceRef;
    public String target;
    public String result;
    public Integer patchSet;
    public List<String> messages;
  }

  private record Review(Lifecycle lc, ObjectId stateId) {}

  private final GitRepositoryManager repoManager;
  private final StateStore store;
  private final SyncService syncService;
  private final PermissionBackend permissionBackend;
  private final ServerSettings settings;
  private final ChangeNotes.Factory notesFactory;
  private final GerritApi gApi;
  private final ProjectConfigLoader configLoader;
  private final boolean moveEnabled;
  private final BranchStatus branchStatus;

  @Inject
  ChangeTarget(
      GitRepositoryManager repoManager,
      StateStore store,
      SyncService syncService,
      PermissionBackend permissionBackend,
      ServerSettings settings,
      ChangeNotes.Factory notesFactory,
      GerritApi gApi,
      ProjectConfigLoader configLoader,
      @GerritServerConfig Config serverConfig,
      BranchStatus branchStatus) {
    this.repoManager = repoManager;
    this.store = store;
    this.syncService = syncService;
    this.permissionBackend = permissionBackend;
    this.settings = settings;
    this.notesFactory = notesFactory;
    this.gApi = gApi;
    this.configLoader = configLoader;
    // Gerrit's own switch for Move Change, which this action relies on.
    this.moveEnabled = serverConfig.getBoolean("change", null, "move", true);
    this.branchStatus = branchStatus;
  }

  @Override
  public Description getDescription(ChangeResource rsrc) {
    Description d = new Description().setLabel("Change target branch").setVisible(false);
    if (!rsrc.getUser().isIdentifiedUser()) {
      return d;
    }
    try (Repository repo = repoManager.openRepository(rsrc.getProject())) {
      Review r = resolve(repo, rsrc, rsrc.getChange());
      // Gerrit's Move needs ABANDON on the Change; the destination is checked when applied.
      return d.setTitle("Review " + r.lc().sourceRef + " against another branch")
          .setVisible(rsrc.permissions().test(ChangePermission.ABANDON));
    } catch (RestApiException | RuntimeException e) {
      return d; // Not applicable: no button.
    } catch (Exception e) {
      log.atWarning().withCause(e).log("cannot describe change-target");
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
    String target = RefNames.fullName(in.branch.trim());
    // Validated before any lookup: a file-backed ref store resolves names as paths.
    if (!target.startsWith(RefNames.REFS_HEADS) || !Repository.isValidRefName(target)) {
      throw new BadRequestException(target + " is not a branch");
    }
    IdentifiedUser user = rsrc.getUser().asIdentifiedUser();
    Project.NameKey project = rsrc.getProject();
    int number = rsrc.getId().get();
    String sourceRef;
    try (Repository repo = repoManager.openRepository(project)) {
      sourceRef = resolve(repo, rsrc, rsrc.getChange()).lc().sourceRef;
      Lock lock = syncService.lockFor(project, sourceRef);
      if (!lock.tryLock(settings.pushWaitSeconds(), TimeUnit.SECONDS)) {
        throw new ResourceConflictException(sourceRef + " is being synchronized; try again");
      }
      try {
        // Again under the branch lock: a push may have been synchronized meanwhile.
        Change change = notesFactory.createChecked(project, rsrc.getId()).getChange();
        Review r = resolve(repo, rsrc, change);
        Lifecycle lc = r.lc();
        checkTarget(repo, rsrc, change, lc, target);
        // Gerrit's Move checks these again; checking first keeps refused requests from writing
        // lifecycle state.
        permissionBackend.user(user).change(rsrc.getNotes()).check(ChangePermission.ABANDON);
        // State first: undoing the plugin's own write never depends on the user's permissions,
        // unlike moving the Change back. FAILED blocks Submit of the patch set computed against
        // the old target and makes recovery recompute it if this request stops before the sync.
        // An untouched copy to restore if Gerrit refuses the move.
        Lifecycle original = store.loadLifecycle(repo, sourceRef).value();
        lc.targetRef = target;
        lc.targetPinned = true;
        lc.targetUnverified = true;
        lc.syncState = Lifecycle.SyncState.FAILED;
        // No branch name: the error is shown to whoever sees the Change, maybe not the target.
        lc.lastError = "target changed from the change page; the patch set is not recomputed yet";
        lc.nextAttemptAfter = null;
        lc.attempts = 0; // A new target gets a full recovery budget.
        lc.lastActor = user.getAccountId().get();
        ObjectId saved =
            store.saveLifecycle(repo, project, lc, r.stateId(), "target changed to " + target);
        try {
          // Gerrit's Move checks its own permissions (ABANDON here, CREATE_CHANGE on the target).
          gApi.changes().id(project.get(), number).move(target);
        } catch (Exception e) {
          switch (afterMoveError(
              target,
              () ->
                  notesFactory
                      .createChecked(project, rsrc.getId())
                      .getChange()
                      .getDest()
                      .branch())) {
            case CONTINUE ->
                log.atWarning().withCause(e).log("move of change %d reported an error", number);
            case KEEP_PIN_AND_FAIL -> throw e;
            case RESTORE_AND_FAIL -> {
              try {
                store.saveLifecycle(
                    repo, project, original, saved, "target change to " + target + " failed");
              } catch (Exception restore) {
                e.addSuppressed(restore);
              }
              throw e;
            }
          }
        }
      } finally {
        lock.unlock();
      }
    }
    // Recompute the squash against the new target (a manual sync refreshes when it moved).
    // On the bounded executor; if it is busy or slow, recovery finishes it (the state is FAILED).
    SyncResult s =
        branchStatus.runManual(project, sourceRef, user.getAccountId(), SyncService.Options.NONE);
    Output o = new Output();
    o.sourceRef = sourceRef;
    o.target = target;
    String now;
    try (Repository repo = repoManager.openRepository(project)) {
      Lifecycle lc = store.loadLifecycle(repo, sourceRef).value();
      now = lc == null ? null : lc.targetRef;
    }
    if (!target.equals(now)) {
      // Another target change came in before this one's sync ran: its result is not this one's.
      o.result = "superseded";
      o.messages = List.of("the target was changed again meanwhile; reload the Change");
      return Response.ok(o);
    }
    o.result = s.kind().metric();
    o.patchSet = s.patchSet() > 0 ? s.patchSet() : null;
    o.messages = s.render();
    return Response.ok(o);
  }

  private static boolean contains(Repository repo, ObjectId tip, String commit) throws IOException {
    try (RevWalk rw = new RevWalk(repo)) {
      return rw.isMergedInto(rw.parseCommit(ObjectId.fromString(commit)), rw.parseCommit(tip));
    } catch (MissingObjectException e) {
      return false;
    }
  }

  /** What to do with the lifecycle written before Gerrit's Move, when the move throws. */
  public enum AfterMoveError {
    /** The Change moved anyway (Gerrit failed after committing it): keep the pin, recompute. */
    CONTINUE,
    /**
     * Outcome unknown: keep the new target (FAILED, unverified) rather than a stale SYNCED state;
     * if the Change did not move, synchronization reports the mismatch.
     */
    KEEP_PIN_AND_FAIL,
    /** The Change stayed where it was: restore the previous lifecycle. */
    RESTORE_AND_FAIL
  }

  public static AfterMoveError afterMoveError(String target, Supplier<String> destination) {
    String now;
    try {
      now = destination.get();
    } catch (RuntimeException e) {
      return AfterMoveError.KEEP_PIN_AND_FAIL;
    }
    return target.equals(now) ? AfterMoveError.CONTINUE : AfterMoveError.RESTORE_AND_FAIL;
  }

  /**
   * {@code GET /changes/{id}/branch-review~change-target}: the branches this review can be moved to
   * now (short names, sorted), for the dialog's suggestions. Every branch passes the same checks as
   * the move itself, so nothing that would be refused is offered.
   */
  @Singleton
  public static class Candidates implements RestReadView<ChangeResource> {
    private final ChangeTarget target;

    @Inject
    Candidates(ChangeTarget target) {
      this.target = target;
    }

    @Override
    public Response<List<String>> apply(ChangeResource rsrc) throws Exception {
      return Response.ok(target.candidates(rsrc));
    }
  }

  List<String> candidates(ChangeResource rsrc) throws Exception {
    if (!rsrc.getUser().isIdentifiedUser()) {
      throw new AuthException("Authentication required");
    }
    try (Repository repo = repoManager.openRepository(rsrc.getProject())) {
      Change change = rsrc.getChange();
      Lifecycle lc = resolve(repo, rsrc, change).lc();
      rsrc.permissions().check(ChangePermission.ABANDON);
      List<String> out = new ArrayList<>();
      for (Ref ref : repo.getRefDatabase().getRefsByPrefix(RefNames.REFS_HEADS)) {
        try {
          checkTarget(repo, rsrc, change, lc, ref.getName());
          out.add(ref.getName().substring(RefNames.REFS_HEADS.length()));
        } catch (RestApiException e) {
          // Not a possible target: left out.
        }
      }
      Collections.sort(out);
      return out;
    }
  }

  /**
   * Why {@code target} cannot be this review's new target (a 404 for a branch the user cannot read,
   * a 409 otherwise), or nothing if it can. Shared by the move and the list of candidates.
   */
  private void checkTarget(
      Repository repo, ChangeResource rsrc, Change change, Lifecycle lc, String target)
      throws IOException, PermissionBackendException, RestApiException {
    Project.NameKey project = rsrc.getProject();
    CurrentUser user = rsrc.getUser();
    // Visibility first: other answers must not reveal a branch the user cannot read.
    Ref targetRef = repo.exactRef(target);
    if (targetRef == null
        || !permissionBackend.user(user).project(project).ref(target).test(RefPermission.READ)) {
      throw new ResourceNotFoundException("branch " + target + " does not exist");
    }
    // The Change's own destination: after a native Move it differs from the lifecycle target,
    // and moving it back to that target must stay possible.
    if (target.equals(change.getDest().branch())) {
      throw new ResourceConflictException("the Change already targets " + target);
    }
    if (target.equals(lc.sourceRef)) {
      throw new ResourceConflictException(target + " is the source branch of this review");
    }
    // Same rule as when the review was created: a branch reused after a submit is only
    // reviewed against a branch that contains that submit, or the squash would include it.
    if (lc.previousMergedCommit != null
        && !contains(repo, targetRef.getObjectId(), lc.previousMergedCommit)) {
      throw new ResourceConflictException(
          target + " does not contain the previous submit of this branch");
    }
    if (store.isReviewedSource(repo, configLoader.load(project), target)) {
      throw new ResourceConflictException(
          target + " is a source branch reviewed by branch-review, not a target");
    }
    // Gerrit's Move checks this again; checking first keeps refused requests from writing state.
    permissionBackend.user(user).project(project).ref(target).check(RefPermission.CREATE_CHANGE);
  }

  /** The active review of this Change, or why the action does not apply. */
  private Review resolve(Repository repo, ChangeResource rsrc, Change change) throws Exception {
    if (settings.emergencyDisabled()) {
      throw new ResourceConflictException("branch-review is disabled");
    }
    if (!change.isNew()) {
      throw new ResourceConflictException("the Change is closed");
    }
    StateStore.Loaded<ChangeLink> link = store.loadLink(repo, rsrc.getId().get());
    if (!link.exists()) {
      throw new ResourceNotFoundException("not a branch-review Change");
    }
    String ref = link.value().sourceRef;
    if (!permissionBackend
        .user(rsrc.getUser())
        .project(rsrc.getProject())
        .ref(ref)
        .test(RefPermission.READ)) {
      throw new ResourceNotFoundException("not a branch-review Change");
    }
    StateStore.Loaded<Lifecycle> loaded = store.loadLifecycle(repo, ref);
    Lifecycle lc = loaded.value();
    if (lc == null || !lc.isActive() || !lc.id.equals(link.value().lifecycleId)) {
      throw new ResourceConflictException(ref + " now belongs to another review");
    }
    BranchReviewConfig cfg = configLoader.load(rsrc.getProject());
    if (!cfg.isEnabled()) {
      throw new ResourceConflictException("branch-review is not enabled for this project");
    }
    // The new patch set is computed from the source branch: it must still be reviewed and exist.
    if (!cfg.isEligibleSource(ref)) {
      throw new ResourceConflictException(ref + " is no longer reviewed by branch-review");
    }
    if (repo.exactRef(ref) == null || lc.syncState == Lifecycle.SyncState.SOURCE_DELETED) {
      // A recreated branch must be continued explicitly (sync --resume), never implicitly here.
      throw new ResourceConflictException(ref + " no longer exists or was deleted and recreated");
    }
    if (lc.pending != null) {
      throw new ResourceConflictException("a synchronization of " + ref + " is in progress");
    }
    if (!cfg.allowTargetChange(ref)) {
      throw new ResourceConflictException(
          "changing the target branch is disabled (allowTargetChange = false)");
    }
    if (!moveEnabled) {
      throw new ResourceConflictException(
          "changing the target branch needs Move Change, disabled on this server (change.move)");
    }
    return new Review(lc, loaded.refId());
  }
}
