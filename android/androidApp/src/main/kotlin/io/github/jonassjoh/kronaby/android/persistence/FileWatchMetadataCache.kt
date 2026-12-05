package io.github.jonassjoh.kronaby.android.persistence

import io.github.jonassjoh.kronaby.core.compatibility.IdentificationStatus
import io.github.jonassjoh.kronaby.core.compatibility.WatchIdentification
import io.github.jonassjoh.kronaby.core.connection.CachedWatchMetadata
import io.github.jonassjoh.kronaby.core.connection.WatchMetadataCache
import io.github.jonassjoh.kronaby.core.connection.WatchMetadataKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Properties

/** Private files; only normalized type/variant identity is retained, never addresses or raw status responses. */
class FileWatchMetadataCache(private val directory: File) : WatchMetadataCache {
    override suspend fun load(key: WatchMetadataKey): CachedWatchMetadata? = withContext(Dispatchers.IO) {
        val file = cacheFile(key)
        if (!file.isFile) return@withContext null
        require(file.length() <= MAX_FILE_BYTES) { "Cached metadata exceeds size limit" }
        val properties = Properties().apply { file.inputStream().use { load(it) } }
        if (properties.getProperty(SCHEMA) != SCHEMA_VERSION ||
            properties.getProperty(MODEL) != key.model || properties.getProperty(FIRMWARE) != key.firmware
        ) {
            return@withContext null
        }

        val commands = linkedMapOf<Int, String>()
        val fields = linkedMapOf<Long, String>()
        for (name in properties.stringPropertyNames()) {
            when {
                name.startsWith(COMMAND_PREFIX) -> {
                    val id = name.removePrefix(COMMAND_PREFIX).toInt()
                    commands[id] = properties.getProperty(name)
                }

                name.startsWith(FIELD_PREFIX) -> {
                    val id = name.removePrefix(FIELD_PREFIX).toLong()
                    fields[id] = properties.getProperty(name)
                }
            }
        }
        val identification = properties.getProperty(IDENTITY_STATUS)?.let { status ->
            WatchIdentification(
                deviceType = properties.getProperty(DEVICE_TYPE)?.toInt(),
                firmwareVariant = properties.getProperty(FIRMWARE_VARIANT)?.toInt(),
                status = IdentificationStatus.valueOf(status),
            )
        }
        CachedWatchMetadata(
            commands,
            fields.takeIf { properties.getProperty(HAS_FIELDS) == "true" },
            identification,
        ).validated()
    }

    override suspend fun save(key: WatchMetadataKey, metadata: CachedWatchMetadata) = withContext(Dispatchers.IO) {
        metadata.validated()
        check(directory.isDirectory || directory.mkdirs()) { "Could not create metadata cache" }
        val properties = Properties().apply {
            setProperty(SCHEMA, SCHEMA_VERSION)
            setProperty(MODEL, key.model)
            setProperty(FIRMWARE, key.firmware)
            setProperty(HAS_FIELDS, (metadata.buildInformationFields != null).toString())
            metadata.commands.forEach { (id, name) -> setProperty("$COMMAND_PREFIX$id", name) }
            metadata.buildInformationFields?.forEach { (id, name) -> setProperty("$FIELD_PREFIX$id", name) }
            metadata.identification?.let { identity ->
                setProperty(IDENTITY_STATUS, identity.status.name)
                identity.deviceType?.let { setProperty(DEVICE_TYPE, it.toString()) }
                identity.firmwareVariant?.let { setProperty(FIRMWARE_VARIANT, it.toString()) }
            }
        }
        val target = cacheFile(key).toPath()
        val temporary = Files.createTempFile(directory.toPath(), "metadata-", ".tmp")
        try {
            Files.newOutputStream(temporary).use { properties.store(it, null) }
            require(Files.size(temporary) <= MAX_FILE_BYTES) { "Cached metadata exceeds size limit" }
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temporary)
        }
        Unit
    }

    override suspend fun clear() = withContext(Dispatchers.IO) {
        directory.listFiles()?.filter { it.isFile && it.extension == "properties" }?.forEach {
            check(it.delete()) { "Could not clear metadata cache" }
        }
        Unit
    }

    private fun cacheFile(key: WatchMetadataKey): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.deviceKey.toByteArray(Charsets.UTF_8))
        val name = digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return File(directory, "$name.properties")
    }

    private companion object {
        const val MAX_FILE_BYTES = 1_048_576L
        const val SCHEMA = "schema"
        const val SCHEMA_VERSION = "1"
        const val MODEL = "model"
        const val FIRMWARE = "firmware"
        const val HAS_FIELDS = "has_fields"
        const val COMMAND_PREFIX = "command."
        const val FIELD_PREFIX = "field."

        // Optional additions preserve existing schema-1 maps; absent identity is populated on the next connection.
        const val IDENTITY_STATUS = "identity.status"
        const val DEVICE_TYPE = "identity.device_type"
        const val FIRMWARE_VARIANT = "identity.firmware_variant"
    }
}
