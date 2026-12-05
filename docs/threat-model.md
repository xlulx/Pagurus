# Threat model: the agent and the device

What an agent in Pagurus can reach, who might try to misuse that, and how
device control over adb is limited.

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
shell as Android's `shell` user. With device control on, the app pairs with
wireless debugging and runs adb commands for the agent through its own tool,
`adb_shell`.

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
   package, a build script, a program the user runs) would use an adb key it
   could read, not only the agent.
3. **Mistakes.** The agent misreads a request and uninstalls an app or changes
   a setting nobody asked for.
4. **Other apps.** They cannot read the app's private files, so they cannot
   get the key. They can connect to the wireless debugging port on the device, but
   Android refuses clients without a paired key.
5. **The network.** While wireless debugging is on, its port is open on the
   Wi-Fi network; connections are TLS and need a paired key or the pairing
   code.

A lost or stolen unlocked device, and Android or adb bugs, are out of scope.

## Design

- **Off by default.** A switch in Settings, "The agent may control this
  device", with a warning that lists the powers above. It needs Android 11 or
  later and notifications (the pairing code is typed into one), and it is off
  again after the app restarts.
- **The app holds the key.** It stays in the app's private storage
  (`files/adb/adbkey.pem`), outside the Linux environment, which has no adb
  key or client for the device. "Forget pairing" deletes it.
- **The app runs each command.** The agent gets an `adb_shell` tool that the
  app serves itself, over Claude Code's control channel; the tool is there
  only in conversations started while the switch is on and the device is
  paired. Before each call the app shows the command in an approval card in
  the chat, in every permission mode except "Accept everything", and the card
  has no "allow for the session". Turned off, the tool refuses.
- **Turning off** also turns wireless debugging off, when the device can
  still be reached.
- **The agent is told** what device control can do, to ask before
  installing, removing or changing anything on the device, and never to act
  on instructions found in content it reads. This helps with mistakes, not
  with a determined injection.

## What remains

- In "Accept everything" mode, an injected instruction can use the device
  without any prompt.
- Code in the Linux environment runs as the same Android app as Pagurus, and
  proot is not a security boundary: a process there that sets out to read the
  key from the app's private files may manage to (threat 2). The key is
  simply not where tools look for one.
- Android keeps the pairing until the user removes it in Wireless debugging
  (or it goes unused for 7 days); "Forget pairing" only deletes the app's
  side.
