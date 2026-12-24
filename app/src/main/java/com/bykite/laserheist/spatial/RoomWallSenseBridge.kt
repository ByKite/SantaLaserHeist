package com.bykite.laserheist.spatial

import android.os.SystemClock
import android.util.Log
import com.bykite.laserheist.core.Vec3
import com.pico.spatial.core.ecs.CollisionComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.Scene
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.PhysicsMaterialResource
import com.pico.spatial.core.ecs.resource.PhysicallyBasedMaterial
import com.pico.spatial.core.ecs.resource.PolygonFillMode
import com.pico.spatial.core.ecs.resource.ShapeResource
import com.pico.spatial.core.ecs.simulation.CollisionCastHitMode
import com.pico.spatial.core.ecs.simulation.CollisionFilter
import com.pico.spatial.core.ecs.simulation.CollisionGroup
import com.pico.spatial.core.ecs.simulation.CollisionInfoDetailLevel
import com.pico.spatial.core.ecs.simulation.CollisionResponseMode
import com.pico.spatial.core.lifecycle.Cancellable
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Transform
import com.pico.spatial.sense.base.AnchorUpdate
import com.pico.spatial.sense.base.SemanticLabelType
import com.pico.spatial.sense.mesh.MeshAnchor
import com.pico.spatial.sense.mesh.MeshTrackingManager
import com.pico.spatial.sense.plane.PlaneAnchor
import com.pico.spatial.sense.plane.PlaneOrientation
import com.pico.spatial.sense.plane.PlaneTrackingManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import java.util.UUID

data class RoomFloorEstimate(
    val floorY: Float?,
    val realMeshCount: Int,
    val realPlaneCount: Int,
)

/**
 * Lightweight invisible real-room spatial mesh & floor sense bridge:
 *  - Builds invisible static room wall/furniture colliders (`GROUP_ROOM_MESH`) from PICO OS 6
 *    `MeshTrackingManager` with 5-second rebuild throttling so Photoid refinements never cause FPS drops.
 *  - Extracts accurate `floorY` from `PlaneTrackingManager` so Start Pad & Vault pedestal sit flush on the real floor.
 *  - Exposes `clampBeamToRealWalls()` using `Scene.rayCast` so laser emitters snap authentically onto real walls!
 */
class RoomWallSenseBridge(
    private val onEstimateChanged: (RoomFloorEstimate) -> Unit,
) {
    val root: Entity = Entity().apply { setName("LaserRoomSenseRoot") }

    private val invisibleMat: PhysicallyBasedMaterial = PhysicallyBasedMaterial.create(BlendingMode.TRANSPARENT).apply {
        toGlobal()
        setBaseColor(Color4(0.5f, 0.9f, 1.0f, 0.0f))
        setOpacity(0.0f)
        setPolygonFillMode(PolygonFillMode.LINE)
    }

    private val roomPhysicsMat = PhysicsMaterialResource(
        staticFriction = 0.5f,
        dynamicFriction = 0.4f,
        restitution = 0.2f,
    ).apply { toGlobal() }

    private data class MeshEntry(
        val colliderEntity: Entity,
        val meshResource: MeshResource,
    )

    private data class TrackedPlane(
        val y: Float,
        val isHorizontal: Boolean,
        val semantics: SemanticLabelType,
        val area: Float,
    )

    private var scope: CoroutineScope? = null
    private var meshSub: Cancellable? = null
    private var planeSub: Cancellable? = null

    private val meshEntries = HashMap<UUID, MeshEntry>()
    private val meshJobs = HashMap<UUID, Job>()
    private val pendingAnchors = HashMap<UUID, MeshAnchor>()
    private val meshLastBuiltMs = HashMap<UUID, Long>()
    private val trackedPlanes = HashMap<UUID, TrackedPlane>()

    @Volatile
    var latestEstimate: RoomFloorEstimate = RoomFloorEstimate(null, 0, 0)
        private set

    private var meshTrackingActive = false

    fun startTracking(enableMeshTracking: Boolean = false) {
        stopTracking()
        scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
        meshTrackingActive = false

        if (enableMeshTracking) {
            runCatching {
                MeshTrackingManager.start()
                meshTrackingActive = true
                meshSub = MeshTrackingManager.subscribeAnchorUpdate { update ->
                    val s = scope ?: return@subscribeAnchorUpdate
                    s.launch {
                        when (update.event) {
                            AnchorUpdate.Event.ADDED, AnchorUpdate.Event.LOADED, AnchorUpdate.Event.UPDATED ->
                                handleMeshAnchor(update.anchor)
                            AnchorUpdate.Event.REMOVED -> handleMeshRemoved(update.anchor.anchorUUID)
                            AnchorUpdate.Event.UNKNOWN -> Unit
                        }
                    }
                }
                scope?.launch {
                    val existing = runCatching { MeshTrackingManager.loadAllAnchors() }.getOrNull()
                    existing?.forEach { handleMeshAnchor(it) }
                }
            }.onFailure { e ->
                meshTrackingActive = false
                Log.w(TAG, "MeshTrackingManager unavailable (virtual corridor walls active): ${e.message}")
            }
        }

        runCatching {
            PlaneTrackingManager.start()
            planeSub = PlaneTrackingManager.subscribeAnchorUpdate { update ->
                val s = scope ?: return@subscribeAnchorUpdate
                s.launch {
                    when (update.event) {
                        AnchorUpdate.Event.ADDED, AnchorUpdate.Event.LOADED, AnchorUpdate.Event.UPDATED -> {
                            recordPlane(update.anchor)
                            publishEstimate()
                        }
                        AnchorUpdate.Event.REMOVED -> {
                            trackedPlanes.remove(update.anchor.anchorUUID)
                            publishEstimate()
                        }
                        AnchorUpdate.Event.UNKNOWN -> Unit
                    }
                }
            }
            scope?.launch {
                val existing = runCatching { PlaneTrackingManager.loadAllAnchors() }.getOrNull()
                if (!existing.isNullOrEmpty()) {
                    existing.forEach { recordPlane(it) }
                    publishEstimate()
                }
            }
        }.onFailure { e ->
            Log.w(TAG, "PlaneTrackingManager unavailable (HMD floor estimate active): ${e.message}")
        }
    }

    fun stopTracking() {
        runCatching { meshSub?.cancel() }
        meshSub = null
        runCatching { planeSub?.cancel() }
        planeSub = null
        scope?.cancel()
        scope = null

        meshJobs.values.forEach { it.cancel() }
        meshJobs.clear()
        pendingAnchors.clear()

        meshEntries.values.forEach { entry ->
            runCatching { entry.colliderEntity.destroy() }
            runCatching { if (entry.meshResource.valid) entry.meshResource.close() }
        }
        meshEntries.clear()
        meshLastBuiltMs.clear()
        trackedPlanes.clear()

        if (meshTrackingActive) {
            meshTrackingActive = false
            runCatching { MeshTrackingManager.stop() }
        }
        runCatching { PlaneTrackingManager.stop() }
    }

    fun close() {
        stopTracking()
        runCatching { if (invisibleMat.valid) invisibleMat.close() }
        runCatching { if (roomPhysicsMat.valid) roomPhysicsMat.close() }
    }

    /**
     * Snaps a raw corridor laser segment `[rawStart, rawEnd]` flush onto scanned vertical real room walls
     * by raycasting outward from the beam midpoint in both directions (clamping narrow walls inward AND
     * extending outward up to 3.15m to bolt turrets onto wider real living room walls).
     * Filters out horizontal surfaces (`|normal.y| > 0.65`, e.g. beds, tables, floor, ceiling) and enforces
     * a minimum walkable half-span (`>= 0.72m`) so furniture never collapses a beam.
     */
    fun clampBeamToRealWalls(
        scene: Scene,
        rawStart: Vec3,
        rawEnd: Vec3,
        clampStart: Boolean = true,
        clampEnd: Boolean = true,
    ): Pair<Vec3, Vec3> {
        if (meshEntries.isEmpty() || (!clampStart && !clampEnd)) return rawStart to rawEnd
        val mid = (rawStart + rawEnd) * 0.5f
        val halfVec = rawEnd - mid
        val halfLen = halfVec.length()
        if (halfLen < 0.25f) return rawStart to rawEnd
        val dir = halfVec * (1f / halfLen)
        val probeMaxDist = 3.15f

        fun probeVerticalWall(rayDir: Vec3, fallback: Vec3): Vec3 = runCatching {
            val worldMid = root.convertPositionTo(mid.toSpatial(), null)
            val worldTip = root.convertPositionTo((mid + rayDir).toSpatial(), null)
            val worldDir = (worldTip.toCore() - worldMid.toCore()).normalized()
            val hits = scene.rayCast(
                worldMid,
                worldDir.toSpatial(),
                probeMaxDist,
                CollisionCastHitMode.ALL,
                CollisionGroup(GROUP_ROOM_MESH),
                null,
            )?.results ?: return@runCatching fallback

            var bestDist = Float.POSITIVE_INFINITY
            for (hit in hits) {
                val localHit = root.convertPositionFrom(hit.position, null).toCore()
                val localNormalEnd = root.convertPositionFrom(
                    com.pico.spatial.core.math.Vector3(
                        hit.position.x + hit.normal.x,
                        hit.position.y + hit.normal.y,
                        hit.position.z + hit.normal.z,
                    ),
                    null,
                ).toCore()
                val n = (localNormalEnd - localHit).normalized()
                // Skip floors, ceilings, beds, and tabletops — only anchor turrets onto vertical walls/pillars.
                if (n.y.isFinite() && abs(n.y) > 0.65f) continue
                val dist = mid.distanceTo(localHit)
                if (dist in 0.72f..2.95f && dist < bestDist) {
                    bestDist = dist
                }
            }
            if (bestDist.isFinite()) mid + rayDir * (bestDist - 0.012f) else fallback
        }.getOrDefault(fallback)

        val clampedEnd = if (clampEnd) probeVerticalWall(dir, rawEnd) else rawEnd
        val clampedStart = if (clampStart) probeVerticalWall(-dir, rawStart) else rawStart
        return clampedStart to clampedEnd
    }

    /**
     * Probes straight ahead along the player's horizontal corridor direction at chest height (`+1.15m`)
     * to find the nearest scanned vertical wall, ensuring Santa's Vault never spawns behind a real room wall!
     */
    fun probeForwardWallClearance(
        scene: Scene,
        headPos: Vec3,
        headForward: Vec3,
        floorY: Float?,
        maxDist: Float = 4.2f,
    ): Float? {
        if (meshEntries.isEmpty()) return null
        val horizFwd = Vec3(headForward.x, 0f, headForward.z).normalized()
        val probeY = (floorY?.takeIf { it.isFinite() } ?: (headPos.y - 1.56f)) + 1.15f
        val origin = Vec3(headPos.x, probeY, headPos.z)
        return runCatching {
            val worldOrigin = root.convertPositionTo(origin.toSpatial(), null)
            val worldTip = root.convertPositionTo((origin + horizFwd).toSpatial(), null)
            val worldDir = (worldTip.toCore() - worldOrigin.toCore()).normalized()
            val hits = scene.rayCast(
                worldOrigin,
                worldDir.toSpatial(),
                maxDist,
                CollisionCastHitMode.ALL,
                CollisionGroup(GROUP_ROOM_MESH),
                null,
            )?.results ?: return@runCatching null

            var bestDist = Float.POSITIVE_INFINITY
            for (hit in hits) {
                val localHit = root.convertPositionFrom(hit.position, null).toCore()
                val localNormalEnd = root.convertPositionFrom(
                    com.pico.spatial.core.math.Vector3(
                        hit.position.x + hit.normal.x,
                        hit.position.y + hit.normal.y,
                        hit.position.z + hit.normal.z,
                    ),
                    null,
                ).toCore()
                val n = (localNormalEnd - localHit).normalized()
                if (n.y.isFinite() && abs(n.y) > 0.65f) continue
                val dist = origin.distanceTo(localHit)
                if (dist in 0.45f..maxDist && dist < bestDist) {
                    bestDist = dist
                }
            }
            if (bestDist.isFinite()) bestDist else null
        }.getOrNull()
    }

    private fun handleMeshAnchor(anchor: MeshAnchor) {
        val uuid = anchor.anchorUUID
        val nowMs = SystemClock.elapsedRealtime()
        val lastMs = meshLastBuiltMs[uuid]
        if (lastMs != null && meshEntries.containsKey(uuid) && (nowMs - lastMs) < MESH_REBUILD_THROTTLE_MS) {
            meshEntries[uuid]?.colliderEntity?.let { applyAnchorTransform(it, anchor.transform) }
            return
        }
        pendingAnchors[uuid] = anchor
        meshJobs.remove(uuid)?.cancel()
        val activeScope = scope ?: return
        val job = activeScope.launch {
            try {
                val latest = pendingAnchors.remove(uuid) ?: anchor
                val loadedMesh = withContext(Dispatchers.IO) {
                    MeshResource.loadFromMeshAnchor(uuid).apply { toGlobal() }
                }

                meshEntries.remove(uuid)?.let { old ->
                    runCatching { old.colliderEntity.destroy() }
                    runCatching { if (old.meshResource.valid) old.meshResource.close() }
                }

                val collider = ModelEntity(loadedMesh, invisibleMat).apply {
                    setName("LaserRoomMesh_${uuid.toString().substring(0, 8)}")
                    components[ModelComponent::class.java]?.isVisible = false
                    components.set(RoomSurfaceTagComponent(isRealMesh = true))
                    components.set(
                        CollisionComponent(
                            collisionShape = listOf(ShapeResource.createStaticMesh(loadedMesh)),
                            physicsMaterial = roomPhysicsMat,
                            collisionResponseMode = CollisionResponseMode.COLLIDER_FULL,
                            collisionFilter = CollisionFilter(
                                group = CollisionGroup(GROUP_ROOM_MESH),
                                mask = CollisionGroup(GROUP_LASER_PROBE),
                            ),
                            collisionInfoDetailLevel = CollisionInfoDetailLevel.DETAILED,
                        ),
                    )
                }
                applyAnchorTransform(collider, latest.transform)
                root.addChild(collider)
                meshEntries[uuid] = MeshEntry(collider, loadedMesh)
                meshLastBuiltMs[uuid] = SystemClock.elapsedRealtime()
                publishEstimate()
            } catch (e: Throwable) {
                Log.w(TAG, "Mesh anchor build failed ($uuid): ${e.message}")
            } finally {
                meshJobs.remove(uuid)
            }
        }
        meshJobs[uuid] = job
    }

    private fun handleMeshRemoved(uuid: UUID) {
        pendingAnchors.remove(uuid)
        meshLastBuiltMs.remove(uuid)
        meshJobs.remove(uuid)?.cancel()
        meshEntries.remove(uuid)?.let { old ->
            runCatching { old.colliderEntity.destroy() }
            runCatching { if (old.meshResource.valid) old.meshResource.close() }
        }
        publishEstimate()
    }

    private fun recordPlane(anchor: PlaneAnchor) {
        val pos = root.convertPositionFrom(anchor.transform.position, null).toCore()
        val size = anchor.boundingBoxSize
        trackedPlanes[anchor.anchorUUID] = TrackedPlane(
            y = pos.y,
            isHorizontal = anchor.planeOrientation == PlaneOrientation.HORIZONTAL_UPWARD,
            semantics = anchor.semantics,
            area = (size.x * size.y).coerceAtLeast(0.01f),
        )
    }

    private fun publishEstimate() {
        val horizontals = trackedPlanes.values.filter { it.isHorizontal }
        val floorCandidate = horizontals
            .filter { it.semantics == SemanticLabelType.FLOOR }
            .maxByOrNull { it.area }
            ?: horizontals
                .filter { it.area >= 0.40f }
                .minByOrNull { it.y }

        val next = RoomFloorEstimate(
            floorY = floorCandidate?.y,
            realMeshCount = meshEntries.size,
            realPlaneCount = trackedPlanes.size,
        )
        latestEstimate = next
        onEstimateChanged(next)
    }

    private fun applyAnchorTransform(entity: Entity, transform: Transform) {
        val pos = root.convertPositionFrom(transform.position, null)
        val rot = root.convertRotationFrom(transform.rotation.toQuat(), null)
        entity.components[TransformComponent::class.java]?.apply {
            position = pos
            quaternion = rot
        }
    }

    companion object {
        private const val TAG = "LaserRoomSense"
        private const val MESH_REBUILD_THROTTLE_MS = 5_000L
    }
}
