# Repository Instructions

## Privacy

- Treat information about actual devices or users as private. This includes hardware models tied to the fleet, serial numbers, account details, user/profile state, installed-application inventories, device snapshots, backup metadata, and local deployment configuration.
- Never put private information in source code or anything that can be committed, including tracked plans, examples, fixtures, logs, comments, commit messages, or documentation.
- Private operational information may be kept in local plans or instructions only when the exact path is confirmed ignored and untracked, or outside the repository. Do not rely on naming conventions alone; verify with `git check-ignore` and `git ls-files`.
- Public compatibility information may name generic Android/API versions and application or launcher versions, but must not associate them with an actual device or user. Use placeholders for device-specific examples.
- Before staging or committing, inspect the complete diff and staged file list for private information.
