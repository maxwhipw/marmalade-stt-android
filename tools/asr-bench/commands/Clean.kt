// Compiled together with :textproc's sources by build-probe.sh (#181), so it runs the app's own text
// cleanup on saved Finals. Reads one clip per line, `id \t language \t numbers \t final1 \t final2 …`, with
// \\, \t and \n escaped and numbers 1 or 0 (TextProcConfig.numbersAsDigits), and writes `id \t text`: the
// Finals joined one by one through TextPipeline.process, as the app joins them, with the default config
// otherwise.
package app.marmalade.stt.textproc

private val pipelines = HashMap<Pair<String, Boolean>, TextPipeline>()

private fun unescape(s: String) = Regex("\\\\(.)").replace(s) {
    when (it.groupValues[1]) { "t" -> "\t"; "n" -> "\n"; else -> it.groupValues[1] }
}

private fun escape(s: String) = s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n")

fun main() {
    val out = System.out.bufferedWriter()
    System.`in`.bufferedReader().forEachLine { line ->
        val parts = line.split('\t').map(::unescape)
        require(parts.size >= 3) { "want id, language, numbers, finals: $line" }
        val p = pipelines.getOrPut(parts[1] to (parts[2] == "1")) {
            TextPipeline(TextProcConfig(language = parts[1], numbersAsDigits = parts[2] == "1"))
        }
        val text = parts.drop(3).fold("") { before, final -> p.process(final, before = before, dictated = before.length).applyTo(before) }
        out.write(escape(parts[0]) + "\t" + escape(text))
        out.newLine()
    }
    out.flush()
}
