package tv.roxy.tv.music

import java.time.LocalDateTime

/**
 * The themes: particles behind the music's pages or over the whole app, after Namida's
 * (namida-themes.md §5, rebuilt from its numbers; every speed and rate is in the field's
 * own time, which runs at 0.4 of real time). A theme is its emitters, back to front, and a
 * scenery under them; each has a lighter variant for over the app.
 */
object Themes {
    const val AUTO = "auto"
    const val NONE = "none"

    /** The themes, in the order the menu lists them, with their names. */
    val ALL = listOf(
        "particles" to "Particles", "fireflies" to "Fireflies", "starfield" to "Starfield", "galaxy" to "Galaxy", "aurora" to "Aurora",
        "deepOcean" to "Deep ocean", "rain" to "Rain", "sakura" to "Sakura", "fireworks" to "Fireworks",
        "christmas" to "Christmas", "halloween" to "Halloween", "ramadan" to "Ramadan",
    )

    fun nameOf(theme: String): String = when (theme) {
        AUTO -> "By the calendar"
        NONE -> "None"
        else -> ALL.firstOrNull { it.first == theme }?.second ?: "None"
    }

    /** What lies under a theme's particles. */
    enum class Scenery { NONE, AURORA, DEEP_WATER }

    class Preset(val emitters: List<Emitter>, val scenery: Scenery = Scenery.NONE)

    private val STARS = listOf(0xFFFFFF, 0xDCE8FF, 0xFFF1D6)
    private fun farStars(count: Int = 70, size: ClosedFloatingPointRange<Float> = 1.6f..3.6f, alpha: ClosedFloatingPointRange<Float> = 0.35f..0.95f) =
        Emitter(Motion.WANDER, listOf(Sprite.DOT), count, size, 1f..4f, alpha, 0.1f..0.45f, colours = STARS, flicker = true)
    private val shootingStar = Emitter(Motion.DRIFT, listOf(Sprite.STREAK), 2, 70f..110f, 420f..640f, 0.6f..0.95f, aligned = true, slope = 0.45f, pause = 9f, colours = STARS, region = Region(0f, 0f, 1f, 0.45f))

    private val NEBULA = listOf(0x7B4DFF, 0x3D6BFF, 0xFF4DA6, 0x29C4D6)
    private val GALAXY_STARS = listOf(0xFFFFFF, 0xBFD4FF, 0xFFD9F0, 0xC9B8FF)
    private val DISC = Region(0.02f, 0.36f, 0.98f, 0.36f)

    private val SEA = listOf(0xD6F3FF, 0xA8E4FF)
    private val SNOW = listOf(0xFFFFFF)
    private val GARLAND = listOf(0xFF4D4D, 0x4DDB6E, 0xFFD24D, 0x4DA6FF)
    private val BATS = listOf(0xC3B1E1, 0xA996D0)
    private val LEAVES = listOf(0xE8731A, 0xC0521B, 0xE0A030, 0x9A5522)
    private val SKULLS = listOf(0xF2EEE3, 0xE3DCCB)
    private val GOLD = listOf(0xFFE9A8, 0xFFFFFF, 0xFFD27A)

    /** A theme's particles behind the pages ([over] false) or over the app (true); null for none. */
    fun preset(theme: String, over: Boolean): Preset? = when (theme) {
        "particles" -> Preset(listOf(if (!over) Emitter(Motion.WANDER, listOf(Sprite.DOT), 30, 4f..9f, 6f..26f, 0.12f..0.42f, audio = 0.35f) else Emitter(Motion.WANDER, listOf(Sprite.DOT), 20, 4f..8f, 6f..26f, 0.10f..0.30f, audio = 0.35f)))
        "fireflies" -> {
            val c = listOf(0xE8FF8A, 0xC6F56B, 0xFFF3A0)
            Preset(listOf(if (!over) Emitter(Motion.WANDER, listOf(Sprite.GLOW), 26, 9f..18f, 5f..16f, 0.45f..0.95f, 0.18f..0.5f, audio = 0.12f, colours = c, flicker = true) else Emitter(Motion.WANDER, listOf(Sprite.GLOW), 16, 9f..16f, 5f..16f, 0.35f..0.8f, 0.18f..0.5f, audio = 0.12f, colours = c, flicker = true)))
        }
        "starfield" -> Preset(
            if (!over) {
                listOf(farStars(), Emitter(Motion.TWINKLE, listOf(Sprite.SPARKLE), 9, 8f..16f, alpha = 0.4f..0.95f, rate = 0.12f..0.4f, audio = 0.6f, colours = STARS), shootingStar)
            } else {
                listOf(farStars(40, 1.6f..3.4f, 0.3f..0.8f), shootingStar)
            },
        )
        "galaxy" -> Preset(
            if (!over) {
                listOf(
                    Emitter(Motion.WANDER, listOf(Sprite.GLOW), 5, 240f..460f, 2f..6f, 0.08f..0.18f, 0.03f..0.07f, audio = 0.04f, colours = NEBULA, flicker = true),
                    farStars(),
                    Emitter(Motion.ORBIT, listOf(Sprite.GLOW), 70, 30f..76f, alpha = 0.10f..0.24f, rate = 0.008f..0.008f, colours = NEBULA, audio = 1f, region = DISC),
                    Emitter(Motion.TWINKLE, listOf(Sprite.GLOW), 1, 210f..210f, alpha = 0.9f..0.9f, rate = 0.05f..0.05f, audio = 0.3f, colours = listOf(0xFFE9C0), region = Region(0.5f, 0.36f, 0.5f, 0.36f)),
                    Emitter(Motion.ORBIT, listOf(Sprite.DOT), 280, 1.4f..3.8f, alpha = 0.45f..1f, rate = 0.008f..0.008f, colours = GALAXY_STARS, audio = 1f, flicker = true, region = DISC),
                    shootingStar,
                )
            } else {
                listOf(
                    Emitter(Motion.ORBIT, listOf(Sprite.GLOW), 36, 30f..70f, alpha = 0.06f..0.14f, rate = 0.008f..0.008f, colours = NEBULA, audio = 1f, region = DISC),
                    Emitter(Motion.TWINKLE, listOf(Sprite.GLOW), 1, 180f..180f, alpha = 0.55f..0.55f, rate = 0.05f..0.05f, audio = 0.3f, colours = listOf(0xFFE9C0), region = Region(0.5f, 0.36f, 0.5f, 0.36f)),
                    Emitter(Motion.ORBIT, listOf(Sprite.DOT), 150, 1.4f..3.4f, alpha = 0.35f..0.85f, rate = 0.008f..0.008f, colours = GALAXY_STARS, audio = 1f, flicker = true, region = DISC),
                    shootingStar,
                )
            },
        )
        "aurora" -> Preset(listOf(Emitter(Motion.TWINKLE, listOf(Sprite.DOT), 26, 1.8f..3.6f, alpha = 0.3f..0.85f, rate = 0.12f..0.4f, colours = STARS, region = Region(0f, 0f, 1f, 0.55f))), Scenery.AURORA)
        "deepOcean" -> {
            val snow = Emitter(Motion.FALL, listOf(Sprite.DOT), if (!over) 40 else 24, 1.4f..3f, 5f..14f, if (!over) 0.15f..0.45f else 0.15f..0.4f, 0.05f..0.15f, sway = 6f, colours = SEA)
            val jelly = Emitter(Motion.RISE, listOf(Sprite.JELLYFISH), if (!over) 5 else 3, if (!over) 40f..84f else 40f..72f, 6f..14f, if (!over) 0.5f..0.85f else 0.35f..0.6f, 0.12f..0.22f, sway = 14f, pulse = 0.07f, audio = 0.4f, shades = 0.35f)
            if (over) {
                Preset(listOf(snow, jelly))
            } else {
                Preset(
                    listOf(
                        snow,
                        Emitter(Motion.WANDER, listOf(Sprite.GLOW), 22, 4f..9f, 3f..9f, 0.3f..0.8f, 0.1f..0.3f, shades = 0.35f, flicker = true),
                        Emitter(Motion.DRIFT, listOf(Sprite.FISH_RIGHT, Sprite.FISH_LEFT), 4, 14f..30f, 18f..42f, 0.45f..0.75f, sway = 10f, audio = 0.3f, pause = 5f, shades = 0.35f, facing = true, region = Region(0f, 0.2f, 1f, 0.9f)),
                        jelly,
                        Emitter(Motion.RISE, listOf(Sprite.BUBBLE), 6, 6f..20f, 22f..56f, 0.3f..0.75f, 0.15f..0.4f, sway = 12f, audio = 0.5f, colours = SEA),
                    ),
                    Scenery.DEEP_WATER,
                )
            }
        }
        "rain" -> {
            val c = listOf(0xCFE3FF, 0xA9C8F0)
            Preset(listOf(if (!over) Emitter(Motion.FALL, listOf(Sprite.STREAK), 70, 16f..34f, 520f..860f, 0.18f..0.5f, audio = 0.5f, wind = 90f, colours = c, aligned = true) else Emitter(Motion.FALL, listOf(Sprite.STREAK), 44, 16f..30f, 520f..860f, 0.14f..0.38f, audio = 0.5f, wind = 90f, colours = c, aligned = true)))
        }
        "sakura" -> {
            val c = listOf(0xFFC2D9, 0xFFA8C8, 0xFFD9E6)
            Preset(listOf(if (!over) Emitter(Motion.FALL, listOf(Sprite.PETAL), 26, 9f..17f, 24f..52f, 0.5f..0.95f, 0.1f..0.3f, sway = 30f, spin = 1.8f, audio = 0.4f, wind = 14f, colours = c) else Emitter(Motion.FALL, listOf(Sprite.PETAL), 16, 9f..16f, 24f..52f, 0.4f..0.8f, 0.1f..0.3f, sway = 30f, spin = 1.8f, audio = 0.4f, wind = 14f, colours = c)))
        }
        "fireworks" -> {
            val c = listOf(0xFF5A5A, 0xFFD24D, 0x5AD1FF, 0x8CFF7A, 0xFF7AE0, 0xFFFFFF)
            val sky = Region(0.12f, 0.08f, 0.88f, 0.55f)
            Preset(listOf(if (!over) Emitter(Motion.BURST, listOf(Sprite.GLOW), 150, 8f..14f, 70f..150f, 0.7f..1f, audio = 1f, pause = 3.5f, colours = c, burstSize = 30, region = sky) else Emitter(Motion.BURST, listOf(Sprite.GLOW), 90, 8f..13f, 70f..140f, 0.55f..0.85f, audio = 1f, pause = 5f, colours = c, burstSize = 30, region = sky)))
        }
        "christmas" -> {
            val farSnow = Emitter(Motion.FALL, listOf(Sprite.GLOW), if (!over) 36 else 28, 4f..8f, 16f..34f, if (!over) 0.35f..0.8f else 0.3f..0.7f, 0.10f..0.30f, sway = 9f, audio = 0.5f, colours = SNOW)
            val nearSnow = Emitter(Motion.FALL, listOf(Sprite.FLAKE), if (!over) 12 else 8, if (!over) 11f..19f else 11f..17f, 28f..52f, if (!over) 0.45f..0.9f else 0.4f..0.8f, 0.08f..0.22f, sway = 18f, spin = 0.7f, audio = 0.5f, colours = SNOW)
            val snowmen = Emitter(Motion.TWINKLE, listOf(Sprite.SNOWMAN), if (!over) 2 else 1, if (!over) 44f..60f else 44f..56f, alpha = if (!over) 0.45f..0.8f else 0.4f..0.65f, rate = 0.04f..0.07f, audio = 0.4f, relocate = true, region = Region(0.08f, 0.5f, 0.92f, 0.9f))
            Preset(if (!over) listOf(snowmen, farSnow, nearSnow, Emitter(Motion.STRING, listOf(Sprite.BULB), 14, 15f..15f, alpha = 0.55f..1f, rate = 0.25f..0.6f, audio = 1f, colours = GARLAND)) else listOf(snowmen, farSnow, nearSnow))
        }
        "halloween" -> Preset(
            if (!over) {
                listOf(
                    Emitter(Motion.TWINKLE, listOf(Sprite.PUMPKIN), 3, 38f..56f, alpha = 0.5f..0.85f, rate = 0.05f..0.09f, audio = 0.5f, relocate = true, region = Region(0.06f, 0.45f, 0.94f, 0.92f)),
                    Emitter(Motion.TWINKLE, listOf(Sprite.SKULL), 2, 30f..44f, alpha = 0.08f..0.16f, rate = 0.06f..0.1f, audio = 0.3f, colours = SKULLS, region = Region(0.06f, 0.1f, 0.94f, 0.6f)),
                    Emitter(Motion.TWINKLE, listOf(Sprite.GHOST), 3, 36f..56f, 6f..12f, 0.3f..0.5f, 0.07f..0.11f, sway = 14f, colours = SNOW, relocate = true, region = Region(0.06f, 0.12f, 0.94f, 0.88f)),
                    Emitter(Motion.FALL, listOf(Sprite.LEAF), 9, 11f..17f, 26f..48f, 0.5f..0.85f, 0.12f..0.3f, sway = 26f, spin = 1.6f, audio = 0.4f, colours = LEAVES),
                    Emitter(Motion.DRIFT, listOf(Sprite.BAT), 5, 26f..44f, 40f..80f, 0.3f..0.6f, 3f..4.6f, sway = 14f, audio = 0.4f, colours = BATS, flapping = true, region = Region(0f, 0.04f, 1f, 0.7f)),
                )
            } else {
                listOf(
                    Emitter(Motion.TWINKLE, listOf(Sprite.PUMPKIN), 1, 34f..48f, alpha = 0.35f..0.6f, rate = 0.05f..0.09f, audio = 0.5f, relocate = true, region = Region(0.06f, 0.45f, 0.94f, 0.92f)),
                    Emitter(Motion.TWINKLE, listOf(Sprite.SKULL), 1, 30f..40f, alpha = 0.06f..0.12f, rate = 0.06f..0.1f, audio = 0.3f, colours = SKULLS, region = Region(0.06f, 0.1f, 0.94f, 0.6f)),
                    Emitter(Motion.TWINKLE, listOf(Sprite.GHOST), 2, 34f..48f, 6f..12f, 0.22f..0.38f, 0.07f..0.11f, sway = 14f, colours = SNOW, relocate = true, region = Region(0.06f, 0.12f, 0.94f, 0.88f)),
                    Emitter(Motion.FALL, listOf(Sprite.LEAF), 7, 11f..16f, 26f..48f, 0.4f..0.75f, 0.12f..0.3f, sway = 26f, spin = 1.6f, audio = 0.4f, colours = LEAVES),
                    Emitter(Motion.DRIFT, listOf(Sprite.BAT), 3, 24f..38f, 40f..80f, 0.25f..0.5f, 3f..4.6f, sway = 14f, audio = 0.4f, colours = BATS, flapping = true, region = Region(0f, 0.04f, 1f, 0.7f)),
                )
            },
        )
        "ramadan" -> {
            val big = Emitter(Motion.TWINKLE, listOf(Sprite.CRESCENT), 1, 88f..88f, alpha = 1f..1f, rate = 0.04f..0.04f, region = Region(0.82f, 0.155f, 0.82f, 0.155f))
            val small = Emitter(Motion.TWINKLE, listOf(Sprite.CRESCENT), 5, 16f..30f, alpha = 0.4f..0.8f, rate = 0.08f..0.2f, audio = 0.4f, region = Region(0.05f, 0.22f, 0.95f, 0.62f))
            Preset(
                if (!over) {
                    listOf(
                        Emitter(Motion.TWINKLE, listOf(Sprite.SPARKLE), 22, 7f..15f, alpha = 0.3f..0.9f, rate = 0.15f..0.5f, audio = 0.6f, colours = GOLD, region = Region(0.02f, 0.02f, 0.98f, 0.6f)),
                        big, small,
                        Emitter(Motion.HANG, listOf(Sprite.LANTERN, Sprite.FANOUS), 4, 96f..136f, alpha = 0.6f..0.9f, rate = 0.12f..0.2f, sway = 0.10f, audio = 0.5f, region = Region(0.05f, 0f, 0.72f, 0.2f)),
                    )
                } else {
                    listOf(
                        big, small,
                        Emitter(Motion.TWINKLE, listOf(Sprite.SPARKLE), 14, 7f..13f, alpha = 0.25f..0.7f, rate = 0.15f..0.5f, audio = 0.6f, colours = GOLD, region = Region(0.02f, 0.02f, 0.98f, 0.5f)),
                        Emitter(Motion.HANG, listOf(Sprite.LANTERN, Sprite.FANOUS), 2, 76f..96f, alpha = 0.45f..0.7f, rate = 0.12f..0.2f, sway = 0.10f, audio = 0.5f, region = Region(0.06f, 0f, 0.70f, 0.16f)),
                    )
                },
            )
        }
        else -> null
    }

    /** How strongly each layer is drawn: behind the pages, and over the app. */
    const val BEHIND_OPACITY = 0.5f
    const val OVER_OPACITY = 0.3f

    // ---- the calendar (namida-themes.md §7)

    /**
     * Which theme the calendar gives [at] (local time), the first rule that holds:
     * fireworks for New Year (Dec 31, Jan 1) and Eid (Shawwal 1-3, Dhu al-Hijjah 10-13);
     * Christmas on Christmas Eve from 18:00 to 06:00; Ramadan (a day of slack either side:
     * the month starts on a sighting); Halloween Oct 25 - Nov 1; Christmas Dec 15 - Jan 5;
     * sakura Mar 25 - Apr 10; galaxy on Jul 7 (Tanabata); else none.
     */
    fun season(at: LocalDateTime): String {
        val d = at.toLocalDate()
        val (m, day) = d.monthValue to d.dayOfMonth
        val hijri = Hijri.of(d)
        val eid = (hijri.month == 10 && hijri.day in 1..3) || (hijri.month == 12 && hijri.day in 10..13)
        if ((m == 12 && day == 31) || (m == 1 && day == 1) || eid) return "fireworks"
        if ((m == 12 && day == 24 && at.hour >= 18) || (m == 12 && day == 25 && at.hour < 6)) return "christmas"
        if (listOf(d, d.plusDays(1), d.minusDays(1)).any { Hijri.of(it).month == 9 }) return "ramadan"
        if ((m == 10 && day >= 25) || (m == 11 && day == 1)) return "halloween"
        if ((m == 12 && day >= 15) || (m == 1 && day <= 5)) return "christmas"
        if ((m == 3 && day >= 25) || (m == 4 && day <= 10)) return "sakura"
        if (m == 7 && day == 7) return "galaxy"
        return NONE
    }

    /** What a layer set to [chosen] shows [at]: the calendar's theme for "auto", else the one chosen. */
    fun shown(chosen: String, at: LocalDateTime): String = if (chosen == AUTO) season(at) else chosen

    /**
     * The name of an occasion, so it is announced once: New Year by the year it begins, Eid
     * by its Hijri year and month, Ramadan by the Hijri year of tomorrow, Christmas by the
     * year of its December, the others by the theme and the year.
     */
    fun occasion(at: LocalDateTime): String? {
        val theme = season(at)
        if (theme == NONE) return null
        val d = at.toLocalDate()
        val hijri = Hijri.of(d)
        return when (theme) {
            "fireworks" -> if (d.monthValue == 12 || d.monthValue == 1) "newyear_${if (d.monthValue == 12) d.year + 1 else d.year}" else "eid_${hijri.year}_${hijri.month}"
            "ramadan" -> "ramadan_${Hijri.of(d.plusDays(1)).year}"
            "christmas" -> "christmas_${if (d.monthValue == 1) d.year - 1 else d.year}"
            else -> "${theme}_${d.year}"
        }
    }

    /**
     * The occasion to announce [at], or null: only when a layer follows the calendar
     * ([behind] or [over] is AUTO), the calendar gives a theme, and that occasion was not
     * announced before ([announced]).
     */
    fun toAnnounce(behind: String, over: String, at: LocalDateTime, announced: Set<String>): String? {
        if (behind != AUTO && over != AUTO) return null
        return occasion(at)?.takeIf { it !in announced }
    }

    /** When the calendar's answer may next change after [at]: the next midnight, or 18:00 on Christmas Eve, or 06:00 on Christmas Day. */
    fun nextLook(at: LocalDateTime): LocalDateTime {
        val d = at.toLocalDate()
        if (d.monthValue == 12 && d.dayOfMonth == 24 && at.hour < 18) return d.atTime(18, 0)
        if (d.monthValue == 12 && d.dayOfMonth == 25 && at.hour < 6) return d.atTime(6, 0)
        return d.plusDays(1).atStartOfDay()
    }
}

/**
 * A date of the arithmetic (tabular) Islamic calendar, as the reference counts it: from the
 * Julian day, by the 30-year cycle of 10,631 days from the epoch day 1,948,440. Within a day
 * of the calendar most countries follow (the Ramadan window takes the difference up).
 */
data class Hijri(val year: Int, val month: Int, val day: Int) {
    companion object {
        fun of(date: java.time.LocalDate): Hijri {
            val jd = julianDay(date.year, date.monthValue, date.dayOfMonth)
            var l = jd - 1948440 + 10632
            val n = (l - 1) / 10631
            l = l - 10631 * n + 354
            val j = ((10985 - l) / 5316) * ((50 * l) / 17719) + (l / 5670) * ((43 * l) / 15238)
            l = l - ((30 - j) / 15) * ((17719 * j) / 50) - (j / 16) * ((15238 * j) / 43) + 29
            val month = (24 * l) / 709
            val day = l - (709 * month) / 24
            val year = 30 * n + j - 30
            return Hijri(year, month, day)
        }

        /** The Julian day number of a Gregorian date (the usual integer formula). */
        fun julianDay(y: Int, m: Int, d: Int): Int {
            val a = (14 - m) / 12
            val yy = y + 4800 - a
            val mm = m + 12 * a - 3
            return d + (153 * mm + 2) / 5 + 365 * yy + yy / 4 - yy / 100 + yy / 400 - 32045
        }
    }
}
