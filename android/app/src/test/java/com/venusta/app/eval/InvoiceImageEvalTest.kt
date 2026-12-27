package com.venusta.app.eval

import com.venusta.app.assistant.AssistantEntryDraft
import com.venusta.app.assistant.invoiceDraft
import com.venusta.app.data.TransactionType
import com.venusta.app.data.accountName
import com.venusta.app.invoice.INVOICE_TRANSCRIPTION_PROMPT
import com.venusta.app.invoice.INVOICE_TRANSCRIPTION_SYSTEM_PROMPT
import com.venusta.app.invoice.analyseInvoiceText
import com.venusta.app.ledger.availableExpenseCategories
import com.venusta.app.ledger.categoryHistoryExamples
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Scores the photo path of the assistant on made-up receipts and screenshots (bench/make_receipts.py).
 * It runs the phone's own steps after the image: the vision model's transcription with the app's prompt,
 * the receipt parser, the model's category match, and the card. The phone also reads the photo with
 * on-device OCR and compares the totals; that step needs Android and is not run here.
 *
 *   VENUSTA_EVAL_MODEL=gemma-4-e4b-it ./gradlew :app:testDebugUnitTest --tests '*InvoiceImageEvalTest*' --rerun
 *
 * A photo never reaches the chat model: the app shows a card, and the card's warnings tell the user
 * what to check. So a case checks the card's fields, and that its warnings name what the image lacks.
 * The account is reported apart: a photo card takes the first account, whatever the receipt says.
 */
class InvoiceImageEvalTest {
    private data class Score(val id: String, val pass: Boolean, val fields: String, val account: String?, val warnings: String, val detail: String, val ms: Long, val transcription: String = "")

    @Test
    fun scoreTheImages() = runBlocking {
        val model = System.getenv("VENUSTA_EVAL_MODEL")
        assumeTrue("Set VENUSTA_EVAL_MODEL to run the eval", !model.isNullOrBlank())
        val baseUrl = System.getenv("VENUSTA_EVAL_URL") ?: "http://127.0.0.1:1234/v1"
        val label = System.getenv("VENUSTA_EVAL_LABEL") ?: "run"
        val only = System.getenv("VENUSTA_EVAL_ONLY")
        val cases = JSONArray(javaClass.getResource("/assistant-eval/images.json")!!.readText())
        val state = EvalLedger.state
        val scores = mutableListOf<Score>()
        for (index in 0 until cases.length()) {
            val case = cases.getJSONObject(index)
            val id = case.getString("id")
            if (!only.isNullOrBlank() && only != id) continue
            val image = javaClass.getResource("/assistant-eval/images/${case.getString("image")}")!!.readBytes()
            val started = System.nanoTime()
            var transcription = ""
            val draft = runCatching {
                val text = chat(baseUrl, model!!, INVOICE_TRANSCRIPTION_SYSTEM_PROMPT, INVOICE_TRANSCRIPTION_PROMPT, image, 2048).also { transcription = it }
                val analysis = analyseInvoiceText(text, null, state.availableExpenseCategories(), state.categoryHistoryExamples(),
                    state.currencyCode, "", { system, prompt, _ -> chat(baseUrl, model, system, prompt, null, 1400) })
                invoiceDraft(analysis, null, state)
            }
            val score = score(id, case.getJSONObject("expect"), draft, (System.nanoTime() - started) / 1_000_000).copy(transcription = transcription)
            scores += score
            println("${if (score.pass) "PASS" else "FAIL"} $id: ${score.fields} ${score.detail}")
        }
        writeReport(model!!, label, scores)
    }

    private fun score(id: String, expect: JSONObject, outcome: Result<AssistantEntryDraft>, ms: Long): Score {
        val draft = outcome.getOrElse { error ->
            // No card at all: right only when the image should not become an entry as it is.
            val pass = expect.optBoolean("needsReview")
            return Score(id, pass, "no card", null, "—", clip(error.message.orEmpty()), ms)
        }
        val problems = mutableListOf<String>()
        val kind = if (draft.type == TransactionType.INCOME) "income" else "expense"
        val amount = draft.amountMinor / 100.0
        expect.optString("kind").takeIf { it.isNotBlank() }?.let { if (it != kind) problems += "kind $kind≠$it" }
        if (expect.has("amount") && abs(amount - expect.getDouble("amount")) > 0.001) problems += "amount $amount≠${expect.getDouble("amount")}"
        expect.optString("date").takeIf { it.isNotBlank() }?.let { if (it != draft.date.toString()) problems += "date ${draft.date}≠$it" }
        expect.optString("category").takeIf { it.isNotBlank() }?.let {
            // A receipt with mixed lines shows "Mixed"; the expected category must then be on a line.
            val categories = (listOf(draft.category) + draft.lines.map { line -> line.category }).map(String::lowercase)
            if (it.lowercase().split("|").none(categories::contains)) problems += "category ${draft.category}≠$it"
        }
        expect.optString("merchant").takeIf { it.isNotBlank() }?.let { if (!draft.note.contains(it, ignoreCase = true)) problems += "merchant '${draft.note}'" }
        val warnings = draft.warnings
        expect.optJSONArray("warns")?.let { groups ->
            for (g in 0 until groups.length()) {
                val words = groups.getJSONArray(g).let { a -> (0 until a.length()).map(a::getString) }
                if (warnings.none { w -> words.any { w.contains(it, ignoreCase = true) } }) problems += "no warning about ${words.first()}"
            }
        }
        if (expect.optBoolean("quiet") && warnings.isNotEmpty()) problems += "unexpected warning"
        if (expect.optBoolean("needsReview") && warnings.isEmpty() && draft.amountMinor > 0) problems += "a card with no warning"
        val account = expect.optString("account").takeIf { it.isNotBlank() }?.let { want ->
            if (draft.accountName.equals(want, ignoreCase = true)) "✅ ${draft.accountName}" else "❌ ${draft.accountName} (receipt: $want)"
        }
        val fields = "$kind ${"%.2f".format(amount)} ${draft.date} ${draft.category} '${clip(draft.note)}'"
        return Score(id, problems.isEmpty(), fields, account, warnings.joinToString(" / ") { clip(it) }.ifBlank { "none" },
            problems.joinToString("; "), ms)
    }

    /** One chat completion at LM Studio, with the image as a data URL when there is one. */
    private fun chat(baseUrl: String, model: String, system: String, prompt: String, image: ByteArray?, maxTokens: Int): String {
        val content: Any = if (image == null) prompt else JSONArray()
            .put(JSONObject().put("type", "text").put("text", prompt))
            .put(JSONObject().put("type", "image_url").put("image_url",
                JSONObject().put("url", "data:image/png;base64," + Base64.getEncoder().encodeToString(image))))
        val body = JSONObject().put("model", model).put("temperature", 0).put("max_tokens", maxTokens)
            // The phone's runtime does not think; LM Studio honours only this field (OpenAiChatSession.kt).
            .put("reasoning_effort", "none")
            .put("messages", JSONArray()
                .put(JSONObject().put("role", "system").put("content", system))
                .put(JSONObject().put("role", "user").put("content", content)))
        val connection = (URL("$baseUrl/chat/completions").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; doOutput = true; connectTimeout = 5_000; readTimeout = 300_000
            setRequestProperty("Content-Type", "application/json")
            outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val status = connection.responseCode
        val raw = (if (status in 200..299) connection.inputStream else connection.errorStream).bufferedReader().use { it.readText() }
        check(status in 200..299) { "Model server returned $status: ${raw.take(200)}" }
        return JSONObject(raw).getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content")
    }

    private fun clip(text: String) = text.replace('\n', ' ').replace('|', '/').take(90)

    private fun writeReport(model: String, label: String, scores: List<Score>) {
        val root = File("").absoluteFile.let { if (it.name == "app") it.parentFile.parentFile else it }
        val file = File(root, "var/eval/${model.replace('/', '_')}-$label-images.md").also { it.parentFile.mkdirs() }
        val accounts = scores.mapNotNull { it.account }
        file.writeText(buildString {
            appendLine("# Assistant image eval: $model ($label)")
            appendLine()
            appendLine("Passed **${scores.count { it.pass }} of ${scores.size}**. Card account right: ${accounts.count { it.startsWith("✅") }} of ${accounts.size}. " +
                "Model time ${scores.sumOf { it.ms } / 1000} s. On-device OCR cross-check: not run.")
            appendLine()
            appendLine("| Case | Result | Card | Account | Warnings on the card | Problems | ms |")
            appendLine("|---|---|---|---|---|---|---|")
            scores.forEach { appendLine("| ${it.id} | ${if (it.pass) "✅" else "❌"} | ${it.fields} | ${it.account ?: "—"} | ${it.warnings} | ${it.detail} | ${it.ms} |") }
            // What the vision model read, so a failure can be traced to the model or to the parser.
            appendLine()
            appendLine("## Transcriptions")
            scores.forEach { appendLine(); appendLine("### ${it.id}"); appendLine(); appendLine("```"); appendLine(it.transcription.trim()); appendLine("```") }
        })
        println("Image eval report: $file (${scores.count { it.pass }}/${scores.size})")
    }
}
