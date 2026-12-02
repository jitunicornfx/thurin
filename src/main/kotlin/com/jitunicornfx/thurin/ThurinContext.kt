package com.jitunicornfx.thurin

import com.jitunicornfx.thurin.launch.ChildProcessRunner
import com.jitunicornfx.thurin.store.CredentialStore
import com.jitunicornfx.thurin.store.CredentialStoreFactory
import com.jitunicornfx.thurin.update.GitHubReleaseSource
import com.jitunicornfx.thurin.update.ReleaseSource
import com.jitunicornfx.thurin.util.Console
import com.jitunicornfx.thurin.util.SystemConsole
import java.io.InputStream
import java.nio.file.Path
import java.time.Clock
import kotlin.io.path.Path

/** Everything a command needs from the outside world, so tests can substitute fakes. */
class ThurinContext(
    val os: Os,
    val env: Map<String, String>,
    val home: Path,
    val cwd: Path,
    val console: Console,
    val stdin: () -> InputStream,
    val clock: Clock,
    storeProvider: () -> CredentialStore,
    val releaseSource: ReleaseSource,
    val selfExecutable: () -> Path?,
    val childRunner: ChildProcessRunner,
) {
    /** Created on first use so commands that never touch secrets don't need a Credential Manager. */
    val store: CredentialStore by lazy(storeProvider)

    val thurinDir: Path get() = home.resolve(".thurin")
    val backupsDir: Path get() = thurinDir.resolve("backups")

    /** Environment lookup that is case-insensitive on Windows, where `Path` and `PATH` are the same variable. */
    fun envVar(name: String): String? =
        env[name] ?: if (os == Os.WINDOWS) env.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value else null

    companion object {
        fun system(): ThurinContext {
            val os = Os.current()
            val env = System.getenv()
            return ThurinContext(
                os = os,
                env = env,
                home = Path(System.getProperty("user.home")),
                cwd = Path("").toAbsolutePath(),
                console = SystemConsole(),
                stdin = { System.`in` },
                clock = Clock.systemUTC(),
                storeProvider = { CredentialStoreFactory.create(os, env) },
                releaseSource = GitHubReleaseSource(BuildInfo.REPOSITORY, BuildInfo.VERSION),
                selfExecutable = ::nativeExecutablePath,
                childRunner = ChildProcessRunner(useWindowsJobObject = os == Os.WINDOWS),
            )
        }

        /** The thurin binary's own path, only when running as a native image (not `java -jar`). */
        private fun nativeExecutablePath(): Path? {
            if (System.getProperty("org.graalvm.nativeimage.imagecode") != "runtime") return null
            return ProcessHandle.current().info().command().map { Path(it).toAbsolutePath() }.orElse(null)
        }
    }
}
