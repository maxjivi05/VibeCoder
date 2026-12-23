---
name: Coding
description: Write, change or refactor code in an existing or new project.
---
# Coding
1. Read before you write: the file you change, who calls it, and one similar feature in the project. Copy its style, names and structure.
2. For more than two files, save the steps with update_plan. Finish and check one step before the next.
3. Make the smallest change that fully solves the request. Do not rename, reformat or "improve" other things.
4. Reuse existing helpers. If you need something twice, make one function.
5. Handle the real cases: empty input, null, zero, one item, very large, wrong type, missing file, no network. Fail with a message that says what was wrong.
6. Names say what a thing is or does. Short functions with one job. No dead code, no placeholder, no TODO.
7. Never put keys or passwords in code. Check input that comes from outside.
8. When you change a function's name or parameters, search for every use and update it.
Check: every import exists, every called name is defined, the code was run or its tests passed after the last change, and every part of the request is done.
