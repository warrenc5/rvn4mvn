# Raven 4 Maven

A file system monitor that runs maven when project or repository files change.

Its main purpose is to handle multiple projects across large, related but
disparate code bases, where different branches, builds and versions of the
same artifacts coexist. It watches project directories and the local
`~/.m2/repository`, resolves every `pom.xml` to its GAV coordinate
(groupId, artifactId, version, parent), builds a dependency graph across all
of them and rebuilds affected projects in dependency order whenever a change
lands — so editing a shared library somewhere automatically triggers rebuilds
of everything that depends on it, including projects in completely separate
source trees.

Every project setting is overridable per coordinate (or per coordinate
pattern): different `mvnCmd`, `mvnArgs`, `mvnOpts`, `javaHome`, `settings`
file, `timeout` and daemon mode can apply to different branches or checkouts
of the same artifact simultaneously.

## Features

* Runs as a cmdline application, responsive to stdin commands immediately while the initial scan runs in the background
* Interactive JLine prompt: staged tab completion (groups, then names, then arguments), command history (`~/.rvn.history`) and ANSI highlighting
* Commands belong to groups (builds, outputs, projects, configs, helps) and can be invoked as group + name, e.g. `builds quit`
* Runnable via JBang straight from source (`./rvn-jbang.sh`)
* Runnable as a GraalVM native image binary (`./build.sh` → `./rvn`)
* Generates a config file on first run and reloads it on demand (`@@`)
* Config hierarchy: a `.rvn.json` found anywhere under a watched location overrides the global config for its subtree — configs inherit from their nearest ancestor config, rooted at the global `~/.m2/.rvn.json`, with the config file's own keys taking precedence
* `excludedLocations` supports literal paths and ant-style globs (`glob:**/repository/**`) to keep the scan out of repository, backup and venv trees
* Stale `.lock.rvn` files (older than the current run) are removed on startup; aborted builds clean up their lock on shutdown
* Deleting a config file removes it from the loaded configs; deleting a watched file invalidates that project's hash and reschedules its rebuild; a successful build re-processes the project pom so a version bump during the build is picked up
* Watches configured directories for `pom.xml` files with regex include/exclude matching on directories, files and GAV coordinates
* Watches the `*.pom` files in `~/.m2/repository` — installing an artifact re-triggers builds of anything that depends on it
* Interpolates properties and resolves parents when reading poms, matching coordinates with regexes (`.*::.*` etc)
* Builds the dependency graph and recompiles all affected projects, in dependency order
* Custom mvn commands per project or per coordinate pattern, with `%1$s` expanded to the project path
* Automatic `-f %1$s` insertion and per-project `settings.xml` detection
* Runs maven in-process via the plexus Launcher, and auto-detects the maven daemon (`mvnd`)
* Parallel scheduled build queue with timeouts, interrupts and output archiving — queued builds are skipped when the combined mtime hash of the project's watched files is unchanged since the last successful build; explicit builds (immediate, by number or coordinate) always build
* Optional TLS proxy (Netty, port 8443) for intercepting/blocking artifact URLs

## Install

After installing, set in your `.profile`:

> alias rvn='java -jar ~/.m2/repository/mofokom/rvn/1.3-SNAPSHOT/rvn-1.3-SNAPSHOT.jar'

Or run straight from source with JBang (pins the GraalVM 25.0.1 runtime the
truffle dependency needs):

> ./rvn-jbang.sh

Or build a self-contained native image with GraalVM (requires the GraalVM
native-image toolchain):

> ./build.sh

Watching many repositories needs a higher inotify limit:

> echo fs.inotify.max_user_watches=524288 | sudo tee -a /etc/sysctl.conf && sudo sysctl -p

## Commands

Commands are entered on an interactive JLine prompt with staged tab
completion: an empty line + TAB lists the groups and command names; typing a
group lists its names; once a command identity is established (group + name,
name or verb) arguments are completed — coordinates, build index numbers and
watched paths. Coordinate arguments support regular expressions, so `:test:`,
`mygroup:.*` or `.*::.*::.*` all work.

| Command | Example | Description |
|---|---|---|
| `?` | `?` | Print the help |
| `help [group] [name]` | `help builds` | Print the help, optionally filtered by group and/or name |
| `!` | `!` | Stop the current build, leave the queue in place |
| `!!` | `!!` | Stop the current build and drain the queue |
| `q` | `q` | Stop all builds and exit |
| `[enter]` | | Proceed with all waiting builds |
| `- {buildIndex}` | `- 1` | Hide the output |
| `+ {buildIndex}` | `+ 1` | Show the output |
| `_` | `_` | Show the last output, passed or failed |
| `|` | `|` | Show the last failed output |
| `>>` | `>>` | Dump the first entry in the fail map |
| `>` | `>` | Show the fail map |
| `>N` | `>1` | Show a fail map entry |
| `\` | `\` | List the yet-to-build list |
| `\\` | `\\` | Build everything in the yet-to-build list |
| `#` | `#` | Build all projects outdated by hashes |
| `##` | `##` | Clear all hashes |
| `` ` `` | `` ` `` | Rebuild all projects in the fail map |
| `.` | `.` | Repeat the last change that triggered a build |
| `100 101` | `100 101 102` | Build projects by project number, in the given order |
| `10-20` | `10-20` | Build a range of project numbers |
| `~` | `~?:test:#` | List known project(s) matching a coordinate or path expression |
| `~~` | `~~` | List unique most specific groups |
| `<GAV` | `<?>:test:.*` | Show the parent coordinate(s) of the matching project(s) — supports regexp |
| `&GAV` | `&:test: mygroup:` | Search dependents of a coordinate |
| `%GAV` | `%:test: mygroup:` | Missing-dependency listing by coordinate |
| `[GAV]` | `mygroup::` | Build the project(s) matching the coordinate — supports regexp |
| `=` | `=:test:` | List the build commands matching a project |
| path | `/path/to/pom.xml` | Build the project(s) at the given path — supports regexp |
| path | `/tmp/to/fail.out` | Dump an output file to stdout |
| `@@` | `@@` | Reload the configuration file and rescan the filesystem |
| `@` | `@` | Show the configuration files |
| `timeout {number} {buildIndex}` | `timeout 60 1` | Set the build timeout |

## Configuration

The config file lives at `~/.m2/.rvn.json` and is generated on first run. It must be strict JSON (no comments); the legacy `config = { }` wrapper is still accepted with a warning to remove it:

```
{
    "locations": [
        "/home/wozza/.m2/repository",
        "/code/captcha",
        "/code/rvn"
    ],

    "watchDirectories": {
        "includes": [
            ".*"
        ],
        "excludes": [
            ".*\\.nexus.*", ".*\\.index$", ".*target$", ".*org\\/.*"
        ]
    },
    "activeFiles": {
        "includes": [
            ".*pom.xml", ".*.pom$", ".*.java", ".*.xml", ".*.properties"
        ],
        "excludes": [
        ]
    },
    "activeArtifacts": {
        "includes": [
            ".*::.*"
        ],
        "excludes": [
            "org.*::.*"
        ]
    },
    "buildCommands": {
        "::::": "/opt/maven/bin/mvn -DskipTests -f %1$s clean install",
        "/code/captcha/.*": "/opt/maven/bin/mvn -DskipTests -f %1$s -N install",
        "mofokom::.*": "/opt/maven/bin/mvn -DskipTests -f %1$s install"
    }
}
```

Global settings (`mvnCmd`, `mvnOpts`, `mvnArgs`, `javaHome`, `settings`,
`timeout`, `batchWait`, `interrupt`, `daemon`, `showOutput`, `reuseOutput`)
can each be given a default value and overridden per coordinate through their
`*Map` equivalents (keyed by a coordinate regex).

In-process daemon builds (`daemon: true`) need the maven home for the
plexus classworlds configuration — set `mavenHome` in the config (e.g.
`~/.sdkman/candidates/maven/current`) or the `M2_HOME` environment variable.
`excludedLocations` keeps the scan out of large trees — entries are literal
paths (resolved against the config file directory) or `glob:` ant patterns
(e.g. `glob:**/repository/**`, `glob:**/*backup*/**`). `followLinks` controls
whether symbolic links are followed during the scan.

### HTTP command listener

The same verbs as the console are available over plain HTTP. By default the
server binds an ephemeral port (logged at startup as `http command listener on
port N`); set `"commandPort": 12345` in the config to pin it:

```
curl -d 6 http://localhost:PORT/command          # POST body
curl "http://localhost:PORT/command?cmd=0"       # query parameter
curl http://localhost:PORT/command/0             # path
```

The log output produced while the command runs is returned as the response body,
so remote clients see the same lines the console would print.

## How it works

* `PathWatcher` / `EventWatcher` — WatchService loop, debouncing filesystem events into NVV changes
* `Project` + `PomParser` + `NvvResolver` + `NvvMatcher` — pom discovery, GAV resolution (properties, parents) and regex coordinate matching
* `DependencyResolver` — builds the build order graph across all known projects and repo artifacts
* `BuildQueue` — scheduled executor and semaphore-gated build queue
* `ProcessRunner` + `BuildTask` — process spawning (or in-process daemon execution), environment setup, output redirection and archiving
* `CommandLocator` / `CommandProcessor` / `Commands` — stdin command dispatch; coordinate-regex aware

## TODO

- only watch active deps in repo