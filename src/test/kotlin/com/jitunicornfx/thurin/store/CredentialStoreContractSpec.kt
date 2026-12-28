package com.jitunicornfx.thurin.store

import com.jitunicornfx.thurin.InMemoryCredentialStore
import com.jitunicornfx.thurin.Os
import com.jitunicornfx.thurin.ThurinException
import com.jitunicornfx.thurin.secrets.CredentialNames
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * Behaviour every backend must share. The real OS Credential Manager is only exercised when
 * THURIN_IT_KEYCHAIN=1, because it writes (and then removes) items in your keychain.
 */
class CredentialStoreContractSpec : FunSpec({
    val backends = buildMap<String, () -> CredentialStore> {
        put("in-memory") { InMemoryCredentialStore() }
        if (System.getenv("THURIN_IT_KEYCHAIN") == "1") {
            put("os") { CredentialStoreFactory.create(Os.current(), System.getenv()) }
        }
    }

    backends.forEach { (label, factory) ->
        context(label) {
            test("put, get, overwrite, delete") {
                val store = factory()
                val name = CredentialNames.generate("thurin-contract-test")
                try {
                    store.get(name) shouldBe null
                    store.exists(name) shouldBe false
                    store.put(name, "first value é中")
                    store.get(name) shouldBe "first value é中"
                    store.put(name, "second")
                    store.get(name) shouldBe "second"
                    store.delete(name) shouldBe true
                    store.get(name) shouldBe null
                    store.delete(name) shouldBe false
                } finally {
                    runCatching { store.delete(name) }
                }
            }

            test("oversized secrets are rejected").config(enabled = label == "os") {
                val store = factory()
                shouldThrow<ThurinException> {
                    store.put(CredentialNames.generate("thurin-contract-test"), "x".repeat(CredentialStore.MAX_SECRET_BYTES + 1))
                }
            }
        }
    }
})
