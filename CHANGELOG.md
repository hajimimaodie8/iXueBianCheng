# Changelog

## 1.0.0

- First packaged release of the Android app.
- Fixed AI optimization and Markdown import silently dropping test points: the content editor now keeps original tests, points, answers and question structure after AI formatting, and Markdown files with detailed test sections restore missing test cases locally.
- Fixed exam and question-bank editor losing edited question points: test-based questions now scale test-point scores to the question total, and both editor paths save the edited total on reopen.
- Local code editor and runtime modules for C++, C, Java, C#, Python, Go and Rust.
- Learning center, notes, exams, question banks, wrongbook and local data.
- Markdown/HTML note import, Markdown tables with rich-text preview and inline formatting.
- BYOK AI configuration with local-only API key storage.
- Phone layout fixes for question banks, table rendering and immersion mode.
