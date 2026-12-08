// Copyright (C) 2026 The branch-review Authors
// SPDX-License-Identifier: Apache-2.0

package io.github.quentinbtd.gerrit.branchreview.compat;

import com.google.common.collect.ImmutableListMultimap;
import com.google.gerrit.entities.BranchNameKey;
import com.google.gerrit.entities.Project;
import com.google.gerrit.server.IdentifiedUser;
import com.google.gerrit.server.events.CommitReceivedEvent;
import com.google.gerrit.server.git.validators.CommitValidators;
import com.google.gerrit.server.patch.DiffOperationsForCommitValidation;
import com.google.gerrit.server.permissions.PermissionBackend;
import java.io.IOException;
import org.eclipse.jgit.lib.Config;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.notes.NoteMap;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.transport.ReceiveCommand;

/**
 * Version adapter (Gerrit 3.15): {@code forReceiveCommits} takes {@code isDirectPush} and {@code
 * CommitReceivedEvent} takes the {@code cherryPickOf} patch set. See the sibling source sets for
 * 3.12, 3.13 and 3.14.
 */
public final class Validators {
  private Validators() {}

  /** The validators Gerrit runs for a direct push of {@code branch} (banned commits excluded). */
  public static CommitValidators forBranchPush(
      CommitValidators.Factory factory,
      PermissionBackend.ForProject perm,
      BranchNameKey branch,
      IdentifiedUser user,
      RevWalk rw) {
    return factory.forReceiveCommits(
        perm, branch, user, NoteMap.newEmptyMap(), rw, null, false, /* isDirectPush= */ true);
  }

  /** A {@code commit-received} event for {@code commitId}, as receive-commits builds it. */
  public static CommitReceivedEvent commitReceived(
      ReceiveCommand command,
      Project project,
      String refName,
      ImmutableListMultimap<String, String> pushOptions,
      Config repoConfig,
      ObjectReader reader,
      ObjectId commitId,
      IdentifiedUser user,
      DiffOperationsForCommitValidation diffOperations)
      throws IOException {
    return new CommitReceivedEvent(
        command,
        project,
        refName,
        pushOptions,
        repoConfig,
        reader,
        commitId,
        user,
        /* cherryPickOf= */ null,
        diffOperations);
  }
}
