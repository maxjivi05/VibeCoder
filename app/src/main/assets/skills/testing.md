---
name: Testing
description: Write tests, or check that code really works.
---
# Testing
1. Find how this project tests: look for a tests folder, package.json scripts, pytest, Gradle. Use the same tool and style.
2. List the cases first: normal use, empty, one, many, the limits (0, -1, maximum), wrong input, and the bug that was reported.
3. Each test checks one behaviour, is named after it, and has three parts: prepare, do, check. Compare with exact expected values you worked out yourself, not values copied from the program's output.
4. For a bug: write the test first and see it fail for the right reason, then fix the code and see it pass.
5. Test through the public functions. Replace only slow or outside things such as network, time and randomness.
6. Tests must not depend on order, on the clock or on each other. Clean up files in a temporary folder.
7. Run them all. If one fails, find out whether the code or the test is wrong. Never weaken or delete a test just to pass.
Finish by saying what was run and the result, with the numbers, and what is not covered.
