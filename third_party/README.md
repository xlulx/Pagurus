# third_party

Code taken from other projects, **unmodified**. Each project has its own
folder:

```
third_party/<project>/
  UPSTREAM   source URL, commit, date, license, files taken, local modifications
  src/       the original files, exactly as upstream has them
```

Our changes never go here: they are patch files in `../patches/<project>/`,
applied in order at build time. Use `tools/upstream-sync` to add, update and check projects. See `THIRD_PARTY.md` and docs/ROADMAP.md,
section 11.
