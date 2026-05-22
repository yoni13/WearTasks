package xyz.nicewhite.weartasks.data

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

const val GOOGLE_TASKS_SCOPE = "https://www.googleapis.com/auth/tasks"

data class GoogleTaskList(
    val id: String,
    val title: String,
)

data class GoogleTask(
    val id: String,
    val title: String,
    val notes: String?,
    val due: String?,
    val completed: String?,
    val status: String,
    val parent: String?,
) {
    val isCompleted: Boolean
        get() = status == "completed"
}

class GoogleTasksApi {
    suspend fun listTaskLists(accessToken: String): List<GoogleTaskList> {
        val response = request(
            method = "GET",
            path = "/tasks/v1/users/@me/lists?maxResults=25",
            accessToken = accessToken,
        )
        val items = JSONObject(response).optJSONArray("items") ?: return emptyList()

        return buildList {
            for (index in 0 until items.length()) {
                val item = items.getJSONObject(index)
                add(
                    GoogleTaskList(
                        id = item.getString("id"),
                        title = item.optString("title", "Tasks"),
                    ),
                )
            }
        }
    }

    suspend fun listTasks(accessToken: String, taskListId: String): List<GoogleTask> {
        val response = request(
            method = "GET",
            path = "/tasks/v1/lists/${taskListId.pathSegment()}/tasks" +
                "?maxResults=100&showCompleted=false&showHidden=true",
            accessToken = accessToken,
        )
        val items = JSONObject(response).optJSONArray("items") ?: return emptyList()

        return buildList {
            for (index in 0 until items.length()) {
                val item = items.getJSONObject(index)
                add(item.toTask())
            }
        }
    }

    suspend fun listCompletedTasks(accessToken: String, taskListId: String): List<GoogleTask> {
        val response = request(
            method = "GET",
            path = "/tasks/v1/lists/${taskListId.pathSegment()}/tasks" +
                "?maxResults=100&showCompleted=true&showHidden=true",
            accessToken = accessToken,
        )
        val items = JSONObject(response).optJSONArray("items") ?: return emptyList()

        return buildList {
            for (index in 0 until items.length()) {
                val task = items.getJSONObject(index).toTask()
                if (task.isCompleted) {
                    add(task)
                }
            }
        }.sortedByDescending { task -> task.completed.orEmpty() }
    }

    suspend fun insertTask(accessToken: String, taskListId: String, title: String): GoogleTask {
        val body = JSONObject().put("title", title)
        val response = request(
            method = "POST",
            path = "/tasks/v1/lists/${taskListId.pathSegment()}/tasks",
            accessToken = accessToken,
            body = body.toString(),
        )

        return JSONObject(response).toTask()
    }

    suspend fun setTaskCompleted(
        accessToken: String,
        taskListId: String,
        taskId: String,
        completed: Boolean,
    ): GoogleTask {
        val body = JSONObject().put("status", if (completed) "completed" else "needsAction")
        if (!completed) {
            body.put("completed", JSONObject.NULL)
        }

        val response = request(
            method = "PATCH",
            path = "/tasks/v1/lists/${taskListId.pathSegment()}/tasks/${taskId.pathSegment()}",
            accessToken = accessToken,
            body = body.toString(),
        )

        return JSONObject(response).toTask()
    }

    private suspend fun request(
        method: String,
        path: String,
        accessToken: String,
        body: String? = null,
    ): String = withContext(Dispatchers.IO) {
        val connection = (URL("$BASE_URL$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            setRequestProperty("Authorization", "Bearer $accessToken")
            setRequestProperty("Accept", "application/json")

            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                outputStream.use { stream ->
                    stream.write(body.toByteArray(Charsets.UTF_8))
                }
            }
        }

        val status = connection.responseCode
        val response = connection.responseText(status)
        connection.disconnect()

        if (status in 200..299) {
            response
        } else {
            throw GoogleTasksException(status, response)
        }
    }

    private fun HttpURLConnection.responseText(status: Int): String {
        val stream = if (status in 200..299) inputStream else errorStream
        if (stream == null) return ""

        return BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
    }

    private fun JSONObject.toTask(): GoogleTask =
        GoogleTask(
            id = getString("id"),
            title = optString("title", "Untitled"),
            notes = optString("notes").takeIf { it.isNotBlank() },
            due = optString("due").takeIf { it.isNotBlank() },
            completed = optString("completed").takeIf { it.isNotBlank() },
            status = optString("status", "needsAction"),
            parent = optString("parent").takeIf { it.isNotBlank() },
        )

    private fun String.pathSegment(): String =
        URLEncoder.encode(this, Charsets.UTF_8.name()).replace("+", "%20")

    private companion object {
        const val BASE_URL = "https://tasks.googleapis.com"
        const val TIMEOUT_MS = 15_000
    }
}

class GoogleTasksException(
    val status: Int,
    response: String,
) : Exception("Google Tasks returned HTTP $status: $response")
