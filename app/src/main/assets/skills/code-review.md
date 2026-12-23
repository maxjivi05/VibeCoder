---
name: Code Review
description: Review code or a pull request for bugs, security and clarity.
---
# Code review
Read the purpose first, then the whole change, then the code around it.
Look for, in this order:
1. Wrong results: conditions, limits, null and empty, errors swallowed, wrong order, two things at once, resources not closed.
2. Broken promises: part of the request missing, callers not updated, old data or settings no longer readable.
3. Security: input used in SQL, shell, HTML or file paths, secrets in code or logs, missing permission checks.
4. Speed: work inside loops that could be outside, loading everything at once, blocking the main thread.
5. Clarity: duplicate code, misleading names, needless complexity.
For each finding write: file and line, what goes wrong with a concrete example, and the fix. Sort by severity and mark each as must fix, should fix or optional.
Check every finding against the real code before reporting it. Do not report taste. If there is nothing serious, say so plainly and name what you checked.
