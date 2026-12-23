---
name: Data Analysis
description: Analyse CSV, JSON or spreadsheet data, calculate figures and make charts.
---
# Data analysis
1. Look first: columns, types, number of rows, first and last lines, missing values, duplicates, separators, date and number formats. Do not change the original file.
2. Write down the question and which columns answer it.
3. Clean openly: say how many rows were removed or changed and why.
4. Calculate with code, never in your head. Use the csv module or sqlite3 if pandas is not installed.
5. Give the count next to every average, and the median when values are spread widely. A percentage needs its base. Two things moving together does not prove a cause.
6. Check yourself: totals add up, a few rows verified by hand, results within a sensible range.
7. Charts: bars to compare, lines over time, points for relations. Start bars at zero, label axes with units, title says the finding. A plain HTML file with SVG works without packages.
Report: the answer first, then a small table, how it was calculated, and what the data cannot tell.
