# patches

Our changes to the code in `../third_party/`, one patch file per change:

```
patches/<project>/
  0001-short-description.patch
  0002-...
```

- Each patch starts with a short note saying what it changes and why.
- Keep patches small. Bigger changes belong in our own files, not in patched
  upstream files; prefer leaving upstream code out of the build over deleting
  it.
- Patches that help upstream too are also sent there; once merged upstream,
  the patch is dropped here.

`tools/upstream-sync apply NAME OUTDIR` writes the patched code; `check`
tells whether every patch still applies.
