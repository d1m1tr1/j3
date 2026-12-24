# Release notes

Each release of j3 has one file here: `<version>.md`, for example `0.1.1.md`.

- The Release workflow reads the file at the commit it builds. It is the text of the release on GitHub.
- The workflow fails at its start when the file is not there or is empty.
- The app says the version of `plugins/j3/resources/j3/version.txt`. The workflow fails at its start when the tag is another version.
- Write for a user of j3: what is new, what is fixed, what to know before the update. Short sentences. No commit hashes.
- Sections, each only when it has a line: `In short` and `Before you update` for a large release, then `New`, `Changed`, `Fixed`, `Known problems`.
- The workflow adds the `Downloads` section itself.
