package com.bykite.laserheist.spatial

import com.bykite.laserheist.core.LaserColor
import com.pico.spatial.core.ecs.BoundingBox
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MaterialCullingMode
import com.pico.spatial.core.ecs.resource.MeshModel
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.PhysicallyBasedMaterial
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector2
import com.pico.spatial.core.math.Vector3
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pooled 4-layer volumetric optical laser rig with precision wall-mounted brass emitters,
 * traveling energy pulse beads, per-rig continuous optical materials, and a live proximity halo!
 */
class LaserBeamRig(
    val root: Entity,
    val beamPivot: Entity,
    val coreEntity: ModelEntity,
    val sheathEntity: ModelEntity,
    val haloEntity: ModelEntity,
    val pulseA: ModelEntity,
    val pulseB: ModelEntity,
    val emitterStart: Entity,
    val emitterStartFallback: Entity,
    val emitterEnd: Entity,
    val emitterEndFallback: Entity,
    val proximityRing: ModelEntity,
    val coreMat: UnlitMaterial,
    val sheathMat: UnlitMaterial,
    val haloMat: UnlitMaterial,
    val proxMat: UnlitMaterial,
    var lastColorHash: Int = -1,
)

class VaultRig(
    val root: Entity,
    val pedestalEntity: Entity,
    val pedestalFallback: Entity,
    val giftPivot: Entity,
    val ringInner: Entity,
    val ringMid: Entity,
    val ringOuter: Entity,
    val lockRingGlow: ModelEntity,
    val sentryDronePivot: Entity,
    val beaconSpinPivot: Entity,
)

class StartPadRig(
    val root: Entity,
    val padGlbHost: Entity,
    val fallbackRing: ModelEntity,
    val escapeRings: List<ModelEntity>,
    val floorRailLeft: ModelEntity,
    val floorRailRight: ModelEntity,
)

/**
 * Flagship precision procedural mesh & optical material factory for 《圣诞大盗：激光潜行》:
 *  - Every mesh is generated ONCE at startup and shared across pre-pooled entities (< 5,500 scene tris).
 *  - Per-laser optical `UnlitMaterial` instances enable smooth continuous intensity/alpha/flash modulation
 *    at 90 Hz without ever swapping `ModelComponent` material arrays!
 */
class HeistCraftMeshFactory {
    // Glow-3D optical calibration ("sharp core + restrained chromatic halo + needle-tapered energy spindles")
    val unitBeamCoreMesh: MeshResource = buildUnitCylinderMesh(radius = 0.0028f, segments = 10, name = "laser_core")
    val unitBeamSheathMesh: MeshResource = buildUnitCylinderMesh(radius = 0.0072f, segments = 12, name = "laser_sheath")
    val unitBeamHaloMesh: MeshResource = buildUnitCylinderMesh(radius = 0.0145f, segments = 12, name = "laser_halo")
    val pulseBeadMesh: MeshResource = buildSpindleMesh(radius = 0.0056f, segments = 10, name = "laser_pulse_spindle")

    val turretBaseMesh: MeshResource = buildUnitCylinderMesh(radius = 0.048f, segments = 16, name = "turret_base")
    val turretCollarMesh: MeshResource = buildUnitCylinderMesh(radius = 0.030f, segments = 16, name = "turret_collar")
    val turretLensMesh: MeshResource = MeshResource.createSphere(0.014f).apply { toGlobal() }
    val turretWallRingMesh: MeshResource = buildRingMesh(innerR = 0.050f, outerR = 0.068f, segments = 24, name = "turret_ring")

    val proximityHaloMesh: MeshResource = buildTorusMesh(majorR = 0.072f, minorR = 0.0075f, majSeg = 28, minSeg = 8, name = "prox_halo")
    val vaultRingInnerMesh: MeshResource = buildTorusMesh(majorR = 0.37f, minorR = 0.0085f, majSeg = 44, minSeg = 10, name = "gyro_in")
    val vaultRingMidMesh: MeshResource = buildTorusMesh(majorR = 0.45f, minorR = 0.0100f, majSeg = 48, minSeg = 10, name = "gyro_mid")
    val vaultRingOuterMesh: MeshResource = buildTorusMesh(majorR = 0.53f, minorR = 0.0080f, majSeg = 52, minSeg = 10, name = "gyro_out")
    val vaultCrackRingMesh: MeshResource = buildTorusMesh(majorR = 0.56f, minorR = 0.0095f, majSeg = 48, minSeg = 10, name = "vault_crack_ring")

    val padOuterRingMesh: MeshResource = buildRingMesh(innerR = 0.52f, outerR = 0.58f, segments = 40, name = "pad_outer")
    val escapeHaloRingMesh: MeshResource = buildTorusMesh(majorR = 0.58f, minorR = 0.0070f, majSeg = 44, minSeg = 8, name = "escape_halo")
    val pedestalDiscMesh: MeshResource = buildUnitCylinderMesh(radius = 0.44f, segments = 24, name = "pedestal_disc")
    val beaconConeMesh: MeshResource = buildConeMesh(radius = 0.16f, height = 1.05f, segments = 16, name = "beacon_cone")

    val sparkSphereMesh: MeshResource = MeshResource.createSphere(0.012f).apply { toGlobal() }
    val snowMoteMesh: MeshResource = MeshResource.createSphere(0.0050f).apply { toGlobal() }
    val floorRailMesh: MeshResource = buildUnitCylinderMesh(radius = 0.0028f, segments = 8, name = "floor_rail")

    // Precision architectural PBR materials
    val obsidianMetalMat: PhysicallyBasedMaterial = PhysicallyBasedMaterial.create(BlendingMode.OPAQUE).apply {
        toGlobal()
        setBaseColor(Color4(0.09f, 0.11f, 0.14f, 1f))
        setMetallic(0.86f)
        setRoughness(0.24f)
    }

    val brushedGoldMat: PhysicallyBasedMaterial = PhysicallyBasedMaterial.create(BlendingMode.OPAQUE).apply {
        toGlobal()
        setBaseColor(Color4(0.98f, 0.80f, 0.30f, 1f))
        setMetallic(0.94f)
        setRoughness(0.18f)
    }

    val darkEmeraldMetalMat: PhysicallyBasedMaterial = PhysicallyBasedMaterial.create(BlendingMode.OPAQUE).apply {
        toGlobal()
        setBaseColor(Color4(0.06f, 0.24f, 0.18f, 1f))
        setMetallic(0.82f)
        setRoughness(0.26f)
    }

    // Shared accent Unlit materials
    val crimsonCoreMat = makeUnlitOpaque(Color4(1.0f, 0.91f, 0.90f, 1f))
    val emeraldCoreMat = makeUnlitOpaque(Color4(0.90f, 1.0f, 0.94f, 1f))
    val goldCoreMat = makeUnlitOpaque(Color4(1.0f, 0.98f, 0.86f, 1f))
    val flashCoreMat = makeUnlitOpaque(Color4(1.0f, 1.0f, 1.0f, 1f))

    val emeraldSheathMat = makeUnlitTrans(Color4(0.04f, 0.96f, 0.48f, 0.64f))
    val goldPadMat = makeUnlitTrans(Color4(1.0f, 0.84f, 0.30f, 0.82f))
    val floorRailMat = makeUnlitTrans(Color4(1.0f, 0.84f, 0.32f, 0.38f))
    val escapeRingMat = makeUnlitTrans(Color4(0.20f, 0.98f, 0.72f, 0.76f))
    val redAlertBeaconMat = makeUnlitTrans(Color4(1.0f, 0.08f, 0.14f, 0.15f))

    val sparkWhiteMat = makeUnlitOpaque(Color4(1.0f, 0.98f, 0.92f, 1f))
    val sparkGoldMat = makeUnlitOpaque(Color4(1.0f, 0.84f, 0.28f, 1f))
    val sparkCrimsonMat = makeUnlitOpaque(Color4(1.0f, 0.18f, 0.24f, 1f))
    val sparkEmeraldMat = makeUnlitOpaque(Color4(0.16f, 0.98f, 0.56f, 1f))
    val snowMoteMat = makeUnlitTrans(Color4(0.90f, 0.97f, 1.0f, 0.56f))

    private val ownedMaterials = ArrayList<UnlitMaterial>(96)

    fun createLaserRig(index: Int): LaserBeamRig {
        val coreMat = makeUnlitOpaque(Color4(1.0f, 0.91f, 0.90f, 1f)).also { ownedMaterials.add(it) }
        val sheathMat = makeUnlitTrans(Color4(1.0f, 0.07f, 0.20f, 0.66f)).also { ownedMaterials.add(it) }
        val haloMat = makeUnlitTrans(Color4(1.0f, 0.04f, 0.14f, 0.18f)).also { ownedMaterials.add(it) }
        val proxMat = makeUnlitTrans(Color4(1.0f, 0.34f, 0.06f, 0.90f)).also { ownedMaterials.add(it) }

        val root = Entity().apply { setName("LaserRig_$index") }
        val beamPivot = Entity().apply {
            setName("LaserBeamPivot_$index")
            components.set(TransformComponent())
        }

        val core = ModelEntity(unitBeamCoreMesh, coreMat).apply {
            setName("LaserCore_$index")
            components.set(TransformComponent())
        }
        val sheath = ModelEntity(unitBeamSheathMesh, sheathMat).apply {
            setName("LaserSheath_$index")
            components.set(TransformComponent())
        }
        val halo = ModelEntity(unitBeamHaloMesh, haloMat).apply {
            setName("LaserHalo_$index")
            components.set(TransformComponent())
        }
        beamPivot.addChild(core)
        beamPivot.addChild(sheath)
        beamPivot.addChild(halo)

        val pulseA = ModelEntity(pulseBeadMesh, coreMat).apply {
            setName("LaserPulseA_$index")
            components.set(TransformComponent(Vector3.ZERO, Quat.identity(), Vector3(1f, 0.085f, 1f)))
        }
        val pulseB = ModelEntity(pulseBeadMesh, coreMat).apply {
            setName("LaserPulseB_$index")
            components.set(TransformComponent(Vector3.ZERO, Quat.identity(), Vector3(1f, 0.065f, 1f)))
        }

        val (emStart, emStartFallback) = createWallEmitter("Start_$index", coreMat)
        val (emEnd, emEndFallback) = createWallEmitter("End_$index", coreMat)

        val proxRing = ModelEntity(proximityHaloMesh, proxMat).apply {
            setName("LaserProxRing_$index")
            components.set(TransformComponent())
            enabled = false
        }

        root.addChild(beamPivot)
        root.addChild(pulseA)
        root.addChild(pulseB)
        root.addChild(emStart)
        root.addChild(emEnd)
        root.addChild(proxRing)

        return LaserBeamRig(
            root = root,
            beamPivot = beamPivot,
            coreEntity = core,
            sheathEntity = sheath,
            haloEntity = halo,
            pulseA = pulseA,
            pulseB = pulseB,
            emitterStart = emStart,
            emitterStartFallback = emStartFallback,
            emitterEnd = emEnd,
            emitterEndFallback = emEndFallback,
            proximityRing = proxRing,
            coreMat = coreMat,
            sheathMat = sheathMat,
            haloMat = haloMat,
            proxMat = proxMat,
        )
    }

    private fun createWallEmitter(tag: String, lensMat: UnlitMaterial): Pair<Entity, Entity> {
        val host = Entity().apply {
            setName("WallTurret_$tag")
            components.set(TransformComponent())
        }
        val fallback = Entity().apply {
            setName("WallTurretFallback_$tag")
            components.set(TransformComponent())
        }
        val flange = ModelEntity(turretBaseMesh, obsidianMetalMat).apply {
            components.set(TransformComponent(Vector3(0f, 0.012f, 0f), Quat.identity(), Vector3(1f, 0.024f, 1f)))
        }
        val wallRing = ModelEntity(turretWallRingMesh, brushedGoldMat).apply {
            components.set(TransformComponent(Vector3(0f, 0.004f, 0f), Quat.identity(), Vector3.ONE))
        }
        val collar = ModelEntity(turretCollarMesh, brushedGoldMat).apply {
            components.set(TransformComponent(Vector3(0f, 0.036f, 0f), Quat.identity(), Vector3(1f, 0.044f, 1f)))
        }
        fallback.addChild(flange)
        fallback.addChild(wallRing)
        fallback.addChild(collar)

        // Dynamic live-colored optical ignition point seated cleanly inside the sculpted turret lens aperture (+0.082m)
        val lens = ModelEntity(turretLensMesh, lensMat).apply {
            setName("WallTurretLensTip_$tag")
            components.set(TransformComponent(Vector3(0f, 0.080f, 0f), Quat.identity(), Vector3(0.36f)))
        }
        host.addChild(fallback)
        host.addChild(lens)
        return host to fallback
    }

    /** Smoothly updates a laser rig's 4-layer optical colors & alpha in place with zero allocations. */
    fun updateLaserOpticalStyle(
        rig: LaserBeamRig,
        color: LaserColor,
        intensity: Float,
        proximityRatio: Float,
        isFlash: Boolean,
        isWarning: Boolean,
    ) {
        val quantInt = (intensity * 10f).toInt()
        val quantProx = (proximityRatio * 8f).toInt()
        val hash = color.ordinal * 1000 + quantInt * 20 + quantProx * 2 + (if (isFlash) 1 else 0) + (if (isWarning) 5000 else 0)
        if (rig.lastColorHash == hash) return
        rig.lastColorHash = hash

        val alphaScale = intensity.coerceIn(0.15f, 1f)
        when {
            isFlash -> {
                rig.coreMat.setBaseColor(Color4(1.0f, 1.0f, 1.0f, 1f))
                rig.sheathMat.setBaseColor(Color4(1.0f, 0.28f, 0.14f, 0.90f))
                rig.haloMat.setBaseColor(Color4(1.0f, 0.08f, 0.14f, 0.34f))
            }
            isWarning -> {
                rig.coreMat.setBaseColor(Color4(1.0f, 0.92f, 0.62f, 1f))
                rig.sheathMat.setBaseColor(Color4(1.0f, 0.78f, 0.22f, 0.42f * alphaScale))
                rig.haloMat.setBaseColor(Color4(1.0f, 0.72f, 0.14f, 0.14f * alphaScale))
            }
            color == LaserColor.CRIMSON -> {
                rig.coreMat.setBaseColor(Color4(1.0f, 0.94f, 0.93f, 1f))
                rig.sheathMat.setBaseColor(Color4(1.0f, 0.05f, 0.18f, (0.62f + proximityRatio * 0.24f) * alphaScale))
                rig.haloMat.setBaseColor(Color4(1.0f, 0.03f, 0.12f, (0.14f + proximityRatio * 0.16f) * alphaScale))
            }
            color == LaserColor.EMERALD -> {
                rig.coreMat.setBaseColor(Color4(0.92f, 1.0f, 0.95f, 1f))
                rig.sheathMat.setBaseColor(Color4(0.02f, 0.96f, 0.46f, (0.60f + proximityRatio * 0.24f) * alphaScale))
                rig.haloMat.setBaseColor(Color4(0.02f, 0.90f, 0.40f, (0.13f + proximityRatio * 0.16f) * alphaScale))
            }
            else -> {
                rig.coreMat.setBaseColor(Color4(1.0f, 0.98f, 0.88f, 1f))
                rig.sheathMat.setBaseColor(Color4(1.0f, 0.78f, 0.12f, (0.62f + proximityRatio * 0.22f) * alphaScale))
                rig.haloMat.setBaseColor(Color4(1.0f, 0.70f, 0.10f, (0.14f + proximityRatio * 0.14f) * alphaScale))
            }
        }

        // High-alert fiery orange-red -> blazing alarm crimson so proximity warning is unmistakably "DANGER, STAY BACK!"
        if (proximityRatio > 0.60f) {
            rig.proxMat.setBaseColor(Color4(1.0f, 0.06f, 0.10f, 0.98f))
        } else {
            rig.proxMat.setBaseColor(Color4(1.0f, 0.34f, 0.06f, 0.90f))
        }
    }

    fun createVaultRig(): VaultRig {
        val root = Entity().apply {
            setName("SantaVaultRoot")
            components.set(TransformComponent())
        }

        val pedestal = Entity().apply {
            setName("SantaVaultPedestal")
            components.set(TransformComponent())
        }
        val pedestalFallback = Entity().apply {
            setName("SantaVaultPedestalFallback")
            components.set(TransformComponent())
        }
        val baseDisc = ModelEntity(pedestalDiscMesh, obsidianMetalMat).apply {
            components.set(TransformComponent(Vector3(0f, 0.025f, 0f), Quat.identity(), Vector3(1f, 0.05f, 1f)))
        }
        val goldTrim = ModelEntity(padOuterRingMesh, brushedGoldMat).apply {
            components.set(TransformComponent(Vector3(0f, 0.052f, 0f), Quat.identity(), Vector3(0.84f, 1f, 0.84f)))
        }
        pedestalFallback.addChild(baseDisc)
        pedestalFallback.addChild(goldTrim)
        pedestal.addChild(pedestalFallback)

        val giftPivot = Entity().apply {
            setName("VaultGiftPivot")
            components.set(TransformComponent(Vector3(0f, 1.24f, 0f), Quat.identity(), Vector3.ONE))
        }

        val ringInner = buildGyroRing("GyroInner", vaultRingInnerMesh, 0.37f, emeraldCoreMat)
        val ringMid = buildGyroRing("GyroMid", vaultRingMidMesh, 0.45f, crimsonCoreMat)
        val ringOuter = buildGyroRing("GyroOuter", vaultRingOuterMesh, 0.53f, goldCoreMat)

        // Sleek thin torus lock progress ring — HIDDEN when idle, lights up cleanly while cracking the Vault!
        val lockRingGlow = ModelEntity(vaultCrackRingMesh, goldPadMat).apply {
            setName("VaultCrackHalo")
            components.set(TransformComponent(Vector3(0f, 1.24f, 0f), Quat.identity(), Vector3.ONE))
            enabled = false
        }

        // Hovering Rudolph / Santa Security Sentry Drone perched above the Vault, tracking the thief!
        val sentryDronePivot = Entity().apply {
            setName("SantaSentryDronePivot")
            components.set(TransformComponent(Vector3(0f, 1.98f, 0f), Quat.identity(), Vector3.ONE))
        }

        val beaconPivot = Entity().apply {
            setName("VaultRedAlertBeacon")
            components.set(TransformComponent(Vector3(0f, 1.96f, 0f), Quat.identity(), Vector3.ONE))
            enabled = false
        }
        val beaconCore = ModelEntity(turretLensMesh, flashCoreMat).apply {
            components.set(TransformComponent(Vector3.ZERO, Quat.identity(), Vector3(1.5f)))
        }
        val coneA = ModelEntity(beaconConeMesh, redAlertBeaconMat).apply {
            components.set(TransformComponent(Vector3(0.54f, -0.14f, 0f), EulerAngles(0f, 0f, 104f).toQuat(), Vector3.ONE))
        }
        val coneB = ModelEntity(beaconConeMesh, redAlertBeaconMat).apply {
            components.set(TransformComponent(Vector3(-0.54f, -0.14f, 0f), EulerAngles(0f, 0f, -104f).toQuat(), Vector3.ONE))
        }
        beaconPivot.addChild(beaconCore)
        beaconPivot.addChild(coneA)
        beaconPivot.addChild(coneB)

        root.addChild(pedestal)
        root.addChild(giftPivot)
        root.addChild(ringInner)
        root.addChild(ringMid)
        root.addChild(ringOuter)
        root.addChild(lockRingGlow)
        root.addChild(sentryDronePivot)
        root.addChild(beaconPivot)

        return VaultRig(
            root = root,
            pedestalEntity = pedestal,
            pedestalFallback = pedestalFallback,
            giftPivot = giftPivot,
            ringInner = ringInner,
            ringMid = ringMid,
            ringOuter = ringOuter,
            lockRingGlow = lockRingGlow,
            sentryDronePivot = sentryDronePivot,
            beaconSpinPivot = beaconPivot,
        )
    }

    private fun buildGyroRing(name: String, torus: MeshResource, radius: Float, nodeMat: UnlitMaterial): Entity {
        val host = Entity().apply {
            setName(name)
            components.set(TransformComponent(Vector3(0f, 1.24f, 0f), Quat.identity(), Vector3.ONE))
        }
        val ring = ModelEntity(torus, brushedGoldMat)
        val nodeA = ModelEntity(turretLensMesh, nodeMat).apply {
            components.set(TransformComponent(Vector3(radius, 0f, 0f), Quat.identity(), Vector3(0.68f)))
        }
        val nodeB = ModelEntity(turretLensMesh, nodeMat).apply {
            components.set(TransformComponent(Vector3(-radius, 0f, 0f), Quat.identity(), Vector3(0.68f)))
        }
        host.addChild(ring)
        host.addChild(nodeA)
        host.addChild(nodeB)
        return host
    }

    fun createStartPadRig(): StartPadRig {
        val root = Entity().apply {
            setName("StartExtractionPadRoot")
            components.set(TransformComponent())
        }
        val padGlbHost = Entity().apply {
            setName("ExtractionPadGlbHost")
            components.set(TransformComponent())
        }
        // Only shown if extraction_pad.glb fails to load (zero flat cartoon stickers around sculpted GLB!)
        val fallbackRing = ModelEntity(padOuterRingMesh, goldPadMat).apply {
            components.set(TransformComponent(Vector3(0f, 0.012f, 0f), Quat.identity(), Vector3.ONE))
        }

        // 3 sleek rising holographic extraction beacon rings (ignite during ESCAPE_RED_ALERT!)
        val escapeRings = List(3) { idx ->
            ModelEntity(escapeHaloRingMesh, if (idx == 1) goldPadMat else escapeRingMat).apply {
                setName("EscapeHaloRing_$idx")
                components.set(TransformComponent(Vector3(0f, 0.15f + idx * 0.45f, 0f), Quat.identity(), Vector3.ONE))
                enabled = false
            }
        }

        // Twin hairline architectural floor corridor guide rails (replacing chunky flat rings!)
        val railRot = EulerAngles(90f, 0f, 0f).toQuat()
        val floorRailLeft = ModelEntity(floorRailMesh, floorRailMat).apply {
            setName("CorridorFloorRailL")
            components.set(TransformComponent(Vector3(-0.9f, 0.008f, 1.4f), railRot, Vector3(1f, 2.0f, 1f)))
        }
        val floorRailRight = ModelEntity(floorRailMesh, floorRailMat).apply {
            setName("CorridorFloorRailR")
            components.set(TransformComponent(Vector3(0.9f, 0.008f, 1.4f), railRot, Vector3(1f, 2.0f, 1f)))
        }

        root.addChild(padGlbHost)
        root.addChild(fallbackRing)
        escapeRings.forEach { root.addChild(it) }
        root.addChild(floorRailLeft)
        root.addChild(floorRailRight)

        return StartPadRig(
            root = root,
            padGlbHost = padGlbHost,
            fallbackRing = fallbackRing,
            escapeRings = escapeRings,
            floorRailLeft = floorRailLeft,
            floorRailRight = floorRailRight,
        )
    }

    fun close() {
        listOf(
            unitBeamCoreMesh, unitBeamSheathMesh, unitBeamHaloMesh, pulseBeadMesh,
            turretBaseMesh, turretCollarMesh, turretLensMesh, turretWallRingMesh,
            proximityHaloMesh, vaultRingInnerMesh, vaultRingMidMesh, vaultRingOuterMesh,
            vaultCrackRingMesh, padOuterRingMesh, escapeHaloRingMesh, pedestalDiscMesh,
            beaconConeMesh, sparkSphereMesh, snowMoteMesh, floorRailMesh,
        ).forEach { runCatching { if (it.valid) it.close() } }

        listOf(
            obsidianMetalMat, brushedGoldMat, darkEmeraldMetalMat,
            crimsonCoreMat, emeraldCoreMat, goldCoreMat, flashCoreMat,
            emeraldSheathMat, goldPadMat, floorRailMat, escapeRingMat, redAlertBeaconMat,
            sparkWhiteMat, sparkGoldMat, sparkCrimsonMat, sparkEmeraldMat, snowMoteMat,
        ).forEach { runCatching { if (it.valid) it.close() } }

        ownedMaterials.forEach { runCatching { if (it.valid) it.close() } }
        ownedMaterials.clear()
    }

    private fun makeUnlitOpaque(color: Color4): UnlitMaterial = UnlitMaterial.create(BlendingMode.OPAQUE).apply {
        toGlobal()
        setApplyToneMapping(false)
        setBaseColor(color)
    }

    private fun makeUnlitTrans(color: Color4): UnlitMaterial = UnlitMaterial.create(BlendingMode.TRANSPARENT).apply {
        toGlobal()
        setCullingMode(MaterialCullingMode.NONE)
        setApplyToneMapping(false)
        setBaseColor(color)
    }

    companion object {
        /** Sleek double-tapered needle spindle (zero boxy cylinder end-caps!) for optical laser energy pulses. */
        private fun buildSpindleMesh(radius: Float, segments: Int, name: String): MeshResource {
            val positions = ArrayList<Vector3>((segments + 1) + 2)
            val normals = ArrayList<Vector3>((segments + 1) + 2)
            val uvs = ArrayList<Vector2>((segments + 1) + 2)
            val indices = ArrayList<Int>(segments * 6)
            // 0 = top needle tip (+0.5), 1 = bottom needle tip (-0.5)
            positions.add(Vector3(0f, 0.5f, 0f)); normals.add(Vector3.UP); uvs.add(Vector2(0.5f, 1f))
            positions.add(Vector3(0f, -0.5f, 0f)); normals.add(Vector3(0f, -1f, 0f)); uvs.add(Vector2(0.5f, 0f))
            for (i in 0..segments) {
                val u = i.toFloat() / segments
                val th = u * 2.0 * PI
                val cx = cos(th).toFloat()
                val sz = sin(th).toFloat()
                positions.add(Vector3(cx * radius, 0f, sz * radius))
                normals.add(Vector3(cx, 0f, sz))
                uvs.add(Vector2(u, 0.5f))
            }
            for (i in 0 until segments) {
                val cur = 2 + i
                val nxt = 2 + i + 1
                indices.add(0); indices.add(cur); indices.add(nxt)
                indices.add(1); indices.add(nxt); indices.add(cur)
            }
            return createGlobalMesh(positions, normals, uvs, indices, name)
        }

        private fun buildUnitCylinderMesh(radius: Float, segments: Int, name: String): MeshResource {
            val positions = ArrayList<Vector3>((segments + 1) * 2)
            val normals = ArrayList<Vector3>((segments + 1) * 2)
            val uvs = ArrayList<Vector2>((segments + 1) * 2)
            val indices = ArrayList<Int>(segments * 6)
            for (i in 0..segments) {
                val u = i.toFloat() / segments
                val th = u * 2.0 * PI
                val cx = cos(th).toFloat()
                val sz = sin(th).toFloat()
                positions.add(Vector3(cx * radius, -0.5f, sz * radius))
                normals.add(Vector3(cx, 0f, sz))
                uvs.add(Vector2(u, 0f))

                positions.add(Vector3(cx * radius, 0.5f, sz * radius))
                normals.add(Vector3(cx, 0f, sz))
                uvs.add(Vector2(u, 1f))
            }
            for (i in 0 until segments) {
                val b = i * 2
                indices.add(b); indices.add(b + 2); indices.add(b + 1)
                indices.add(b + 1); indices.add(b + 2); indices.add(b + 3)
            }
            return createGlobalMesh(positions, normals, uvs, indices, name)
        }

        private fun buildOpenCylinderMesh(radius: Float, height: Float, segments: Int, name: String): MeshResource {
            val positions = ArrayList<Vector3>((segments + 1) * 2)
            val normals = ArrayList<Vector3>((segments + 1) * 2)
            val uvs = ArrayList<Vector2>((segments + 1) * 2)
            val indices = ArrayList<Int>(segments * 6)
            val halfH = height * 0.5f
            for (i in 0..segments) {
                val u = i.toFloat() / segments
                val th = u * 2.0 * PI
                val cx = cos(th).toFloat()
                val sz = sin(th).toFloat()
                positions.add(Vector3(cx * radius, -halfH, sz * radius))
                normals.add(Vector3(cx, 0f, sz))
                uvs.add(Vector2(u, 0f))
                positions.add(Vector3(cx * radius, halfH, sz * radius))
                normals.add(Vector3(cx, 0f, sz))
                uvs.add(Vector2(u, 1f))
            }
            for (i in 0 until segments) {
                val b = i * 2
                indices.add(b); indices.add(b + 2); indices.add(b + 1)
                indices.add(b + 1); indices.add(b + 2); indices.add(b + 3)
            }
            return createGlobalMesh(positions, normals, uvs, indices, name)
        }

        private fun buildRingMesh(innerR: Float, outerR: Float, segments: Int, name: String): MeshResource {
            val positions = ArrayList<Vector3>((segments + 1) * 2)
            val normals = ArrayList<Vector3>((segments + 1) * 2)
            val uvs = ArrayList<Vector2>((segments + 1) * 2)
            val indices = ArrayList<Int>(segments * 6)
            for (i in 0..segments) {
                val u = i.toFloat() / segments
                val th = u * 2.0 * PI
                val cx = cos(th).toFloat()
                val sz = sin(th).toFloat()
                positions.add(Vector3(cx * innerR, 0f, sz * innerR))
                normals.add(Vector3.UP)
                uvs.add(Vector2(u, 0f))
                positions.add(Vector3(cx * outerR, 0f, sz * outerR))
                normals.add(Vector3.UP)
                uvs.add(Vector2(u, 1f))
            }
            for (i in 0 until segments) {
                val b = i * 2
                indices.add(b); indices.add(b + 1); indices.add(b + 2)
                indices.add(b + 1); indices.add(b + 3); indices.add(b + 2)
            }
            return createGlobalMesh(positions, normals, uvs, indices, name)
        }

        private fun buildTorusMesh(majorR: Float, minorR: Float, majSeg: Int, minSeg: Int, name: String): MeshResource {
            val positions = ArrayList<Vector3>((majSeg + 1) * (minSeg + 1))
            val normals = ArrayList<Vector3>((majSeg + 1) * (minSeg + 1))
            val uvs = ArrayList<Vector2>((majSeg + 1) * (minSeg + 1))
            val indices = ArrayList<Int>(majSeg * minSeg * 6)

            for (i in 0..majSeg) {
                val u = i.toFloat() / majSeg
                val phi = u * 2.0 * PI
                val cPhi = cos(phi).toFloat()
                val sPhi = sin(phi).toFloat()
                for (j in 0..minSeg) {
                    val v = j.toFloat() / minSeg
                    val theta = v * 2.0 * PI
                    val cTh = cos(theta).toFloat()
                    val sTh = sin(theta).toFloat()
                    val r = majorR + minorR * cTh
                    positions.add(Vector3(r * cPhi, minorR * sTh, r * sPhi))
                    normals.add(Vector3(cTh * cPhi, sTh, cTh * sPhi))
                    uvs.add(Vector2(u, v))
                }
            }
            val stride = minSeg + 1
            for (i in 0 until majSeg) {
                for (j in 0 until minSeg) {
                    val a = i * stride + j
                    val b = (i + 1) * stride + j
                    val c = (i + 1) * stride + (j + 1)
                    val d = i * stride + (j + 1)
                    indices.add(a); indices.add(b); indices.add(d)
                    indices.add(b); indices.add(c); indices.add(d)
                }
            }
            return createGlobalMesh(positions, normals, uvs, indices, name)
        }

        private fun buildConeMesh(radius: Float, height: Float, segments: Int, name: String): MeshResource {
            val positions = ArrayList<Vector3>(segments + 2)
            val normals = ArrayList<Vector3>(segments + 2)
            val uvs = ArrayList<Vector2>(segments + 2)
            val indices = ArrayList<Int>(segments * 3)
            positions.add(Vector3(0f, height * 0.5f, 0f))
            normals.add(Vector3.UP)
            uvs.add(Vector2(0.5f, 1f))
            val invLen = 1f / sqrt(1f + 0.35f * 0.35f)
            for (i in 0..segments) {
                val u = i.toFloat() / segments
                val th = u * 2.0 * PI
                val cx = cos(th).toFloat()
                val sz = sin(th).toFloat()
                positions.add(Vector3(cx * radius, -height * 0.5f, sz * radius))
                normals.add(Vector3(cx * invLen, 0.35f * invLen, sz * invLen))
                uvs.add(Vector2(u, 0f))
            }
            for (i in 1..segments) {
                indices.add(0); indices.add(i); indices.add(i + 1)
            }
            return createGlobalMesh(positions, normals, uvs, indices, name)
        }

        private fun createGlobalMesh(
            positions: List<Vector3>,
            normals: List<Vector3>,
            uvs: List<Vector2>,
            indices: List<Int>,
            name: String,
        ): MeshResource {
            val first = positions.first()
            var minX = first.x; var minY = first.y; var minZ = first.z
            var maxX = first.x; var maxY = first.y; var maxZ = first.z
            for (p in positions) {
                minX = min(minX, p.x); minY = min(minY, p.y); minZ = min(minZ, p.z)
                maxX = max(maxX, p.x); maxY = max(maxY, p.y); maxZ = max(maxZ, p.z)
            }
            val bounds = BoundingBox(
                Vector3((minX + maxX) * 0.5f, (minY + maxY) * 0.5f, (minZ + maxZ) * 0.5f),
                Vector3((maxX - minX) * 0.5f + 0.02f, (maxY - minY) * 0.5f + 0.02f, (maxZ - minZ) * 0.5f + 0.02f),
            )
            val model = MeshModel(
                positions = positions,
                normals = normals,
                triangleIndices = indices,
                uv0 = uvs,
            )
            return MeshResource.createWithMeshModel(model, bounds, name).apply { toGlobal() }
        }
    }
}
