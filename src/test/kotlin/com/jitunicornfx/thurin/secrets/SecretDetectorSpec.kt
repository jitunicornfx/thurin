package com.jitunicornfx.thurin.secrets

import io.kotest.core.spec.style.FunSpec
import io.kotest.datatest.withTests
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldMatch
import io.kotest.matchers.string.shouldStartWith
import io.kotest.property.Arb
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll

class SecretDetectorSpec : FunSpec({
    context("sensitive names") {
        withTests(
            "INSIGHTIDR_API_KEY", "CLIENT_ID", "apiKey", "DATABASE_URL", "GITHUB_TOKEN", "DB_PASSWORD",
            "AWS_SECRET_ACCESS_KEY", "Authorization", "X-API-Key", "auth", "githubAccessToken", "OPENAI_APIKEY",
            "clientSecret", "SLACK_BOT_TOKEN",
        ) { name -> SecretDetector.isSensitiveName(name) shouldBe true }
    }

    context("names that are not sensitive") {
        withTests(
            "INSIGHTIDR_REGION", "PROVIDER", "WIDTH", "DEBUG", "LOG_LEVEL", "X-Trace", "IDENTITY_MODE", "KEYBOARD",
            "HOME", "TOKENIZER_MODEL",
        ) { name -> SecretDetector.isSensitiveName(name) shouldBe false }
    }

    test("references and placeholders are not migrated") {
        SecretDetector.isMigratableValue("\${GITHUB_TOKEN}") shouldBe false
        SecretDetector.isMigratableValue("{{github-1234}}") shouldBe false
        SecretDetector.isMigratableValue("   ") shouldBe false
        SecretDetector.isMigratableValue("ghp_real") shouldBe true
    }

    test("secret-looking arguments are reported by option name only") {
        SecretDetector.secretLookingArgs(listOf("--api-key=abc", "--region", "us", "--token", "xyz", "--verbose"))
            .shouldBe(listOf("--api-key", "--token"))
        SecretDetector.secretLookingArgs(listOf("--token", "\${TOKEN}")) shouldBe emptyList()
    }

    test("secrets embedded in arguments are reported by name only") {
        fun found(vararg args: String) = SecretDetector.secretLookingArgs(args.toList())
        found("--header", "Authorization: Bearer abc") shouldBe listOf("Authorization")
        found("--header=Authorization: Bearer abc") shouldBe listOf("Authorization")
        found("run", "-e", "API_KEY=abc", "--env=DB_PASSWORD=x", "img") shouldBe listOf("API_KEY", "DB_PASSWORD")
        found("https://h/mcp?tavilyApiKey=abc&api-version=2&project_id=7#key=x") shouldBe listOf("tavilyApiKey")
        found("--url=postgres://user:pw@db/x") shouldBe listOf("URL password")
        found("--header", "Authorization:\${AUTH}", "-e", "API_KEY", "https://user@h:8080/p", "C:\\keys\\x.jar", "--port", "80") shouldBe emptyList()
    }

    test("names built only from non-keyword words are never sensitive") {
        val words = Arb.element("REGION", "URL", "HOST", "PORT", "MODE", "LEVEL", "INSIGHTIDR", "WIDTH", "NAME", "TIMEOUT", "Debug")
        checkAll(Arb.list(words, 1..5)) { parts ->
            SecretDetector.isSensitiveName(parts.joinToString("_")) shouldBe false
        }
    }

    test("credential names are sanitized and validated") {
        val name = CredentialNames.generate("My Server/../x")
        name shouldStartWith "My-Server-..-x-"
        CredentialNames.isValid(name) shouldBe true
        CredentialNames.generate("insightidr") shouldMatch Regex("insightidr-[0-9a-f-]{36}")
        CredentialNames.isValid("insightidr-uuid") shouldBe false
        CredentialNames.isValid("-x-123e4567-e89b-42d3-a456-426614174000") shouldBe false
        CredentialNames.isValid("x\"; rm -rf /-123e4567-e89b-42d3-a456-426614174000") shouldBe false
        CredentialNames.sanitizePrefix("///") shouldBe "mcp"
    }
})
