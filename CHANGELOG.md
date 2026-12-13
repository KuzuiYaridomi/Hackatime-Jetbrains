# Changelog

## [Unreleased]

## [1.0.2]

### Fixed
- Fixed an "Error in plugin Hackatime" popup when opening the terminal (e.g. after "Merge All Project Windows"). Terminal output no longer counts as coding.

## [1.0.1]

### New
- AI vs human tracking: Hackatime now sees which lines you typed and which lines AI wrote.
- AI agents editing your code count as "AI coding". Accepted AI completions count as AI lines, but your time stays "coding".
- New categories: "debugging", "building" and "code reviewing" (pull/merge request reviews).
- Optional "Sync AI Agent Transcripts" for agents outside the IDE (Claude Code, Codex…). Off by default.
- Hack Club checks: warns about hidden file/project names, the WakaTime plugin also being on, and projects without Git.
- Hackatime menu: Open Config File, Open Log File, and a Git warning switch.
- Status bar tells you when your API key is rejected, with a one-click "Log In".
- Uses hackatime-cli (same as the VS Code extension) instead of wakatime-cli.

### Fixed
- Normal coding was counted as "AI coding" while an AI agent ran somewhere else.
- AI agent sessions could land in the wrong project.
- "Log In / Switch Account…" crashed on IntelliJ 2026.2 and newer.
- Gradle/Maven build tasks didn't count as "building".
- Any diff counted as "code reviewing"; now only real PR reviews do.
- One-line AI completions counted 0 AI lines.
- git pull and other outside changes were counted as your typing.
- Saving several files at once could send the wrong cursor position.
- A `.wakatime.cfg` saved by some Windows tools wasn't read (asked to log in again).
- Saving Settings could lose lines in `.wakatime.cfg`, and briefly froze the IDE.
- Long CLI runs were stopped halfway, losing activity.
- The same file could show up as two languages ("Java" and "JAVA").
- Debug mode didn't write anything to the log.

### Security
- Proxy passwords are no longer written to the IDE log.
- A failed download no longer turns off certificate checks for the whole IDE.
- Login errors no longer show the server's raw response.

## [1.0.0]

- Initial release of Hackatime for JetBrains IDEs (2023.1 and newer).
- One-click Hackatime Login: the browser opens, you authorize, and your API key is configured automatically.
- Shows which Hackatime account you're connected as.
- Your existing `~/.wakatime.cfg` settings are kept; only Hackatime's keys are updated.
- Coding time with no detectable project is no longer sent under a made-up "Unknown Project" name.
- Status bar shows today's coding time from Hackatime (with a Hackatime icon in light and dark themes).
- Near-live tracking: while you work in a file, activity is recorded every 30 seconds.
- No more "connected" popups. The status bar says "Hackatime connected!", then "Start coding!" until your first time today shows up.
- New "HACKATIME IS CONNECTED!" page after logging in in the browser.
