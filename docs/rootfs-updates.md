# Rootfs updates

How a new rootfs reaches an installed app, what it keeps, and how the app
changes an installed rootfs when its layout changes.

## Versions

A rootfs version is a whole number (`rootfs/build.sh OUTDIR VERSION`). The
`Rootfs` workflow publishes it to `xlulx/Pagurus-Components` and updates the
`rootfs` entry of `catalog.json`, so a new rootfs needs no app release. An
entry's `minAppVersionCode` keeps it from apps too old for it.

The installed version, its SHA-256 and its format are in
`files/linux/rootfs.properties`.

The app also carries one rootfs entry, `ComponentCatalog.BUILT_IN_ROOTFS`: it
installs that one when the catalog cannot be read, and checks an archive
installed "From a file…" against it then. Set it to the catalog's rootfs
before an app release.

## Updating

Settings shows "Debian rootfs N is available" when the catalog has a higher
version than the installed one (`LinuxEnvironment.updateAvailable`). It
checks once per app start, and says nothing when the catalog cannot be read.
**Update** asks first, then:

1. downloads the archive (resuming a partial download) and checks its SHA-256;
2. unpacks it into `rootfs.staging/` and checks it is a rootfs;
3. closes terminals and conversations, which run in the old rootfs;
4. moves the old rootfs's `/root` and `/home` to `rootfs.keep/`;
5. swaps the new rootfs in and moves them back: `/root` in place of the
   image's, and each folder of `/home` in place of the image's folder of that
   name (a user the image adds keeps its new home);
6. records the new rootfs and deletes the old one.

Only the home folders (`/root` and `/home`) are kept: projects, Claude Code
and its sign-in, conversations (transcripts in `~/.claude`) and dotfiles.
Everything else comes from the new image, so packages installed with apt and
changes outside the home folders are gone. The confirmation says so. Security updates do not
need a new rootfs: `apt upgrade` in the environment gets them.

Moving folders is a rename on the same file system, so it takes no time
whatever the home folders hold.

### When it is cut short

`RootfsInstaller.install` never leaves a mix of two rootfs:

- Up to step 3 the old rootfs is untouched. A failure, or `beforeReplace`
  throwing, leaves it installed.
- The marker (`rootfs.properties`) is deleted before step 4. From then on a
  crash reads as "not installed", and the user installs again.
- The home folders wait in `rootfs.keep/` until a single rename moves each
  into the new rootfs; the image's `/home` folders the user lacks are moved
  into the kept `/home` first. The next install finds what is still there and
  keeps it rather than the folders of whatever rootfs is on disk (an older
  app kept only `/root`, in `home.keep/`; it is still read). **Remove**
  deletes them with the rest.

## Formats and migrations

`RootfsInstaller.FORMAT` is the layout of an installed rootfs that the app
expects; `rootfs.properties` records the format a rootfs has been brought to.
A rootfs installed before formats were recorded is format 1.

When the app changes what it expects of an installed rootfs (a file moves,
a setting changes), it raises `FORMAT` and adds a step to
`RootfsInstaller.MIGRATIONS` under the new number. Before starting any
process, the app runs the steps above the recorded format in order, and
records each format once its step succeeds; a step that fails runs again next
time. Steps must be safe to repeat.

A new rootfs version is not a migration: an update installs a new image with
the current format.
