package com.jitunicornfx.thurin.update

import com.jitunicornfx.thurin.FakeReleaseSource
import com.jitunicornfx.thurin.newTempDir
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class UpdateCheckerSpec : FunSpec({
    fun clockAt(iso: String) = Clock.fixed(Instant.parse(iso), ZoneOffset.UTC)

    test("semantic version ordering") {
        Versions.compare("v1.2.0", "1.1.9") shouldBe 1
        Versions.compare("1.0.0", "1.0.0") shouldBe 0
        Versions.compare("1.0.0-rc.1", "1.0.0") shouldBe -1
        Versions.compare("0.9.10", "0.10.0") shouldBe -1
        Versions.isValid("v1.0.0\u001b[31m") shouldBe false
    }

    test("newer, same and older releases") {
        val cache = newTempDir().resolve("update-check.json")
        val clock = clockAt("2026-12-01T00:00:00Z")
        UpdateChecker(FakeReleaseSource("v0.2.0"), cache, clock, "0.1.0").check(force = true).updateAvailable shouldBe true
        UpdateChecker(FakeReleaseSource("v0.1.0"), cache, clock, "0.1.0").check(force = true).updateAvailable shouldBe false
        UpdateChecker(FakeReleaseSource("v0.0.9"), cache, clock, "0.1.0").check(force = true).updateAvailable shouldBe false
    }

    test("checks at most once a day using the cache") {
        val cache = newTempDir().resolve("update-check.json")
        val source = FakeReleaseSource("v1.0.0")
        UpdateChecker(source, cache, clockAt("2026-12-01T00:00:00Z"), "0.1.0").check()
        UpdateChecker(source, cache, clockAt("2026-12-01T23:00:00Z"), "0.1.0").check().latest shouldBe "v1.0.0"
        source.calls shouldBe 1
        UpdateChecker(source, cache, clockAt("2026-12-02T01:00:00Z"), "0.1.0").check()
        source.calls shouldBe 2
    }

    test("network failures and junk tags are ignored") {
        val cache = newTempDir().resolve("update-check.json")
        val clock = clockAt("2026-12-01T00:00:00Z")
        UpdateChecker(FakeReleaseSource(null), cache, clock, "0.1.0").check(force = true).updateAvailable shouldBe false
        val junk = UpdateChecker(FakeReleaseSource("v9.9.9 \u001b]8;;http://evil\u0007"), cache, clock, "0.1.0")
        val status = junk.check(force = true)
        status.latest shouldBe null
        junk.notice(status) shouldBe null
    }

    test("notice points at the fixed releases URL") {
        val checker = UpdateChecker(FakeReleaseSource("v2.0.0"), newTempDir().resolve("c.json"), clockAt("2026-12-01T00:00:00Z"), "1.0.0")
        val notice = checker.notice(checker.check(force = true))
        notice shouldNotBe null
        notice!! shouldContain "https://github.com/jitunicornfx/thurin/releases/latest"
    }
})
