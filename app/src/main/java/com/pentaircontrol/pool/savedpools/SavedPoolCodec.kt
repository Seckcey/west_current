package com.pentaircontrol.pool.savedpools

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.charset.StandardCharsets

/**
 * Versioned pure-Kotlin codec for the decrypted saved-pools vault payload.
 * Rejects unknown versions and truncated/malformed data without excessive allocation.
 *
 * Schema v1 (PR #3 unmerged — preferred flag included; no released migration required):
 * after preferredRoute UTF, write boolean isPreferred.
 */
object SavedPoolCodec {
    const val SCHEMA_VERSION: Int = 1
    private const val MAGIC = "WCSV"
    private const val MAX_PROFILES = 50
    private const val MAX_STRING = 4_096
    const val MAX_PAYLOAD = 512_000

    fun encode(profiles: List<SavedPoolProfile>): ByteArray {
        require(profiles.size <= MAX_PROFILES) { "Too many profiles" }
        val ids = profiles.map { it.id.value }.toSet()
        require(ids.size == profiles.size) { "Duplicate profile ids" }
        val baos = ZeroingByteArrayOutputStream()
        try {
            DataOutputStream(baos).use { out ->
                out.writeBytes(MAGIC)
                out.writeShort(SCHEMA_VERSION)
                out.writeInt(profiles.size)
                for (p in profiles) {
                    writeString(out, p.id.value)
                    writeString(out, p.displayName)
                    writeString(out, p.adapterId)
                    writeString(out, p.controllerIdentity ?: "")
                    out.writeLong(p.createdAtMs)
                    out.writeLong(p.lastSuccessAtMs)
                    out.writeUTF(p.preferredRoute.name)
                    out.writeBoolean(p.isPreferred)
                    out.writeInt(p.routes.size)
                    for (r in p.routes) {
                        when (r) {
                            is SavedRoute.ScreenLogicRemote -> {
                                out.writeUTF("sl_remote")
                                writeString(out, r.systemCode)
                                writeString(out, r.password ?: "")
                                out.writeBoolean(r.passwordRequired)
                                out.writeBoolean(r.blankPasswordSucceeded)
                            }
                            is SavedRoute.ScreenLogicLocal -> {
                                out.writeUTF("sl_local")
                                writeString(out, r.address)
                                out.writeInt(r.port)
                                writeString(out, r.gatewayLabel)
                                writeString(out, r.password ?: "")
                                out.writeBoolean(r.passwordRequired)
                                out.writeBoolean(r.blankPasswordSucceeded)
                                writeString(out, r.controllerIdentity ?: "")
                            }
                        }
                    }
                }
            }
            val bytes = baos.toByteArray()
            require(bytes.size <= MAX_PAYLOAD) { "Payload too large" }
            return bytes
        } finally {
            baos.zero()
        }
    }

    fun decode(bytes: ByteArray): List<SavedPoolProfile> {
        if (bytes.size > MAX_PAYLOAD) {
            throw VaultException(VaultHealth.CORRUPT, "Payload exceeds size limit")
        }
        if (bytes.size < 8) {
            throw VaultException(VaultHealth.CORRUPT, "Truncated vault payload")
        }
        return try {
            DataInputStream(ByteArrayInputStream(bytes)).use { inp ->
                val magic = ByteArray(4)
                inp.readFully(magic)
                if (String(magic, StandardCharsets.US_ASCII) != MAGIC) {
                    throw VaultException(VaultHealth.CORRUPT, "Bad vault magic")
                }
                val version = inp.readUnsignedShort()
                if (version != SCHEMA_VERSION) {
                    throw VaultException(
                        VaultHealth.UNSUPPORTED_SCHEMA,
                        "Unsupported vault schema $version"
                    )
                }
                val count = inp.readInt()
                if (count < 0 || count > MAX_PROFILES) {
                    throw VaultException(VaultHealth.CORRUPT, "Invalid profile count")
                }
                val profiles = ArrayList<SavedPoolProfile>(count)
                val seen = HashSet<String>()
                repeat(count) {
                    val id = readString(inp)
                    if (!seen.add(id)) {
                        throw VaultException(VaultHealth.CORRUPT, "Duplicate profile id")
                    }
                    val displayName = readString(inp)
                    val adapterId = readString(inp)
                    val controllerId = readString(inp).ifEmpty { null }
                    val created = inp.readLong()
                    val lastSuccess = inp.readLong()
                    val preferred = SavedRouteKind.valueOf(inp.readUTF())
                    val isPreferred = inp.readBoolean()
                    val routeCount = inp.readInt()
                    if (routeCount < 0 || routeCount > 8) {
                        throw VaultException(VaultHealth.CORRUPT, "Invalid route count")
                    }
                    val routes = mutableListOf<SavedRoute>()
                    repeat(routeCount) {
                        when (val type = inp.readUTF()) {
                            "sl_remote" -> {
                                val code = readString(inp)
                                val password = readString(inp).ifEmpty { null }
                                val passwordRequired = inp.readBoolean()
                                val blankOk = inp.readBoolean()
                                routes += SavedRoute.ScreenLogicRemote(
                                    systemCode = code,
                                    password = password,
                                    passwordRequired = passwordRequired,
                                    blankPasswordSucceeded = blankOk
                                )
                            }
                            "sl_local" -> {
                                val address = readString(inp)
                                val port = inp.readInt()
                                val label = readString(inp)
                                val password = readString(inp).ifEmpty { null }
                                val passwordRequired = inp.readBoolean()
                                val blankOk = inp.readBoolean()
                                val cid = readString(inp).ifEmpty { null }
                                routes += SavedRoute.ScreenLogicLocal(
                                    address = address,
                                    port = port,
                                    gatewayLabel = label,
                                    password = password,
                                    passwordRequired = passwordRequired,
                                    blankPasswordSucceeded = blankOk,
                                    controllerIdentity = cid
                                )
                            }
                            else -> throw VaultException(
                                VaultHealth.UNSUPPORTED_SCHEMA,
                                "Unknown route type"
                            )
                        }
                    }
                    profiles += SavedPoolProfile(
                        id = SavedPoolId(id),
                        displayName = displayName,
                        adapterId = adapterId,
                        controllerIdentity = controllerId,
                        createdAtMs = created,
                        lastSuccessAtMs = lastSuccess,
                        preferredRoute = preferred,
                        routes = routes,
                        isPreferred = isPreferred
                    )
                }
                if (inp.available() != 0) {
                    throw VaultException(VaultHealth.CORRUPT, "Trailing vault data")
                }
                profiles
            }
        } catch (e: VaultException) {
            throw e
        } catch (e: Exception) {
            throw VaultException(VaultHealth.CORRUPT, "Failed to decode vault", e)
        }
    }

    private fun writeString(out: DataOutputStream, value: String) {
        val raw = value.toByteArray(StandardCharsets.UTF_8)
        try {
            require(raw.size <= MAX_STRING) { "String too long" }
            out.writeInt(raw.size)
            out.write(raw)
        } finally {
            // Best-effort: system codes / passwords / addresses may be in this buffer.
            raw.fill(0)
        }
    }

    private fun readString(inp: DataInputStream): String {
        val len = inp.readInt()
        if (len < 0 || len > MAX_STRING) {
            throw VaultException(VaultHealth.CORRUPT, "Invalid string length")
        }
        val raw = ByteArray(len)
        try {
            inp.readFully(raw)
            return String(raw, StandardCharsets.UTF_8)
        } finally {
            // Best-effort zero of UTF-8 intermediate. Immutable JVM String cannot be zeroed.
            raw.fill(0)
        }
    }

    /**
     * [ByteArrayOutputStream] whose internal buffer can be wiped after [toByteArray].
     * Does not make immutable Strings zeroable — only intermediate byte buffers.
     */
    class ZeroingByteArrayOutputStream : ByteArrayOutputStream() {
        fun zero() {
            buf.fill(0)
            count = 0
        }
    }
}
