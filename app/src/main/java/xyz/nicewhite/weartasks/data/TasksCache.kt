package xyz.nicewhite.weartasks.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class CachedTasks(
    val taskLists: List<GoogleTaskList>,
    val selectedTaskListId: String?,
    val tasks: List<GoogleTask>,
)

class TasksCache(context: Context) {
    private val appContext = context.applicationContext

    suspend fun read(): CachedTasks? = withContext(Dispatchers.IO) {
        runCatching {
            val file = appContext.getFileStreamPath(CACHE_FILE)
            if (!file.exists()) return@withContext null

            val json = JSONObject(file.readText())
            CachedTasks(
                taskLists = json.optJSONArray("taskLists").toTaskLists(),
                selectedTaskListId = json.optString("selectedTaskListId").takeIf { it.isNotBlank() },
                tasks = json.optJSONArray("tasks").toTasks(),
            )
        }.getOrNull()
    }

    suspend fun write(taskLists: List<GoogleTaskList>, selectedTaskListId: String?, tasks: List<GoogleTask>) {
        withContext(Dispatchers.IO) {
            val json = JSONObject()
                .put("taskLists", taskListsToJson(taskLists))
                .put("selectedTaskListId", selectedTaskListId ?: "")
                .put("tasks", tasksToJson(tasks))

            appContext.openFileOutput(CACHE_FILE, Context.MODE_PRIVATE).use { output ->
                output.write(json.toString().toByteArray(Charsets.UTF_8))
            }
        }
    }

    suspend fun clear() {
        withContext(Dispatchers.IO) {
            appContext.deleteFile(CACHE_FILE)
        }
    }

    private fun JSONArray?.toTaskLists(): List<GoogleTaskList> {
        if (this == null) return emptyList()
        return buildList {
            for (index in 0 until length()) {
                val item = getJSONObject(index)
                add(
                    GoogleTaskList(
                        id = item.getString("id"),
                        title = item.optString("title", "Tasks"),
                    ),
                )
            }
        }
    }

    private fun JSONArray?.toTasks(): List<GoogleTask> {
        if (this == null) return emptyList()
        return buildList {
            for (index in 0 until length()) {
                val item = getJSONObject(index)
                add(
                    GoogleTask(
                        id = item.getString("id"),
                        title = item.optString("title", "Untitled"),
                        notes = item.optString("notes").takeIf { it.isNotBlank() },
                        due = item.optString("due").takeIf { it.isNotBlank() },
                        completed = item.optString("completed").takeIf { it.isNotBlank() },
                        status = item.optString("status", "needsAction"),
                        parent = item.optString("parent").takeIf { it.isNotBlank() },
                    ),
                )
            }
        }
    }

    private fun taskListsToJson(taskLists: List<GoogleTaskList>): JSONArray =
        JSONArray().also { array ->
            taskLists.forEach { taskList ->
                array.put(
                    JSONObject()
                        .put("id", taskList.id)
                        .put("title", taskList.title),
                )
            }
        }

    private fun tasksToJson(tasks: List<GoogleTask>): JSONArray =
        JSONArray().also { array ->
            tasks.forEach { task ->
                array.put(
                    JSONObject()
                        .put("id", task.id)
                        .put("title", task.title)
                        .put("notes", task.notes ?: "")
                        .put("due", task.due ?: "")
                        .put("completed", task.completed ?: "")
                        .put("status", task.status)
                        .put("parent", task.parent ?: ""),
                )
            }
        }

    private companion object {
        const val CACHE_FILE = "tasks_cache.json"
    }
}
