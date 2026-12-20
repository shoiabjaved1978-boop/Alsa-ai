package com.elsa.ai.tools

import android.util.Base64
import com.elsa.ai.data.Prefs
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/** Builds the workspace project as an APK with GitHub Actions. Uses only the "elsa-build" branch. */
class GitHubBuild(private val prefs: Prefs) {
    private class HttpError(val code: Int, message: String) : IOException(message)

    val repo: String get() = prefs.str("githubRepo").trim()

    private fun open(url: String, method: String, body: JSONObject?, auth: Boolean): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000
        c.readTimeout = 60_000
        c.instanceFollowRedirects = false
        c.requestMethod = method
        if (auth) {
            val token = prefs.secret("githubToken")
            require(token.isNotEmpty()) { "Add a GitHub token in Settings" }
            c.setRequestProperty("Authorization", "Bearer $token")
            c.setRequestProperty("Accept", "application/vnd.github+json")
        }
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        return c
    }

    private fun api(path: String, method: String = "GET", body: JSONObject? = null): JSONObject {
        require(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+").matches(repo)) { "Set the GitHub repository in Settings as name/repository" }
        val c = open("https://api.github.com/repos/$repo$path", method, body, true)
        try {
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val message = runCatching { JSONObject(text).getString("message") }.getOrDefault("request failed")
                throw HttpError(code, "GitHub error $code: $message")
            }
            return JSONObject(text.ifEmpty { "{}" })
        } finally { c.disconnect() }
    }

    fun isPrivate(): Boolean = api("").getBoolean("private")

    /** Commits the files to the elsa-build branch and returns the commit id. */
    fun push(files: List<Pair<String, ByteArray>>): String {
        val project = files.toMutableList()
        if (project.none { it.first == WORKFLOW_PATH }) project += WORKFLOW_PATH to WORKFLOW.toByteArray()

        val parent = try {
            api("/git/ref/heads/$BRANCH").getJSONObject("object").getString("sha")
        } catch (e: HttpError) {
            if (e.code != 404) throw e
            val main = api("").getString("default_branch")
            val sha = api("/git/ref/heads/$main").getJSONObject("object").getString("sha")
            api("/git/refs", "POST", JSONObject().put("ref", "refs/heads/$BRANCH").put("sha", sha))
            sha
        }
        val entries = JSONArray()
        for ((path, bytes) in project) {
            val blob = api("/git/blobs", "POST", JSONObject()
                .put("content", Base64.encodeToString(bytes, Base64.NO_WRAP)).put("encoding", "base64"))
            entries.put(JSONObject().put("path", path).put("mode", "100644").put("type", "blob")
                .put("sha", blob.getString("sha")))
        }
        // No base tree: the branch then holds exactly the current workspace.
        val tree = api("/git/trees", "POST", JSONObject().put("tree", entries)).getString("sha")
        val commit = api("/git/commits", "POST", JSONObject().put("message", "Build from ELSA")
            .put("tree", tree).put("parents", JSONArray().put(parent))).getString("sha")
        api("/git/refs/heads/$BRANCH", "PATCH", JSONObject().put("sha", commit))
        return commit
    }

    /** Waits up to 8 minutes for the build of this commit. */
    fun result(commit: String, cancelled: AtomicBoolean): JSONObject {
        var url = "https://github.com/$repo/actions"
        repeat(48) {
            check(!cancelled.get()) { "Stopped" }
            Thread.sleep(10_000)
            val run = api("/actions/runs?head_sha=$commit").getJSONArray("workflow_runs").optJSONObject(0)
                ?: return@repeat
            url = run.getString("html_url")
            if (run.getString("status") != "completed") return@repeat
            val ok = run.getString("conclusion") == "success"
            val out = JSONObject().put("success", ok).put("url", url)
            if (ok) out.put("note", "The APK is under Artifacts on that page") else out.put("errors", errors(run.getLong("id")))
            return out
        }
        return JSONObject().put("status", "Still running or not started").put("url", url)
    }

    private fun errors(run: Long): String {
        val jobs = api("/actions/runs/$run/jobs").getJSONArray("jobs")
        val job = (0 until jobs.length()).map { jobs.getJSONObject(it) }
            .firstOrNull { it.optString("conclusion") == "failure" } ?: return "No failed job log found"
        val first = open("https://api.github.com/repos/$repo/actions/jobs/${job.getLong("id")}/logs", "GET", null, true)
        val location = try { first.getHeaderField("Location") } finally { first.disconnect() }
            ?: return "Could not read the log"
        // The log link is signed by itself, so the token is not sent to it.
        val second = open(location, "GET", null, false)
        val lines = try { second.inputStream.bufferedReader().use { it.readLines() } } finally { second.disconnect() }
        val important = lines.filter { " e: " in it || "error:" in it.lowercase() || "What went wrong" in it }
        return (important.take(30) + "--- end of log ---" + lines.takeLast(40)).joinToString("\n").takeLast(8000)
    }

    private companion object {
        const val BRANCH = "elsa-build"
        const val WORKFLOW_PATH = ".github/workflows/build.yml"
        val WORKFLOW = """
name: Build APK
on: [push, workflow_dispatch]
jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with: { distribution: temurin, java-version: '17' }
      - uses: gradle/actions/setup-gradle@v4
      - run: if [ -f gradlew ]; then sh ./gradlew assembleDebug; else gradle assembleDebug; fi
      - uses: actions/upload-artifact@v4
        with:
          name: apk
          path: '**/build/outputs/apk/debug/*.apk'
""".trimStart()
    }
}
