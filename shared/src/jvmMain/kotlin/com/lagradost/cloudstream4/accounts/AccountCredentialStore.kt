package com.lagradost.cloudstream4.accounts

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

internal interface AccountCredentialStore {
    fun read(): String?
    fun write(record: String)
    fun clear()
}

internal fun credentialStore(directory: File, identity: String): AccountCredentialStore {
    val backend = if (System.getProperty("os.name").startsWith("Windows")) {
        DpapiAccountStore(File(directory, "$identity.dat"), identity)
    } else {
        SecretServiceAccountStore(identity)
    }
    val removal = File(directory, "$identity.removing")
    return object : AccountCredentialStore {
        override fun read(): String? {
            if (!removal.exists()) return backend.read()
            clear()
            return null
        }

        override fun write(record: String) {
            check(!removal.exists())
            backend.write(record)
        }

        override fun clear() {
            directory.mkdirs()
            Files.write(removal.toPath(), byteArrayOf(), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
            backend.clear()
            Files.delete(removal.toPath())
        }
    }
}

private class DpapiAccountStore(private val file: File, private val identity: String) : AccountCredentialStore {
    override fun read(): String? = if (file.isFile) {
        require(file.length() in 1..65536)
        transform(file.readText(), false)
    } else null

    override fun write(record: String) {
        val encrypted = transform(record, true)
        file.parentFile.mkdirs()
        val temp = Files.createTempFile(file.parentFile.toPath(), "account-", ".tmp")
        try {
            Files.writeString(temp, encrypted)
            Files.move(temp, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    override fun clear() { Files.deleteIfExists(file.toPath()) }

    private fun transform(value: String, encrypt: Boolean): String {
        val mode = if (encrypt) "Protect" else "Unprotect"
        val shell = File(System.getenv("SystemRoot"), "System32/WindowsPowerShell/v1.0/powershell.exe")
        require(shell.isAbsolute && shell.isFile)
        val salt = Base64.getEncoder().encodeToString("CloudStream OAuth $identity".toByteArray())
        val script = """
            ${'$'}ErrorActionPreference = 'Stop'
            Add-Type -AssemblyName System.Security
            ${'$'}value = [Convert]::FromBase64String([Console]::In.ReadToEnd())
            ${'$'}entropy = [Convert]::FromBase64String('$salt')
            ${'$'}result = [Security.Cryptography.ProtectedData]::$mode(${'$'}value,${'$'}entropy,[Security.Cryptography.DataProtectionScope]::CurrentUser)
            [Console]::Out.Write([Convert]::ToBase64String(${'$'}result))
        """.trimIndent()
        val input = if (encrypt) Base64.getEncoder().encodeToString(value.toByteArray()) else value
        val result = runStoreCommand(listOf(shell.path, "-NoProfile", "-NonInteractive", "-Command", script), input)
        check(result.first == 0 && result.second.isNotBlank())
        return if (encrypt) result.second else String(Base64.getDecoder().decode(result.second), Charsets.UTF_8)
    }
}

private class SecretServiceAccountStore(private val identity: String) : AccountCredentialStore {
    private val attributes = listOf("application", "cloudstream-desktop-oauth", "account", identity)

    override fun read(): String? {
        val (status, result, error) = runStoreCommand(listOf("secret-tool", "lookup") + attributes)
        check(status == 0 || (status == 1 && !error))
        return result.trim().takeIf { status == 0 && it.isNotEmpty() }
    }

    override fun write(record: String) {
        val (status, _) = runStoreCommand(listOf("secret-tool", "store", "--label=CloudStream provider account") + attributes, record)
        check(status == 0)
    }

    override fun clear() {
        val result = runStoreCommand(listOf("secret-tool", "clear") + attributes)
        check(result.first == 0 || (result.first == 1 && !result.third))
    }
}

private fun runStoreCommand(command: List<String>, input: String? = null): Triple<Int, String, Boolean> {
    val child = ProcessBuilder(command).start()
    try {
        val reply = CompletableFuture.supplyAsync {
            child.inputStream.use { it.readNBytes(65537) }
        }
        val error = CompletableFuture.supplyAsync {
            child.errorStream.use { it.readNBytes(4096).isNotEmpty() }
        }
        child.outputStream.use { if (input != null) it.write(input.toByteArray()) }
        check(child.waitFor(10, TimeUnit.SECONDS))
        val bytes = reply.get(1, TimeUnit.SECONDS)
        check(bytes.size <= 65536)
        return Triple(child.exitValue(), String(bytes, Charsets.UTF_8), error.get(1, TimeUnit.SECONDS))
    } finally {
        if (child.isAlive) child.destroyForcibly()
    }
}
