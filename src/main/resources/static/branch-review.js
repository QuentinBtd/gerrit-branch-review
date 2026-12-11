// Copyright (C) 2026 The branch-review Authors
// SPDX-License-Identifier: Apache-2.0

// Shows the source branch of a branch-review Change in the change-page metadata block (from
// ChangeInfo.plugins, filled by SourceBranchAttribute; other Changes show nothing), and runs the
// "Delete source branch" change action that DeleteSourceBranch offers on closed Changes, the
// "Change target branch" action that ChangeTarget offers on open ones, and the "Create source
// branch" action that CreateSourceBranch offers on open Changes without a source branch.
Gerrit.install((plugin) => {
  const name = plugin.getPluginName();

  class SourceBranchItem extends HTMLElement {
    set change(c) {
      this._change = c;
      this.render();
    }

    get change() {
      return this._change;
    }

    render() {
      const info = (this._change?.plugins || []).find((p) => p.name === name);
      const ref = info?.source_branch;
      this.replaceChildren();
      if (!ref) return;
      // Light DOM with the classes of gr-change-metadata, so the row inherits its styles.
      const section = document.createElement('section');
      const title = document.createElement('span');
      title.className = 'title';
      title.textContent = 'Source branch';
      const value = document.createElement('span');
      value.className = 'value';
      const branch = ref.replace(/^refs\/heads\//, '');
      // Link to the repository browser (e.g. gitiles) while the branch exists, else plain text;
      // struck through once the branch is deleted.
      const url = info.source_branch_url;
      const label = document.createElement(url ? 'a' : 'span');
      if (url) label.href = url;
      label.title = info.source_branch_deleted ? `${ref} (deleted)` : ref;
      if (info.source_branch_deleted) label.style.textDecoration = 'line-through';
      label.textContent = branch;
      // Gerrit's own copy button, as next to the commit SHA.
      const copy = document.createElement('gr-copy-clipboard');
      copy.text = branch;
      copy.hideInput = true;
      copy.hasTooltip = true;
      copy.buttonTitle = 'Copy branch name to clipboard';
      copy.copyTargetName = 'Branch name';
      // Gerrit's button needs the async clipboard API, which plain-HTTP pages do not have: there,
      // take the click before it reaches the inner button and copy the legacy way.
      copy.addEventListener(
        'click',
        (e) => {
          if (navigator.clipboard) return;
          e.stopPropagation();
          legacyCopy(branch, copy);
        },
        true,
      );
      // Keep name and button on one line, as gr-commit-info does for the SHA.
      const line = document.createElement('span');
      line.style.cssText = 'display: inline-flex; align-items: center; gap: var(--spacing-s, 4px);';
      line.append(label, copy);
      value.append(line);
      section.append(title, value);
      this.append(section);
    }
  }

  function legacyCopy(text, source) {
    let focused = document.activeElement;
    while (focused?.shadowRoot?.activeElement) focused = focused.shadowRoot.activeElement;
    const area = document.createElement('textarea');
    area.value = text;
    area.style.cssText = 'position: fixed; opacity: 0;';
    document.body.append(area);
    area.select();
    const ok = document.execCommand('copy');
    area.remove();
    focused?.focus(); // select() moved focus to the textarea
    toast(source, ok ? 'Branch name copied to clipboard' : 'Could not copy the branch name');
  }

  function toast(source, message) {
    // Gerrit shows this event as its usual toast.
    source.dispatchEvent(
      new CustomEvent('show-alert', {detail: {message}, bubbles: true, composed: true}),
    );
  }

  // Gerrit renders plugin change actions but leaves running them to the plugin.
  const deleteAction = `${name}~delete-source-branch`;
  let shownChange;
  async function deleteSourceBranch(e) {
    const change = shownChange;
    const node = e.detail?.node ?? document.body;
    const info = (change?.plugins || []).find((p) => p.name === name);
    const branch = (info?.source_branch ?? 'the source branch').replace(/^refs\/heads\//, '');
    if (!window.confirm(`Delete the branch ${branch}? This cannot be undone.`)) return;
    try {
      await plugin
        .restApi()
        .post(
          `/changes/${encodeURIComponent(change.project)}~${change._number}/${deleteAction}`,
          {},
        );
      toast(node, `Deleted source branch ${branch}`);
      // Reload the Change: the action and the branch link go away.
      node.dispatchEvent(new CustomEvent('reload', {detail: {}, bubbles: true, composed: true}));
    } catch (err) {
      toast(node, `Could not delete ${branch}: ${err?.message ?? err}`);
    }
  }
  // "Change target branch": Gerrit's own dialog and autocomplete (as in its Move Change dialog),
  // suggesting only the branches the server would accept.
  const targetAction = `${name}~change-target`;
  const dialogStyle = `
    dialog.branch-review-dialog {
      margin: auto; /* Gerrit's global reset removes the margins that center a modal. */
      padding: 0;
      border: 1px solid var(--border-color);
      border-radius: var(--border-radius);
      background: var(--dialog-background-color);
      box-shadow: var(--elevation-level-5);
      font-family: var(--font-family, ''), 'Roboto', Arial, sans-serif;
      font-size: var(--font-size-normal, 1rem);
      line-height: var(--line-height-normal, 1.4);
      color: var(--primary-text-color, black);
    }
    dialog.branch-review-dialog::backdrop { background-color: black; opacity: var(--modal-opacity, 0.6); }
    dialog.branch-review-dialog gr-dialog { width: 30em; }
    dialog.branch-review-dialog .main { display: flex; flex-direction: column; width: 100%; }
    dialog.branch-review-dialog label { display: block; margin-top: var(--spacing-m); cursor: pointer; }
    dialog.branch-review-dialog .empty { color: var(--deemphasized-text-color); }
    dialog.branch-review-dialog input {
      padding: var(--spacing-s) var(--spacing-m);
      border: 1px solid var(--border-color);
      border-radius: var(--border-radius);
      background: var(--view-background-color);
      color: inherit;
      font: inherit;
    }`;

  function ensureDialogStyle() {
    if (document.getElementById('branch-review-dialog-style')) return;
    const style = document.createElement('style');
    style.id = 'branch-review-dialog-style';
    style.textContent = dialogStyle;
    document.head.append(style);
  }

  function askTarget(change) {
    ensureDialogStyle();
    const info = (change.plugins || []).find((p) => p.name === name);
    const source = (info?.source_branch ?? 'the source branch').replace(/^refs\/heads\//, '');
    const dialog = document.createElement('dialog');
    dialog.className = 'branch-review-dialog';
    const box = document.createElement('gr-dialog');
    box.confirmLabel = 'Change target';
    box.disabled = true;
    const header = document.createElement('div');
    header.slot = 'header';
    header.id = 'branch-review-target-title';
    header.textContent = 'Change target branch';
    dialog.setAttribute('aria-labelledby', header.id);
    const main = document.createElement('div');
    main.slot = 'main';
    main.className = 'main';
    const help = document.createElement('p');
    help.textContent =
      `Current target: ${change.branch}. A new patch set is computed against the new branch, ` +
      `and later pushes of ${source} follow it.`;
    const input = document.createElement('gr-autocomplete');
    input.placeholder = 'Destination branch';
    input.showBlueFocusBorder = true;
    // Typed text is only checked against the list once it is there.
    input.disabled = true;
    // A label above the field, as in Gerrit's Move Change dialog (its own label property draws
    // one inside the field's border). `for` cannot reach the field inside the autocomplete.
    const label = document.createElement('label');
    label.textContent = 'New target branch';
    label.addEventListener('click', () => input.focus());
    main.append(help, label, input);
    box.append(header, main);
    dialog.append(box);
    document.body.append(dialog);

    let candidates = [];
    input.query = (text) => {
      const t = text.toLowerCase();
      return Promise.resolve(
        candidates
          .filter((b) => b.toLowerCase().includes(t))
          .slice(0, 15)
          .map((b) => ({name: b})),
      );
    };
    // Only a branch the server listed can be confirmed.
    input.addEventListener('text-changed', (e) => {
      box.disabled = !candidates.includes(e.detail.value);
    });
    const loaded = plugin
      .restApi()
      .get(`/changes/${encodeURIComponent(change.project)}~${change._number}/${targetAction}`)
      .then((branches) => {
        candidates = branches || [];
        if (!candidates.length) {
          const empty = document.createElement('p');
          empty.className = 'empty';
          empty.textContent = 'No branch is available as a new target for this review.';
          input.replaceWith(empty);
          label.remove();
          return;
        }
        input.disabled = false;
        box.disabled = !candidates.includes(input.text);
      })
      .catch((err) => {
        help.textContent = `Could not list the branches: ${err?.message ?? err}`;
      });

    return new Promise((resolve) => {
      box.addEventListener('confirm', () => dialog.close(input.text));
      box.addEventListener('cancel', () => dialog.close(''));
      dialog.addEventListener('close', () => {
        dialog.remove();
        resolve(dialog.returnValue);
      });
      dialog.showModal();
      input.updateComplete
        .then(() => {
          // The dropdown positions itself on its target, which it does not find on its own when
          // the autocomplete is not in a shadow root: without it the list opens beside the field.
          input.suggestionsDropdown?.setPositionTarget?.(input);
          // The text field inside renders on its own; focusing earlier finds no input.
          return input.shadowRoot?.querySelector('#input')?.updateComplete;
        })
        .then(() => loaded)
        .then(() => input.updateComplete)
        .then(() => input.focus());
    });
  }

  async function changeTarget(e) {
    const change = shownChange;
    const node = e.detail?.node ?? document.body;
    // Open after the menu click is done: gr-autocomplete drops its focus on any document click
    // outside itself, and that click would otherwise reach the document after it is shown.
    await new Promise((r) => setTimeout(r));
    const branch = await askTarget(change);
    if (!branch) return;
    try {
      const r = await plugin
        .restApi()
        .post(
          `/changes/${encodeURIComponent(change.project)}~${change._number}/${targetAction}`,
          // Full ref: a branch whose short name starts with refs/heads/ stays that branch.
          {branch: `refs/heads/${branch}`},
        );
      if (r?.result === 'in_progress') {
        // Still running: the outcome is not known yet.
        toast(node, `Target changed to ${branch}; the new patch set is still being computed`);
      } else if (r?.result === 'superseded') {
        // Another target change came in first: this request's outcome is unknown.
        toast(node, (r.messages || []).join(' '));
      } else if (r?.result === 'updated' || r?.result === 'noop') {
        const ps = r.patch_set ? ` · patch set ${r.patch_set}` : '';
        toast(node, `Target changed to ${branch}${ps}`);
      } else {
        // The Change moved, but its patch set still reflects the old target: say why.
        const why = (r?.messages || [])
          .map((m) => m.trim())
          // Drop the push-style header line and the Change URL.
          .filter((m) => m && !m.startsWith(`${r?.source_ref}:`) && !/^https?:\/\//.test(m))
          .join(' · ');
        toast(node, `Target changed to ${branch}, but the patch set was not recomputed: ${why}`);
      }
      node.dispatchEvent(new CustomEvent('reload', {detail: {}, bubbles: true, composed: true}));
    } catch (err) {
      toast(node, `Could not change the target to ${branch}: ${err?.message ?? err}`);
    }
  }

  // "Create source branch": asks for the name of the branch to create at the current patch set.
  const createAction = `${name}~create-source-branch`;
  function askBranch() {
    ensureDialogStyle();
    const dialog = document.createElement('dialog');
    dialog.className = 'branch-review-dialog';
    const box = document.createElement('gr-dialog');
    box.confirmLabel = 'Create branch';
    box.confirmOnEnter = true;
    box.disabled = true;
    const header = document.createElement('div');
    header.slot = 'header';
    header.id = 'branch-review-create-title';
    header.textContent = 'Create source branch';
    dialog.setAttribute('aria-labelledby', header.id);
    const main = document.createElement('div');
    main.slot = 'main';
    main.className = 'main';
    const help = document.createElement('p');
    help.textContent =
      'The branch is created at the current patch set. Pushes of this branch then add patch ' +
      'sets to this Change.';
    const label = document.createElement('label');
    label.textContent = 'Branch name';
    label.htmlFor = 'branch-review-create-name';
    const input = document.createElement('input');
    input.id = label.htmlFor;
    input.placeholder = 'feature/my-branch';
    input.autocomplete = 'off';
    input.spellcheck = false;
    input.addEventListener('input', () => {
      box.disabled = !input.value.trim();
    });
    main.append(help, label, input);
    box.append(header, main);
    dialog.append(box);
    document.body.append(dialog);
    return new Promise((resolve) => {
      box.addEventListener('confirm', () => dialog.close(input.value.trim()));
      box.addEventListener('cancel', () => dialog.close(''));
      dialog.addEventListener('close', () => {
        dialog.remove();
        resolve(dialog.returnValue);
      });
      dialog.showModal();
      input.focus();
    });
  }

  async function createSourceBranch(e) {
    const change = shownChange;
    const node = e.detail?.node ?? document.body;
    const branch = (await askBranch()).replace(/^refs\/heads\//, '');
    if (!branch) return;
    try {
      await plugin
        .restApi()
        .post(
          `/changes/${encodeURIComponent(change.project)}~${change._number}/${createAction}`,
          // Full ref: a branch whose short name starts with refs/heads/ stays that branch.
          {branch: `refs/heads/${branch}`},
        );
      toast(node, `Created source branch ${branch}; push it to update this Change`);
      // Reload the Change: the action goes away and the source branch shows.
      node.dispatchEvent(new CustomEvent('reload', {detail: {}, bubbles: true, composed: true}));
    } catch (err) {
      toast(node, `Could not create ${branch}: ${err?.message ?? err}`);
    }
  }

  plugin.on('showchange', (change) => {
    shownChange = change;
    // The same function objects: re-adding them on every Change view is a no-op.
    plugin.changeActions().addTapListener(deleteAction, deleteSourceBranch);
    plugin.changeActions().addTapListener(targetAction, changeTarget);
    plugin.changeActions().addTapListener(createAction, createSourceBranch);
  });

  const tag = 'branch-review-source-branch';
  if (!customElements.get(tag)) customElements.define(tag, SourceBranchItem);
  plugin.registerCustomComponent('change-metadata-item', tag);
});
