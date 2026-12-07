package com.jack.assistant

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object Claude {
    const val MODEL = "claude-sonnet-5-5"

    fun send(key: String, system: String, messages: JSONArray, tools: JSONArray, maxTokens: Int = 1500): JSONObject {
        val body = JSONObject()
            .put("model", MODEL)
            .put("max_tokens", maxTokens)
            .put("system", system)
            .put("messages", messages)
            .put("tools", tools)
        val c = URL("https://api.anthropic.com/v1/messages").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = 20000
        c.readTimeout = 120000
        c.doOutput = true
        c.setRequestProperty("content-type", "application/json")
        c.setRequestProperty("x-api-key", key)
        c.setRequestProperty("anthropic-version", "2023-06-01")
        c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val code = c.responseCode
        val stream = if (code in 200..299) c.inputStream else c.errorStream
        val txt = stream?.bufferedReader()?.use { it.readText() } ?: ""
        if (code !in 200..299) {
            val msg = try { JSONObject(txt).getJSONObject("error").getString("message") } catch (e: Exception) { txt }
            throw Exception(
                when {
                    code == 401 -> "your Claude API key is not valid. Please check it in Settings."
                    msg.contains("credit", true) -> "your Claude account has no credit left. Please add credit at console.anthropic.com."
                    code == 429 -> "too many requests. Please try again in a minute."
                    code == 529 || code >= 500 -> "Claude is busy right now. Please try again."
                    else -> msg
                }
            )
        }
        return JSONObject(txt)
    }
}
