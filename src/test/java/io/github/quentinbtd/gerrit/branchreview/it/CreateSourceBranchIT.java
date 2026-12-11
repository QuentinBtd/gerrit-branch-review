// Copyright (C) 2026 The branch-review Authors
// SPDX-License-Identifier: Apache-2.0

package io.github.quentinbtd.gerrit.branchreview.it;

import static com.google.common.truth.Truth.assertThat;
import static com.google.gerrit.acceptance.testsuite.project.TestProjectUpdate.block;

import com.google.gerrit.acceptance.PushOneCommit;
import com.google.gerrit.acceptance.RestResponse;
import com.google.gerrit.acceptance.testsuite.request.RequestScopeOperations;
import com.google.gerrit.entities.Permission;
import com.google.gerrit.extensions.api.projects.BranchInput;
import com.google.gerrit.extensions.client.ListChangesOption;
import com.google.gerrit.extensions.client.SubmitType;
import com.google.gerrit.extensions.common.ChangeInfo;
import com.google.gerrit.extensions.common.ChangeInput;
import com.google.gerrit.server.group.SystemGroupBackend;
import com.google.inject.Inject;
import io.github.quentinbtd.gerrit.branchreview.api.CreateSourceBranch;
import io.github.quentinbtd.gerrit.branchreview.state.Lifecycle;
import org.eclipse.jgit.internal.storage.dfs.InMemoryRepository;
import org.eclipse.jgit.junit.TestRepository;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.junit.Before;
import org.junit.Test;

public class CreateSourceBranchIT extends AbstractBranchReviewIT {
  private static final String FEATURE = "refs/heads/feature/adopted";
  private static final String ACTION = "branch-review~create-source-branch";

  @Inject private RequestScopeOperations requestScopeOperations;

  private TestRepository<InMemoryRepository> repo;
  private int number;

  @Before
  public void pushOrdinaryChange() throws Exception {
    enable();
    repo = cloneAs(user);
    number = ordinaryChange();
  }

  /** A Change pushed to refs/for/master as {@code user}, on top of the HEAD of {@link #repo}. */
  private int ordinaryChange() throws Exception {
    PushOneCommit.Result r = pushFactory.create(user.newIdent(), repo).to("refs/for/master");
    r.assertOkStatus();
    return r.getChange().getId().get();
  }

  private RestResponse create(int change, String branch) throws Exception {
    CreateSourceBranch.Input in = new CreateSourceBranch.Input();
    in.branch = branch;
    return userRestSession.post("/changes/" + change + "/" + ACTION, in);
  }

  private boolean offered() throws Exception {
    requestScopeOperations.setApiUser(user.id());
    try {
      var actions =
          gApi.changes().id(project.get(), number).get(ListChangesOption.CHANGE_ACTIONS).actions;
      return actions != null && actions.containsKey(ACTION);
    } finally {
      requestScopeOperations.setApiUser(admin.id());
    }
  }

  private ChangeInfo change() throws Exception {
    return gApi.changes()
        .id(project.get(), number)
        .get(ListChangesOption.ALL_REVISIONS, ListChangesOption.CURRENT_COMMIT);
  }

  private boolean linked(int change) throws Exception {
    try (Repository r = repoManager.openRepository(project)) {
      return stateStore.loadLink(r, change).exists();
    }
  }

  @Test
  public void attachesABranchThatThenUpdatesTheSameChange() throws Exception {
    assertThat(offered()).isTrue();
    ChangeInfo before = change();
    ObjectId patchSet = ObjectId.fromString(before.currentRevision);

    create(number, "feature/adopted").assertOK();

    assertThat(refValue(FEATURE)).isEqualTo(patchSet);
    assertThat(change().revisions).hasSize(1);
    assertThat(offered()).isFalse();
    Lifecycle lc = lifecycle(FEATURE);
    assertThat(lc.changeNumber).isEqualTo(number);
    assertThat(lc.changeKey).isEqualTo(before.changeId);
    assertThat(lc.targetRef).isEqualTo("refs/heads/master");
    assertThat(lc.targetPinned).isNull();
    assertThat(lc.syncState).isEqualTo(Lifecycle.SyncState.SYNCED);

    // The developer continues on the branch: same Change, the message stays theirs.
    repo.reset(patchSet);
    commits(repo, "more", 1);
    assertOk(push(repo, FEATURE), FEATURE);
    assertThat(onlyChange()).isEqualTo(number);
    ChangeInfo after = change();
    assertThat(after.revisions).hasSize(2);
    assertThat(after.changeId).isEqualTo(before.changeId);
    assertThat(after.subject).isEqualTo(before.subject);
    ObjectId squash = ObjectId.fromString(after.currentRevision);
    assertThat(fileAt(squash, "more/file1.txt")).isEqualTo("more content 1\n");
    assertThat(fileAt(squash, "a.txt")).isEqualTo(fileAt(patchSet, "a.txt"));
    assertThat(lifecycle(FEATURE).syncState).isEqualTo(Lifecycle.SyncState.SYNCED);

    approveAndSubmit(number);
    assertThat(fileAt(refValue("refs/heads/master"), "more/file1.txt"))
        .isEqualTo("more content 1\n");
  }

  @Test
  public void notesTheBranchWithoutActingAsAReviewReply() throws Exception {
    // A reviewer whose attention is requested attaches the branch: a review reply would take
    // them out of the attention set, and add a caller who is not a reviewer as CC.
    gApi.changes().id(project.get(), number).addReviewer(admin.email());
    ChangeInfo before = gApi.changes().id(project.get(), number).get();
    assertThat(before.attentionSet).containsKey(admin.id().get());

    CreateSourceBranch.Input in = new CreateSourceBranch.Input();
    in.branch = "feature/adopted";
    adminRestSession.post("/changes/" + number + "/" + ACTION, in).assertOK();

    ChangeInfo after = gApi.changes().id(project.get(), number).get();
    assertThat(after.messages.stream().map(m -> m.message).toList().toString())
        .contains("Created source branch feature/adopted");
    assertThat(after.attentionSet.keySet()).isEqualTo(before.attentionSet.keySet());
    assertThat(after.reviewers.toString()).isEqualTo(before.reviewers.toString());
  }

  @Test
  public void pinsTheTargetWhenTheConfigRoutesTheBranchElsewhere() throws Exception {
    gApi.projects().name(project.get()).branch("refs/heads/develop").create(new BranchInput());
    setConfig(
        """
        [branchReview]
          enabled = true
          targetBranch = refs/heads/master
          sourceBranchPattern = refs/heads/feature/*
        [target "refs/heads/develop"]
          sourceBranchPattern = refs/heads/bugfix/*
        """);
    create(number, "bugfix/adopted").assertOK();
    Lifecycle lc = lifecycle("refs/heads/bugfix/adopted");
    assertThat(lc.targetRef).isEqualTo("refs/heads/master");
    assertThat(lc.targetPinned).isTrue();
  }

  @Test
  public void refusesWhatCouldNotBeReviewedAsABranch() throws Exception {
    // Not a source branch of the configuration.
    create(number, "other/x").assertConflict();
    assertThat(refValue("refs/heads/other/x")).isNull();

    // Based on another open Change: a squash onto master would include that Change.
    int stacked = ordinaryChange();
    create(stacked, "feature/stacked").assertConflict();
    assertThat(refValue("refs/heads/feature/stacked")).isNull();
    assertThat(linked(stacked)).isFalse();

    // Nothing to review: a push of an empty branch would not be synchronized either.
    int empty =
        gApi.changes().create(new ChangeInput(project.get(), "master", "empty")).get()._number;
    create(empty, "feature/empty").assertConflict();
    assertThat(refValue("refs/heads/feature/empty")).isNull();

    // Private: the branch would show it to everyone who can read the branch.
    requestScopeOperations.setApiUser(user.id());
    gApi.changes().id(project.get(), number).setPrivate(true);
    create(number, "feature/adopted").assertConflict();
    assertThat(refValue(FEATURE)).isNull();
    gApi.changes().id(project.get(), number).setPrivate(false);
    requestScopeOperations.setApiUser(admin.id());

    // A submit type that Submit of a branch review refuses: the Change stays an ordinary one.
    setSubmitType(SubmitType.MERGE_ALWAYS);
    create(number, "feature/adopted").assertConflict();
    assertThat(refValue(FEATURE)).isNull();
    assertThat(linked(number)).isFalse();
    setSubmitType(SubmitType.MERGE_IF_NECESSARY);

    // Already a branch review: neither offered nor accepted, whatever the name.
    create(number, "feature/adopted").assertOK();
    create(number, "feature/again").assertConflict();
    assertThat(refValue("refs/heads/feature/again")).isNull();
  }

  @Test
  public void asksForARebaseWhenSubmitWouldNotFastForward() throws Exception {
    // MERGE_IF_NECESSARY (the default) only fast-forwards a branch review.
    serverCommit("refs/heads/master", "moved.txt", "moved\n");
    create(number, "feature/adopted").assertConflict();
    assertThat(refValue(FEATURE)).isNull();
    assertThat(linked(number)).isFalse();

    setSubmitType(SubmitType.REBASE_IF_NECESSARY);
    create(number, "feature/adopted").assertOK();
  }

  @Test
  public void needsGerritsCreatePermissionOnTheBranch() throws Exception {
    projectOperations
        .project(project)
        .forUpdate()
        .add(
            block(Permission.CREATE)
                .ref("refs/heads/feature/locked")
                .group(SystemGroupBackend.REGISTERED_USERS))
        .update();
    create(number, "feature/locked").assertForbidden();
    assertThat(refValue("refs/heads/feature/locked")).isNull();
    assertThat(linked(number)).isFalse();
    assertThat(lifecycle("refs/heads/feature/locked")).isNull();
  }
}
