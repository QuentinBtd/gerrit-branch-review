// Copyright (C) 2026 The branch-review Authors
// SPDX-License-Identifier: Apache-2.0

package io.github.quentinbtd.gerrit.branchreview.it;

import static com.google.common.truth.Truth.assertThat;

import io.github.quentinbtd.gerrit.branchreview.recovery.RecoveryService;
import io.github.quentinbtd.gerrit.branchreview.state.Lifecycle;
import org.eclipse.jgit.lib.Repository;
import org.junit.Test;

/**
 * Recovery of a target change left to it. In its own class: {@link RecoveryService#runOnce} counts
 * the work of every project of the test server, which other tests would add to.
 */
public class ChangeTargetRecoveryIT extends AbstractBranchReviewIT {
  private static final String FEATURE = "refs/heads/feature/retarget";

  @Test
  public void recoverySkipsWhatCannotSyncAndResumesLater() throws Exception {
    enable();
    var repo = cloneAs(user);
    commits(repo, "a", 1);
    assertOk(push(repo, FEATURE), FEATURE);
    int number = onlyChange();
    // A move whose recompute was left to recovery.
    try (Repository r = repoManager.openRepository(project)) {
      var loaded = stateStore.loadLifecycle(r, FEATURE);
      Lifecycle lc = loaded.value();
      lc.syncState = Lifecycle.SyncState.FAILED;
      lc.targetUnverified = true;
      stateStore.saveLifecycle(r, project, lc, loaded.refId(), "test recovery");
    }
    RecoveryService recovery = plugin.getSysInjector().getInstance(RecoveryService.class);
    gApi.changes().id(project.get(), number).abandon();
    assertThat(recovery.runOnce()).isEqualTo(0);
    assertThat(lifecycle(FEATURE).syncState).isEqualTo(Lifecycle.SyncState.FAILED);

    gApi.changes().id(project.get(), number).restore();
    // Nor while the source is no longer routed.
    setConfig(DEFAULT_CONFIG.replace("sourceBranchPattern = refs/heads/feature/*\n", ""));
    assertThat(recovery.runOnce()).isEqualTo(0);
    enable();
    assertThat(recovery.runOnce()).isEqualTo(1);
    waitFor(() -> lifecycle(FEATURE).syncState == Lifecycle.SyncState.SYNCED);

    // Abandoned with its source deleted: still synced, so that the deletion is recorded and a
    // recreated branch must be resumed explicitly.
    try (Repository r = repoManager.openRepository(project)) {
      var loaded = stateStore.loadLifecycle(r, FEATURE);
      Lifecycle lc = loaded.value();
      lc.syncState = Lifecycle.SyncState.FAILED;
      lc.targetUnverified = true;
      stateStore.saveLifecycle(r, project, lc, loaded.refId(), "test recovery");
    }
    gApi.changes().id(project.get(), number).abandon();
    gApi.projects().name(project.get()).branch(FEATURE).delete();
    assertThat(recovery.runOnce()).isEqualTo(1);
    waitFor(() -> lifecycle(FEATURE).syncState == Lifecycle.SyncState.SOURCE_DELETED);
  }
}
