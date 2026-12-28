# Security Policy

thurin handles API keys and other secrets for MCP servers, so security reports are taken seriously.

## Reporting a vulnerability

**Please do not open a public issue, discussion or pull request for a security problem.**

Report it privately through GitHub's private vulnerability reporting:

1. Go to <https://github.com/jitunicornfx/thurin/security/advisories/new>
   (repository **Security** tab, then **Report a vulnerability**).
2. Include the thurin version (`thurin --version`), your OS and version, the steps to reproduce, and the
   impact you expect. Please redact real secrets from logs and configs.

What to expect:
- Acknowledgement within **3 business days**.
- An initial assessment within **10 business days**.
- A fix or mitigation for confirmed issues, released as a new GitHub release, with credit in the advisory
  unless you would rather stay anonymous.
- Coordinated disclosure: please give us up to **90 days** to ship a fix before publishing details.

Only the latest release receives security fixes.

## What thurin reads, modifies and talks to

| Resource | Access | When |
|---|---|---|
| `~/.claude.json` (or `$CLAUDE_CONFIG_DIR/.claude.json`) | read; **rewritten** | read by `migrate-secrets`, `inspect`, `delete`; rewritten only by `migrate-secrets` and `restore` after you confirm |
| `claude_desktop_config.json` (`%APPDATA%\Claude\`, the MSIX package folder, `%LOCALAPPDATA%\Claude-Data\claude_*\`, `~/Library/Application Support/Claude/`, `~/.config/Claude/`) | read; **rewritten** | as above |
| OS Credential Manager items in the `thurin` namespace (Windows target `thurin:<name>`, Keychain / Secret Service service `thurin`) | create, read, update, delete | `migrate-secrets`, `add`, `set`, `delete` write; `launch`, `headers`, `inspect` read |
| `~/.thurin/backups/thurin.<timestamp>.json` | created (owner-only) | `migrate-secrets`, read by `restore`; **contains the original plaintext secrets** until you delete it |
| `~/.thurin/update-check.json` | read / written | release check cache (timestamp and latest version only) |
| `https://api.github.com/repos/jitunicornfx/thurin/releases/latest` | HTTPS GET | at most once a day, by interactive commands only; sends only a `thurin/<version>` User-Agent. Disable with `--no-update-check` or `THURIN_NO_UPDATE_CHECK=1` |
| The wrapped MCP server process | started, receives secrets in its environment, stopped | `launch` |
| `secret-tool` (Linux only) | executed, with the secret sent on stdin | all credential operations on Linux |

thurin makes no other network connections and collects no telemetry. It doesn't read Credential Manager items
outside its own namespace, and its credential name validation stops it from being made to.

## Scope

**In scope:**
- Leaks of secret values: to stdout/stderr, logs, error messages, command lines, temporary files, or the
  rewritten configs.
- Anything that makes `launch` or `headers` read a credential outside the `thurin` namespace, or run a
  different program than the one configured: argument or command injection, PATH/PATHEXT hijacking,
  `.bat`/`.cmd` argument injection, dangerous environment variables.
- Header injection through `headers`.
- Config rewriting bugs that corrupt configs, lose entries, or leave secrets in place after reporting success.
- Weak permissions on backups or other files thurin creates.
- Problems with the update check, such as spoofed or terminal-escape content being shown.
- Release integrity: build workflows and published binaries.

**Out of scope:**
- An attacker who already runs code as your user. They can query the Credential Manager or read a running
  server's environment directly.
- Vulnerabilities in the MCP servers that thurin launches, in Claude Code / Claude Desktop, or in the OS
  credential stores themselves.
- Secrets you choose to keep in plaintext (`--exclude`), keep as command-line arguments, or leave in an
  undeleted migration backup.
- Denial of service that needs local write access to the config files.

## Built-in protections

- Secrets are stored only in the OS Credential Manager. There is no file fallback, and thurin exits with code 3
  when none is available.
- Secrets reach servers only through environment variables, never argv. Values are never printed.
- Servers start without a shell, from an absolute path. The current directory and relative `PATH` entries
  are never searched, and only `.com/.exe/.bat/.cmd` are considered on Windows.
- For `.bat`/`.cmd` targets, arguments containing `& | < > ^` are quoted, and arguments containing `%`, `"` or
  a line break are refused.
- `migrate-secrets` writes nothing `launch` or `headers` would refuse, and nothing a shell could interpret
  goes into a `headersHelper` command.
- Loader and interpreter control variables (`PATH`, `LD_PRELOAD`, `DYLD_*`, `NODE_OPTIONS`, `JAVA_TOOL_OPTIONS`,
  `PYTHONPATH`, …) can't be set from a credential.
- Credential names must match `<mcp-name>-<uuid>`, and HTTP header names must be valid tokens. Header
  values with CR/LF are refused.
- `@argfile` expansion is disabled.
- Configs are written atomically with their original permissions, and only if they didn't change after
  thurin read them. Every stored secret is read back and verified before any config is touched. On failure,
  credentials created in that run are rolled back.
- Backups are owner-only, and `inspect` reports them until they are removed.
- On Windows, a Job Object with kill-on-close ensures servers don't outlive thurin. Elsewhere, shutdown
  hooks stop the server gently, then forcibly after 5 seconds.
- Release-check output is limited to strict semantic-version tags and a fixed URL.
- CI actions are pinned to commit SHAs and the Gradle download to its checksum. Release binaries ship with
  SHA-256 checksums and signed build provenance.
