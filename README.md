# Hackatime for JetBrains IDEs

Track your coding time in IntelliJ IDEA, PyCharm, WebStorm, CLion, GoLand, Rider, Android Studio and every other
JetBrains IDE, and see it on your [Hackatime](https://hackatime.hackclub.com) dashboard. Built for
[Hack Club](https://hackclub.com).

**Version:** 1.0.1 · **Supported IDEs:** 2023.1 and newer

## Features

- **One-click login**: log in with your Hackatime account and the plugin sets up your API key for you.
- **Today's time** in the status bar and the top toolbar (total and the current project).
- **Switch accounts** without logging out in your browser first.
- **AI vs human tracking**: Hackatime sees which lines you typed and which lines AI wrote. AI agents editing your code
  count as "AI coding".
- **Categories**: coding, AI coding, debugging, building, and code reviewing (pull/merge request reviews).
- **Hack Club checks**: warns you if your config hides file or project names, if the WakaTime plugin is also enabled,
  or if a project has no Git repository.

## Install

1. Download the latest `hackatime-jetbrains-x.y.z.zip` from
   [Releases](https://github.com/KuzuiYaridomi/Hackatime-Jetbrains/releases). Don't unzip it.
2. In your IDE, open **Settings → Plugins → ⚙ → Install Plugin from Disk…** and pick the zip.
3. Restart the IDE.

(Marketplace listing coming soon.)

## Set up

1. Open any project. The plugin asks to connect to Hackatime. Click **Yes, proceed!**
2. Your browser opens. Log in to Hackatime and authorize the plugin.
3. Done. The status bar shows **Hackatime connected!** and then your time for today.

To log in again or use a different account: **Tools → Hackatime → Log In / Switch Account…**

## The Hackatime menu

Find it under **Tools → Hackatime**, or click the clock in the status bar or toolbar.

| Item | What it does |
|---|---|
| Log In / Switch Account… | Log in, or switch to another Hackatime account |
| Open Hackatime Dashboard | Opens your dashboard in the browser |
| Open Config File | Opens `~/.wakatime.cfg` in the editor |
| Open Log File | Opens hackatime-cli's log (`~/.wakatime/wakatime.log`) |
| Warn About Projects Without Git | Turns the "no Git repository" hint on or off |
| Sync AI Agent Transcripts | Also sends sessions of AI agents you run outside the IDE (Claude Code, Codex…). Off by default |
| Hackatime Settings… | API key, proxy, debug logging, status bar on/off |

## Your config file

Settings live in `~/.wakatime.cfg`, the same file hackatime-cli and other editor plugins read, so your other editors
keep working. The plugin only changes its own keys (`api_url`, `api_key`, …) and leaves everything else alone.

## Troubleshooting

- **No time showing up?** Check the status bar. "log in again" means your API key was rejected: use
  **Log In / Switch Account…**.
- **Need details?** Turn on **Debug** in **Hackatime Settings…**, then open **Help → Show Log in Explorer/Finder**
  (`idea.log`) and look for lines with `Hackatime`. Also check **Open Log File**.
- **Behind a proxy?** Set it in **Hackatime Settings…** or in the IDE's HTTP proxy settings.
- **Still stuck?** Ask in the Hack Club Slack.

## Building from source

Needs JDK 17 or newer.

```bash
./gradlew runIde        # sandbox IDE with the plugin (uses your real ~/.wakatime.cfg, back it up first!)
./gradlew buildPlugin   # installable zip in build/distributions/
./gradlew test          # unit tests
./gradlew verifyPlugin  # compatibility check against IntelliJ 2023.1 … newest
```

On Windows use `.\gradlew.bat` instead of `./gradlew`.

## Changelog

See [CHANGELOG.md](CHANGELOG.md).

## Credits & license

This plugin is a fork of [wakatime/jetbrains-wakatime](https://github.com/wakatime/jetbrains-wakatime), written by
Alan Hamlett and contributors, and is distributed under the same [BSD 3-Clause license](LICENSE). It is not affiliated
with or endorsed by WakaTime.
