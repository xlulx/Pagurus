# Security

## Reporting a problem

Please do not open a public issue for a security problem. Report it
privately through GitHub instead:
[**Report a vulnerability**](https://github.com/xlulx/Pagurus/security/advisories/new)
(the repository's Security tab). The aim is to answer within a week.

Useful details: the app version (Settings → About), the device and Android
version, what an attacker can do, and how to reproduce it.

## What counts

- Another app or a web page getting into the Linux environment, its files or
  the agent's session.
- The app running something the user did not ask for, or the agent running a
  tool without the permission the user chose.
- Secrets (the Claude sign-in, keys) leaving the device or becoming readable
  by other apps.
- A downloaded component (the Debian image) being used without its checksum
  matching.

What an agent can reach, and the planned limits on device control:
[docs/threat-model.md](docs/threat-model.md).

Problems in Claude Code itself go to Anthropic
([HackerOne](https://hackerone.com/anthropic-vdp)); problems in Debian
packages go to Debian.

## Supported versions

Only the latest release gets fixes.

## Releases

Release APKs are built and signed only by the Release workflow in this
repository. Test builds (the "Pagurus Dev" app) are signed with a key that is
public on purpose (`app/keystores/dev.jks`); install them only from places
you trust.
