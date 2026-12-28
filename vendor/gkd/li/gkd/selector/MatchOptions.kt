// GKD v1.13.2 | GPL-3.0-only | 2026-12-27: JVM-only, no JS exports or expect/actual.
package li.gkd.selector


public data class MatchOptions(
    val fastQuery: Boolean = false,
) {
    public companion object {
        public val default: MatchOptions = MatchOptions()
    }
}
