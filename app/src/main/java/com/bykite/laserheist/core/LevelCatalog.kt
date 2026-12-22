package com.bykite.laserheist.core

/**
 * 5 handcrafted, ergonomically verified Christmas Laser Heist missions.
 *
 * Ergonomic & Architectural Craft Invariants across ALL corridor presets (`2.15m / 2.85m / 3.60m`):
 *  - Every laser beam anchors cleanly from wall-to-wall (`u = -1f .. +1f`), floor-to-wall, or
 *    opposite room walls — ZERO mid-air floating turrets!
 *  - Start Pad breathing zone (`zFrac < 0.28`) stays clear of the player's face & Lobby/Victory UI.
 *  - Vault grab zone (`zFrac > 0.86`) keeps the floating velvet Gift Box & Rudolph Sentry Drone framed cleanly.
 *  - Every longitudinal slice preserves at least a `>= 0.62m` human clearance path (duck under `>= 1.04m`,
 *    step over `<= 0.38m`, or weave laterally through diagonal gaps), guaranteeing zero soft-locks.
 */
object LevelCatalog {
    const val MAX_POOL_LASERS = 16

    val missions: List<MissionSpec> = listOf(
        // Mission 1: Warm-up heist — 6 clean wall-to-wall crimson/emerald/gold beams, crisp 12s first-play hook!
        MissionSpec(
            id = 1,
            titleZh = "烟囱走廊",
            subtitleZh = "经典红绿交错 · 俯身钻过第一道防线",
            stars = 1,
            parTimeSec = 14.0f,
            lasers = listOf(
                // High horizontal limbo gate (comfortable start clearance at z=0.30, duck cleanly under 1.24m)
                LaserSpec(CorridorPoint(-1f, 1.24f, 0.30f), CorridorPoint(1f, 1.24f, 0.30f), LaserColor.CRIMSON),
                // Upper diagonal framing beam wall-to-wall (stay left or crouch)
                LaserSpec(CorridorPoint(-1f, 1.74f, 0.43f), CorridorPoint(1f, 0.86f, 0.47f), LaserColor.EMERALD),
                // Low step-over ankle laser wall-to-wall (easy step over 0.34m)
                LaserSpec(CorridorPoint(-1f, 0.34f, 0.56f), CorridorPoint(1f, 0.34f, 0.56f), LaserColor.CRIMSON),
                // Opposite diagonal slash wall-to-wall
                LaserSpec(CorridorPoint(-1f, 0.86f, 0.68f), CorridorPoint(1f, 1.74f, 0.71f), LaserColor.EMERALD),
                // Twin grand wall-to-wall golden vault framing diagonals (ZERO mid-air floating turrets!)
                LaserSpec(CorridorPoint(-1f, 1.18f, 0.79f), CorridorPoint(1f, 2.08f, 0.83f), LaserColor.GOLD),
                LaserSpec(CorridorPoint(-1f, 2.08f, 0.83f), CorridorPoint(1f, 1.18f, 0.79f), LaserColor.CRIMSON),
                // Red-Alert escape sweeper slams in once the Gift is stolen for instant Mission-1 spy thrill!
                LaserSpec(
                    CorridorPoint(-1f, 1.24f, 0.62f),
                    CorridorPoint(1f, 1.24f, 0.62f),
                    LaserColor.CRIMSON,
                    LaserBehavior.SweepVertical(amplitudeM = 0.34f, speedRadPerSec = 1.65f, phaseRad = 0.4f),
                    escapeOnly = true,
                ),
            ),
        ),

        // Mission 2: Moving searchlight sweepers — 8 beams including 2 smooth vertical scanners!
        MissionSpec(
            id = 2,
            titleZh = "驯鹿扫射",
            subtitleZh = "动态巡检激光 · 抓准时机俯身穿梭",
            stars = 2,
            parTimeSec = 16.5f,
            lasers = listOf(
                LaserSpec(CorridorPoint(-1f, 1.18f, 0.29f), CorridorPoint(1f, 1.18f, 0.29f), LaserColor.CRIMSON),
                LaserSpec(
                    CorridorPoint(-1f, 1.10f, 0.40f),
                    CorridorPoint(1f, 1.10f, 0.40f),
                    LaserColor.EMERALD,
                    LaserBehavior.SweepVertical(amplitudeM = 0.44f, speedRadPerSec = 1.35f, phaseRad = 0f),
                ),
                LaserSpec(CorridorPoint(-1f, 1.76f, 0.50f), CorridorPoint(1f, 0.72f, 0.52f), LaserColor.CRIMSON),
                LaserSpec(CorridorPoint(-1f, 0.36f, 0.58f), CorridorPoint(1f, 0.36f, 0.58f), LaserColor.GOLD),
                LaserSpec(
                    CorridorPoint(-1f, 1.18f, 0.68f),
                    CorridorPoint(1f, 1.18f, 0.68f),
                    LaserColor.EMERALD,
                    LaserBehavior.SweepVertical(amplitudeM = 0.42f, speedRadPerSec = 1.50f, phaseRad = 2.6f),
                ),
                LaserSpec(CorridorPoint(-1f, 0.76f, 0.77f), CorridorPoint(1f, 1.76f, 0.79f), LaserColor.CRIMSON),
                LaserSpec(CorridorPoint(-1f, 1.48f, 0.84f), CorridorPoint(1f, 1.48f, 0.84f), LaserColor.GOLD),
                // Extra Red-Alert escape sweeper!
                LaserSpec(
                    CorridorPoint(-1f, 1.26f, 0.46f),
                    CorridorPoint(1f, 1.26f, 0.46f),
                    LaserColor.CRIMSON,
                    LaserBehavior.SweepHorizontal(amplitudeZFrac = 0.08f, speedRadPerSec = 1.7f, phaseRad = 0.8f),
                    escapeOnly = true,
                ),
            ),
        ),

        // Mission 3: Mission Impossible rhythm pulse windows — 10 beams with fair visual telegraphs!
        MissionSpec(
            id = 3,
            titleZh = "糖果脉冲",
            subtitleZh = "节拍通断激光门 · 趁熄灭瞬间突围",
            stars = 3,
            parTimeSec = 18.0f,
            lasers = listOf(
                LaserSpec(
                    CorridorPoint(-1f, 1.36f, 0.30f),
                    CorridorPoint(1f, 1.36f, 0.30f),
                    LaserColor.CRIMSON,
                    LaserBehavior.Pulse(onSec = 1.65f, offSec = 1.35f, warnSec = 0.55f, phaseOffsetSec = 0f),
                ),
                LaserSpec(
                    CorridorPoint(-1f, 0.78f, 0.30f),
                    CorridorPoint(1f, 0.78f, 0.30f),
                    LaserColor.EMERALD,
                    LaserBehavior.Pulse(onSec = 1.65f, offSec = 1.35f, warnSec = 0.55f, phaseOffsetSec = 0f),
                ),
                LaserSpec(CorridorPoint(-1f, 1.84f, 0.43f), CorridorPoint(1f, 0.88f, 0.45f), LaserColor.GOLD),
                LaserSpec(CorridorPoint(-1f, 0.34f, 0.48f), CorridorPoint(1f, 0.34f, 0.48f), LaserColor.CRIMSON),
                LaserSpec(
                    CorridorPoint(-1f, 1.68f, 0.58f),
                    CorridorPoint(1f, 0.62f, 0.60f),
                    LaserColor.EMERALD,
                    LaserBehavior.Pulse(onSec = 1.55f, offSec = 1.35f, warnSec = 0.55f, phaseOffsetSec = 1.6f),
                ),
                LaserSpec(
                    CorridorPoint(-1f, 0.62f, 0.60f),
                    CorridorPoint(1f, 1.68f, 0.58f),
                    LaserColor.CRIMSON,
                    LaserBehavior.Pulse(onSec = 1.55f, offSec = 1.35f, warnSec = 0.55f, phaseOffsetSec = 1.6f),
                ),
                LaserSpec(CorridorPoint(-1f, 1.12f, 0.73f), CorridorPoint(1f, 1.12f, 0.73f), LaserColor.CRIMSON),
                LaserSpec(CorridorPoint(-1f, 1.84f, 0.82f), CorridorPoint(1f, 1.16f, 0.84f), LaserColor.EMERALD),
                LaserSpec(
                    CorridorPoint(-1f, 1.05f, 0.41f),
                    CorridorPoint(1f, 1.05f, 0.41f),
                    LaserColor.CRIMSON,
                    LaserBehavior.Pulse(onSec = 1.35f, offSec = 1.25f, warnSec = 0.50f, phaseOffsetSec = 0.9f),
                    escapeOnly = true,
                ),
                LaserSpec(
                    CorridorPoint(-1f, 1.44f, 0.69f),
                    CorridorPoint(1f, 1.44f, 0.69f),
                    LaserColor.GOLD,
                    LaserBehavior.SweepVertical(amplitudeM = 0.32f, speedRadPerSec = 1.6f, phaseRad = 0f),
                    escapeOnly = true,
                ),
            ),
        ),

        // Mission 4: Viral Limbo Showcase — 12 dramatic wall-to-wall crisscrossing diamond/triangle spy gaps!
        MissionSpec(
            id = 4,
            titleZh = "金库矩阵",
            subtitleZh = "极限下腰三角阵 · 最炸裂的潜行名场面",
            stars = 4,
            parTimeSec = 20.0f,
            lasers = listOf(
                // Grand wall-to-wall diamond portal #1
                LaserSpec(CorridorPoint(-1f, 1.06f, 0.29f), CorridorPoint(1f, 2.04f, 0.31f), LaserColor.CRIMSON),
                LaserSpec(CorridorPoint(-1f, 2.04f, 0.31f), CorridorPoint(1f, 1.06f, 0.29f), LaserColor.EMERALD),
                LaserSpec(CorridorPoint(-1f, 1.04f, 0.38f), CorridorPoint(1f, 1.04f, 0.38f), LaserColor.CRIMSON),
                // Crisscross slash corridor
                LaserSpec(CorridorPoint(-1f, 1.86f, 0.48f), CorridorPoint(1f, 0.58f, 0.50f), LaserColor.EMERALD),
                LaserSpec(CorridorPoint(-1f, 0.38f, 0.52f), CorridorPoint(1f, 0.38f, 0.52f), LaserColor.GOLD),
                // Sweeping red limbo scanner in the heart of the room
                LaserSpec(
                    CorridorPoint(-1f, 1.12f, 0.60f),
                    CorridorPoint(1f, 1.12f, 0.60f),
                    LaserColor.CRIMSON,
                    LaserBehavior.SweepVertical(amplitudeM = 0.38f, speedRadPerSec = 1.65f, phaseRad = 0.4f),
                ),
                // Diagonal triangle vault shield
                LaserSpec(CorridorPoint(-1f, 0.60f, 0.70f), CorridorPoint(1f, 1.86f, 0.72f), LaserColor.EMERALD),
                LaserSpec(CorridorPoint(-1f, 1.48f, 0.77f), CorridorPoint(1f, 0.94f, 0.79f), LaserColor.CRIMSON),
                LaserSpec(CorridorPoint(-1f, 0.94f, 0.83f), CorridorPoint(1f, 1.52f, 0.84f), LaserColor.GOLD),
                // High architectural canopy laser wall-to-wall
                LaserSpec(CorridorPoint(-1f, 1.96f, 0.34f), CorridorPoint(1f, 1.96f, 0.74f), LaserColor.EMERALD),
                // Escape red-alert cross lasers
                LaserSpec(
                    CorridorPoint(-1f, 1.28f, 0.44f),
                    CorridorPoint(1f, 1.28f, 0.44f),
                    LaserColor.CRIMSON,
                    LaserBehavior.Pulse(onSec = 1.3f, offSec = 1.2f, warnSec = 0.5f, phaseOffsetSec = 0.3f),
                    escapeOnly = true,
                ),
                LaserSpec(
                    CorridorPoint(-1f, 1.00f, 0.65f),
                    CorridorPoint(1f, 1.00f, 0.65f),
                    LaserColor.CRIMSON,
                    LaserBehavior.SweepHorizontal(amplitudeZFrac = 0.07f, speedRadPerSec = 1.8f, phaseRad = 1.2f),
                    escapeOnly = true,
                ),
            ),
        ),

        // Mission 5: Santa's Ultimate Security Grid — 14 high-craft wall-to-wall lasers combining every mechanic!
        MissionSpec(
            id = 5,
            titleZh = "圣诞终极安保",
            subtitleZh = "大师全混合激光网 · 零触碰封神挑战",
            stars = 5,
            parTimeSec = 23.0f,
            lasers = listOf(
                LaserSpec(CorridorPoint(-1f, 1.06f, 0.29f), CorridorPoint(1f, 1.06f, 0.29f), LaserColor.CRIMSON),
                LaserSpec(CorridorPoint(-1f, 1.90f, 0.34f), CorridorPoint(1f, 0.76f, 0.36f), LaserColor.EMERALD),
                LaserSpec(
                    CorridorPoint(-1f, 1.16f, 0.41f),
                    CorridorPoint(1f, 1.16f, 0.41f),
                    LaserColor.GOLD,
                    LaserBehavior.SweepVertical(amplitudeM = 0.44f, speedRadPerSec = 1.75f, phaseRad = 0f),
                ),
                LaserSpec(
                    CorridorPoint(-1f, 1.44f, 0.48f),
                    CorridorPoint(1f, 1.44f, 0.48f),
                    LaserColor.CRIMSON,
                    LaserBehavior.Pulse(onSec = 1.45f, offSec = 1.25f, warnSec = 0.50f, phaseOffsetSec = 0f),
                ),
                LaserSpec(
                    CorridorPoint(-1f, 0.74f, 0.48f),
                    CorridorPoint(1f, 0.74f, 0.48f),
                    LaserColor.EMERALD,
                    LaserBehavior.Pulse(onSec = 1.45f, offSec = 1.25f, warnSec = 0.50f, phaseOffsetSec = 0f),
                ),
                LaserSpec(CorridorPoint(-1f, 0.36f, 0.56f), CorridorPoint(1f, 0.36f, 0.56f), LaserColor.CRIMSON),
                LaserSpec(CorridorPoint(-1f, 0.66f, 0.62f), CorridorPoint(1f, 1.84f, 0.64f), LaserColor.EMERALD),
                LaserSpec(
                    CorridorPoint(-1f, 1.18f, 0.70f),
                    CorridorPoint(1f, 1.18f, 0.70f),
                    LaserColor.CRIMSON,
                    LaserBehavior.SweepVertical(amplitudeM = 0.42f, speedRadPerSec = 1.85f, phaseRad = 2.9f),
                ),
                LaserSpec(CorridorPoint(-1f, 1.76f, 0.77f), CorridorPoint(1f, 0.92f, 0.79f), LaserColor.GOLD),
                LaserSpec(CorridorPoint(-1f, 1.22f, 0.84f), CorridorPoint(1f, 1.22f, 0.84f), LaserColor.CRIMSON),
                // Ceiling crossbeams for dramatic architectural atmosphere
                LaserSpec(CorridorPoint(-1f, 2.00f, 0.30f), CorridorPoint(1f, 2.00f, 0.80f), LaserColor.EMERALD),
                LaserSpec(CorridorPoint(1f, 2.00f, 0.30f), CorridorPoint(-1f, 2.00f, 0.80f), LaserColor.CRIMSON),
                // Escape red-alert dual overdrive beams
                LaserSpec(
                    CorridorPoint(-1f, 1.02f, 0.53f),
                    CorridorPoint(1f, 1.02f, 0.53f),
                    LaserColor.CRIMSON,
                    LaserBehavior.SweepHorizontal(amplitudeZFrac = 0.08f, speedRadPerSec = 2.0f, phaseRad = 0.5f),
                    escapeOnly = true,
                ),
                LaserSpec(
                    CorridorPoint(-1f, 1.32f, 0.74f),
                    CorridorPoint(1f, 1.32f, 0.74f),
                    LaserColor.GOLD,
                    LaserBehavior.Pulse(onSec = 1.25f, offSec = 1.15f, warnSec = 0.45f, phaseOffsetSec = 1.1f),
                    escapeOnly = true,
                ),
            ),
        ),
    )

    fun getMission(id: Int): MissionSpec {
        return missions.firstOrNull { it.id == id } ?: missions.first()
    }
}
