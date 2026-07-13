package com.pentaircontrol.pool.adapter.screenlogic

import com.pentaircontrol.pool.data.BodyStatus
import com.pentaircontrol.pool.data.Circuit
import com.pentaircontrol.pool.data.HeatMode
import com.pentaircontrol.pool.data.PoolStatus
import com.pentaircontrol.pool.domain.CircuitRole
import com.pentaircontrol.pool.domain.CircuitVisibility
import com.pentaircontrol.pool.domain.ConnectionPath
import com.pentaircontrol.pool.protocol.ControllerConfigDecoder.CircuitConfigRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 1.5.2: circuit metadata classification, conservative visibility, and
 * safe duplicate-name presentation. Reproduces the physical finding of two
 * distinct circuits both configured "Pool".
 */
class ScreenLogicCircuitClassificationTest {

    private fun record(
        id: Int,
        name: String?,
        function: Int = 0,
        iface: Int = 0,
        deviceId: Int = 0
    ) = CircuitConfigRecord(
        circuitId = id,
        configuredName = name,
        functionCode = function,
        interfaceCode = iface,
        flags = 0,
        colorSet = 0,
        colorPosition = 0,
        colorStagger = 0,
        deviceId = deviceId,
        defaultRuntimeSeconds = 0
    )

    private fun status(vararg circuits: Circuit) = PoolStatus(
        pool = BodyStatus(0, "Pool", 81, 100, heatMode = HeatMode.OFF, heatActive = false),
        spa = BodyStatus(1, "Spa", 88, 99, heatMode = HeatMode.HEATER, heatActive = true),
        circuits = circuits.toList()
    )

    // ——— Semantic mapping ———

    @Test
    fun functionCodes_mapToSemanticRoles() {
        assertEquals(CircuitRole.GENERIC, ScreenLogicCircuitSemantics.roleFor(record(1, "x", function = 0)))
        assertEquals(CircuitRole.SPA, ScreenLogicCircuitSemantics.roleFor(record(1, "x", function = 1)))
        assertEquals(CircuitRole.POOL, ScreenLogicCircuitSemantics.roleFor(record(1, "x", function = 2)))
        assertEquals(CircuitRole.SECOND_SPA, ScreenLogicCircuitSemantics.roleFor(record(1, "x", function = 3)))
        assertEquals(CircuitRole.SECOND_POOL, ScreenLogicCircuitSemantics.roleFor(record(1, "x", function = 4)))
        assertEquals(CircuitRole.CLEANER, ScreenLogicCircuitSemantics.roleFor(record(1, "x", function = 5)))
        assertEquals(CircuitRole.CLEANER, ScreenLogicCircuitSemantics.roleFor(record(1, "x", function = 6)))
        assertEquals(CircuitRole.LIGHT, ScreenLogicCircuitSemantics.roleFor(record(1, "x", function = 7)))
        assertEquals(CircuitRole.LIGHT, ScreenLogicCircuitSemantics.roleFor(record(1, "x", function = 16)))
        assertEquals(CircuitRole.VALVE, ScreenLogicCircuitSemantics.roleFor(record(1, "x", function = 13)))
        assertEquals(CircuitRole.SPILLWAY, ScreenLogicCircuitSemantics.roleFor(record(1, "x", function = 14)))
        assertEquals(CircuitRole.OTHER, ScreenLogicCircuitSemantics.roleFor(record(1, "x", function = 42)))
        // Generic function on the Features interface is a Feature.
        assertEquals(
            CircuitRole.FEATURE,
            ScreenLogicCircuitSemantics.roleFor(record(1, "x", function = 0, iface = 2))
        )
        // No metadata at all stays GENERIC.
        assertEquals(CircuitRole.GENERIC, ScreenLogicCircuitSemantics.roleFor(null))
    }

    @Test
    fun interfaceCodes_mapToSemanticGroups() {
        val groups = ScreenLogicCircuitSemantics.InterfaceGroup.entries
        assertEquals(
            listOf(
                ScreenLogicCircuitSemantics.InterfaceGroup.POOL,
                ScreenLogicCircuitSemantics.InterfaceGroup.SPA,
                ScreenLogicCircuitSemantics.InterfaceGroup.FEATURES,
                ScreenLogicCircuitSemantics.InterfaceGroup.SYNC_SWIM,
                ScreenLogicCircuitSemantics.InterfaceGroup.LIGHTS,
                ScreenLogicCircuitSemantics.InterfaceGroup.DONT_SHOW,
                ScreenLogicCircuitSemantics.InterfaceGroup.INVALID
            ),
            (0..6).map { ScreenLogicCircuitSemantics.interfaceGroupFor(it) }
        )
        assertEquals(
            ScreenLogicCircuitSemantics.InterfaceGroup.OTHER,
            ScreenLogicCircuitSemantics.interfaceGroupFor(99)
        )
        assertTrue(groups.isNotEmpty())
    }

    @Test
    fun visibility_isConservative() {
        // Explicit don't-show / invalid → hidden.
        assertEquals(
            CircuitVisibility.HIDDEN,
            ScreenLogicCircuitSemantics.visibilityFor(record(1, "x", iface = 5))
        )
        assertEquals(
            CircuitVisibility.HIDDEN,
            ScreenLogicCircuitSemantics.visibilityFor(record(1, "x", iface = 6))
        )
        // Secondary variants stay real equipment, off the Home surface.
        assertEquals(
            CircuitVisibility.EQUIPMENT_ONLY,
            ScreenLogicCircuitSemantics.visibilityFor(record(1, "x", function = 4))
        )
        assertEquals(
            CircuitVisibility.EQUIPMENT_ONLY,
            ScreenLogicCircuitSemantics.visibilityFor(record(1, "x", function = 3))
        )
        // Everything else — including missing metadata — stays visible.
        assertEquals(
            CircuitVisibility.PRIMARY,
            ScreenLogicCircuitSemantics.visibilityFor(record(1, "x", function = 2))
        )
        assertEquals(CircuitVisibility.PRIMARY, ScreenLogicCircuitSemantics.visibilityFor(null))
    }

    // ——— Mapper: duplicates, hiding, disambiguation ———

    @Test
    fun exactDuplicateCircuitIds_collapseToOneRecord() {
        val snap = ScreenLogicMapper.toDomain(
            status(
                Circuit(505, "Pool", true),
                Circuit(505, "Pool", true) // exact duplicate record
            ),
            ConnectionPath.REMOTE_MANUFACTURER
        )
        assertEquals(1, snap.circuits.size)
        assertEquals(ScreenLogicIds.circuit(505), snap.circuits[0].id)
    }

    @Test
    fun dontShowCircuits_areHiddenAndNotControllable() {
        val config = mapOf(519 to record(519, "AuxEx", iface = 5))
        val snap = ScreenLogicMapper.toDomain(
            status(
                Circuit(500, "Spa", true),
                Circuit(519, "AuxEx", false)
            ),
            ConnectionPath.REMOTE_MANUFACTURER,
            circuitConfig = config
        )
        val hidden = snap.circuits.first { it.id == ScreenLogicIds.circuit(519) }
        assertEquals(CircuitVisibility.HIDDEN, hidden.visibility)
        assertFalse(hidden.id in snap.capabilities.controllableCircuits)
        // Still present in the snapshot for diagnostics.
        assertEquals(2, snap.circuits.size)
    }

    @Test
    fun poolAndSecondPool_remainDistinct_withClearLabels() {
        val config = mapOf(
            505 to record(505, "Pool", function = 2),
            510 to record(510, "Pool", function = 4)
        )
        val snap = ScreenLogicMapper.toDomain(
            status(Circuit(505, "Pool", false), Circuit(510, "Pool", false)),
            ConnectionPath.REMOTE_MANUFACTURER,
            circuitConfig = config
        )
        assertEquals(2, snap.circuits.size)
        val primary = snap.circuits.first { it.id == ScreenLogicIds.circuit(505) }
        val second = snap.circuits.first { it.id == ScreenLogicIds.circuit(510) }
        assertEquals("Pool", primary.displayName)
        assertEquals(CircuitRole.POOL, primary.role)
        assertEquals("Second Pool", second.displayName)
        assertEquals(CircuitRole.SECOND_POOL, second.role)
        assertEquals(CircuitVisibility.EQUIPMENT_ONLY, second.visibility)
    }

    @Test
    fun frankieScenario_twoCircuitsNamedPool_stayDistinctWithHonestLabels() {
        // Physical finding: 505 (function Pool) and 508 (no useful function) both
        // configured "Pool" — dual-speed style setup.
        val config = mapOf(
            500 to record(500, "Spa", function = 1, iface = 1),
            502 to record(502, "Pool Light", function = 16, iface = 4),
            505 to record(505, "Pool", function = 2, iface = 0),
            508 to record(508, "Pool", function = 0, iface = 0)
        )
        val snap = ScreenLogicMapper.toDomain(
            status(
                Circuit(500, "Spa", true),
                Circuit(502, "Pool Light", false),
                Circuit(505, "Pool", false),
                Circuit(508, "Pool", false)
            ),
            ConnectionPath.REMOTE_MANUFACTURER,
            circuitConfig = config
        )
        // Never merged, never hidden — both remain addressable equipment.
        assertEquals(4, snap.circuits.size)
        val pool = snap.circuits.first { it.id == ScreenLogicIds.circuit(505) }
        val poolHigh = snap.circuits.first { it.id == ScreenLogicIds.circuit(508) }
        // The metadata-confirmed Pool keeps the clean name (Home shows no suffix);
        // the other gets the known safe ID fallback label.
        assertEquals("Pool", pool.displayName)
        assertEquals("Pool High", poolHigh.displayName)
        assertEquals("Pool", poolHigh.configuredName) // raw name preserved for diagnostics
        assertTrue(poolHigh.technicalDetail!!.contains("protocol 508"))
        // Labels unique across the snapshot.
        assertEquals(snap.circuits.size, snap.circuits.map { it.displayName }.toSet().size)
    }

    @Test
    fun sameNameWithoutAnyMetadata_getsTechnicalSuffix_notMergedNotHidden() {
        val snap = ScreenLogicMapper.toDomain(
            status(Circuit(600, "Pool", false), Circuit(601, "Pool", true)),
            ConnectionPath.REMOTE_MANUFACTURER
        )
        assertEquals(2, snap.circuits.size)
        val names = snap.circuits.map { it.displayName }.toSet()
        assertEquals(2, names.size)
        assertTrue("Pool" in names)
        assertTrue(names.any { it.startsWith("Pool · Circuit ") })
        // The clean name stays on the Home-eligible surface; the technically
        // suffixed one moves to Equipment — but nothing is merged or hidden,
        // and both remain controllable.
        val clean = snap.circuits.first { it.displayName == "Pool" }
        val suffixed = snap.circuits.first { it.displayName.contains("· Circuit") }
        assertEquals(CircuitVisibility.PRIMARY, clean.visibility)
        assertEquals(CircuitVisibility.EQUIPMENT_ONLY, suffixed.visibility)
        assertTrue(snap.circuits.all { it.id in snap.capabilities.controllableCircuits })
    }

    @Test
    fun relabel_neverCollidesWithAnotherCircuitsGenuineName() {
        // 501 is genuinely configured "Pool High"; the 505/508 duplicate pair must
        // not relabel 508 to "Pool High" — that would recreate the ambiguity.
        val config = mapOf(
            501 to record(501, "Pool High", function = 0),
            505 to record(505, "Pool", function = 2),
            508 to record(508, "Pool", function = 0)
        )
        val snap = ScreenLogicMapper.toDomain(
            status(
                Circuit(501, "Pool High", false),
                Circuit(505, "Pool", false),
                Circuit(508, "Pool", false)
            ),
            ConnectionPath.REMOTE_MANUFACTURER,
            circuitConfig = config
        )
        val names = snap.circuits.map { it.displayName }
        assertEquals("all labels unique snapshot-wide", names.size, names.toSet().size)
        assertEquals(
            "Pool High",
            snap.circuits.first { it.id == ScreenLogicIds.circuit(501) }.displayName
        )
        assertTrue(
            snap.circuits.first { it.id == ScreenLogicIds.circuit(508) }
                .displayName.startsWith("Pool · Circuit ")
        )
    }

    @Test
    fun roleLabelRelabel_neverCollidesWithGenuineSecondPoolName() {
        val config = mapOf(
            505 to record(505, "Pool", function = 2),
            510 to record(510, "Pool", function = 4), // SECOND_POOL
            511 to record(511, "Second Pool", function = 0)
        )
        val snap = ScreenLogicMapper.toDomain(
            status(
                Circuit(505, "Pool", false),
                Circuit(510, "Pool", false),
                Circuit(511, "Second Pool", false)
            ),
            ConnectionPath.REMOTE_MANUFACTURER,
            circuitConfig = config
        )
        val names = snap.circuits.map { it.displayName }
        assertEquals(names.size, names.toSet().size)
        // 511 keeps its genuine configured name; 510 cannot steal "Second Pool".
        assertEquals(
            "Second Pool",
            snap.circuits.first { it.id == ScreenLogicIds.circuit(511) }.displayName
        )
        assertTrue(
            snap.circuits.first { it.id == ScreenLogicIds.circuit(510) }
                .displayName.startsWith("Pool · Circuit ")
        )
    }

    @Test
    fun positionalFactoryDefaults_notUsedOutsideDualSpeedPair() {
        // Two lights both configured "Pool Light" with no useful function metadata:
        // 503's factory default ("Spa Light") must NOT be invented for it.
        val snap = ScreenLogicMapper.toDomain(
            status(Circuit(502, "Pool Light", false), Circuit(503, "Pool Light", false)),
            ConnectionPath.REMOTE_MANUFACTURER
        )
        val relabeled = snap.circuits.first { it.id == ScreenLogicIds.circuit(503) }
        assertFalse(
            "positional default 'Spa Light' would contradict real wiring",
            relabeled.displayName.equals("Spa Light", ignoreCase = true)
        )
        assertTrue(relabeled.displayName.startsWith("Pool Light · Circuit "))
    }

    @Test
    fun cleanName_goesToTheCircuitWhoseRoleMatchesIt() {
        // Pathological config: a SPA-function circuit named "Pool" at a lower ID
        // than the real POOL-function circuit. The POOL circuit keeps "Pool".
        val config = mapOf(
            500 to record(500, "Pool", function = 1), // spa function, named Pool
            550 to record(550, "Pool", function = 2)  // the real pool
        )
        val snap = ScreenLogicMapper.toDomain(
            status(Circuit(500, "Pool", false), Circuit(550, "Pool", false)),
            ConnectionPath.REMOTE_MANUFACTURER,
            circuitConfig = config
        )
        assertEquals(
            "Pool",
            snap.circuits.first { it.id == ScreenLogicIds.circuit(550) }.displayName
        )
        // And the Home Pool slot therefore never needs a suffixed label.
        assertFalse(
            snap.circuits.first { it.id == ScreenLogicIds.circuit(550) }
                .displayName.contains("· Circuit")
        )
    }

    @Test
    fun secondPool_remainsControllableInCapabilities() {
        val config = mapOf(
            505 to record(505, "Pool", function = 2),
            510 to record(510, "Pool", function = 4)
        )
        val snap = ScreenLogicMapper.toDomain(
            status(Circuit(505, "Pool", false), Circuit(510, "Pool", false)),
            ConnectionPath.REMOTE_MANUFACTURER,
            circuitConfig = config
        )
        val second = snap.circuits.first { it.id == ScreenLogicIds.circuit(510) }
        assertEquals(CircuitVisibility.EQUIPMENT_ONLY, second.visibility)
        assertTrue(
            "equipment-only circuits stay commandable",
            second.id in snap.capabilities.controllableCircuits
        )
    }

    @Test
    fun sameIdDuplicateCollapse_isVisibleInDiagnostics() {
        val snap = ScreenLogicMapper.toDomain(
            status(Circuit(505, "Pool", false), Circuit(505, "Pool", true)),
            ConnectionPath.REMOTE_MANUFACTURER
        )
        assertEquals(1, snap.circuits.size)
        assertTrue(
            snap.circuits[0].technicalDetail!!.contains("duplicate status records collapsed (2×")
        )
        // First record wins the state.
        assertFalse(snap.circuits[0].isOn)
    }

    @Test
    fun configuredName_isNullWhenNoConfigRecordExists() {
        val snap = ScreenLogicMapper.toDomain(
            status(Circuit(505, "Pool Low", true)),
            ConnectionPath.REMOTE_MANUFACTURER
        )
        // Honest diagnostics: nothing was configured, so nothing is claimed.
        assertNull(snap.circuits[0].configuredName)
        assertTrue(snap.circuits[0].technicalDetail!!.contains("no config record"))
    }

    @Test
    fun lightFamilyAndCleanerFunctionCodes_allMapCorrectly() {
        listOf(8, 9, 10, 11, 12, 17, 19).forEach { code ->
            assertEquals(
                "function $code should be LIGHT",
                CircuitRole.LIGHT,
                ScreenLogicCircuitSemantics.roleFor(record(1, "x", function = code))
            )
        }
        assertEquals(
            CircuitRole.CLEANER,
            ScreenLogicCircuitSemantics.roleFor(record(1, "x", function = 15))
        )
    }

    @Test
    fun commandTargets_keepOriginalOpaqueIds() {
        val config = mapOf(
            505 to record(505, "Pool", function = 2),
            508 to record(508, "Pool", function = 0)
        )
        val snap = ScreenLogicMapper.toDomain(
            status(Circuit(505, "Pool", false), Circuit(508, "Pool", false)),
            ConnectionPath.REMOTE_MANUFACTURER,
            circuitConfig = config
        )
        // Renaming never rewrites the command target.
        assertEquals(
            setOf(ScreenLogicIds.circuit(505), ScreenLogicIds.circuit(508)),
            snap.circuits.map { it.id }.toSet()
        )
        assertEquals(505, ScreenLogicIds.protocolCircuitId(snap.circuits[0].id))
    }

    @Test
    fun technicalDetail_containsProtocolMetadata_butNoSecrets() {
        val config = mapOf(505 to record(505, "Pool", function = 2, iface = 0, deviceId = 4))
        val snap = ScreenLogicMapper.toDomain(
            status(Circuit(505, "Pool", false)),
            ConnectionPath.REMOTE_MANUFACTURER,
            circuitConfig = config
        )
        val detail = snap.circuits[0].technicalDetail!!
        assertTrue(detail.contains("protocol 505"))
        assertTrue(detail.contains("function 2"))
        assertTrue(detail.contains("interface 0"))
        assertTrue(detail.contains("device 4"))
    }

    @Test
    fun circuitWithoutConfigRecord_staysGenericPrimary_withHonestDetail() {
        val snap = ScreenLogicMapper.toDomain(
            status(Circuit(777, "Mystery", true)),
            ConnectionPath.REMOTE_MANUFACTURER
        )
        val c = snap.circuits[0]
        assertEquals(CircuitRole.GENERIC, c.role)
        assertEquals(CircuitVisibility.PRIMARY, c.visibility)
        assertEquals("Mystery", c.displayName)
        assertTrue(c.technicalDetail!!.contains("no config record"))
    }

    // ——— Disambiguation unit rules ———

    @Test
    fun disambiguation_prefersRoleLabel_thenSafeFallback_thenSuffix() {
        val out = ScreenLogicCircuitSemantics.disambiguateNames(
            listOf(
                ScreenLogicCircuitSemantics.NameCandidate(
                    505, "Pool", CircuitRole.POOL, CircuitVisibility.PRIMARY
                ),
                ScreenLogicCircuitSemantics.NameCandidate(
                    510, "Pool", CircuitRole.SECOND_POOL, CircuitVisibility.EQUIPMENT_ONLY
                ),
                ScreenLogicCircuitSemantics.NameCandidate(
                    508, "Pool", CircuitRole.GENERIC, CircuitVisibility.PRIMARY
                ),
                ScreenLogicCircuitSemantics.NameCandidate(
                    601, "Pool", CircuitRole.GENERIC, CircuitVisibility.PRIMARY
                )
            )
        )
        assertEquals("Pool", out[505]!!.label) // primary role keeps the clean name
        assertFalse(out[505]!!.suffixed)
        assertEquals("Second Pool", out[510]!!.label) // role label
        assertEquals("Pool High", out[508]!!.label) // known safe ID fallback (dual-speed pair)
        assertFalse(out[508]!!.suffixed)
        assertEquals("Pool · Circuit 601", out[601]!!.label) // last resort
        assertTrue(out[601]!!.suffixed)
        assertEquals(4, out.values.map { it.label }.toSet().size)
    }

    @Test
    fun uniqueNames_passThroughUnchanged() {
        val out = ScreenLogicCircuitSemantics.disambiguateNames(
            listOf(
                ScreenLogicCircuitSemantics.NameCandidate(
                    500, "Spa", CircuitRole.SPA, CircuitVisibility.PRIMARY
                ),
                ScreenLogicCircuitSemantics.NameCandidate(
                    501, "Jets", CircuitRole.GENERIC, CircuitVisibility.PRIMARY
                )
            )
        )
        assertEquals("Spa", out[500]!!.label)
        assertEquals("Jets", out[501]!!.label)
    }

    @Test
    fun hiddenDuplicates_neverStealTheCleanName() {
        val out = ScreenLogicCircuitSemantics.disambiguateNames(
            listOf(
                ScreenLogicCircuitSemantics.NameCandidate(
                    519, "Pool", CircuitRole.GENERIC, CircuitVisibility.HIDDEN
                ),
                ScreenLogicCircuitSemantics.NameCandidate(
                    505, "Pool", CircuitRole.POOL, CircuitVisibility.PRIMARY
                )
            )
        )
        assertEquals("Pool", out[505]!!.label)
        assertFalse(out[519]!!.label == "Pool")
    }
}
