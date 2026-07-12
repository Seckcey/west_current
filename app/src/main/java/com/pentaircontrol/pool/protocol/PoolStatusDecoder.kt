package com.pentaircontrol.pool.protocol

import com.pentaircontrol.pool.data.BodyStatus
import com.pentaircontrol.pool.data.Circuit
import com.pentaircontrol.pool.data.HeatMode
import com.pentaircontrol.pool.data.PoolStatus

/**
 * Decodes POOLSTATUS_ANSWER (12527) payload into domain models.
 *
 * Layout matches screenlogicpy `decode_pool_status` / node-screenlogic
 * `EquipmentStateMessage.decodeEquipmentStateResponse`:
 *
 * - u32 controller state
 * - u8 freeze, remotes, poolDelay, spaDelay, cleanerDelay + 3 pad
 * - i32 air temp
 * - u32 body count (capped at 2)
 * - per body: u32 bodyType, i32 lastTemp, heatStatus, heatSetPoint, coolSetPoint, heatMode
 * - u32 circuit count + per circuit (id, state, 4 color/delay bytes)
 * - optional chemistry tail
 */
object PoolStatusDecoder {

    fun decode(payload: ByteArray): PoolStatus {
        if (payload.size < 20) {
            throw ScreenLogicException(
                "Pool status response too short (${payload.size} bytes)"
            )
        }
        val r = try {
            SlMessage.Reader(payload)
        } catch (e: Exception) {
            throw ScreenLogicException("Failed to read pool status: ${e.message}", e)
        }

        try {
            val controllerState = r.readUInt32()
            val freezeMode = r.readUInt8()
            r.readUInt8() // remotes
            val poolDelay = r.readUInt8()
            val spaDelay = r.readUInt8()
            val cleanerDelay = r.readUInt8()
            r.skip(3) // unknown padding to 4-byte alignment

            val airTemp = r.readInt32()

            // Body count is part of the wire format (not hardcoded).
            var bodiesCount = r.readUInt32()
            if (bodiesCount > 2) bodiesCount = 2
            if (bodiesCount < 0) bodiesCount = 0

            var pool = BodyStatus.empty(0, "Pool")
            var spa = BodyStatus.empty(1, "Spa")

            repeat(bodiesCount) {
                var bodyType = r.readInt32()
                if (bodyType !in 0..1) bodyType = 0

                val lastTemp = r.readInt32()
                val heatStatus = r.readInt32()
                val heatSetPoint = r.readInt32()
                val coolSetPoint = r.readInt32()
                val heatMode = r.readInt32()

                val status = BodyStatus(
                    bodyId = bodyType,
                    name = if (bodyType == 0) "Pool" else "Spa",
                    currentTemp = lastTemp,
                    heatSetPoint = heatSetPoint,
                    coolSetPoint = coolSetPoint,
                    heatMode = HeatMode.fromCode(heatMode),
                    heatActive = heatStatus != 0
                )
                if (bodyType == 0) pool = status else spa = status
            }

            val circuitCountRaw = if (r.remaining() >= 4) r.readInt32() else 0
            val circuitCount = circuitCountRaw.coerceIn(0, 64)
            val circuits = mutableListOf<Circuit>()
            repeat(circuitCount) {
                // Each circuit is 12 bytes; stop cleanly if firmware truncated the frame.
                if (r.remaining() < 12) return@repeat
                val id = r.readInt32()
                val state = r.readInt32()
                val colorSet = r.readUInt8()
                val colorPos = r.readUInt8()
                val colorStagger = r.readUInt8()
                val delay = r.readUInt8()
                circuits += Circuit(
                    id = id,
                    name = defaultCircuitName(id),
                    isOn = state != 0,
                    colorSet = colorSet,
                    colorPos = colorPos,
                    colorStagger = colorStagger,
                    hasDelay = delay != 0
                )
            }

            var pH: Float? = null
            var orp: Int? = null
            var saltPpm: Int? = null
            if (r.remaining() >= 12) {
                pH = r.readInt32() / 100f
                orp = r.readInt32()
                // saturation (skip)
                if (r.remaining() >= 4) r.readInt32()
                // salt is stored as value * 50 on wire in community clients
                if (r.remaining() >= 4) {
                    saltPpm = r.readInt32() * 50
                }
            }

            return PoolStatus(
                controllerState = controllerState,
                freezeMode = (freezeMode and 0x08) != 0,
                poolDelay = poolDelay,
                spaDelay = spaDelay,
                cleanerDelay = cleanerDelay,
                airTemp = airTemp,
                pool = pool,
                spa = spa,
                circuits = circuits,
                pH = pH,
                orp = orp,
                saltPpm = saltPpm
            )
        } catch (e: ScreenLogicException) {
            throw e
        } catch (e: Exception) {
            throw ScreenLogicException(
                "Failed to decode pool status (${payload.size} bytes, offset error): ${e.message}",
                e
            )
        }
    }

    /**
     * Applies circuit names from CTRLCONFIG when available.
     */
    fun applyCircuitNames(status: PoolStatus, names: Map<Int, String>): PoolStatus {
        if (names.isEmpty()) return status
        return status.copy(
            circuits = status.circuits.map { c ->
                names[c.id]?.let { c.copy(name = it) } ?: c
            }
        )
    }

    private fun defaultCircuitName(id: Int): String = when (id) {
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
        else -> "Circuit $id"
    }
}
