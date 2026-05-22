package xyz.nicewhite.weartasks.presentation

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.android.gms.auth.GoogleAuthException
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.UserRecoverableAuthException
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.auth.api.signin.GoogleSignInStatusCodes
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import xyz.nicewhite.weartasks.data.GOOGLE_TASKS_SCOPE
import xyz.nicewhite.weartasks.data.GoogleTask
import xyz.nicewhite.weartasks.data.GoogleTaskList
import xyz.nicewhite.weartasks.data.GoogleTasksApi
import xyz.nicewhite.weartasks.data.TasksCache

data class TasksUiState(
    val accessToken: String? = null,
    val accountName: String? = null,
    val isAuthorizing: Boolean = false,
    val isLoading: Boolean = false,
    val updatingTaskIds: Set<String> = emptySet(),
    val taskLists: List<GoogleTaskList> = emptyList(),
    val selectedTaskListId: String? = null,
    val tasks: List<GoogleTask> = emptyList(),
    val isShowingCompleted: Boolean = false,
    val newTaskTitle: String = "",
    val message: String? = null,
) {
    val isSignedIn: Boolean
        get() = accessToken != null || taskLists.isNotEmpty() || tasks.isNotEmpty()

    val selectedTaskList: GoogleTaskList?
        get() = taskLists.firstOrNull { it.id == selectedTaskListId }
}

class TasksController(
    context: Context,
    private val scope: CoroutineScope,
    private val launchGoogleSignIn: (Intent) -> Unit,
    private val api: GoogleTasksApi = GoogleTasksApi(),
) {
    private val appContext = context.applicationContext
    private val signInClient = GoogleSignIn.getClient(appContext, googleSignInOptions())
    private val cache = TasksCache(appContext)

    var onStateChanged: ((TasksUiState) -> Unit)? = null

    var uiState = TasksUiState()
        private set(value) {
            field = value
            onStateChanged?.invoke(value)
        }

    init {
        loadCachedState()
        restoreLastSignedInAccount()
    }

    fun connect() {
        uiState = uiState.copy(isAuthorizing = true, message = null)
        launchGoogleSignIn(signInClient.signInIntent)
    }

    fun handleGoogleSignInResult(resultCode: Int, data: Intent?) {
        Log.d(TAG, "Google sign-in activity resultCode=$resultCode dataPresent=${data != null}")
        if (data == null) {
            val resultName = if (resultCode == Activity.RESULT_OK) "RESULT_OK" else "RESULT_CANCELED"
            uiState = uiState.copy(
                isAuthorizing = false,
                message = "Google login returned $resultName without account data",
            )
            return
        }

        scope.launch {
            runCatching {
                GoogleSignIn.getSignedInAccountFromIntent(data).getResult(ApiException::class.java)
            }.onSuccess { account ->
                Log.d(TAG, "Google sign-in returned account=${account.email ?: account.displayName}")
                authorizeTasks(account)
            }.onFailure { error ->
                if (error is ApiException) {
                    Log.w(
                        TAG,
                        "Google sign-in failed status=${error.statusCode} " +
                            GoogleSignInStatusCodes.getStatusCodeString(error.statusCode),
                        error,
                    )
                } else {
                    Log.w(TAG, "Google sign-in failed", error)
                }
                uiState = uiState.copy(
                    isAuthorizing = false,
                    message = error.signInMessage(),
                )
            }
        }
    }

    fun refresh() {
        val token = uiState.accessToken ?: return connect()
        scope.launch {
            if (uiState.isShowingCompleted) {
                uiState.selectedTaskListId?.let { taskListId ->
                    loadCompletedTasks(token, taskListId)
                } ?: loadTaskListsAndTasks(token, uiState.selectedTaskListId)
            } else {
                loadTaskListsAndTasks(token, uiState.selectedTaskListId)
            }
        }
    }

    fun showCompletedView() {
        val token = uiState.accessToken ?: return connect()
        val taskListId = uiState.selectedTaskListId ?: return
        if (uiState.isShowingCompleted) return

        scope.launch {
            uiState = uiState.copy(
                isShowingCompleted = true,
                tasks = emptyList(),
                message = null,
            )
            loadCompletedTasks(token, taskListId)
        }
    }

    fun showActiveView() {
        val token = uiState.accessToken ?: return connect()
        val taskListId = uiState.selectedTaskListId ?: return
        if (!uiState.isShowingCompleted) return

        scope.launch {
            uiState = uiState.copy(
                isShowingCompleted = false,
                tasks = emptyList(),
                message = null,
            )
            loadTasks(token, taskListId)
        }
    }

    fun selectTaskList(taskListId: String) {
        val token = uiState.accessToken ?: return
        uiState = uiState.copy(selectedTaskListId = taskListId, isShowingCompleted = false)

        scope.launch {
            cache.write(uiState.taskLists, taskListId, emptyList())
            loadTasks(token, taskListId)
        }
    }

    fun updateNewTaskTitle(title: String) {
        uiState = uiState.copy(newTaskTitle = title)
    }

    fun addTask(titleOverride: String? = null) {
        val token = uiState.accessToken ?: return connect()
        val taskListId = uiState.selectedTaskListId ?: return
        val title = (titleOverride ?: uiState.newTaskTitle).trim()
        if (title.isBlank()) return

        scope.launch {
            uiState = uiState.copy(isLoading = true, isShowingCompleted = false, message = null)

            runCatching {
                api.insertTask(token, taskListId, title)
            }.onSuccess {
                uiState = uiState.copy(newTaskTitle = "")
                loadTasks(token, taskListId)
            }.onFailure { error ->
                uiState = uiState.copy(
                    isLoading = false,
                    message = error.userMessage("Could not add task"),
                )
            }
        }
    }

    fun toggleTask(task: GoogleTask) {
        val token = uiState.accessToken ?: return connect()
        val taskListId = uiState.selectedTaskListId ?: return

        scope.launch {
            val previousTasks = uiState.tasks
            val wasShowingCompleted = uiState.isShowingCompleted
            val optimisticTasks = previousTasks.map {
                if (it.id == task.id) it.copy(status = if (task.isCompleted) "needsAction" else "completed") else it
            }
            uiState = uiState.copy(
                tasks = optimisticTasks,
                updatingTaskIds = uiState.updatingTaskIds + task.id,
                message = null,
            )

            runCatching {
                api.setTaskCompleted(
                    accessToken = token,
                    taskListId = taskListId,
                    taskId = task.id,
                    completed = !task.isCompleted,
                )
            }.onSuccess {
                uiState = uiState.copy(
                    tasks = uiState.tasks.filterNot { updatedTask ->
                        (wasShowingCompleted && updatedTask.id == task.id && !updatedTask.isCompleted) ||
                            (!wasShowingCompleted && updatedTask.id == task.id && updatedTask.isCompleted) ||
                            (!wasShowingCompleted && task.parent == null && updatedTask.parent == task.id)
                    },
                    updatingTaskIds = uiState.updatingTaskIds - task.id,
                )
                if (!wasShowingCompleted) {
                    cache.write(uiState.taskLists, uiState.selectedTaskListId, uiState.tasks)
                }
            }.onFailure { error ->
                uiState = uiState.copy(
                    tasks = previousTasks,
                    updatingTaskIds = uiState.updatingTaskIds - task.id,
                    message = error.userMessage("Could not update task"),
                )
            }
        }
    }

    fun disconnect() {
        scope.launch {
            val token = uiState.accessToken
            uiState = TasksUiState(message = "Signed out on this watch")

            runCatching {
                if (!token.isNullOrBlank()) {
                    withContext(Dispatchers.IO) {
                        GoogleAuthUtil.clearToken(appContext, token)
                    }
                }
                signInClient.signOut().await()
                cache.clear()
            }
        }
    }

    private fun loadCachedState() {
        scope.launch {
            cache.read()?.let { cached ->
                uiState = uiState.copy(
                    taskLists = cached.taskLists,
                    selectedTaskListId = cached.selectedTaskListId,
                    tasks = cached.tasks,
                    isShowingCompleted = false,
                    message = if (cached.tasks.isNotEmpty() || cached.taskLists.isNotEmpty()) {
                        "Loaded cached tasks"
                    } else {
                        uiState.message
                    },
                )
            }
        }
    }

    private fun restoreLastSignedInAccount() {
        val account = GoogleSignIn.getLastSignedInAccount(appContext) ?: return
        if (!GoogleSignIn.hasPermissions(account, Scope(GOOGLE_TASKS_SCOPE))) return

        scope.launch {
            uiState = uiState.copy(isAuthorizing = true, message = "Restoring Google login...")
            authorizeTasks(account)
        }
    }

    private suspend fun authorizeTasks(account: GoogleSignInAccount) {
        val androidAccount = account.account
        if (androidAccount == null) {
            uiState = uiState.copy(
                isAuthorizing = false,
                message = "Google did not return an Android account",
            )
            return
        }

        runCatching {
            withContext(Dispatchers.IO) {
                GoogleAuthUtil.getToken(appContext, androidAccount, "oauth2:$GOOGLE_TASKS_SCOPE")
            }
        }.onSuccess { token ->
            Log.d(TAG, "Google Tasks token acquired for ${account.email ?: account.displayName}")
            uiState = uiState.copy(
                accessToken = token,
                accountName = account.email ?: account.displayName,
                isAuthorizing = false,
                message = if (uiState.tasks.isNotEmpty()) "Refreshing tasks..." else null,
            )
            loadTaskListsAndTasks(token, uiState.selectedTaskListId)
        }.onFailure { error ->
            if (error is UserRecoverableAuthException) {
                Log.w(TAG, "Google Tasks token requires recoverable auth", error)
                val recoveryIntent = error.intent
                if (recoveryIntent != null) {
                    uiState = uiState.copy(isAuthorizing = true, message = "Confirm Google Tasks access")
                    launchGoogleSignIn(recoveryIntent)
                } else {
                    uiState = uiState.copy(
                        isAuthorizing = false,
                        message = "Google Tasks access needs confirmation, but no recovery screen was returned",
                    )
                }
            } else {
                Log.w(TAG, "Google Tasks token failed", error)
                uiState = uiState.copy(
                    isAuthorizing = false,
                    message = error.userMessage("Could not authorize Google Tasks"),
                )
            }
        }
    }

    private suspend fun loadTaskListsAndTasks(accessToken: String, preferredTaskListId: String?) {
        uiState = uiState.copy(isLoading = true, message = null)

        runCatching {
            api.listTaskLists(accessToken)
        }.onSuccess { taskLists ->
            val selectedId = preferredTaskListId
                ?.takeIf { candidate -> taskLists.any { it.id == candidate } }
                ?: taskLists.firstOrNull()?.id

            uiState = uiState.copy(
                isLoading = selectedId != null,
                taskLists = taskLists,
                selectedTaskListId = selectedId,
                isShowingCompleted = false,
                tasks = if (selectedId == uiState.selectedTaskListId) uiState.tasks else emptyList(),
                message = if (taskLists.isEmpty()) "No Google Tasks lists found" else null,
            )
            cache.write(taskLists, selectedId, uiState.tasks)

            if (selectedId != null) {
                loadTasks(accessToken, selectedId)
            }
        }.onFailure { error ->
            uiState = uiState.copy(
                isLoading = false,
                message = error.userMessage("Could not load task lists"),
            )
        }
    }

    private suspend fun loadTasks(accessToken: String, taskListId: String) {
        uiState = uiState.copy(isLoading = true, message = null)

        runCatching {
            api.listTasks(accessToken, taskListId)
        }.onSuccess { tasks ->
            uiState = uiState.copy(
                isLoading = false,
                tasks = tasks,
                message = if (tasks.isEmpty()) "No tasks in this list" else null,
            )
            cache.write(uiState.taskLists, taskListId, tasks)
        }.onFailure { error ->
            uiState = uiState.copy(
                isLoading = false,
                message = error.userMessage("Could not load tasks"),
            )
        }
    }

    private suspend fun loadCompletedTasks(accessToken: String, taskListId: String) {
        uiState = uiState.copy(isLoading = true, message = null)

        runCatching {
            api.listCompletedTasks(accessToken, taskListId)
        }.onSuccess { tasks ->
            uiState = uiState.copy(
                isLoading = false,
                tasks = tasks,
                message = if (tasks.isEmpty()) "No completed tasks" else null,
            )
        }.onFailure { error ->
            uiState = uiState.copy(
                isLoading = false,
                message = error.userMessage("Could not load completed tasks"),
            )
        }
    }

    private fun googleSignInOptions(): GoogleSignInOptions =
        GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .requestProfile()
            .requestScopes(Scope(GOOGLE_TASKS_SCOPE))
            .build()

    private fun Throwable.userMessage(prefix: String): String {
        if (this is GoogleAuthException && message.isNullOrBlank()) return prefix
        return message?.takeIf { it.isNotBlank() }?.let { "$prefix: $it" } ?: prefix
    }

    private fun Throwable.signInMessage(): String =
        if (this is ApiException) {
            "Google login failed: ${GoogleSignInStatusCodes.getStatusCodeString(statusCode)} ($statusCode)"
        } else {
            userMessage("Google login failed")
        }

    private companion object {
        const val TAG = "WearTasksAuth"
    }
}
