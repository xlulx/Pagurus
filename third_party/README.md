# third_party

Code taken from other projects, each in its own folder:

```
third_party/<project>/
  UPSTREAM   source URL, commit, date, license, files taken, local modifications
  src/       the original files, exactly as upstream has them; never edited
  patches/   our changes, one patch file per change, applied in name order
```

`droiddeck/proot-patches/` holds our changes to proot itself: DroidDeck's
build script applies them to termux/proot after its own.

Some projects also hold our build files for their code (Gradle modules,
`CMakeLists.txt`, configuration headers) and code generated from it
(the Wayland projects' `generated/`, by `tools/wayland-generate`).

- Each patch starts with a short note saying what it changes and why.
- Keep patches small. Bigger changes belong in our own files, not in patched
  upstream files; prefer leaving upstream code out of the build over deleting
  it.
- Patches that help upstream too are also sent there; once merged upstream,
  the patch is dropped here.

Use `tools/upstream-sync` to add, update and check projects: `apply NAME
OUTDIR` writes the patched code, `check` tells whether every patch still
applies. See `THIRD_PARTY.md`.
