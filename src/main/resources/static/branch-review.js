// Copyright (C) 2026 The branch-review Authors
// SPDX-License-Identifier: Apache-2.0

// Shows the source branch of a branch-review Change in the change-page metadata block (from
// ChangeInfo.plugins, filled by SourceBranchAttribute; other Changes show nothing), and runs the
// "Delete source branch" change action that DeleteSourceBranch offers on closed Changes, and the
// "Change target branch" action that ChangeTarget offers on open ones.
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
  // "Change target branch": a dialog with the project's branches as suggestions.
  const targetAction = `${name}~change-target`;
  function askTarget(change) {
    const current = change.branch;
    const source = (change.plugins || []).find((p) => p.name === name)?.source_branch;
    const dialog = document.createElement('dialog');
    dialog.style.cssText =
      'border: 1px solid var(--border-color, #ddd); border-radius: var(--border-radius, 4px);' +
      ' background: var(--dialog-background-color, #fff); color: var(--primary-text-color);' +
      ' padding: var(--spacing-xl, 16px); width: 420px; max-width: 90vw;' +
      // Gerrit's global styles reset margins, which centers a modal dialog.
      ' margin: auto;';
    const form = document.createElement('form');
    form.method = 'dialog';
    const title = document.createElement('h3');
    title.className = 'heading-3';
    title.textContent = 'Change target branch';
    title.id = 'branch-review-target-title';
    dialog.setAttribute('aria-labelledby', title.id);
    title.style.margin = '0 0 var(--spacing-m, 8px)';
    const help = document.createElement('p');
    help.textContent =
      `Current target: ${current}. A new patch set is computed against the new branch, and ` +
      'later pushes of the source branch follow it.';
    help.style.margin = '0 0 var(--spacing-l, 12px)';
    const label = document.createElement('label');
    label.textContent = 'New target branch';
    const input = document.createElement('input');
    input.required = true;
    input.autocomplete = 'off';
    input.setAttribute('list', 'branch-review-targets');
    input.style.cssText = 'display: block; width: 100%; box-sizing: border-box; margin: 4px 0;';
    const list = document.createElement('datalist');
    list.id = 'branch-review-targets';
    label.append(input, list);
    const buttons = document.createElement('div');
    buttons.style.cssText =
      'display: flex; justify-content: flex-end; gap: var(--spacing-m, 8px); margin-top: 16px;';
    const cancel = document.createElement('gr-button');
    cancel.textContent = 'Cancel';
    cancel.setAttribute('link', '');
    cancel.addEventListener('click', () => dialog.close(''));
    const ok = document.createElement('gr-button');
    ok.textContent = 'Change target';
    ok.setAttribute('primary', '');
    ok.addEventListener('click', () => form.requestSubmit());
    buttons.append(cancel, ok);
    form.append(title, help, label, buttons);
    dialog.append(form);
    form.addEventListener('submit', (e) => {
      e.preventDefault();
      dialog.close(input.value.trim());
    });
    document.body.append(dialog);
    plugin
      .restApi()
      .get(`/projects/${encodeURIComponent(change.project)}/branches/?n=500`)
      .then((branches) => {
        for (const b of branches || []) {
          const short = b.ref.replace(/^refs\/heads\//, '');
          if (short === b.ref || short === current || b.ref === source) continue;
          const option = document.createElement('option');
          option.value = short;
          list.append(option);
        }
      })
      .catch(() => {}); // Suggestions only: the name can still be typed.
    return new Promise((resolve) => {
      dialog.addEventListener('close', () => {
        dialog.remove();
        resolve(dialog.returnValue);
      });
      dialog.showModal();
      input.focus();
    });
  }

  async function changeTarget(e) {
    const change = shownChange;
    const node = e.detail?.node ?? document.body;
    const branch = await askTarget(change);
    if (!branch) return;
    try {
      const r = await plugin
        .restApi()
        .post(
          `/changes/${encodeURIComponent(change.project)}~${change._number}/${targetAction}`,
          {branch},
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
          .filter((m) => m && !/^https?:\/\//.test(m))
          .join(' · ');
        toast(node, `Target changed to ${branch}, but the patch set was not recomputed: ${why}`);
      }
      node.dispatchEvent(new CustomEvent('reload', {detail: {}, bubbles: true, composed: true}));
    } catch (err) {
      toast(node, `Could not change the target to ${branch}: ${err?.message ?? err}`);
    }
  }

  plugin.on('showchange', (change) => {
    shownChange = change;
    // The same function objects: re-adding them on every Change view is a no-op.
    plugin.changeActions().addTapListener(deleteAction, deleteSourceBranch);
    plugin.changeActions().addTapListener(targetAction, changeTarget);
  });

  const tag = 'branch-review-source-branch';
  if (!customElements.get(tag)) customElements.define(tag, SourceBranchItem);
  plugin.registerCustomComponent('change-metadata-item', tag);
});
