package com.pentaircontrol.pool.protocol

/**
 * Deterministic decoder for ScreenLogic CTRLCONFIG_ANSWER payloads.
 *
 * Layout aligned with community reference (screenlogicpy `decode_pool_config`):
 *
 * ```
 * u32 controllerId
 * 2 × { u8 minSet, u8 maxSet }   // body setpoint limits
 * u8 isCelsius
 * u8 controllerType
 * u8 hardwareType
 * u8 controllerData
 * u32 equipmentFlags
 * SL-string defaultCircuitName
 * u32 circuitCount
 * circuitCount × {
 *   i32 circuitId
 *   SL-string name
 *   u8 nameIndex, function, interface, flags
 *   u8 colorSet, colorPos, colorStagger, deviceId
 *   u16 defaultRuntime
 *   u8 pad, u8 pad
 * }
 * u32 colorCount
 * colorCount × { SL-string colorName, u32 r, u32 g, u32 b }
 * …
 * ```
 *
 * Circuit names are accepted **only** when paired with a circuit ID from a structured
 * circuit record. Arbitrary length-prefixed strings (including light color names such as
 * Cyan / Green that appear later in the color table) are never assigned by position.
 *
 * On any parse failure, returns an empty name map so callers keep safe ID fallbacks.
 */
object ControllerConfigDecoder {

    /**
     * One structured circuit record from CTRLCONFIG. All integers are raw
     * ScreenLogic wire values and must stay inside the protocol/adapter layers —
     * the ScreenLogic adapter maps them to vendor-neutral semantics.
     */
    data class CircuitConfigRecord(
        val circuitId: Int,
        /** Sanitized configured name, or null when unusable. */
        val configuredName: String?,
        val functionCode: Int,
        val interfaceCode: Int,
        val flags: Int,
        val colorSet: Int,
        val colorPosition: Int,
        val colorStagger: Int,
        val deviceId: Int,
        val defaultRuntimeSeconds: Int
    )

    data class Result(
        val circuitNamesById: Map<Int, String>,
        /**
         * Controller-reported temperature scale. Strictly validated:
         * wire byte 0 → false (Fahrenheit), 1 → true (Celsius), anything else → null
         * (unknown — never treated as authoritative).
         */
        val isCelsius: Boolean?,
        val circuitCount: Int,
        val colorNames: List<String>,
        /**
         * Controller-reported identity from the CTRLCONFIG header, as an **unsigned**
         * 32-bit value (0..4294967295). Null when the payload failed structured decode.
         * This — never a credential, address, or connection target — is the only
         * permissible source material for persistent per-controller preference keys.
         */
        val controllerId: Long? = null,
        /**
         * Full structured circuit records keyed by circuit ID. Metadata is only
         * attached to an ID when that circuit's structured record decoded fully —
         * a malformed record never shifts metadata onto a different circuit.
         */
        val circuitRecords: Map<Int, CircuitConfigRecord> = emptyMap()
    ) {
        companion object {
            val EMPTY = Result(
                emptyMap(), null, 0, emptyList(),
                controllerId = null, circuitRecords = emptyMap()
            )
        }
    }

    /**
     * Decode circuit ID → configured name pairs from a CTRLCONFIG payload.
     * Never throws; malformed/truncated data yields [Result.EMPTY] or a partial safe map.
     */
    fun decode(payload: ByteArray): Result {
        if (payload.size < 20) return Result.EMPTY
        return try {
            decodeStrict(payload)
        } catch (_: Exception) {
            Result.EMPTY
        }
    }

    /**
     * Safe circuit display name: prefer validated configured name, else known EasyTouch-style
     * fallbacks, else "Circuit {id}". Never invents names from string order.
     */
    fun displayName(circuitId: Int, configured: Map<Int, String>): String {
        configured[circuitId]?.let { raw ->
            val cleaned = sanitizeName(raw)
            if (cleaned != null) return cleaned
        }
        return fallbackName(circuitId)
    }

    fun fallbackName(circuitId: Int): String = when (circuitId) {
        500 -> "Spa"
        501 -> "Waterfall"
        502 -> "Pool Light"
        503 -> "Spa Light"
        504 -> "Cleaner"
        505 -> "Pool Low"
        506 -> "Yard Light"
        507 -> "Aux 6"
        508 -> "Pool High"
        510 -> "Feature 1"
        511 -> "Feature 2"
        512 -> "Feature 3"
        513 -> "Feature 4"
        514 -> "Feature 5"
        515 -> "Feature 6"
        516 -> "Feature 7"
        517 -> "Feature 8"
        519 -> "AuxEx"
        else -> "Circuit $circuitId"
    }

    private fun decodeStrict(payload: ByteArray): Result {
        val r = SlMessage.Reader(payload)
        // Unsigned 32-bit controller identity: mask so a high bit can never produce an
        // unstable negative rendering ("-2" vs "4294967294").
        val controllerId = r.readInt32().toLong() and 0xFFFF_FFFFL
        // Two body min/max setpoint pairs
        repeat(2) {
            r.readUInt8()
            r.readUInt8()
        }
        val isCelsiusByte = r.readUInt8()
        r.readUInt8() // controllerType
        r.readUInt8() // hardwareType
        r.readUInt8() // controllerData
        r.readUInt32() // equipmentFlags
        r.readSlString() // default circuit name (unused for mapping)

        val circuitCount = r.readUInt32().coerceIn(0, 128)
        val records = linkedMapOf<Int, CircuitConfigRecord>()
        var truncated = false
        repeat(circuitCount) {
            if (truncated) return@repeat
            if (r.remaining() < 8) {
                // Stop rather than continue misaligned: a partial record must never
                // let later bytes masquerade as a different circuit's metadata.
                truncated = true
                return@repeat
            }
            val circuitId = r.readInt32()
            val name = sanitizeName(r.readSlString())
            // Structured fields after name — read strictly to stay aligned.
            r.readUInt8() // nameIndex
            val functionCode = r.readUInt8()
            val interfaceCode = r.readUInt8()
            val flags = r.readUInt8()
            val colorSet = r.readUInt8()
            val colorPosition = r.readUInt8()
            val colorStagger = r.readUInt8()
            val deviceId = r.readUInt8()
            if (r.remaining() < 2) {
                truncated = true
                return@repeat // record incomplete — discard it and stop
            }
            val defaultRuntime = r.readUInt16()
            if (r.remaining() >= 2) {
                r.readUInt8()
                r.readUInt8()
            } else {
                truncated = true
            }
            if (circuitId in 1..10_000) {
                records[circuitId] = CircuitConfigRecord(
                    circuitId = circuitId,
                    configuredName = name,
                    functionCode = functionCode,
                    interfaceCode = interfaceCode,
                    flags = flags,
                    colorSet = colorSet,
                    colorPosition = colorPosition,
                    colorStagger = colorStagger,
                    deviceId = deviceId,
                    defaultRuntimeSeconds = defaultRuntime
                )
            }
        }
        val names = records.values
            .filter { it.configuredName != null }
            .associateTo(linkedMapOf()) { it.circuitId to it.configuredName!! }

        // Color table follows circuits — parse only to keep alignment for tests that
        // include color names; never assign color names to circuit IDs.
        val colorNames = mutableListOf<String>()
        if (r.remaining() >= 4) {
            val colorCount = r.readUInt32().coerceIn(0, 64)
            repeat(colorCount) {
                if (r.remaining() < 8) return@repeat
                val colorName = r.readSlString()
                colorNames += colorName
                if (r.remaining() >= 12) {
                    r.readUInt32()
                    r.readUInt32()
                    r.readUInt32()
                }
            }
        }

        return Result(
            circuitNamesById = names,
            // Conservative: only exact 0/1 are trusted. Any other byte means the
            // field is not understood and must not become authoritative Celsius.
            isCelsius = when (isCelsiusByte) {
                0 -> false
                1 -> true
                else -> null
            },
            circuitCount = circuitCount,
            colorNames = colorNames,
            controllerId = controllerId,
            circuitRecords = records
        )
    }

    private fun sanitizeName(raw: String): String? {
        val t = raw.trim().trim { it == '\u0000' }
        if (t.isEmpty() || t.length > 40) return null
        if (!t.any { it.isLetter() }) return null
        if (!t.all { it.code in 32..126 }) return null
        return t
    }

    // --- Test fixture builder (structured, not heuristic) ---

    /**
     * Build a minimal CTRLCONFIG-style payload for unit tests.
     * [circuits] are ordered (id, name) records.
     * [colors] are color-table names that must not become circuit labels.
     * [controllerId] is written as an unsigned 32-bit header value.
     * [unitByteOverride] writes a raw isCelsius wire byte (e.g. 2, 255) for
     * invalid-flag tests; when null, [isCelsius] chooses 0 or 1.
     */
    fun buildFixture(
        circuits: List<Pair<Int, String>>,
        colors: List<String> = emptyList(),
        isCelsius: Boolean = false,
        controllerId: Long = 1L,
        unitByteOverride: Int? = null,
        /** Structured records take precedence over [circuits] when provided. */
        records: List<CircuitConfigRecord>? = null
    ): ByteArray {
        val effectiveRecords = records ?: circuits.map { (id, name) ->
            CircuitConfigRecord(
                circuitId = id,
                configuredName = name,
                functionCode = 0,
                interfaceCode = 0,
                flags = 0,
                colorSet = 0,
                colorPosition = 0,
                colorStagger = 0,
                deviceId = 0,
                defaultRuntimeSeconds = 0
            )
        }
        val parts = ArrayList<ByteArray>()
        parts += packU32((controllerId and 0xFFFF_FFFFL).toInt()) // controllerId (unsigned wire value)
        parts += byteArrayOf(40, 104, 40, 104) // min/max ×2
        val unitByte = (unitByteOverride ?: if (isCelsius) 1 else 0) and 0xFF
        parts += byteArrayOf(unitByte.toByte(), 0, 0, 0) // unit + types + data
        parts += packU32(0) // equipment flags
        parts += SlMessage.encodeSlString("Circuit")
        parts += packU32(effectiveRecords.size)
        for (rec in effectiveRecords) {
            parts += packI32(rec.circuitId)
            parts += SlMessage.encodeSlString(rec.configuredName ?: "")
            parts += byteArrayOf(
                0,
                (rec.functionCode and 0xFF).toByte(),
                (rec.interfaceCode and 0xFF).toByte(),
                (rec.flags and 0xFF).toByte()
            ) // nameIndex, function, interface, flags
            parts += byteArrayOf(
                (rec.colorSet and 0xFF).toByte(),
                (rec.colorPosition and 0xFF).toByte(),
                (rec.colorStagger and 0xFF).toByte(),
                (rec.deviceId and 0xFF).toByte()
            ) // color + deviceId
            parts += packU16(rec.defaultRuntimeSeconds) // runtime
            parts += byteArrayOf(0, 0) // pad
        }
        parts += packU32(colors.size)
        for (c in colors) {
            parts += SlMessage.encodeSlString(c)
            parts += packU32(0)
            parts += packU32(0)
            parts += packU32(0)
        }
        val total = parts.sumOf { it.size }
        val out = ByteArray(total)
        var o = 0
        for (p in parts) {
            System.arraycopy(p, 0, out, o, p.size)
            o += p.size
        }
        return out
    }

    private fun packU32(v: Int): ByteArray = SlMessage.packUInt32(v)
    private fun packI32(v: Int): ByteArray = SlMessage.packUInt32(v)
    private fun packU16(v: Int): ByteArray =
        byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())
}
