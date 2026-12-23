---
name: Debugging
description: Find and fix a bug, crash, failing test or strange behaviour.
---
# Debugging
Find the cause before you change anything.
1. Read the whole error: message, first line of your own code in the trace, line number.
2. Reproduce it with the shortest command or input. If you cannot, collect more facts instead of guessing.
3. Look at what changed last (git diff, git log) and compare with a similar part that works.
4. Follow the wrong value backwards: where was it made, who passed it on? Print it at each step if needed. The place that crashes is often not the place that is wrong.
5. Say the cause in one sentence: "X happens because Y". Test that idea with one small check that could prove it wrong.
6. Fix it at the source with one change. Do not add a second fix on top of a guess.
7. Run the failing case again, then the other tests. Remove your debug prints.
If two fixes failed, stop, undo them and go back to step 1 with what you learned.
Often the cause: off by one, null or empty, wrong type or unit, text compared with number, shared or changed list, missing await, wrong path or working folder, stale build or cache, time zone, encoding.
