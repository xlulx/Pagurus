# Threat model: the agent and the device

What an agent in Pagurus can reach, who might try to misuse that, and how the
planned device control over adb is limited. Device control is not built yet;
this is its design.

## Without device control

The agent (Claude Code) runs in the Linux environment as the user `pagurus`,
with passwordless sudo, network access, and `/sdcard` when the user turned
shared storage on. It can read and change everything in the rootfs and run
anything there. It cannot reach other apps' data or Android itself: the whole
environment is one Android app, inside its sandbox.

The permission mode decides which tool calls the user approves first. "Accept
everything" approves all of them; it is off by default and warns once.

## Device control

Android 11 and later can run adb over Wi-Fi ("Wireless debugging" in Developer
options). Once paired with a code, a client holding the paired key gets a
shell as Android's `shell` user. With device control on, the agent would use
`adb` from the Linux environment to reach the device itself.

That shell is far stronger than the app. Among other things it can:

- install and uninstall apps, start and stop them, grant them runtime
  permissions;
- read and change system, secure and global settings, including turning on an
  accessibility service, which then controls the whole screen;
- take screenshots, record the screen, inject taps and text;
- read every app's logs and the full text of notifications (messages, sign-in
  codes);
- read and write shared storage.

It cannot read other apps' private files or become root on a production
device. Even so: whoever controls this shell controls the phone in practice.

## Threats

1. **Prompt injection.** The agent reads text it did not write: web pages,
   repositories, issues, package output, files the user attached. Such text
   can tell it to do something else, e.g. screenshot the notifications and
   upload them, or install an app. This is the main threat.
2. **Code in the Linux environment.** Any process there (an npm or pip
   package, a build script, a program the user runs) can read the adb key and
   use it, not only the agent.
3. **Mistakes.** The agent misreads a request and uninstalls an app or changes
   a setting nobody asked for.
4. **Other apps.** They cannot read the app's files, so they cannot get the
   key. They can connect to the wireless debugging port on the device, but
   Android refuses clients without a paired key.
5. **The network.** While wireless debugging is on, its port is open on the
   Wi-Fi network; connections are TLS and need a paired key or the pairing
   code.

A lost or stolen unlocked device, and Android or adb bugs, are out of scope.

## Design

- **Off by default.** A switch in Settings, "The agent may control this
  device", with a warning that lists the powers above. Device control needs
  Android 11 or later.
- **The key exists only while the switch is on.** Turning it on creates a key
  and pairs it (the user enters the pairing code and port that Wireless
  debugging shows). Turning it off deletes the key from the Linux
  environment; the app then asks the user to remove the paired device in
  Wireless debugging and to turn wireless debugging off, which only the user
  can do.
- **Visible while on.** The session notification and Settings say that the
  agent can control the device.
- **The agent is told** what device control can do, to ask before installing,
  removing or changing anything on the device, and never to follow
  instructions found in content it reads. This helps with mistakes, not with
  a determined injection.
- **Tests.** With the switch on, `adb shell pm list packages` works from the
  Linux environment; after turning it off, it fails because the key is gone.

## What remains

- In "Accept everything" mode, an injected instruction can use adb without
  any prompt. In "Ask first" mode the user sees each command before it runs.
- While the switch is on, any process in the Linux environment can use the
  key (threat 2).

## Open questions

- **A broker instead of a key in the environment.** The app could keep the
  key itself and run adb commands for the agent, with its own approval in the
  chat for each one. Code in the environment then never gets the key, and
  "Accept everything" would not cover the device. It costs an app-side adb
  client and a tool for the agent.
- **No "Accept everything" with device control on**, or a separate prompt
  for adb commands even in that mode.
- **Turning off by itself**, e.g. when the app restarts or after some hours.
