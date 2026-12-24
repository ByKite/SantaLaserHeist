package com.bykite.laserheist.spatial

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import com.bykite.laserheist.core.CorridorFrame
import com.bykite.laserheist.core.HeistPhase
import com.pico.spatial.core.ecs.BoundingBox
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MeshModel
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.PhysicallyBasedMaterial
import com.pico.spatial.core.ecs.resource.TextureResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector2
import com.pico.spatial.core.math.Vector3
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Ultra-lightweight 90 FPS 360-degree "Santa's Midnight Vault Hall" environment for PICO OS 6 `StageStyle.Full`:
 *  - Batched down from 108 unbatched ModelEntities to just **7 static opaque ModelEntities** (~2,100 tris total,
 *    ZERO double-sided transparent glass walls, ZERO per-frame static transform writes!).
 *  - Procedural bitmaps are baked off-main-thread (`prepareBitmaps()`); native GPU `TextureResource` and
 *    merged architectural `MeshResource`s are created and released strictly on the UI thread.
 *  - Single `accentStripMat` shifts the entire hall's lighting trim, sconces, fairy lights, tree stars,
 *    and vault inner ring from Warm Christmas Gold -> Pulsing Red Alert Crimson -> Celebration Emerald!
 */
class ChristmasVaultEnvironment(
    private val meshFactory: HeistCraftMeshFactory,
) {
    val root: Entity = Entity().apply { setName("ChristmasVaultEnvRoot") }

    private val skyDomeMesh: MeshResource = buildInwardSkyboxSphere(radius = 18.0f, lonSeg = 24, latSeg = 12)
    private val unitPlaneMesh: MeshResource = buildUnitFloorPlaneMesh()

    private var skyTexture: TextureResource? = null
    private var floorTexture: TextureResource? = null
    private var carpetTexture: TextureResource? = null

    private var archDarkMesh: MeshResource? = null
    private var archGoldMesh: MeshResource? = null
    private var foliageMesh: MeshResource? = null
    private var glowAccentMesh: MeshResource? = null

    // Unlit opaque materials for sky, baked marble floor, royal carpet, and dynamic glow accents (0 IBL cost!)
    private val skyMat: UnlitMaterial = UnlitMaterial.create(BlendingMode.OPAQUE).apply {
        toGlobal()
        setApplyToneMapping(false)
        setBaseColor(Color4(1f, 1f, 1f, 1f))
    }

    private val marbleFloorMat: UnlitMaterial = UnlitMaterial.create(BlendingMode.OPAQUE).apply {
        toGlobal()
        setApplyToneMapping(false)
        setBaseColor(Color4(1f, 1f, 1f, 1f))
    }

    private val royalCarpetMat: UnlitMaterial = UnlitMaterial.create(BlendingMode.OPAQUE).apply {
        toGlobal()
        setApplyToneMapping(false)
        setBaseColor(Color4(1f, 1f, 1f, 1f))
    }

    private val accentStripMat: UnlitMaterial = UnlitMaterial.create(BlendingMode.OPAQUE).apply {
        toGlobal()
        setApplyToneMapping(false)
        setBaseColor(Color4(1.0f, 0.80f, 0.32f, 1f))
    }

    // Only 3 batched PBR architectural meshes receive directional + IBL shading
    private val wainscotWallMat: PhysicallyBasedMaterial = PhysicallyBasedMaterial.create(BlendingMode.OPAQUE).apply {
        toGlobal()
        setBaseColor(Color4(0.06f, 0.17f, 0.14f, 1f))
        setMetallic(0.32f)
        setRoughness(0.42f)
    }

    private val pineFoliageMat: PhysicallyBasedMaterial = PhysicallyBasedMaterial.create(BlendingMode.OPAQUE).apply {
        toGlobal()
        setBaseColor(Color4(0.07f, 0.30f, 0.17f, 1f))
        setMetallic(0.10f)
        setRoughness(0.68f)
    }

    private val skyDomeEntity: ModelEntity
    private val hallRoot: Entity = Entity().apply {
        setName("VaultHallArchitectureRoot")
        components.set(TransformComponent())
    }
    private val floorEntity: ModelEntity
    private val carpetEntity: ModelEntity

    private var archDarkEntity: ModelEntity? = null
    private var archGoldEntity: ModelEntity? = null
    private var foliageEntity: ModelEntity? = null
    private var glowAccentEntity: ModelEntity? = null

    private var iblAttachmentHook: ((Entity) -> Unit)? = null
    private var builtDimKey: Triple<Int, Int, Int>? = null
    private var lastCorridor: CorridorFrame? = null
    private var lastAtmosphereHash = -1

    data class PreparedBitmaps(
        val sky: Bitmap,
        val floor: Bitmap,
        val carpet: Bitmap,
    )

    init {
        skyDomeEntity = ModelEntity(skyDomeMesh, skyMat).apply {
            setName("ChristmasAuroraSkyDome")
            components.set(TransformComponent(Vector3.ZERO, Quat.identity(), Vector3.ONE))
        }
        root.addChild(skyDomeEntity)
        root.addChild(hallRoot)

        floorEntity = ModelEntity(unitPlaneMesh, marbleFloorMat).apply {
            setName("VaultMarbleFloor")
            components.set(TransformComponent(Vector3(0f, -0.008f, 1.5f), Quat.identity(), Vector3(14f, 1f, 16f)))
        }
        carpetEntity = ModelEntity(unitPlaneMesh, royalCarpetMat).apply {
            setName("VaultRoyalCarpet")
            components.set(TransformComponent(Vector3(0f, 0.002f, 1.4f), Quat.identity(), Vector3(1.6f, 1f, 4.2f)))
        }
        hallRoot.addChild(floorEntity)
        hallRoot.addChild(carpetEntity)
    }

    /** Pure-CPU procedural bitmap baking (safe on Dispatchers.Default / IO). */
    fun prepareBitmaps(): PreparedBitmaps = PreparedBitmaps(
        sky = renderAuroraSkyBitmap(768, 384),
        floor = renderMarbleFloorBitmap(512, 512),
        carpet = renderRoyalCarpetBitmap(256, 512),
    )

    /** Uploads GPU textures and builds initial batched static meshes on the UI thread. */
    fun uploadPreparedResourcesOnUiThread(
        prepared: PreparedBitmaps,
        corridor: CorridorFrame,
        attachIbl: (Entity) -> Unit,
    ) {
        iblAttachmentHook = attachIbl
        runCatching {
            skyTexture = TextureResource.create(prepared.sky).apply { toGlobal() }
            skyTexture?.let { skyMat.setBaseColorTexture(it) }
        }
        runCatching {
            floorTexture = TextureResource.create(prepared.floor).apply { toGlobal() }
            floorTexture?.let { marbleFloorMat.setBaseColorTexture(it) }
        }
        runCatching {
            carpetTexture = TextureResource.create(prepared.carpet).apply { toGlobal() }
            carpetTexture?.let { royalCarpetMat.setBaseColorTexture(it) }
        }
        prepared.sky.recycle()
        prepared.floor.recycle()
        prepared.carpet.recycle()

        syncToCorridor(corridor, force = true)
    }

    /**
     * Aligns the entire Midnight Vault Hall flush to `CorridorFrame`.
     * Dirty-checked: executes ZERO transform or mesh writes when `c` hasn't changed!
     */
    fun syncToCorridor(c: CorridorFrame, force: Boolean = false) {
        if (!force && c == lastCorridor) return
        lastCorridor = c

        val padQuat = yawRadToQuat(c.yawRad)
        hallRoot.components[TransformComponent::class.java]?.apply {
            position = c.startPadPos.toSpatial()
            quaternion = padQuat
            scaleVector = Vector3.ONE
        }

        val skyCenter = c.startPadPos + c.forward * (c.lengthM * 0.5f)
        skyDomeEntity.components[TransformComponent::class.java]?.apply {
            position = skyCenter.toSpatial()
            quaternion = padQuat
            scaleVector = Vector3.ONE
        }

        val dimKey = Triple(
            (c.widthM * 100f).toInt(),
            (c.lengthM * 100f).toInt(),
            (c.ceilingM * 100f).toInt(),
        )
        if (force || dimKey != builtDimKey) {
            builtDimKey = dimKey
            rebuildStaticBatchedHall(c)
        }
    }

    private fun rebuildStaticBatchedHall(c: CorridorFrame) {
        val halfW = c.widthM * 0.5f
        val wallX = halfW + 0.08f
        val wallStartZ = -1.15f
        val wallEndZ = c.lengthM + 0.85f
        val hallLen = wallEndZ - wallStartZ
        val midZ = (wallStartZ + wallEndZ) * 0.5f
        val ceilY = c.ceilingM
        val colScaleY = ceilY / 2.45f
        val archScaleX = (c.widthM / 2.40f).coerceIn(0.84f, 1.25f)

        floorEntity.components[TransformComponent::class.java]?.apply {
            position = Vector3(0f, -0.008f, midZ)
            scaleVector = Vector3(14f, 1f, 16f)
        }
        carpetEntity.components[TransformComponent::class.java]?.apply {
            position = Vector3(0f, 0.002f, midZ - 0.05f)
            scaleVector = Vector3((c.widthM * 0.66f).coerceIn(1.1f, 2.2f), 1f, hallLen - 0.15f)
        }

        val darkBuilder = StaticMeshBuilder()
        val goldBuilder = StaticMeshBuilder()
        val foliageBuilder = StaticMeshBuilder()
        val glowBuilder = StaticMeshBuilder()

        // 1. Left & right marble wainscot walls + brushed-gold crown cornices + luminous trim strips
        val wainscotH = 0.94f
        darkBuilder.addBox(-wallX, wainscotH * 0.5f, midZ, 0.12f, wainscotH, hallLen)
        darkBuilder.addBox(wallX, wainscotH * 0.5f, midZ, 0.12f, wainscotH, hallLen)

        goldBuilder.addBox(-wallX, ceilY - 0.02f, midZ, 0.16f, 0.11f, hallLen + 0.18f)
        goldBuilder.addBox(wallX, ceilY - 0.02f, midZ, 0.16f, 0.11f, hallLen + 0.18f)

        glowBuilder.addBox(-wallX + 0.055f, wainscotH + 0.015f, midZ, 0.028f, 0.032f, hallLen - 0.08f)
        glowBuilder.addBox(wallX - 0.055f, wainscotH + 0.015f, midZ, 0.028f, 0.032f, hallLen - 0.08f)

        // 2. 5 pairs of architectural columns framing the open starry aurora vista (NO glass overdraw!)
        for (i in 0 until PILLAR_PAIRS) {
            val frac = i.toFloat() / (PILLAR_PAIRS - 1)
            val z = wallStartZ + 0.06f + frac * (hallLen - 0.12f)
            for (side in intArrayOf(-1, 1)) {
                val px = side * (wallX - 0.02f)
                goldBuilder.addBox(px, 0.08f * colScaleY, z, 0.20f, 0.16f * colScaleY, 0.20f)
                darkBuilder.addBox(px, 1.22f * colScaleY, z, 0.13f, 2.16f * colScaleY, 0.13f)
                goldBuilder.addBox(px, 2.34f * colScaleY, z, 0.21f, 0.14f * colScaleY, 0.21f)
                glowBuilder.addOctaBulb(px - side * 0.07f, 1.72f * colScaleY, z, 0.032f, 0.058f, 0.032f)
            }
        }

        // 3. 4 overhead vault ceiling rafters + catenary glowing Christmas fairy crystal bulbs
        val beamSpan = c.widthM + 0.24f
        for (i in 0 until CEILING_BEAM_COUNT) {
            val frac = (i + 0.4f) / CEILING_BEAM_COUNT
            val z = wallStartZ + frac * hallLen
            darkBuilder.addBox(0f, ceilY - 0.02f, z, beamSpan, 0.085f, 0.11f)
            for (b in 0 until BULBS_PER_BEAM) {
                val u = -0.82f + (b.toFloat() / (BULBS_PER_BEAM - 1)) * 1.64f
                val sag = (1f - u * u) * 0.09f
                glowBuilder.addOctaBulb(u * halfW, ceilY - 0.09f - sag, z, 0.028f, 0.034f, 0.028f)
            }
        }

        // 4. Monumental Golden Vault back-wall archway behind Santa's Gift Pedestal
        val backZ = wallEndZ + 0.04f
        darkBuilder.addBox(0f, 1.24f * colScaleY, backZ, 2.80f * archScaleX, 2.48f * colScaleY, 0.14f)
        goldBuilder.addBox(0f, 2.44f * colScaleY, backZ - 0.07f, 2.86f * archScaleX, 0.10f * colScaleY, 0.08f)
        goldBuilder.addVerticalTorus(
            cx = 0f,
            cy = 1.28f * colScaleY,
            cz = backZ - 0.09f,
            majorRx = 0.96f * archScaleX,
            majorRy = 0.96f * colScaleY,
            minorR = 0.042f,
            majSeg = 32,
            minSeg = 8,
        )
        glowBuilder.addVerticalTorus(
            cx = 0f,
            cy = 1.28f * colScaleY,
            cz = backZ - 0.10f,
            majorRx = 0.78f * archScaleX,
            majorRy = 0.78f * colScaleY,
            minorR = 0.022f,
            majSeg = 28,
            minSeg = 6,
        )

        // 5. Rear entry portal archway behind the Start Pad (360° seamless immersion when looking back!)
        val rearZ = wallStartZ - 0.04f
        darkBuilder.addBox(-1.05f * archScaleX, 1.22f * colScaleY, rearZ, 0.65f * archScaleX, 2.44f * colScaleY, 0.14f)
        darkBuilder.addBox(1.05f * archScaleX, 1.22f * colScaleY, rearZ, 0.65f * archScaleX, 2.44f * colScaleY, 0.14f)
        goldBuilder.addBox(0f, 2.34f * colScaleY, rearZ, 2.75f * archScaleX, 0.22f * colScaleY, 0.16f)

        // 6. Flanking glowing stylized Christmas trees beside the Vault altar
        val treeX = (halfW - 0.34f).coerceAtLeast(0.68f)
        val treeZ = c.lengthM + 0.38f
        val ts = 0.88f
        for (side in intArrayOf(-1, 1)) {
            val tx = side * treeX
            goldBuilder.addBox(tx, 0.12f * ts, treeZ, 0.24f * ts, 0.24f * ts, 0.24f * ts)
            foliageBuilder.addCone(tx, 0.62f * ts, treeZ, 0.34f * 1.25f * ts, 0.68f * 1.15f * ts, 12)
            foliageBuilder.addCone(tx, 1.10f * ts, treeZ, 0.34f * 0.95f * ts, 0.68f * 1.00f * ts, 12)
            foliageBuilder.addCone(tx, 1.50f * ts, treeZ, 0.34f * 0.65f * ts, 0.68f * 0.85f * ts, 12)
            glowBuilder.addOctaBulb(tx, 1.84f * ts, treeZ, 0.056f * ts, 0.072f * ts, 0.056f * ts)
            for (k in 0 until 6) {
                val ang = k * (2.0 * PI / 6.0)
                val oy = (0.56f + (k % 3) * 0.38f) * ts
                val r = (0.36f - (k % 3) * 0.08f) * ts
                glowBuilder.addOctaBulb(
                    tx + cos(ang).toFloat() * r,
                    oy,
                    treeZ + sin(ang).toFloat() * r,
                    0.026f * ts,
                    0.026f * ts,
                    0.026f * ts,
                )
            }
        }

        // Release previous batched entities/meshes cleanly if corridor dimensions changed
        destroyBatchedEntities()

        archDarkMesh = darkBuilder.build("vault_arch_dark_batched")
        archGoldMesh = goldBuilder.build("vault_arch_gold_batched")
        foliageMesh = foliageBuilder.build("vault_foliage_batched")
        glowAccentMesh = glowBuilder.build("vault_glow_batched")

        val attach = iblAttachmentHook
        archDarkEntity = ModelEntity(archDarkMesh!!, wainscotWallMat).apply {
            setName("VaultArchDarkBatched")
            components.set(TransformComponent())
        }.also {
            hallRoot.addChild(it)
            attach?.invoke(it)
        }
        archGoldEntity = ModelEntity(archGoldMesh!!, meshFactory.brushedGoldMat).apply {
            setName("VaultArchGoldBatched")
            components.set(TransformComponent())
        }.also {
            hallRoot.addChild(it)
            attach?.invoke(it)
        }
        foliageEntity = ModelEntity(foliageMesh!!, pineFoliageMat).apply {
            setName("VaultFoliageBatched")
            components.set(TransformComponent())
        }.also {
            hallRoot.addChild(it)
            attach?.invoke(it)
        }
        glowAccentEntity = ModelEntity(glowAccentMesh!!, accentStripMat).apply {
            setName("VaultGlowAccentBatched")
            components.set(TransformComponent())
        }.also {
            hallRoot.addChild(it)
        }
    }

    /** Animates ambient Christmas warm glow vs dramatic pulsing Red Alert vault lockdown (1 material write!). */
    fun updateAtmosphere(totalTimeSec: Float, phase: HeistPhase) {
        val isEscape = phase == HeistPhase.ESCAPE_RED_ALERT
        val isVictory = phase == HeistPhase.VICTORY
        val wave = (0.5f + 0.5f * sin((totalTimeSec * (if (isEscape) 6.5 else 1.8)).toDouble()).toFloat())
        val qWave = (wave * 8f).toInt()
        val hash = phase.ordinal * 100 + qWave
        if (hash == lastAtmosphereHash) return
        lastAtmosphereHash = hash

        when {
            isEscape -> {
                val r = 0.65f + 0.35f * wave
                val g = 0.05f + 0.07f * wave
                accentStripMat.setBaseColor(Color4(r, g, 0.09f, 1f))
            }
            isVictory -> {
                accentStripMat.setBaseColor(Color4(0.24f, 0.98f, 0.62f, 1f))
            }
            else -> {
                val glow = 0.84f + 0.16f * wave
                accentStripMat.setBaseColor(Color4(1.0f * glow, 0.80f * glow, 0.32f * glow, 1f))
            }
        }
    }

    fun close() {
        destroyBatchedEntities()
        listOf(skyDomeMesh, unitPlaneMesh).forEach { runCatching { if (it.valid) it.close() } }
        listOf(
            skyMat, marbleFloorMat, royalCarpetMat, accentStripMat,
            wainscotWallMat, pineFoliageMat,
        ).forEach { runCatching { if (it.valid) it.close() } }
        listOfNotNull(skyTexture, floorTexture, carpetTexture).forEach {
            runCatching { if (it.valid) it.close() }
        }
        skyTexture = null
        floorTexture = null
        carpetTexture = null
    }

    private fun destroyBatchedEntities() {
        listOfNotNull(archDarkEntity, archGoldEntity, foliageEntity, glowAccentEntity).forEach { e ->
            runCatching { if (e.valid) { e.removeFromParent(); e.destroy() } }
        }
        archDarkEntity = null
        archGoldEntity = null
        foliageEntity = null
        glowAccentEntity = null

        listOfNotNull(archDarkMesh, archGoldMesh, foliageMesh, glowAccentMesh).forEach { m ->
            runCatching { if (m.valid) m.close() }
        }
        archDarkMesh = null
        archGoldMesh = null
        foliageMesh = null
        glowAccentMesh = null
    }

    private class StaticMeshBuilder {
        private val pos = ArrayList<Vector3>(512)
        private val norm = ArrayList<Vector3>(512)
        private val uvs = ArrayList<Vector2>(512)
        private val idx = ArrayList<Int>(1024)

        fun addBox(cx: Float, cy: Float, cz: Float, sx: Float, sy: Float, sz: Float) {
            val hx = sx * 0.5f
            val hy = sy * 0.5f
            val hz = sz * 0.5f
            fun face(p0: Vector3, p1: Vector3, p2: Vector3, p3: Vector3, n: Vector3) {
                val base = pos.size
                pos.add(p0); pos.add(p1); pos.add(p2); pos.add(p3)
                repeat(4) { norm.add(n) }
                uvs.add(Vector2(0f, 0f)); uvs.add(Vector2(1f, 0f)); uvs.add(Vector2(1f, 1f)); uvs.add(Vector2(0f, 1f))
                idx.add(base); idx.add(base + 1); idx.add(base + 2)
                idx.add(base); idx.add(base + 2); idx.add(base + 3)
            }
            val x0 = cx - hx; val x1 = cx + hx
            val y0 = cy - hy; val y1 = cy + hy
            val z0 = cz - hz; val z1 = cz + hz
            face(Vector3(x0, y0, z1), Vector3(x1, y0, z1), Vector3(x1, y1, z1), Vector3(x0, y1, z1), Vector3(0f, 0f, 1f))
            face(Vector3(x1, y0, z0), Vector3(x0, y0, z0), Vector3(x0, y1, z0), Vector3(x1, y1, z0), Vector3(0f, 0f, -1f))
            face(Vector3(x0, y0, z0), Vector3(x0, y0, z1), Vector3(x0, y1, z1), Vector3(x0, y1, z0), Vector3(-1f, 0f, 0f))
            face(Vector3(x1, y0, z1), Vector3(x1, y0, z0), Vector3(x1, y1, z0), Vector3(x1, y1, z1), Vector3(1f, 0f, 0f))
            face(Vector3(x0, y1, z1), Vector3(x1, y1, z1), Vector3(x1, y1, z0), Vector3(x0, y1, z0), Vector3(0f, 1f, 0f))
            face(Vector3(x0, y0, z0), Vector3(x1, y0, z0), Vector3(x1, y0, z1), Vector3(x0, y0, z1), Vector3(0f, -1f, 0f))
        }

        fun addCone(cx: Float, cy: Float, cz: Float, radius: Float, height: Float, segments: Int) {
            val base = pos.size
            val invLen = 1f / sqrt(1f + 0.45f * 0.45f)
            pos.add(Vector3(cx, cy + height * 0.5f, cz))
            norm.add(Vector3.UP)
            uvs.add(Vector2(0.5f, 1f))
            for (i in 0..segments) {
                val u = i.toFloat() / segments
                val th = u * 2.0 * PI
                val c = cos(th).toFloat()
                val s = sin(th).toFloat()
                pos.add(Vector3(cx + c * radius, cy - height * 0.5f, cz + s * radius))
                norm.add(Vector3(c * invLen, 0.45f * invLen, s * invLen))
                uvs.add(Vector2(u, 0f))
            }
            for (i in 1..segments) {
                idx.add(base); idx.add(base + i + 1); idx.add(base + i)
            }
        }

        fun addOctaBulb(cx: Float, cy: Float, cz: Float, rx: Float, ry: Float, rz: Float) {
            val base = pos.size
            // 0 = top, 1 = bottom, 2..5 = equator CCW from +Y
            pos.add(Vector3(cx, cy + ry, cz)); norm.add(Vector3.UP); uvs.add(Vector2(0.5f, 1f))
            pos.add(Vector3(cx, cy - ry, cz)); norm.add(Vector3(0f, -1f, 0f)); uvs.add(Vector2(0.5f, 0f))
            pos.add(Vector3(cx + rx, cy, cz)); norm.add(Vector3(1f, 0f, 0f)); uvs.add(Vector2(0f, 0.5f))
            pos.add(Vector3(cx, cy, cz - rz)); norm.add(Vector3(0f, 0f, -1f)); uvs.add(Vector2(0.25f, 0.5f))
            pos.add(Vector3(cx - rx, cy, cz)); norm.add(Vector3(-1f, 0f, 0f)); uvs.add(Vector2(0.5f, 0.5f))
            pos.add(Vector3(cx, cy, cz + rz)); norm.add(Vector3(0f, 0f, 1f)); uvs.add(Vector2(0.75f, 0.5f))
            for (k in 0 until 4) {
                val cur = base + 2 + k
                val nxt = base + 2 + ((k + 1) % 4)
                idx.add(base); idx.add(cur); idx.add(nxt)
                idx.add(base + 1); idx.add(nxt); idx.add(cur)
            }
        }

        fun addVerticalTorus(
            cx: Float,
            cy: Float,
            cz: Float,
            majorRx: Float,
            majorRy: Float,
            minorR: Float,
            majSeg: Int,
            minSeg: Int,
        ) {
            val base = pos.size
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
                    val x = cx + (majorRx + minorR * cTh) * cPhi
                    val y = cy + (majorRy + minorR * cTh) * sPhi
                    val z = cz + minorR * sTh
                    pos.add(Vector3(x, y, z))
                    norm.add(Vector3(cTh * cPhi, cTh * sPhi, sTh))
                    uvs.add(Vector2(u, v))
                }
            }
            val stride = minSeg + 1
            for (i in 0 until majSeg) {
                for (j in 0 until minSeg) {
                    val a = base + i * stride + j
                    val b = base + (i + 1) * stride + j
                    val c = base + (i + 1) * stride + (j + 1)
                    val d = base + i * stride + (j + 1)
                    idx.add(a); idx.add(b); idx.add(d)
                    idx.add(b); idx.add(c); idx.add(d)
                }
            }
        }

        fun build(name: String): MeshResource = createGlobalMesh(pos, norm, uvs, idx, name)
    }

    companion object {
        private const val PILLAR_PAIRS = 5
        private const val CEILING_BEAM_COUNT = 4
        private const val BULBS_PER_BEAM = 6

        private fun renderAuroraSkyBitmap(w: Int, h: Int): Bitmap {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)

            // 1. Deep Arctic Christmas midnight sky gradient
            paint.shader = LinearGradient(
                0f, 0f, 0f, h.toFloat(),
                intArrayOf(
                    Color.rgb(4, 9, 24),
                    Color.rgb(8, 22, 48),
                    Color.rgb(16, 44, 68),
                    Color.rgb(12, 26, 38),
                    Color.rgb(4, 9, 16),
                ),
                floatArrayOf(0f, 0.30f, 0.50f, 0.62f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
            paint.shader = null

            // 2. Flowing Emerald & Gold Aurora Borealis ribbons across the upper hemisphere
            val auroraColors = intArrayOf(
                Color.argb(68, 26, 238, 152),
                Color.argb(50, 56, 206, 255),
                Color.argb(46, 255, 204, 88),
            )
            for (band in 0 until 3) {
                val baseY = h * (0.17f + band * 0.065f)
                val path = Path()
                for (x in 0..w step 16) {
                    val u = x.toFloat() / w
                    val y = baseY +
                        sin(u * 2.0 * PI * (2 + band) + band * 1.4).toFloat() * (h * 0.045f) +
                        cos(u * 2.0 * PI * 3.0 + band).toFloat() * (h * 0.020f)
                    if (x == 0) path.moveTo(x.toFloat(), y) else path.lineTo(x.toFloat(), y)
                }
                path.lineTo(w.toFloat(), baseY + h * 0.14f)
                path.lineTo(0f, baseY + h * 0.14f)
                path.close()
                paint.shader = LinearGradient(
                    0f, baseY - h * 0.06f, 0f, baseY + h * 0.14f,
                    intArrayOf(Color.TRANSPARENT, auroraColors[band], Color.TRANSPARENT),
                    floatArrayOf(0f, 0.42f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawPath(path, paint)
            }
            paint.shader = null

            // 3. Soft glowing Christmas Eve moon framed ahead of the corridor
            val moonX = w * 0.56f
            val moonY = h * 0.25f
            paint.shader = RadialGradient(
                moonX, moonY, h * 0.11f,
                intArrayOf(Color.argb(240, 255, 250, 232), Color.argb(90, 210, 236, 255), Color.TRANSPARENT),
                floatArrayOf(0.18f, 0.45f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawCircle(moonX, moonY, h * 0.11f, paint)
            paint.shader = null

            // 4. Crisp 420-star Christmas night field
            val rng = Random(20261225)
            for (i in 0 until 420) {
                val sx = rng.nextFloat() * w
                val sy = rng.nextFloat() * (h * 0.49f)
                val r = 0.65f + rng.nextFloat() * 1.5f
                val alpha = 120 + rng.nextInt(135)
                paint.color = when (i % 5) {
                    0 -> Color.argb(alpha, 255, 234, 178)
                    1 -> Color.argb(alpha, 185, 235, 255)
                    else -> Color.argb(alpha, 245, 250, 255)
                }
                canvas.drawCircle(sx, sy, r, paint)
            }

            // 5. Snowy mountain silhouettes & pine ridge around horizon
            val ridge = Path().apply {
                moveTo(0f, h * 0.62f)
                for (x in 0..w step 12) {
                    val u = x.toFloat() / w
                    val mountain = sin(u * 2.0 * PI * 4.0).toFloat() * 16f +
                        cos(u * 2.0 * PI * 9.0 + 0.8).toFloat() * 7f
                    lineTo(x.toFloat(), h * 0.52f - mountain)
                }
                lineTo(w.toFloat(), h * 0.62f)
                close()
            }
            paint.color = Color.rgb(9, 20, 32)
            canvas.drawPath(ridge, paint)

            // Distant warm golden Christmas village lights along the horizon
            for (i in 0 until 36) {
                val vx = rng.nextFloat() * w
                val vy = h * (0.515f + rng.nextFloat() * 0.025f)
                paint.color = Color.argb(190, 255, 208, 102)
                canvas.drawCircle(vx, vy, 1.3f + rng.nextFloat() * 1.3f, paint)
            }
            return bmp
        }

        private fun renderMarbleFloorBitmap(w: Int, h: Int): Bitmap {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            canvas.drawColor(Color.rgb(10, 20, 19))

            val tiles = 8
            val step = w.toFloat() / tiles
            for (gy in 0 until tiles) {
                for (gx in 0 until tiles) {
                    val dark = (gx + gy) % 2 == 0
                    paint.color = if (dark) Color.rgb(13, 27, 25) else Color.rgb(20, 42, 37)
                    canvas.drawRect(gx * step, gy * step, (gx + 1) * step, (gy + 1) * step, paint)
                }
            }
            // Fine brushed-gold grout inlay grid
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2.0f
            paint.color = Color.argb(128, 224, 184, 88)
            for (i in 0..tiles) {
                val pos = i * step
                canvas.drawLine(pos, 0f, pos, h.toFloat(), paint)
                canvas.drawLine(0f, pos, w.toFloat(), pos, paint)
            }
            // Soft radial baked studio lighting falloff (replaces expensive per-pixel PBR floor shader!)
            paint.style = Paint.Style.FILL
            paint.shader = RadialGradient(
                w * 0.5f, h * 0.5f, w * 0.62f,
                intArrayOf(Color.argb(38, 255, 232, 180), Color.TRANSPARENT, Color.argb(130, 3, 7, 10)),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
            return bmp
        }

        private fun renderRoyalCarpetBitmap(w: Int, h: Int): Bitmap {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.shader = LinearGradient(
                0f, 0f, w.toFloat(), 0f,
                intArrayOf(
                    Color.rgb(88, 13, 22),
                    Color.rgb(136, 20, 34),
                    Color.rgb(112, 16, 28),
                    Color.rgb(136, 20, 34),
                    Color.rgb(88, 13, 22),
                ),
                floatArrayOf(0f, 0.18f, 0.5f, 0.82f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
            paint.shader = null

            // Dual embroidered gold borders along both long carpet edges
            paint.color = Color.rgb(235, 190, 78)
            canvas.drawRect(8f, 0f, 20f, h.toFloat(), paint)
            canvas.drawRect(26f, 0f, 30f, h.toFloat(), paint)
            canvas.drawRect(w - 20f, 0f, w - 8f, h.toFloat(), paint)
            canvas.drawRect(w - 30f, 0f, w - 26f, h.toFloat(), paint)
            return bmp
        }

        private fun buildInwardSkyboxSphere(radius: Float, lonSeg: Int, latSeg: Int): MeshResource {
            val positions = ArrayList<Vector3>((lonSeg + 1) * (latSeg + 1))
            val normals = ArrayList<Vector3>((lonSeg + 1) * (latSeg + 1))
            val uvs = ArrayList<Vector2>((lonSeg + 1) * (latSeg + 1))
            val indices = ArrayList<Int>(lonSeg * latSeg * 6)
            for (lat in 0..latSeg) {
                val vFrac = lat.toFloat() / latSeg
                val phi = vFrac * PI
                val sinPhi = sin(phi).toFloat()
                val cosPhi = cos(phi).toFloat()
                for (lon in 0..lonSeg) {
                    val uFrac = lon.toFloat() / lonSeg
                    val theta = uFrac * 2.0 * PI
                    val nx = (-sin(theta) * sinPhi).toFloat()
                    val ny = cosPhi
                    val nz = (cos(theta) * sinPhi).toFloat()
                    positions.add(Vector3(nx * radius, ny * radius, nz * radius))
                    normals.add(Vector3(-nx, -ny, -nz))
                    uvs.add(Vector2(uFrac, 1f - vFrac))
                }
            }
            val stride = lonSeg + 1
            for (lat in 0 until latSeg) {
                for (lon in 0 until lonSeg) {
                    val a = lat * stride + lon
                    val b = a + 1
                    val c = (lat + 1) * stride + lon
                    val d = c + 1
                    indices.add(a); indices.add(d); indices.add(b)
                    indices.add(a); indices.add(c); indices.add(d)
                }
            }
            return createGlobalMesh(positions, normals, uvs, indices, "xmas_vault_skybox")
        }

        private fun buildUnitFloorPlaneMesh(): MeshResource {
            val positions = listOf(
                Vector3(-0.5f, 0f, -0.5f),
                Vector3(0.5f, 0f, -0.5f),
                Vector3(0.5f, 0f, 0.5f),
                Vector3(-0.5f, 0f, 0.5f),
            )
            val normals = List(4) { Vector3.UP }
            val uvs = listOf(Vector2(0f, 0f), Vector2(1f, 0f), Vector2(1f, 1f), Vector2(0f, 1f))
            val indices = listOf(0, 2, 1, 0, 3, 2)
            return createGlobalMesh(positions, normals, uvs, indices, "vault_unit_plane")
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
            return MeshResource.createWithMeshModel(
                MeshModel(positions = positions, normals = normals, triangleIndices = indices, uv0 = uvs),
                bounds,
                name,
            ).apply { toGlobal() }
        }
    }
}
