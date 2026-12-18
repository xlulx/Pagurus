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
everything" approves all of them; it is off by default and warns once. A
conversation opened again takes its other modes from its transcript, never
this one: other programs can write the transcript.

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
   get the key. They reach the Linux home folder only through the system file
   picker, after the user picks it, and links there never lead outside Linux.
   They can connect to the wireless debugging port on the device, but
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
  app serves itself, over Claude Code's control channel, in every
  conversation on Android 11 or later. While the switch is off or the device
  is not paired, the tool refuses; turning it on works in open conversations
  too.
- **Claude Code asks first,** as for its own tools: the permission card shows
  the command. Its permission mode and rules decide, as for any other tool.
- **Each command is checked again just before it is sent,** once connected,
  so turning off or forgetting while it connects sends nothing, even if
  device control is turned on again meanwhile. A command
  that may have reached the device is not sent again: if the connection
  breaks after sending, the agent is told it may have run.
- **Turning off** also turns wireless debugging off, when the device can
  still be reached and device control is still off when it is sent. Turning off or forgetting also ends a pairing in
  progress: its notification closes, and a code typed later pairs nothing. A
  code goes only to the pairing dialog it was asked for.
- **The agent is told** what device control can do, to ask before
  installing, removing or changing anything on the device, and never to act
  on instructions found in content it reads. This helps with mistakes, not
  with a determined injection.

## What remains

- Claude Code may run a device command without asking: in "Accept
  everything" mode, in auto mode when its classifier allows the call, after
  "Always in this session" (which allows every device command for the rest
  of the session), or when a rule allows the tool. Rules are read from
  settings files in the Linux environment (`~/.claude/settings.json`, a
  project's `.claude/settings.json`), so a repository or a program there can
  add one. An injected instruction can then use the device without a prompt.
- Code in the Linux environment runs as the same Android app as Pagurus, and
  proot is not a security boundary: a process there that sets out to read the
  key from the app's private files may manage to (threat 2). The key is
  simply not where tools look for one.
- What is typed on the desktop with the on-screen keyboard, passwords
  included, goes through `pagurus-input`, a program in the Linux
  environment that KWin runs as its input method, on its way to the window
  it is typed into. A program there
  that sets out to read it may manage to, as it may read anything else in
  the environment: install only programs you trust.
- `pagurus-input` also tells the app when a text field in a desktop app is
  focused, and of what kind. For a password, a PIN or a field marked hidden
  or sensitive, the Android keyboard is asked to show no suggestions and
  learn nothing, as outside a text field. A desktop app that does not mark
  its password field so gets suggestions there, and the Android keyboard
  may learn what is typed. When the focus moves to a private field, the
  keyboard is told about 50 milliseconds later (`pagurus-input` waits for
  everything KWin has to say about the field): a key pressed before then
  reaches a keyboard still set up for the field before.
- For a field that is not private, `pagurus-input` also passes on the text
  around the cursor (up to 4000 bytes), which the Android keyboard reads for
  its suggestions and corrections, and may learn from. It never passes on a
  private field's text. As above, a field the desktop app does not mark as
  private is not private here.
  Text composed for one field is dropped once another has the focus, so it
  does not land in a field the keyboard was not set up for.
  A program that takes `pagurus-input`'s place can report any field as not
  private, and so have the Android keyboard suggest and learn there.
- Android keeps the pairing until the user removes it in Wireless debugging
  (or it goes unused for 7 days); "Forget pairing" only deletes the app's
  side.
