# thurin

Claude Code (`~/.claude.json`) and Claude Desktop (`claude_desktop_config.json`) keep MCP server API keys
in plaintext, in the `env` block of each stdio server and the `headers` block of each HTTP server. Anyone or
anything that can read those files (backups, dotfile sync, a screen share, an accidental commit) gets the keys.

**thurin** moves those secrets into your operating system's credential store: Windows Credential Manager, the
macOS Keychain, or KDE Wallet / GNOME Keyring on Linux. Together these are called the **Credential Manager**
below. thurin then rewrites each MCP entry so the secrets are injected at launch time:

- **stdio servers** are started through `thurin launch`. It reads the secrets, adds them to the server's
  environment, runs the server with its stdio passed straight through, and exits with the server's exit code.
- **HTTP servers** get a Claude Code `headersHelper` that runs `thurin headers`, which prints the headers with
  the secrets filled in.

If no Credential Manager is available, thurin stops with an error (exit code 3). It never falls back to a file.

## Quickstart

1. Download the binary for your OS from the
   [latest release](https://github.com/jitunicornfx/thurin/releases/latest), check it against `SHA256SUMS`,
   and put it somewhere permanent, such as `C:\Tools\thurin\thurin.exe` or `/usr/local/bin/thurin`.
   The migrated configs point at this absolute path. Releases after 0.1.1 are also signed with build
   provenance: `gh attestation verify thurin-windows-x64.exe --repo jitunicornfx/thurin`.
2. Quit Claude Code and Claude Desktop, because they rewrite their config files while running.
3. Preview what would move:
   ```
   thurin migrate-secrets --dry-run
   ```
4. Migrate. thurin stores and verifies every secret, asks before it rewrites anything, and saves a backup:
   ```
   thurin migrate-secrets
   ```
5. Start Claude again and check your MCP servers work. If they don't, `thurin restore` puts the original
   entries back.
6. Delete the backup in `~/.thurin/backups/` (it contains the old plaintext secrets), then confirm everything
   is clean:
   ```
   thurin inspect
   ```

## Commands

| Command | Summary |
|---|---|
| `thurin migrate-secrets [--dry-run] [--yes] [--exclude [SERVER:]VAR]... [--thurin-path PATH]` | Finds credential-like `env` / `headers` values in `mcpServers` (top level and per-project in `.claude.json`, plus `claude_desktop_config.json`). Stores each one in the Credential Manager, reads it back to verify it, asks for confirmation, writes a backup to `~/.thurin/backups/thurin.<timestamp>.json`, and then rewrites the entries. `--dry-run` only reports. |
| `thurin restore [BACKUP] [--dry-run] [--yes]` | Undoes a migration: puts the original entries from a backup (the newest by default) back, with their plaintext secrets. Only entries thurin wraps now are replaced; the rest of the config stays as it is. |
| `thurin launch [--unhide VAR=CREDENTIAL]... -- COMMAND [ARGS]...` | Starts an MCP server with `VAR` set to the stored credential. Writes nothing to stdout, stops the server when it is stopped itself, and returns the server's exit code. |
| `thurin headers --header "NAME=TEMPLATE"...` | Prints a JSON object of HTTP headers for Claude Code's `headersHelper`. `{{credential-name}}` in a template is replaced by the stored secret. |
| `thurin inspect` | Reports plaintext credentials that thurin doesn't wrap, thurin entries whose credential is missing or malformed, secrets in command-line arguments or URLs, and leftover migration backups. Exits 1 if it finds anything. |
| `thurin add <mcp-name> [credential] [--stdin]` | Stores a new credential and prints its generated name, for example `insightidr-3f0c…`. |
| `thurin set <credential-name> [credential] [--stdin]` | Replaces the secret stored under an existing name. |
| `thurin delete <credential-name> [--yes]` | Deletes a credential, after warning if a config still references it. |
| `thurin update-check` | Checks GitHub for a newer release right away. |
| `thurin --version` | Prints the version. |

Global option: `--no-update-check`, or set `THURIN_NO_UPDATE_CHECK=1`.
`migrate-secrets`, `inspect` and `delete` also accept `--claude-config PATH` and `--desktop-config PATH` to
work on specific files instead of the auto-detected ones.

For `add` and `set`, leave out the credential to be prompted with hidden input, or pipe it in with `--stdin`.
Passing it as an argument works, but it can end up in shell history and process listings, so thurin warns
when you do that.

### What counts as a credential

Variable and header names are split into words (on `_`, `-`, `.` and camelCase). A name counts as a
credential when any word is one of API, KEY, APIKEY, PASSWORD, PASSWD, PWD, PASS, SECRET, ID, TOKEN,
DATABASE, AUTH, AUTHORIZATION, CREDENTIAL(S), COOKIE, PAT or BEARER, or ends in TOKEN, SECRET, PASSWORD,
APIKEY, ACCESSKEY or SECRETKEY. Whole words matter: `CLIENT_ID` matches, but `INSIGHTIDR_REGION` doesn't.
Empty values, values containing a `${VAR}` reference (such as `Bearer ${TOKEN}`, which Claude fills in) and
existing `{{…}}` placeholders are skipped. Use `--exclude` for false positives, for example
`--exclude DATABASE_NAME` or `--exclude myserver:DB_ID`.

Some credentials are found but left in place, with a warning, because the server would stop working:
- values over 2560 bytes, and header values containing a line break;
- variables `launch` refuses to set, and header names that aren't plain letters, digits, `-` or `_`;
- on Windows, servers started through a `.bat`/`.cmd` file with `%` or `"` in their arguments.

### Release notifications

`migrate-secrets`, `restore`, `inspect`, `add`, `set` and `delete` check
`https://api.github.com/repos/jitunicornfx/thurin/releases/latest` at most once every 24 hours (cached in
`~/.thurin/update-check.json`). When a newer release exists they print a one-line notice to stderr.
`launch` and `headers` never check: they run under Claude and must stay fast, offline and silent.

## Examples

The example server is the Rapid7 InsightIDR MCP server.

**Before** (plaintext key):

```json
"insightidr": {
  "command": "java",
  "args": ["-jar", "C:\\MCP Servers\\rapid7-insightidr-mcp.jar", "--stdio"],
  "env": {
    "INSIGHTIDR_API_KEY": "fake-text-here-for-placeholder",
    "INSIGHTIDR_REGION": "us"
  }
}
```

**After** `thurin migrate-secrets`:

```json
"insightidr": {
  "command": "C:\\Tools\\thurin\\thurin.exe",
  "args": [
    "launch",
    "--unhide", "INSIGHTIDR_API_KEY=insightidr-3f0c2a9e-6f1d-4c55-9a0b-2b7d8e1f4c11",
    "--",
    "java", "-jar", "C:\\MCP Servers\\rapid7-insightidr-mcp.jar", "--stdio"
  ],
  "env": {
    "INSIGHTIDR_REGION": "us"
  }
}
```

**HTTP server** (Claude Code only), before:

```json
"remote": {
  "type": "http",
  "url": "https://mcp.example.com/mcp",
  "headers": { "Authorization": "Bearer abc123" }
}
```

after (the stored credential is the whole header value, `Bearer abc123`):

```json
"remote": {
  "type": "http",
  "url": "https://mcp.example.com/mcp",
  "headersHelper": "\"C:/Tools/thurin/thurin.exe\" headers --header \"Authorization={{remote-8d6e…}}\""
}
```

### Windows (PowerShell)

```powershell
# Preview, then migrate both configs (%USERPROFILE%\.claude.json and %APPDATA%\Claude\claude_desktop_config.json)
C:\Tools\thurin\thurin.exe migrate-secrets --dry-run
C:\Tools\thurin\thurin.exe migrate-secrets

# Add a secret for a new server without it touching shell history (hidden prompt)
C:\Tools\thurin\thurin.exe add github
# -> github-5b2e…   use it in: "args": ["launch", "--unhide", "GITHUB_TOKEN=github-5b2e…", "--", "npx", "-y", "@modelcontextprotocol/server-github"]

# Rotate it
Get-Content .\new-token.txt -Raw | C:\Tools\thurin\thurin.exe set github-5b2e… --stdin

# See what thurin stored (names only)
cmdkey /list:thurin*

# Remove it
C:\Tools\thurin\thurin.exe delete github-5b2e…
```

Notes for Windows:
- `npx`, `uvx` and similar commands are usually `.cmd` files. thurin finds them through `PATH`/`PATHEXT`
  without searching the current directory. For `.bat`/`.cmd` targets it quotes arguments containing
  `& | < > ^`, and refuses arguments containing `%`, `"` or a line break, which quoting can't make safe.
- Besides `%APPDATA%\Claude\`, thurin automatically finds Claude Desktop configs in
  `%LOCALAPPDATA%\Packages\Claude_*\LocalCache\Roaming\Claude\` (Microsoft Store installs) and
  `%LOCALAPPDATA%\Claude-Data\claude_*\` (one folder per install). Every config it finds is migrated and
  inspected.
- thurin puts itself in a Job Object, so the server is killed even if thurin itself is terminated abruptly.

### macOS (zsh)

```zsh
# Preview, then migrate (~/.claude.json and ~/Library/Application Support/Claude/claude_desktop_config.json)
thurin migrate-secrets --dry-run
thurin migrate-secrets
```

The first time a credential is read after an update, macOS may ask whether `thurin` can use the item.
Choose **Always Allow** so the server can start unattended.

```zsh
# Add from the clipboard without echoing it
pbpaste | thurin add insightidr --stdin
# -> insightidr-3f0c…

# Look at the item in Keychain Access, or:
security find-generic-password -s thurin -a insightidr-3f0c…

# Rotate and delete
thurin set insightidr-3f0c… --stdin < new-key.txt
thurin delete insightidr-3f0c…

# Check that nothing is left in plaintext and every reference resolves
thurin inspect
```

### Linux

thurin uses the freedesktop Secret Service through `secret-tool` (package `libsecret-tools` /
`libsecret`). GNOME Keyring provides it, and so does KDE Wallet 5.97 or later. The secret is passed to
`secret-tool` on stdin, never as an argument.

## Security model

**What thurin protects against:** secrets at rest in Claude's config files, and every copy of those files:
backups, dotfile repos, cloud sync, support bundles, screen shares and pasted snippets. After migration, the
config files only hold credential *names*.

**How:**
- Secrets live only in the OS Credential Manager, under the `thurin` namespace (Windows target
  `thurin:<name>`; Keychain/Secret Service service `thurin`). `launch` and `headers` only accept names that
  match `<mcp-name>-<uuid>`, so thurin can't be used to read other applications' secrets.
- Secrets reach the server only through its **environment**, never its command line (command lines are
  visible to every user in process listings). Values are never logged or printed, and error messages name
  credentials, not values.
- `launch` runs the server **without a shell**. The command is resolved to an absolute path. Empty or relative
  `PATH` entries and the current directory are never searched. Option parsing stops at the server command.
- `launch` refuses to set variables that change how programs load code (`PATH`, `LD_PRELOAD` and
  other loader settings, `DYLD_*`, `NODE_OPTIONS`, `JAVA_TOOL_OPTIONS`, `PYTHONPATH`, `BASH_ENV`, and others)
  and invalid variable names. Names such as `LD_API_KEY` are allowed.
- `headers` refuses values containing CR/LF, so a secret can't inject extra headers.
- `@argfile` expansion is disabled, so arguments like `@modelcontextprotocol/server-x` pass through
  unchanged.
- Config files are rewritten atomically (temporary file, then rename) with their original permissions, line
  endings and BOM kept. thurin aborts if a file changed after it was read.
- The migration backup is owner-only (POSIX `0600`, or an owner-only Windows ACL) in an owner-only
  `~/.thurin/backups/` directory, and `inspect` keeps warning until you delete it.
- Rewritten entries use the **absolute path** of the thurin binary, so a `PATH` change can't swap in a
  different `thurin`.
- The update check sends only a `thurin/<version>` User-Agent. It shows a release tag only if the tag is a
  plain semantic version, and it always links to a fixed URL.

**What thurin does not protect against:**
- Malware running as your user. It can ask the Credential Manager itself, or read a running server's
  environment (for example `/proc/<pid>/environ` on Linux).
- The MCP servers themselves: a server receives its secret and can do what it likes with it.
- The migration backup until you delete it.
- Secrets in `args` or in a server's `url`. `inspect` and `migrate-secrets` flag the common forms, but they
  must be moved to environment variables or headers by hand.

Windows Credential Manager limits a secret to 2560 bytes, and thurin applies the same limit everywhere.

See [SECURITY.md](SECURITY.md) for how to report a vulnerability.

## Building from source

Requires GraalVM for JDK 25 (`GRAALVM_HOME` or `JAVA_HOME` pointing at it). On Windows you also need the
Visual Studio Build Tools (MSVC).

```
./gradlew test            # kotest suite on the JVM
./gradlew nativeCompile   # build/native/nativeCompile/thurin(.exe)
```

To run the store contract tests against your real Credential Manager (this creates and then deletes
`thurin-contract-test-*` items):

```
THURIN_IT_KEYCHAIN=1 ./gradlew test --tests '*CredentialStoreContractSpec*'
```

The OS calls use the Java FFM API (`java.lang.foreign`). The downcalls are registered for native-image in
`src/main/resources/META-INF/native-image/com.jitunicornfx/thurin/reachability-metadata.json`.

Exit codes: `0` ok, `1` error / findings / declined, `2` credential not found, `3` no Credential Manager,
`4` a config changed while thurin was working on it, `126` server could not be started, `127` server command
not found. Otherwise `launch` returns the server's own exit code.

## License

MIT. See [LICENSE](LICENSE).
