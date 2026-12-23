---
name: Python
description: Write Python scripts, tools and data processing.
---
# Python
- Script layout: imports, constants, small functions, def main(), then if __name__ == "__main__": main(). Use argparse for options and return a non-zero exit code on failure.
- Prefer the standard library: pathlib, json, csv, re, dataclasses, collections, itertools, subprocess, sqlite3, urllib. Before using another package, check it is installed.
- Open files with with and encoding="utf-8". Read big files line by line. csv files need newline="".
- Use f-strings, comprehensions for simple cases, enumerate and zip instead of index counting, and dict.get for optional keys.
- Never use a list or dict as a default argument; use None. Compare with None using is.
- Catch only the exceptions you expect and say what failed. subprocess.run takes a list, check=True and text=True, not shell=True with outside input.
- Money uses Decimal. Dates use datetime with a time zone.
Check: run python3 -m py_compile on each file, run it once with real input and once with wrong input, and check every module you use is imported.
