# Contributing

Thanks for your interest. Pagurus is in alpha. Bug reports are very welcome:
use the issue templates, and say which device and Android version you use.
For larger changes, open an issue first so we can agree on the approach.

## Ground rules

- Code, comments, commit messages and documentation are in English.
- Follow the official Kotlin style guide. In Compose, hoist state.
- Source folders leave out each module's root package, as the style guide
  allows: `io.github.xlulx.pagurus.agent.AgentChat` is in
  `agent/src/main/kotlin/AgentChat.kt`, `io.github.xlulx.pagurus.ui.ChatPane`
  in `app/src/main/kotlin/ui/ChatPane.kt`.
- Every feature comes with unit tests.
- Comments are rare and factual: they explain only non-obvious external
  constraints or invariants.
- Keep commits small and focused.
- Never commit secrets: keystores (other than the public dev key), API keys,
  adb keys.

## Code from other projects

- Files under `third_party/<project>/src/` are never edited directly. Put each
  change in its own patch file under `third_party/<project>/patches/`, with a
  short note at the top saying why.
- Keep the original copyright headers and update `THIRD_PARTY.md` and the
  project's `UPSTREAM` file.
- Fixes that help the original project too should also be sent upstream.

## Building

See the Development section of the [README](README.md).

## License

By contributing you agree that your contributions are licensed under the
GNU General Public License, version 3 or later.
