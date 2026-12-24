<!-- Modified by j3. -->
# Contributing to j3

j3 is a personal project. Issues are welcome. Before you write a large change, open an issue first, so that we can agree on it.

## Where the code is

- All of j3's own code is in [`plugins/j3`](./plugins/j3): Kotlin, with its tests in `plugins/j3/testSrc`.
- The rest of this repository is the platform that j3 is built on, as forked by [Rebased](https://github.com/DetachHead/rebased). The [README](./README.md#credits) has the credits.
- j3 changes the platform as little as possible. Every file j3 changes outside `plugins/j3` has a row in [`plugins/j3/PLATFORM_EDITS.md`](./plugins/j3/PLATFORM_EDITS.md) that says why. A pull request that changes such a file adds its row.

## What you need

- macOS on Apple Silicon. The release builds for Windows and Linux are made on GitHub, and building there on your own computer is not tried yet.
- Git, and plenty of free disk space: the build and its caches are large.
- Nothing else: `./bazel.cmd` gets Bazel and the JDK it needs.

## Build, test, run

Run the j3 tests:

```bash
./bazel.cmd test //plugins/j3:j3-tests_test
```

Build the app image (`out/idea-ce/artifacts/j3-aarch64.dmg`):

```bash
./installers.cmd -Dintellij.build.target.os=current \
  -Dintellij.build.target.arch=aarch64 \
  -Dintellij.build.skip.build.steps=maven_artifacts
```

Run a development build from this checkout:

```bash
./bazel.cmd run //build:idea_community
```

Start it with `JAVA_TOOL_OPTIONS=-Dj3.home=$HOME/.j3-dev` so it keeps its threads in `~/.j3-dev`. Your own `~/.j3` then stays untouched.

## How a change is made here

- **Tests first.** Write a test that fails, then make it pass. The whole suite must pass before a commit.
- **UI follows its design.** A visible change starts from a drawn design, and the code follows it exactly.
- **Privacy rules hold everywhere.** j3 never handles, stores or logs API keys, passwords, tokens, account names, or machine ids.
- **No language servers, and no new network calls.** j3 goes online only where [`PRIVACY.md`](./PRIVACY.md) says. A change that needs a new place changes that page too, and is discussed first.
- **Agents stay out of tests.** Tests and development runs never send a prompt to a real agent; they use j3's Replay agent.

## Keeping up with the platform

j3 follows Rebased, which follows the releases of the platform. How Rebased merges upstream releases is described in [Rebased's own contributing guide](https://github.com/DetachHead/rebased/blob/master/CONTRIBUTING.md).

Rebased does not accept AI-generated code. j3 is written with coding agents, so do not send j3's code to Rebased.
