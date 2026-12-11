Review ordinary feature branch pushes as a single Gerrit Change.

When a project opts in with `branch-review.config` on `refs/meta/config`, every
push to a matching source branch is mirrored into one Work-in-Progress Change
that targets the configured branch. Each later push adds a synthetic squash
patch set to the same Change. Review and Submit work as for any other Change. The change page shows the
source branch in its metadata block, with a copy button and a link to the
repository browser (e.g. gitiles) while the branch exists; once it is deleted,
the name is struck through. Once the Change is
merged or abandoned, users allowed to delete the branch get a "Delete source
branch" action, refused if the branch has commits the Change does not have.
An open Change that was not created from a branch (pushed to `refs/for/...`)
gets a "Create source branch" action: it creates a branch at the current patch
set, and later pushes of that branch add patch sets to the same Change.
While the Change is open, a "Change target branch" action moves it to another
existing branch (Gerrit's Move Change permissions apply) and recomputes the
squash against that branch; later pushes keep following it, whatever
`branch-review.config` routes the source branch to. Set `allowTargetChange = false`
to turn the action off.

Configuration, permissions, recovery and the security model are documented below.
