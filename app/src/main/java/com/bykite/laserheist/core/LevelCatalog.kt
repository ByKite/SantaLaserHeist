package com.bykite.laserheist.core

/**
 * 5 handcrafted, ergonomically verified Christmas Laser Heist missions.
 *
 * Wide-Spacing Multi-Action Gate Architecture across ALL corridor presets (`2.15m / 2.85m / 3.60m`):
 *  - Every laser endpoint anchors cleanly on a real structural boundary (left/right wall `|u| >= 0.99`,
 *    floor `yM <= 0.05`, or ceiling `yM >= 2.24`) — ZERO mid-air floating turrets!
 *  - Missions 1–4 use 3 spacious architectural laser gates (`z = 0.28 / 0.57 / 0.86`, `Δz = 0.29` ->
 *    `0.83m` full walking stride between gates in Standard preset!); Mission 5 uses 4 gates (`Δz >= 0.19`).
 *  - Escape Red-Alert reinforcement beams mount inside existing gate planes instead of crowding the
 *    breathing aisles between gates.
 *  - Alternating left/right full-height partition gates force upright S-curve side-stepping mixed with
 *    gentle waist-bend limbo and generous rhythmic pulse windows — eliminating cramped crouch-cheese!
 */
object LevelCatalog {
    const val MAX_POOL_LASERS = 16
    const val FLOOR_ANCHOR_Y_M = 0.02f
    const val CEILING_ANCHOR_Y_M = 2.28f

    /** Left half + center blocked floor-to-ceiling; right lane (`u in [+0.18, +1.0]`) wide open to walk upright! */
    private fun leftBlockedGate(
        z: Float,
        pillarColor: LaserColor,
        crossTopColor: LaserColor,
        crossBottomColor: LaserColor,
    ): List<LaserSpec> = listOf(
        LaserSpec(CorridorPoint(-0.02f, FLOOR_ANCHOR_Y_M, z), CorridorPoint(-0.02f, CEILING_ANCHOR_Y_M, z), pillarColor),
        LaserSpec(CorridorPoint(-1f, 1.56f, z), CorridorPoint(-0.02f, FLOOR_ANCHOR_Y_M, z), crossTopColor),
        LaserSpec(CorridorPoint(-1f, 0.56f, z), CorridorPoint(-0.02f, CEILING_ANCHOR_Y_M, z), crossBottomColor),
    )

    /** Right half + center blocked floor-to-ceiling; left lane (`u in [-1.0, -0.18]`) wide open to walk upright! */
    private fun rightBlockedGate(
        z: Float,
        pillarColor: LaserColor,
        crossTopColor: LaserColor,
        crossBottomColor: LaserColor,
    ): List<LaserSpec> = listOf(
        LaserSpec(CorridorPoint(0.02f, FLOOR_ANCHOR_Y_M, z), CorridorPoint(0.02f, CEILING_ANCHOR_Y_M, z), pillarColor),
        LaserSpec(CorridorPoint(1f, 1.56f, z), CorridorPoint(0.02f, FLOOR_ANCHOR_Y_M, z), crossTopColor),
        LaserSpec(CorridorPoint(1f, 0.56f, z), CorridorPoint(0.02f, CEILING_ANCHOR_Y_M, z), crossBottomColor),
    )

    val missions: List<MissionSpec> = listOf(
        // Mission 1: Wide-stride S-curve warm-up — Right pass (upright) -> Gentle duck (1.34m) -> Left pass (upright)!
        MissionSpec(
            id = 1,
            titleZh = "烟囱走廊",
            subtitleZh = "大间距 S 型绕行 · 站立侧身 + 轻弯腰入门",
            stars = 1,
            parTimeSec = 16.0f,
            lasers = buildList {
                // Gate 1 (z = 0.28): Left blocked -> step right and walk through upright!
                addAll(leftBlockedGate(0.28f, LaserColor.CRIMSON, LaserColor.EMERALD, LaserColor.CRIMSON))
                // Gate 2 (z = 0.57, +0.83m stride): Comfortable high horizontal beam (gentle bow under 1.34m, no deep squat)
                add(LaserSpec(CorridorPoint(-1f, 1.34f, 0.57f), CorridorPoint(1f, 1.34f, 0.57f), LaserColor.GOLD))
                // Gate 3 (z = 0.86, +0.83m stride): Right blocked -> step left upright & grab the Gift Box!
                addAll(rightBlockedGate(0.86f, LaserColor.CRIMSON, LaserColor.GOLD, LaserColor.EMERALD))
                // Escape Red-Alert reinforcement mounted IN Gate 2 plane (zero aisle crowding, generous 2.1s OFF window!)
                add(
                    LaserSpec(
                        CorridorPoint(-1f, 0.90f, 0.57f),
                        CorridorPoint(1f, 0.90f, 0.57f),
                        LaserColor.CRIMSON,
                        LaserBehavior.Pulse(onSec = 1.15f, offSec = 2.10f, warnSec = 0.65f, phaseOffsetSec = 0.8f),
                        escapeOnly = true,
                    ),
                )
            },
        ),

        // Mission 2: Smooth vertical scanner + alternating upright side-step gates!
        MissionSpec(
            id = 2,
            titleZh = "驯鹿扫射",
            subtitleZh = "舒缓巡检扫描 · 抓高点钻过再左右绕门",
            stars = 2,
            parTimeSec = 18.0f,
            lasers = buildList {
                // Gate 1 (z = 0.28): Slow vertical searchlight scanner (1.06m..1.66m, calm ~6.6s period)
                add(
                    LaserSpec(
                        CorridorPoint(-1f, 1.36f, 0.28f),
                        CorridorPoint(1f, 1.36f, 0.28f),
                        LaserColor.EMERALD,
                        LaserBehavior.SweepVertical(amplitudeM = 0.30f, speedRadPerSec = 0.95f, phaseRad = 0f),
                    ),
                )
                // Gate 2 (z = 0.57): Left blocked -> stand tall & walk through right lane!
                addAll(leftBlockedGate(0.57f, LaserColor.CRIMSON, LaserColor.EMERALD, LaserColor.GOLD))
                // Gate 3 (z = 0.86): Right blocked -> stand tall & cut left to Vault!
                addAll(rightBlockedGate(0.86f, LaserColor.GOLD, LaserColor.CRIMSON, LaserColor.EMERALD))
                // Escape Red-Alert gentle scanner inside Gate 2 plane
                add(
                    LaserSpec(
                        CorridorPoint(-1f, 1.34f, 0.57f),
                        CorridorPoint(1f, 1.34f, 0.57f),
                        LaserColor.CRIMSON,
                        LaserBehavior.SweepVertical(amplitudeM = 0.28f, speedRadPerSec = 1.05f, phaseRad = 1.4f),
                        escapeOnly = true,
                    ),
                )
            },
        ),

        // Mission 3: Mission Impossible rhythm pulse gates + wide center partition!
        MissionSpec(
            id = 3,
            titleZh = "糖果脉冲",
            subtitleZh = "宽裕节拍脉冲门 · 趁熄灭直立大步突围",
            stars = 3,
            parTimeSec = 19.5f,
            lasers = buildList {
                // Gate 1 (z = 0.28): Synchronized dual pulse bars (2.05s wide-open OFF window -> walk straight through!)
                add(
                    LaserSpec(
                        CorridorPoint(-1f, 1.46f, 0.28f),
                        CorridorPoint(1f, 1.46f, 0.28f),
                        LaserColor.CRIMSON,
                        LaserBehavior.Pulse(onSec = 1.30f, offSec = 2.05f, warnSec = 0.65f, phaseOffsetSec = 0f),
                    ),
                )
                add(
                    LaserSpec(
                        CorridorPoint(-1f, 0.86f, 0.28f),
                        CorridorPoint(1f, 0.86f, 0.28f),
                        LaserColor.EMERALD,
                        LaserBehavior.Pulse(onSec = 1.30f, offSec = 2.05f, warnSec = 0.65f, phaseOffsetSec = 0f),
                    ),
                )
                // Gate 2 (z = 0.57): Right blocked -> step left upright!
                addAll(rightBlockedGate(0.57f, LaserColor.EMERALD, LaserColor.CRIMSON, LaserColor.GOLD))
                // Gate 3 (z = 0.86): Dramatic synchronized pulsing X-gate (staggered phase, 2.05s OFF window!)
                add(
                    LaserSpec(
                        CorridorPoint(-1f, 1.82f, 0.86f),
                        CorridorPoint(1f, 0.72f, 0.86f),
                        LaserColor.EMERALD,
                        LaserBehavior.Pulse(onSec = 1.30f, offSec = 2.05f, warnSec = 0.65f, phaseOffsetSec = 1.7f),
                    ),
                )
                add(
                    LaserSpec(
                        CorridorPoint(-1f, 0.72f, 0.86f),
                        CorridorPoint(1f, 1.82f, 0.86f),
                        LaserColor.CRIMSON,
                        LaserBehavior.Pulse(onSec = 1.30f, offSec = 2.05f, warnSec = 0.65f, phaseOffsetSec = 1.7f),
                    ),
                )
                // Escape Red-Alert rhythmic pulse bar inside Gate 2 plane
                add(
                    LaserSpec(
                        CorridorPoint(-1f, 1.24f, 0.57f),
                        CorridorPoint(1f, 1.24f, 0.57f),
                        LaserColor.GOLD,
                        LaserBehavior.Pulse(onSec = 1.15f, offSec = 2.00f, warnSec = 0.65f, phaseOffsetSec = 0.7f),
                        escapeOnly = true,
                    ),
                )
            },
        ),

        // Mission 4: Viral Showcase — Architectural diamond portal + alternating side-step gates!
        MissionSpec(
            id = 4,
            titleZh = "金库矩阵",
            subtitleZh = "侧身门 + 钻石拱门 · 电影感特工名场面",
            stars = 4,
            parTimeSec = 21.0f,
            lasers = buildList {
                // Gate 1 (z = 0.28): Left blocked + upper golden lintel (step right & slight nod under 1.46m!)
                addAll(leftBlockedGate(0.28f, LaserColor.CRIMSON, LaserColor.EMERALD, LaserColor.CRIMSON))
                add(LaserSpec(CorridorPoint(-1f, 1.46f, 0.28f), CorridorPoint(1f, 1.46f, 0.28f), LaserColor.GOLD))
                // Gate 2 (z = 0.57): Grand wall-to-wall diamond arch + calm vertical sweep
                add(LaserSpec(CorridorPoint(-1f, 1.12f, 0.57f), CorridorPoint(1f, 2.08f, 0.57f), LaserColor.CRIMSON))
                add(LaserSpec(CorridorPoint(-1f, 2.08f, 0.57f), CorridorPoint(1f, 1.12f, 0.57f), LaserColor.EMERALD))
                add(
                    LaserSpec(
                        CorridorPoint(-1f, 1.28f, 0.57f),
                        CorridorPoint(1f, 1.28f, 0.57f),
                        LaserColor.CRIMSON,
                        LaserBehavior.SweepVertical(amplitudeM = 0.30f, speedRadPerSec = 1.05f, phaseRad = 0.5f),
                    ),
                )
                // Gate 3 (z = 0.86): Right blocked -> stand tall & cut left!
                addAll(rightBlockedGate(0.86f, LaserColor.EMERALD, LaserColor.GOLD, LaserColor.CRIMSON))
                // Escape Red-Alert pulse inside Gate 3 plane
                add(
                    LaserSpec(
                        CorridorPoint(-1f, 1.20f, 0.86f),
                        CorridorPoint(1f, 1.20f, 0.86f),
                        LaserColor.CRIMSON,
                        LaserBehavior.Pulse(onSec = 1.20f, offSec = 1.95f, warnSec = 0.65f, phaseOffsetSec = 0.4f),
                        escapeOnly = true,
                    ),
                )
            },
        ),

        // Mission 5: Santa's Ultimate Security Grid — 4 spacious mixed-mechanic gates + dramatic ceiling canopy!
        MissionSpec(
            id = 5,
            titleZh = "圣诞终极安保",
            subtitleZh = "四道全混合特工门 · 侧身/脉冲/巡检大满贯",
            stars = 5,
            parTimeSec = 24.0f,
            lasers = buildList {
                // Gate 1 (z = 0.28): Left blocked -> stand tall & pass right!
                addAll(leftBlockedGate(0.28f, LaserColor.CRIMSON, LaserColor.EMERALD, LaserColor.GOLD))
                // Gate 2 (z = 0.47): Synchronized dual pulse bars (1.95s OFF window!)
                add(
                    LaserSpec(
                        CorridorPoint(-1f, 1.44f, 0.47f),
                        CorridorPoint(1f, 1.44f, 0.47f),
                        LaserColor.CRIMSON,
                        LaserBehavior.Pulse(onSec = 1.30f, offSec = 1.95f, warnSec = 0.65f, phaseOffsetSec = 0f),
                    ),
                )
                add(
                    LaserSpec(
                        CorridorPoint(-1f, 0.86f, 0.47f),
                        CorridorPoint(1f, 0.86f, 0.47f),
                        LaserColor.EMERALD,
                        LaserBehavior.Pulse(onSec = 1.30f, offSec = 1.95f, warnSec = 0.65f, phaseOffsetSec = 0f),
                    ),
                )
                // Gate 3 (z = 0.66): Calm vertical searchlight sweep (1.00m..1.64m)
                add(
                    LaserSpec(
                        CorridorPoint(-1f, 1.32f, 0.66f),
                        CorridorPoint(1f, 1.32f, 0.66f),
                        LaserColor.GOLD,
                        LaserBehavior.SweepVertical(amplitudeM = 0.32f, speedRadPerSec = 1.15f, phaseRad = 0f),
                    ),
                )
                // Gate 4 (z = 0.86): Right blocked -> stand tall & pass left!
                addAll(rightBlockedGate(0.86f, LaserColor.CRIMSON, LaserColor.GOLD, LaserColor.EMERALD))
                // High ceiling architectural crossbeams (anchored at ceiling height — pure dramatic atmosphere!)
                add(LaserSpec(CorridorPoint(-1f, CEILING_ANCHOR_Y_M, 0.28f), CorridorPoint(1f, CEILING_ANCHOR_Y_M, 0.86f), LaserColor.EMERALD))
                add(LaserSpec(CorridorPoint(1f, CEILING_ANCHOR_Y_M, 0.28f), CorridorPoint(-1f, CEILING_ANCHOR_Y_M, 0.86f), LaserColor.CRIMSON))
                // Escape Red-Alert rhythmic pulses inside Gate 1 & Gate 4 planes (zero mid-aisle crowding!)
                add(
                    LaserSpec(
                        CorridorPoint(-1f, 1.26f, 0.28f),
                        CorridorPoint(1f, 1.26f, 0.28f),
                        LaserColor.CRIMSON,
                        LaserBehavior.Pulse(onSec = 1.15f, offSec = 1.90f, warnSec = 0.65f, phaseOffsetSec = 0.3f),
                        escapeOnly = true,
                    ),
                )
                add(
                    LaserSpec(
                        CorridorPoint(-1f, 1.22f, 0.86f),
                        CorridorPoint(1f, 1.22f, 0.86f),
                        LaserColor.GOLD,
                        LaserBehavior.Pulse(onSec = 1.15f, offSec = 1.90f, warnSec = 0.65f, phaseOffsetSec = 1.2f),
                        escapeOnly = true,
                    ),
                )
            },
        ),
    )

    fun getMission(id: Int): MissionSpec {
        return missions.firstOrNull { it.id == id } ?: missions.first()
    }
}
