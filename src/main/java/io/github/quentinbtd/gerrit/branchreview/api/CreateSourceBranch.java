// Copyright (C) 2026 The branch-review Authors
// SPDX-License-Identifier: Apache-2.0

package io.github.quentinbtd.gerrit.branchreview.api;

import com.google.common.flogger.FluentLogger;
import com.google.gerrit.entities.Change;
import com.google.gerrit.entities.PatchSet;
import com.google.gerrit.entities.Project;
import com.google.gerrit.entities.RefNames;
import com.google.gerrit.extensions.api.GerritApi;
import com.google.gerrit.extensions.api.changes.NotifyHandling;
import com.google.gerrit.extensions.api.changes.ReviewInput;
import com.google.gerrit.extensions.api.projects.BranchInput;
import com.google.gerrit.extensions.restapi.AuthException;
import com.google.gerrit.extensions.restapi.BadRequestException;
import com.google.gerrit.extensions.restapi.ResourceConflictException;
import com.google.gerrit.extensions.restapi.Response;
import com.google.gerrit.extensions.restapi.RestApiException;
import com.google.gerrit.extensions.restapi.RestModifyView;
import com.google.gerrit.extensions.webui.UiAction;
import com.google.gerrit.server.IdentifiedUser;
import com.google.gerrit.server.change.ChangeResource;
import com.google.gerrit.server.git.GitRepositoryManager;
import com.google.gerrit.server.notedb.ChangeNotes;
import com.google.gerrit.server.permissions.ChangePermission;
import com.google.gerrit.server.permissions.PermissionBackend;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import io.github.quentinbtd.gerrit.branchreview.config.BranchReviewConfig;
import io.github.quentinbtd.gerrit.branchreview.config.ProjectConfigLoader;
import io.github.quentinbtd.gerrit.branchreview.config.ServerSettings;
import io.github.quentinbtd.gerrit.branchreview.state.ChangeLink;
import io.github.quentinbtd.gerrit.branchreview.state.Lifecycle;
import io.github.quentinbtd.gerrit.branchreview.state.StateStore;
import io.github.quentinbtd.gerrit.branchreview.sync.SyncService;
import io.github.quentinbtd.gerrit.branchreview.text.TextOwnership;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;

/**
 * {@code POST /changes/{id}/branch-review~create-source-branch}, body {@code {"branch":
 * "feature/x"}}: creates a source branch at the current patch set of an open Change that has none
 * (an ordinary Gerrit Change) and makes it the review of that branch, so that later pushes of the
 * branch add patch sets to this Change. The branch is created by Gerrit's Create Branch (its
 * permissions and validators apply). The commit message stays the user's: it is never regenerated.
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

  @Inject
  CreateSourceBranch(
      GitRepositoryManager repoManager,
      StateStore store,
      SyncService syncService,
      PermissionBackend permissionBackend,
      ServerSettings settings,
      ChangeNotes.Factory notesFactory,
      GerritApi gApi,
      ProjectConfigLoader configLoader) {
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
    ObjectId tip;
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
        if (pinned && store.isReviewedSource(repo, cfg, target)) {
          throw new ResourceConflictException(
              "the Change targets a source branch reviewed by branch-review");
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
        tip = commit.copy();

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
        try {
          store.saveLink(repo, project, number, link, ObjectId.zeroId());
          store.saveLifecycle(repo, project, lc, previous.refId(), "adopt change " + number);
        } catch (Exception e) {
          throw new ResourceConflictException(
              ref + " was created but not attached to the Change; delete it and try again", e);
        }
      } finally {
        lock.unlock();
      }
    }
    log.atInfo().log(
        "branch-review adopt project=%s ref=%s actor=%d change=%d",
        project, ref, user.getAccountId().get(), number);
    try {
      ReviewInput message =
          ReviewInput.create()
              .message(
                  "Created source branch "
                      + ref.substring(RefNames.REFS_HEADS.length())
                      + " at "
                      + tip.abbreviate(7).name()
                      + "; pushes of this branch now update this Change (branch-review).");
      message.notify = NotifyHandling.NONE;
      gApi.changes().id(project.get(), number).current().review(message);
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
    if (!notes.getChange().isNew()) {
      throw new ResourceConflictException("the Change is closed");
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
