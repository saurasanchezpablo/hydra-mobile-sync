package gg.hydralauncher.mobile.core.downloads

private val PartRar = Regex("""(.+)\.part(\d+)\.rar""", RegexOption.IGNORE_CASE)
private val Numbered = Regex("""(.+\.(?:zip|7z|rar))\.(\d{3})""", RegexOption.IGNORE_CASE)
private val OldRar = Regex("""(.+)\.([r-y])(\d{2})""", RegexOption.IGNORE_CASE)
private val Single = Regex(""".+\.(?:zip|7z|rar)""", RegexOption.IGNORE_CASE)

/**
 * The archives among [names], each as its volumes in order: `a.part1.rar, a.part2.rar`,
 * `b.7z.001, b.7z.002`, `c.rar, c.r00, c.r01`, or a file on its own. None when there's a program
 * next to them: then they belong to the game or its installer, which needs them as they are.
 */
internal fun archiveSets(names: Collection<String>): List<List<String>> {
    if (names.any { it.endsWith(".exe", ignoreCase = true) }) return emptyList()
    val known = names.mapTo(HashSet()) { it.lowercase() }
    return names.mapNotNull { name ->
        val volume = PartRar.matchEntire(name)?.destructured?.let { (base, number) -> "$base.part.rar" to number.toBigInteger() }
            ?: Numbered.matchEntire(name)?.destructured?.let { (base, number) -> "$base.000" to number.toBigInteger() }
            ?: OldRar.matchEntire(name)?.destructured
                ?.takeIf { (base) -> "$base.rar".lowercase() in known }
                ?.let { (base, letter, number) -> "$base.rar" to (1 + (letter.lowercase()[0] - 'r') * 100 + number.toInt()).toBigInteger() }
            ?: name.takeIf(Single::matches)?.let { it to 0.toBigInteger() }
            ?: return@mapNotNull null
        Triple(volume.first.lowercase(), volume.second, name)
    }.groupBy { it.first }.toSortedMap().values.map { volumes -> volumes.sortedBy { it.second }.map { it.third } }
}
