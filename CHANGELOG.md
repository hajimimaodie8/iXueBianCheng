# Changelog

## 1.0.0

- First packaged release of the Android app.
- Compacted ordinary problem samples into one tight row per sample and capped them at two, including a migration for already-imported 20-sample problems and their sample-generated test points. Added an “编辑题目” button in the problem bar; saving clears stale inline test results.
- Changed problem testing to run directly inside the problem bar: “测试本题” now uses the problem’s samples, shows AC/WA/TLE/RE per test point in place, and no longer opens the test screen or changes the test bench. Ordinary problem import now replaces tests with the imported problem’s samples and replaces a same-title local problem, avoiding test-point pile-up. The spiral matrix example now contains only its two official samples.
- Problem mode now imports ordinary programming problems, not just Luogu/web links: a local JSON single problem or array (title, statement, samples, source, limits) imports directly, while Markdown, TXT, Word, PDF and image files are converted by AI when an API key is configured. Samples are added to the test bench automatically.
- Fixed formal-exam code input freezing below the visible textarea: the line-number gutter was stretching the editor beyond the actual 240px textarea, so lower lines were only highlight text and not editable. Textarea, highlight layer and gutter now share the same height and auto-expand with code. Also ported main-editor Enter auto-indent, auto-pair, Tab and Ctrl+Enter behavior, and added copy-question/copy-code/paste controls plus text-selection support.
- Rebuilt AI question-bank conversion around source question units: deterministic detection of headings/numbered/typed questions, AI anchor-boundary fallback for irregular documents, one conversion request per source question, strict one-question-or-group per unit, missing/failed units abort the import, no cross-unit dedupe, sequential question IDs, and source-title preservation.
- Fixed two severe regressions: AI conversion can no longer leave one source question split into two adjacent code questions (added source-count split merger and a stricter conversion prompt), and returning from background no longer leaves an invisible closing overlay/inert state that freezes the page (closing overlays pass touches through; resume recovery clears stuck overlays, inert, and touch-scroll state).
- Hardened bank import and processing: JSON files now accept UTF-8 BOM/code fences, Markdown source-test recovery also covers real test tables and strict “line count / numeric input” descriptions, question-count detection no longer counts numbered lists, AI completion reuses source tests, stale AI source snapshots and dependent formal exams are cleaned on bank replacement, and bank optimization/editor AI formatting no longer blanks fields or breaks chapters without questions. Multi-bank exam builder now scales test-point scores to the configured per-type score.
- Fixed AI optimization and Markdown import silently dropping test points: the content editor now keeps original tests, points, answers and question structure after AI formatting, and Markdown files with detailed test sections restore missing test cases locally.
- Fixed exam and question-bank editor losing edited question points: test-based questions now scale test-point scores to the question total, and both editor paths save the edited total on reopen.
- Local code editor and runtime modules for C++, C, Java, C#, Python, Go and Rust.
- Learning center, notes, exams, question banks, wrongbook and local data.
- Markdown/HTML note import, Markdown tables with rich-text preview and inline formatting.
- BYOK AI configuration with local-only API key storage.
- Phone layout fixes for question banks, table rendering and immersion mode.
