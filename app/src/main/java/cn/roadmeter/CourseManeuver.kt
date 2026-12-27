package cn.roadmeter

import java.util.Locale

internal enum class CourseTurn(val spoken: String, val label: String, val clip: String) {
    LEFT("左转", "左转", "left"), RIGHT("右转", "右转", "right"),
    STRAIGHT("直行", "直行", "straight"),
    SHARP_LEFT("向左急转", "向左急转", "sharp_left"), SHARP_RIGHT("向右急转", "向右急转", "sharp_right"),
    LEFT_BEND("沿路向左转弯", "沿路左弯", "bend_left"),
    RIGHT_BEND("沿路向右转弯", "沿路右弯", "bend_right"),
    UTURN("掉头", "掉头", "uturn"),
    FORK_LEFT("岔路口靠左", "岔路靠左", "fork_left"),
    FORK_RIGHT("岔路口靠右", "岔路靠右", "fork_right"),
    ROUNDABOUT("进入环岛", "进入环岛", "roundabout"),
    EXIT_ROUNDABOUT("驶出环岛", "驶出环岛", "exit_roundabout");
}

/** Interpret instructions at the GPX boundary. Arbitrary waypoint names remain landmarks. */
internal data class CourseManeuver(
    val turn: CourseTurn,
    val label: String = turn.label,
    val spoken: String = turn.spoken,
    val detail: String? = null,
    val clip: String? = turn.clip
) {
    companion object {
        private val namedRoad = Regex("""^(向?[左右](?:急)?转)(?:进入|驶入|，进入)\s*(.+)$""")
        private val englishRoad = Regex("""^((?:turn (?:sharp(?:ly)? )?)?(?:left|right)) (?:onto|on to) (.+)$""", RegexOption.IGNORE_CASE)
        private val exitNumber = Regex("""^进入环岛[，,]\s*从第\s*(\d{1,2})\s*个出口驶出$""")
        private val englishExit = Regex("""^(?:at the roundabout,? )?take the (\d{1,2})(?:st|nd|rd|th) exit$""", RegexOption.IGNORE_CASE)
        // A standalone ordinal does not establish the presence of a roundabout.
        private val ordinalExit = Regex("""^([1-9]|[12]\d|30)(st|nd|rd|th)\s+exit$""", RegexOption.IGNORE_CASE)
        private val numberedExit = Regex("""第\s*([1-9]|[12]\d|30)\s*个出口""")
        private fun cueText(source: String) = source.trim().trimEnd('。', '.', '！', '!')

        /** Placement and display must agree on which visit to a shared gate is the finish. */
        fun finishLabel(source: String): String? =
            when (cueText(source).lowercase(Locale.ROOT)) {
                "finish", "终点" -> "终点"
                "finish line", "终点线" -> "终点线"
                else -> null
            }

        /** The ordinal applies to the outbound visit only, even without a known junction type. */
        fun standaloneExit(source: String): Int? {
            val name = cueText(source)
            numberedExit.matchEntire(name)?.let { return it.groupValues[1].toInt() }
            val match = ordinalExit.matchEntire(name) ?: return null
            val number = match.groupValues[1].toInt()
            val suffix = when (number) {
                1, 21 -> "st"
                2, 22 -> "nd"
                3, 23 -> "rd"
                else -> "th"
            }
            return number.takeIf { match.groupValues[2].equals(suffix, true) }
        }

        /** Format explicit cues only when building navigation. Leave source names and IDs intact. */
        fun navigationName(source: String, atEnd: Boolean): String {
            if (atEnd) finishLabel(source)?.let { return it }
            val name = cueText(source)
            // Some exporters cut the street name off at "Left onto ".
            if (name.equals("left onto", true)) return "左转"
            if (name.equals("right onto", true)) return "右转"
            return standaloneExit(name)?.let { "第${it}个出口" } ?: source
        }

        private val aliases = buildMap {
            CourseTurn.entries.forEach { value -> put(value.spoken, value); put(value.label, value) }
            fun aliasesOf(turn: CourseTurn, vararg names: String) = names.forEach { put(it, turn) }
            aliasesOf(CourseTurn.LEFT, "向左转", "路口左转", "turn left", "left")
            aliasesOf(CourseTurn.RIGHT, "向右转", "路口右转", "turn right", "right")
            aliasesOf(CourseTurn.STRAIGHT, "继续直行", "路口直行", "straight", "continue straight", "go straight", "straight ahead")
            aliasesOf(CourseTurn.SHARP_LEFT, "左急转", "急左转", "sharp left", "turn sharp left", "turn sharply left")
            aliasesOf(CourseTurn.SHARP_RIGHT, "右急转", "急右转", "sharp right", "turn sharp right", "turn sharply right")
            aliasesOf(CourseTurn.LEFT_BEND, "路线向左弯", "左弯", "slight left", "turn slightly left")
            aliasesOf(CourseTurn.RIGHT_BEND, "路线向右弯", "右弯", "slight right", "turn slightly right")
            aliasesOf(CourseTurn.UTURN, "调头", "u-turn", "make a u-turn", "uturn")
            aliasesOf(CourseTurn.FORK_LEFT, "在岔路口靠左行驶", "keep left", "keep left at the fork")
            aliasesOf(CourseTurn.FORK_RIGHT, "在岔路口靠右行驶", "keep right", "keep right at the fork")
            aliasesOf(CourseTurn.ROUNDABOUT, "enter the roundabout", "roundabout")
            aliasesOf(CourseTurn.EXIT_ROUNDABOUT, "exit the roundabout", "leave the roundabout")
        }

        fun parse(text: String?): CourseManeuver? {
            val name = cueText(text ?: return null)
            aliases[name.lowercase(Locale.ROOT)]?.let { return CourseManeuver(it) }
            val exit = (exitNumber.matchEntire(name) ?: englishExit.matchEntire(name))
                ?.groupValues?.get(1)?.toIntOrNull()
            if (exit != null && exit in 1..30) {
                return CourseManeuver(CourseTurn.ROUNDABOUT, "第${exit}个出口",
                    "进入环岛，从第${exit}个出口驶出", "进入环岛", "roundabout_$exit")
            }
            val road = namedRoad.matchEntire(name) ?: englishRoad.matchEntire(name) ?: return null
            val turn = aliases[road.groupValues[1].lowercase(Locale.ROOT)] ?: return null
            val street = road.groupValues[2].trim()
            return if (street.isEmpty()) CourseManeuver(turn) else
                CourseManeuver(turn, spoken = turn.spoken + "进入" + street, detail = street, clip = null)
        }
    }
}
