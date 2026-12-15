package ai.id.vasperalabs.litebox.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class Sandbox(val suffix: String, val colorName: String?) {
    DEFAULT("", null),
    INCOGNITO("incognito", null),
    RED("sandbox.red", "red"),
    GREEN("sandbox.green", "green"),
    BLUE("sandbox.blue", "blue"),
    PURPLE("sandbox.purple", "purple"),
    YELLOW("sandbox.yellow", "yellow"),
    PINK("sandbox.pink", "pink"),
    ORANGE("sandbox.orange", "orange"),
    BROWN("sandbox.brown", "brown"),
    LIME("sandbox.lime", "lime"),
    CYAN("sandbox.cyan", "cyan"),
    CRIMSON("sandbox.crimson", "crimson"),
    VIOLET("sandbox.violet", "violet"),
    LAVENDER("sandbox.lavender", "lavender"),
    OLIVE("sandbox.olive", "olive"),
    INDIGO("sandbox.indigo", "indigo"),
    TEAL("sandbox.teal", "teal"),
    AQUAMARINE("sandbox.aquamarine", "aquamarine"),
    BRICK("sandbox.brick", "brick"),
    AMBER("sandbox.amber", "amber"),
    TANGERINE("sandbox.tangerine", "tangerine");

    companion object {
        fun fromProcessSuffix(suffix: String): Sandbox =
            entries.firstOrNull { it.suffix == suffix } ?: DEFAULT
    }
}
