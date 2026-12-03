// Copyright (C) 2026 The branch-review Authors
// SPDX-License-Identifier: Apache-2.0

package io.github.quentinbtd.gerrit.branchreview.unit;

import static com.google.common.truth.Truth.assertThat;
import static io.github.quentinbtd.gerrit.branchreview.api.ChangeTarget.afterMoveError;

import io.github.quentinbtd.gerrit.branchreview.api.ChangeTarget.AfterMoveError;
import org.junit.Test;

/** The lifecycle decision after Gerrit's Move throws (a NoteDb read failure cannot be staged). */
public class ChangeTargetTest {
  private static final String STABLE = "refs/heads/stable";

  @Test
  public void keepsThePinWhenTheChangeMovedAnyway() {
    assertThat(afterMoveError(STABLE, () -> STABLE)).isEqualTo(AfterMoveError.CONTINUE);
  }

  @Test
  public void restoresWhenTheChangeStayed() {
    assertThat(afterMoveError(STABLE, () -> "refs/heads/master"))
        .isEqualTo(AfterMoveError.RESTORE_AND_FAIL);
  }

  @Test
  public void keepsThePinWhenTheDestinationCannotBeRead() {
    assertThat(
            afterMoveError(
                STABLE,
                () -> {
                  throw new IllegalStateException("NoteDb unavailable");
                }))
        .isEqualTo(AfterMoveError.KEEP_PIN_AND_FAIL);
  }
}
