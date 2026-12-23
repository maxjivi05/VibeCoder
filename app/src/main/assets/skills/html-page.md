---
name: HTML Page
description: Build a single web page, small web app or browser game in HTML, CSS and JavaScript.
---
# HTML page
1. Put everything in one index.html unless the user asks for more files: CSS in <style>, JavaScript in one <script> at the end of <body>. No build step and no CDN unless the user agrees, so it opens offline.
2. Start with: <!DOCTYPE html>, <html lang>, <meta charset="utf-8">, <meta name="viewport" content="width=device-width, initial-scale=1">, a real <title>.
3. Use the right elements: header, nav, main, section, button for actions, a for links, label for every input, alt for every image.
4. Layout with CSS grid or flexbox. Write for a 360px phone first, then add @media (min-width: 700px). Nothing may scroll sideways.
5. JavaScript: const and let, addEventListener instead of onclick attributes, one state object and one render() function. Put user text in with textContent, never innerHTML.
6. Save data with localStorage inside try/catch. Draw games with requestAnimationFrame and time deltas, and support touch and keyboard.
7. Every button and link must do something. No "coming soon", no lorem ipsum, no empty handlers.
Check before finishing: every id used in the script exists in the HTML, every function called is defined, all tags are closed, and the page works at 360px and 1200px.
