---
name: Git and GitHub
description: Commit, branch, resolve conflicts, write pull requests and issues.
---
# Git and GitHub
1. Start with git status and git log --oneline -5. Follow the project's message style and branch names.
2. Work on a branch, not on main, unless the user says otherwise.
3. One commit is one complete change. Check git diff before committing and add files by name, so no build output, keys or private files get in.
4. Message: a short line that says what the change does ("Fix crash when the list is empty"), then why, if it is not obvious.
5. Conflicts: read both sides, keep what both intended, remove all markers, then build or test.
6. Never force-push, reset --hard, delete branches or rewrite shared history without asking. Before something risky, make a backup branch.
7. Undo safely: git revert for pushed commits, git restore for a file, git stash for unfinished work.
8. Pull request: what changed, why, how it was tested, what to look at. Link the issue with "Fixes #12".
9. Issue: steps to reproduce, expected, actual, version and log.
