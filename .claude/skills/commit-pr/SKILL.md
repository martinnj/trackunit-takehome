---
name: commit-pr
description: Write a commit message or pull request title and description in this repo's style. Use when asked to commit, compose or review a commit message, or prepare a PR.
argument-hint: "Anything the message should mention or leave out"
---

Write the message from the actual changes, not from memory of the conversation.

## 1. Review the changes

- Run `git status` and `git log -5`. For a commit, read `git diff --cached`. For a PR, read `git log main..HEAD` and `git diff main...HEAD`.
- If nothing is staged, say so and suggest what to stage. Don't stage files unasked.
- Look for mistakes: typos, secrets, personal data, unintended files, ports or settings opened by accident, and docs that no longer match the code. Report them separately from the message; don't fix them unasked.
- If the changes serve more than one purpose, suggest how to split them. Reviewers read this history.

## 2. Write the title

- Format: `Action: Brief description`, for example `Chore: Bootstrap Spring Boot app and Postgres`.
- At most 50 characters in total, as git's documentation recommends. Count them. GitHub cuts titles off at around 72 and adds a suffix such as ` (#3)` when squash-merging.
- Start the description with a verb in the imperative: "Add", not "Added". No full stop at the end.

| Action | Use for |
|---|---|
| `Feat` | New behaviour |
| `Fix` | Corrected behaviour |
| `Test` | Only tests |
| `Docs` | Only documentation |
| `Refactor` | Restructured code, same behaviour |
| `Chore` | Build, tooling, dependencies, configuration |

## 3. Write the summary

- Leave one blank line after the title. Keep every line to 100 characters or fewer.
- Open with one or two sentences on what changed and why. The diff already shows how.
- Add short bullets only when there are several distinct changes.
- Be succinct but complete: name every change a reviewer would otherwise be surprised by.
- Be honest about state: say what is missing, rough or untested. Never claim a test passed without running it.

For a PR, use the same title and summary rules, cover the whole branch, and add how it was tested.

## 4. Deliver

- Asked for a message: return it in a code block and leave committing to the user.
- Asked to commit: commit only what is staged. If on `main`, create a branch first.
- Push or open a PR only when asked. Never amend pushed commits or force-push.
