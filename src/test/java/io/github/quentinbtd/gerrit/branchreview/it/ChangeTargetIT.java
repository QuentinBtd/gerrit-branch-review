// Copyright (C) 2026 The branch-review Authors
// SPDX-License-Identifier: Apache-2.0

package io.github.quentinbtd.gerrit.branchreview.it;

import static com.google.common.truth.Truth.assertThat;
import static com.google.common.truth.Truth.assertWithMessage;
import static com.google.gerrit.acceptance.testsuite.project.TestProjectUpdate.block;
import static com.google.gerrit.testing.GerritJUnit.assertThrows;

import com.google.gerrit.acceptance.RestResponse;
import com.google.gerrit.acceptance.RestSession;
import com.google.gerrit.acceptance.TestAccount;
import com.google.gerrit.acceptance.config.GerritConfig;
import com.google.gerrit.acceptance.testsuite.request.RequestScopeOperations;
import com.google.gerrit.entities.Permission;
import com.google.gerrit.extensions.api.changes.ReviewInput;
import com.google.gerrit.extensions.api.projects.BranchInput;
import com.google.gerrit.extensions.client.ListChangesOption;
import com.google.gerrit.extensions.common.ChangeInfo;
import com.google.gerrit.extensions.restapi.ResourceConflictException;
import com.google.gerrit.server.group.SystemGroupBackend;
import com.google.inject.Inject;
import io.github.quentinbtd.gerrit.branchreview.api.ChangeTarget;
import io.github.quentinbtd.gerrit.branchreview.api.PostSync;
import io.github.quentinbtd.gerrit.branchreview.state.Lifecycle;
import io.github.quentinbtd.gerrit.branchreview.sync.SyncService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.locks.Lock;
import org.eclipse.jgit.internal.storage.dfs.InMemoryRepository;
import org.eclipse.jgit.junit.TestRepository;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.junit.Before;
import org.junit.Test;

public class ChangeTargetIT extends AbstractBranchReviewIT {
  private static final String FEATURE = "refs/heads/feature/retarget";
  private static final String STABLE = "refs/heads/stable";
  private static final String ACTION = "branch-review~change-target";

  @Inject private RequestScopeOperations requestScopeOperations;

  private TestRepository<InMemoryRepository> repo;
  private int number;

  @Before
  public void pushFeatureBranch() throws Exception {
    enable();
    // A release branch cut from master, which then moves on.
    gApi.projects().name(project.get()).branch(STABLE).create(new BranchInput());
    serverCommit(STABLE, "stable.txt", "stable\n");
    repo = cloneAs(user);
    commits(repo, "a", 2);
    assertOk(push(repo, FEATURE), FEATURE);
    number = onlyChange();
  }

  private ChangeInfo change() throws Exception {
    return gApi.changes().id(project.get(), number).get(ListChangesOption.ALL_REVISIONS);
  }

  private boolean offered() throws Exception {
    var actions =
        gApi.changes().id(project.get(), number).get(ListChangesOption.CHANGE_ACTIONS).actions;
    return actions != null && actions.containsKey(ACTION);
  }

  private RestResponse retarget(RestSession session, String branch) throws Exception {
    ChangeTarget.Input in = new ChangeTarget.Input();
    in.branch = branch;
    return session.post("/changes/" + number + "/" + ACTION, in);
  }

  private ObjectId lifecycleRef() throws Exception {
    try (Repository r = repoManager.openRepository(project)) {
      return stateStore.loadLifecycle(r, FEATURE).refId();
    }
  }

  private ObjectId currentParent() throws Exception {
    return ObjectId.fromString(
        gApi.changes().id(project.get(), number).current().commit(false).parents.get(0).commit);
  }

  @Test
  public void movesTheReviewAndRecomputesItAgainstTheNewTarget() throws Exception {
    requestScopeOperations.setApiUser(user.id());
    assertThat(offered()).isTrue();
    requestScopeOperations.setApiUser(admin.id());

    RestResponse r = retarget(userRestSession, "stable");
    r.assertOK();
    assertThat(r.getEntityContent()).contains("\"result\":\"updated\"");

    assertThat(change().branch).isEqualTo("stable");
    assertThat(change().revisions).hasSize(2);
    assertThat(currentParent()).isEqualTo(refValue(STABLE));
    Lifecycle lc = lifecycle(FEATURE);
    assertThat(lc.targetRef).isEqualTo(STABLE);
    assertThat(lc.targetPinned).isTrue();
    assertThat(lc.syncState).isEqualTo(Lifecycle.SyncState.SYNCED);
  }

  @Test
  public void laterPushesAndSubmitFollowThePinnedTarget() throws Exception {
    ObjectId master = refValue("refs/heads/master");
    retarget(userRestSession, "refs/heads/stable").assertOK();

    commits(repo, "b", 1);
    assertOk(push(repo, FEATURE), FEATURE);
    assertThat(change().revisions).hasSize(3);
    assertThat(lifecycle(FEATURE).syncState).isEqualTo(Lifecycle.SyncState.SYNCED);
    assertThat(currentParent()).isEqualTo(refValue(STABLE));

    approveAndSubmit(number);
    assertThat(fileAt(refValue(STABLE), "b/file1.txt")).isEqualTo("b content 1\n");
    assertThat(refValue("refs/heads/master")).isEqualTo(master);

    // Reusing the branch name: the next review targets master, which lacks the submitted commit,
    // so no reset onto stable (that would bring stable's history into it) is suggested.
    waitFor(() -> lifecycle(FEATURE).status == Lifecycle.Status.MERGED);
    commits(repo, "more", 1);
    String out = joined(push(repo, FEATURE));
    assertThat(out).contains("already submitted");
    assertThat(out).doesNotContain("origin/stable");
    assertThat(out).doesNotContain("merge");
    assertThat(out).contains("Start a new branch from refs/heads/master");
    assertThat(out).contains("cherry-pick");

    // Rebuilt from the submitted stable tip, it contains the commit but would bring stable's
    // other changes into a review against master: refused the same way.
    repo.git()
        .fetch()
        .setRemote("origin")
        .setRefSpecs("+" + STABLE + ":refs/remotes/origin/stable")
        .call();
    repo.reset(refValue(STABLE));
    commits(repo, "rebuilt", 1);
    out = joined(push(repo, "HEAD:" + FEATURE, true));
    assertThat(out).contains("Start a new branch from refs/heads/master");
    assertThat(changes()).hasSize(1);

    // A target the pusher cannot read is not named.
    projectOperations
        .project(project)
        .forUpdate()
        .add(
            block(Permission.READ)
                .ref("refs/heads/master")
                .group(SystemGroupBackend.REGISTERED_USERS))
        .update();
    commits(repo, "again", 1);
    out = joined(push(repo, FEATURE));
    assertThat(out).contains("not allowed to create a review for the configured target branch");
    assertThat(out).doesNotContain("refs/heads/master");
    assertThat(out).doesNotContain("cherry-pick");
  }

  @Test
  public void refusesAnInvalidBranchName() throws Exception {
    retarget(userRestSession, "../../config").assertBadRequest();
    retarget(userRestSession, "a..b").assertBadRequest();
    assertThat(change().branch).isEqualTo("master");
  }

  @Test
  public void refusesAnUnknownBranch() throws Exception {
    retarget(userRestSession, "nope").assertNotFound();
    assertThat(change().branch).isEqualTo("master");
  }

  @Test
  public void refusesTheCurrentTarget() throws Exception {
    retarget(userRestSession, "master").assertConflict();
    retarget(userRestSession, "feature/retarget").assertConflict();
    // Another reviewed source branch is not a target either.
    gApi.projects()
        .name(project.get())
        .branch("refs/heads/feature/other")
        .create(new BranchInput());
    RestResponse r = retarget(userRestSession, "feature/other");
    r.assertConflict();
    assertThat(r.getEntityContent()).contains("source branch reviewed by branch-review");
    // So is a branch reviewed before, whose abandoned review can still delete it.
    String old = "refs/heads/bugfix/old";
    assertOk(push(repo, old), old);
    gApi.changes().id(project.get(), lifecycle(old).changeNumber).abandon();
    setConfig(DEFAULT_CONFIG.replace("sourceBranchPattern = refs/heads/bugfix/*\n", ""));
    retarget(userRestSession, "bugfix/old").assertConflict();
    assertThat(change().revisions).hasSize(1);
  }

  @Test
  public void notOfferedOnAClosedChange() throws Exception {
    gApi.changes().id(project.get(), number).abandon();
    assertThat(offered()).isFalse();
    retarget(adminRestSession, "stable").assertConflict();
  }

  @Test
  public void refusedWithoutMovePermission() throws Exception {
    // Not the owner: no ABANDON on the Change, so Gerrit's Move refuses.
    TestAccount other = accountCreator.user2();
    requestScopeOperations.setApiUser(other.id());
    assertThat(offered()).isFalse();
    requestScopeOperations.setApiUser(admin.id());
    ObjectId state = lifecycleRef();
    retarget(server.createRestSession(other), "stable").assertForbidden();
    // Refused before any state write.
    assertThat(lifecycleRef()).isEqualTo(state);
    assertThat(change().branch).isEqualTo("master");
    // The state saved before the refused move is restored.
    Lifecycle lc = lifecycle(FEATURE);
    assertThat(lc.targetRef).isEqualTo("refs/heads/master");
    assertThat(lc.targetPinned).isNull();
    assertThat(lc.syncState).isEqualTo(Lifecycle.SyncState.SYNCED);
    assertThat(lc.targetUnverified).isNull();
    assertThat(lc.lastActor).isEqualTo(user.id().get());
  }

  @Test
  public void notOfferedWhenDisabledInTheConfiguration() throws Exception {
    setConfig(DEFAULT_CONFIG + "  allowTargetChange = false\n");
    assertThat(offered()).isFalse();
    RestResponse r = retarget(userRestSession, "stable");
    r.assertConflict();
    assertThat(r.getEntityContent()).contains("allowTargetChange = false");
    assertThat(change().branch).isEqualTo("master");
  }

  @Test
  @GerritConfig(name = "change.move", value = "false")
  public void notOfferedWhenMoveChangeIsDisabled() throws Exception {
    assertThat(offered()).isFalse();
    RestResponse r = retarget(userRestSession, "stable");
    r.assertConflict();
    assertThat(r.getEntityContent()).contains("change.move");
  }

  @Test
  public void aConflictOnTheNewTargetIsReportedAndBlocksSubmit() throws Exception {
    serverCommit(STABLE, "a/file1.txt", "conflicting\n");

    RestResponse r = retarget(userRestSession, "stable");
    r.assertOK();
    assertThat(r.getEntityContent()).contains("\"result\":\"not_synchronized\"");
    assertThat(change().branch).isEqualTo("stable");
    assertThat(lifecycle(FEATURE).syncState).isNotEqualTo(Lifecycle.SyncState.SYNCED);

    // The patch set computed against master must not be submitted to stable.
    var api = gApi.changes().id(project.get(), number);
    api.setReadyForReview();
    api.current().review(ReviewInput.approve());
    assertThrows(ResourceConflictException.class, () -> api.current().submit());

    // Deleting the source does not make the patch set computed against master submittable, even
    // with a submit type that would apply it onto stable.
    setSubmitType(com.google.gerrit.extensions.client.SubmitType.CHERRY_PICK);
    gApi.projects().name(project.get()).branch(FEATURE).delete();
    syncViaRest(admin, FEATURE, new PostSync.Input());
    Lifecycle lc = lifecycle(FEATURE);
    assertThat(lc.syncState).isEqualTo(Lifecycle.SyncState.SOURCE_DELETED);
    assertThat(lc.targetUnverified).isTrue();
    var e = assertThrows(ResourceConflictException.class, () -> api.current().submit());
    assertThat(e).hasMessageThat().contains("not recomputed");
  }

  @Test
  public void refusedWhenTheSourceIsNoLongerReviewed() throws Exception {
    setConfig(DEFAULT_CONFIG.replace("sourceBranchPattern = refs/heads/feature/*\n", ""));
    assertThat(offered()).isFalse();
    RestResponse r = retarget(userRestSession, "stable");
    r.assertConflict();
    assertThat(r.getEntityContent()).contains("no longer reviewed");
    assertThat(change().branch).isEqualTo("master");
  }

  @Test
  public void refusedWhenTheSourceWasDeleted() throws Exception {
    gApi.projects().name(project.get()).branch(FEATURE).delete();
    assertThat(offered()).isFalse();
    RestResponse r = retarget(userRestSession, "stable");
    r.assertConflict();
    assertThat(r.getEntityContent()).contains("no longer exists");
    assertThat(change().branch).isEqualTo("master");

    // Recreated under the same name: still refused, it must be resumed explicitly.
    syncViaRest(admin, FEATURE, new PostSync.Input());
    gApi.projects().name(project.get()).branch(FEATURE).create(new BranchInput());
    retarget(userRestSession, "stable").assertConflict();
    assertThat(change().branch).isEqualTo("master");
  }

  @Test
  public void refusedWhileASynchronizationIsReserved() throws Exception {
    try (Repository r = repoManager.openRepository(project)) {
      var loaded = stateStore.loadLifecycle(r, FEATURE);
      Lifecycle lc = loaded.value();
      lc.pending = new Lifecycle.Pending();
      stateStore.saveLifecycle(r, project, lc, loaded.refId(), "test reservation");
    }
    RestResponse r = retarget(userRestSession, "stable");
    r.assertConflict();
    assertThat(r.getEntityContent()).contains("in progress");
    assertThat(change().branch).isEqualTo("master");
  }

  @Test
  @GerritConfig(name = "plugin.branch-review.pushWaitSeconds", value = "1")
  public void refusedWhileTheBranchIsBusy() throws Exception {
    Lock lock = plugin.getSysInjector().getInstance(SyncService.class).lockFor(project, FEATURE);
    ExecutorService other = Executors.newSingleThreadExecutor();
    try {
      other.submit(lock::lock).get();
      RestResponse r = retarget(userRestSession, "stable");
      r.assertConflict();
      assertThat(r.getEntityContent()).contains("try again");
    } finally {
      other.submit(lock::unlock).get();
      other.shutdown();
    }
    assertThat(change().branch).isEqualTo("master");
  }

  @Test
  public void statusHidesAPinnedTargetTheCallerCannotRead() throws Exception {
    retarget(adminRestSession, "stable").assertOK();
    projectOperations
        .project(project)
        .forUpdate()
        .add(block(Permission.READ).ref(STABLE).group(SystemGroupBackend.REGISTERED_USERS))
        .update();
    String body = status(user, FEATURE).getEntityContent();
    assertThat(body).doesNotContain("refs/heads/stable");
  }

  @Test
  public void aMismatchDoesNotNameAPinnedTargetTheUserCannotRead() throws Exception {
    // A conflict leaves an error naming stable in the lifecycle.
    serverCommit(STABLE, "a/file1.txt", "conflicting\n");
    retarget(adminRestSession, "stable").assertOK();
    // The state a stop between the state write and the move leaves: the Change on master.
    gApi.changes().id(project.get(), number).move("master");
    projectOperations
        .project(project)
        .forUpdate()
        .add(block(Permission.READ).ref(STABLE).group(SystemGroupBackend.REGISTERED_USERS))
        .update();
    assertThat(status(user, FEATURE).getEntityContent()).doesNotContain("stable");
    // The hidden pin answers like any unreadable branch.
    retarget(userRestSession, "stable").assertNotFound();
    retarget(userRestSession, "nope").assertNotFound();

    commits(repo, "b", 1);
    String out = joined(push(repo, FEATURE));
    assertThat(out).contains("targets refs/heads/master instead of the branch its review targets");
    assertThat(out).doesNotContain("stable");
    assertThat(status(user, FEATURE).getEntityContent()).doesNotContain("stable");
  }

  @Test
  public void aMoverWhoCannotUploadLeavesTheReviewBlockedNotRetrying() throws Exception {
    // The admin may move the Change but not upload patch sets to it on stable.
    projectOperations
        .project(project)
        .forUpdate()
        .add(block(Permission.ADD_PATCH_SET).ref("refs/for/" + STABLE).group(adminGroupUuid()))
        .update();
    RestResponse r = retarget(adminRestSession, "stable");
    r.assertOK();
    assertThat(r.getEntityContent()).contains("not allowed to upload a patch set");
    Lifecycle lc = lifecycle(FEATURE);
    assertThat(lc.syncState).isEqualTo(Lifecycle.SyncState.BLOCKED);
    assertThat(lc.targetUnverified).isTrue();

    // The owner finishes it.
    syncViaRest(user, FEATURE, new PostSync.Input());
    lc = lifecycle(FEATURE);
    assertThat(lc.syncState).isEqualTo(Lifecycle.SyncState.SYNCED);
    assertThat(lc.targetUnverified).isNull();
    assertThat(currentParent()).isEqualTo(refValue(STABLE));
  }

  @Test
  public void aDeniedPushOfAnotherUserKeepsTheMoversRecovery() throws Exception {
    // A move whose recompute was left to recovery, as admin.
    try (Repository r = repoManager.openRepository(project)) {
      var loaded = stateStore.loadLifecycle(r, FEATURE);
      Lifecycle lc = loaded.value();
      lc.syncState = Lifecycle.SyncState.FAILED;
      lc.targetUnverified = true;
      lc.lastActor = admin.id().get();
      stateStore.saveLifecycle(r, project, lc, loaded.refId(), "test recovery");
    }
    // Another user may push the branch but not upload patch sets to the Change.
    projectOperations
        .project(project)
        .forUpdate()
        .add(
            block(Permission.ADD_PATCH_SET)
                .ref("refs/for/refs/heads/master")
                .group(SystemGroupBackend.REGISTERED_USERS))
        .update();
    TestAccount other = accountCreator.user2();
    TestRepository<InMemoryRepository> otherRepo = cloneAs(other);
    otherRepo.git().fetch().setRemote("origin").setRefSpecs("+" + FEATURE + ":" + FEATURE).call();
    otherRepo.reset(refValue(FEATURE));
    commits(otherRepo, "c", 1);
    assertThat(joined(push(otherRepo, FEATURE))).contains("not allowed to upload a patch set");

    Lifecycle lc = lifecycle(FEATURE);
    assertThat(lc.syncState).isEqualTo(Lifecycle.SyncState.FAILED);
    assertThat(lc.lastActor).isEqualTo(admin.id().get());
  }

  @Test
  public void aMoveGerritRefusesRestoresTheReview() throws Exception {
    // A Change with the same Change-Id on stable makes Gerrit's Move fail after our checks.
    String key = change().changeId;
    repo.git()
        .fetch()
        .setRemote("origin")
        .setRefSpecs("+" + STABLE + ":refs/remotes/origin/stable")
        .call();
    repo.reset(refValue(STABLE));
    repo.branch("HEAD")
        .commit()
        .message("duplicate\n\nChange-Id: " + key)
        .author(user.newIdent())
        .committer(user.newIdent())
        .add("dup.txt", "dup\n")
        .create();
    var pr = push(repo, "HEAD:refs/for/stable", false);
    assertWithMessage(pr.getMessages() + pr.getRemoteUpdate("refs/for/stable"))
        .that(gApi.changes().query("change:" + key).get())
        .hasSize(2);

    RestResponse r = retarget(userRestSession, "stable");
    assertThat(r.getStatusCode()).isNotEqualTo(200);
    assertThat(change().branch).isEqualTo("master");
    Lifecycle lc = lifecycle(FEATURE);
    assertThat(lc.targetRef).isEqualTo("refs/heads/master");
    assertThat(lc.targetPinned).isNull();
    assertThat(lc.targetUnverified).isNull();
    assertThat(lc.syncState).isEqualTo(Lifecycle.SyncState.SYNCED);
  }

  @Test
  public void repairsANativeMoveFromTheChangeDestination() throws Exception {
    gApi.changes().id(project.get(), number).move("stable");
    // stable is where the Change is: refused; master is where its review is: accepted.
    retarget(userRestSession, "stable").assertConflict();
    retarget(userRestSession, "master").assertOK();
    assertThat(change().branch).isEqualTo("master");
    Lifecycle lc = lifecycle(FEATURE);
    assertThat(lc.targetRef).isEqualTo("refs/heads/master");
    assertThat(lc.syncState).isEqualTo(Lifecycle.SyncState.SYNCED);
    assertThat(lc.targetUnverified).isNull();
  }

  @Test
  public void aReusedBranchIsOnlyMovedToATargetWithItsPreviousSubmit() throws Exception {
    // First review submitted to master; the branch is then reused from the submitted master tip.
    approveAndSubmit(number);
    waitFor(() -> lifecycle(FEATURE).status == Lifecycle.Status.MERGED);
    repo.git()
        .fetch()
        .setRemote("origin")
        .setRefSpecs("+refs/heads/master:refs/remotes/origin/master")
        .call();
    repo.reset(refValue("refs/heads/master"));
    commits(repo, "next", 1);
    assertThat(joined(push(repo, "HEAD:" + FEATURE, true))).contains("created Change");
    number = lifecycle(FEATURE).changeNumber;

    // stable was cut before that submit: the squash against it would include the first review.
    RestResponse r = retarget(userRestSession, "stable");
    r.assertConflict();
    assertThat(r.getEntityContent()).contains("does not contain the previous submit");
    assertThat(change().branch).isEqualTo("master");

    // A branch cut after that submit is fine, until it is rewound before the submit.
    ObjectId submitted = refValue("refs/heads/master");
    gApi.projects().name(project.get()).branch("refs/heads/release").create(new BranchInput());
    retarget(userRestSession, "release").assertOK();
    int revisions = change().revisions.size();
    try (Repository rr = repoManager.openRepository(project);
        TestRepository<Repository> tr = new TestRepository<>(rr)) {
      tr.update("refs/heads/release", tr.getRevWalk().parseCommit(submitted).getParent(0));
    }
    // Submitting now (a fast-forward would restore the rewound submit) is refused.
    setSubmitType(com.google.gerrit.extensions.client.SubmitType.FAST_FORWARD_ONLY);
    var api = gApi.changes().id(project.get(), number);
    api.setReadyForReview();
    api.current().review(ReviewInput.approve());
    var e = assertThrows(ResourceConflictException.class, () -> api.current().submit());
    assertThat(e).hasMessageThat().contains("no longer contains the previous submit");
    commits(repo, "after", 1);
    assertThat(joined(push(repo, FEATURE))).contains("no longer contains the previous submit");
    assertThat(change().revisions).hasSize(revisions);
    assertThat(lifecycle(FEATURE).syncState).isEqualTo(Lifecycle.SyncState.BLOCKED);
  }

  @Test
  public void aPinnedTargetThatBecomesASourceBlocksSubmitAndSync() throws Exception {
    retarget(userRestSession, "stable").assertOK();
    setConfig(DEFAULT_CONFIG + "  sourceBranchPattern = refs/heads/stable\n");

    var api = gApi.changes().id(project.get(), number);
    api.setReadyForReview();
    api.current().review(ReviewInput.approve());
    var e = assertThrows(ResourceConflictException.class, () -> api.current().submit());
    assertThat(e).hasMessageThat().contains("a reviewed source branch");

    commits(repo, "b", 1);
    assertThat(joined(push(repo, FEATURE))).contains("a reviewed source branch");
    assertThat(lifecycle(FEATURE).syncState).isEqualTo(Lifecycle.SyncState.BLOCKED);
  }

  @Test
  public void aPinnedTargetWithItsOwnReviewHistoryBlocksSubmit() throws Exception {
    retarget(userRestSession, "stable").assertOK();
    // stable got a review of its own meanwhile (routed for a while, then the route removed).
    try (Repository r = repoManager.openRepository(project)) {
      Lifecycle other = new Lifecycle();
      other.id = "stable-review";
      other.project = project.get();
      other.sourceRef = STABLE;
      other.status = Lifecycle.Status.CLOSED;
      stateStore.saveLifecycle(r, project, other, null, "test lifecycle");
    }

    var api = gApi.changes().id(project.get(), number);
    api.setReadyForReview();
    api.current().review(ReviewInput.approve());
    var e = assertThrows(ResourceConflictException.class, () -> api.current().submit());
    assertThat(e).hasMessageThat().contains("a reviewed source branch");
  }

  @Test
  public void listsOnlyTheBranchesTheMoveWouldAccept() throws Exception {
    gApi.projects().name(project.get()).branch("refs/heads/release").create(new BranchInput());
    // Another reviewed source: refused as a target, so not listed.
    gApi.projects()
        .name(project.get())
        .branch("refs/heads/feature/other")
        .create(new BranchInput());

    RestResponse r = userRestSession.get("/changes/" + number + "/" + ACTION);
    r.assertOK();
    // Not master (current destination) nor feature/retarget (the source).
    assertThat(r.getEntityContent()).endsWith("[\"release\",\"stable\"]");

    // Not offered to someone who may not move the Change, nor on a closed Change.
    server
        .createRestSession(accountCreator.user2())
        .get("/changes/" + number + "/" + ACTION)
        .assertForbidden();
    gApi.changes().id(project.get(), number).abandon();
    userRestSession.get("/changes/" + number + "/" + ACTION).assertConflict();
  }
}
