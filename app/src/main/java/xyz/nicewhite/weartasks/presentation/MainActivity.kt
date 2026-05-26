package xyz.nicewhite.weartasks.presentation

import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.CheckboxButton
import androidx.wear.compose.material3.CheckboxButtonDefaults
import androidx.wear.compose.material3.CompactButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import xyz.nicewhite.weartasks.data.GoogleTask
import xyz.nicewhite.weartasks.presentation.theme.WearTasksTheme

class MainActivity : ComponentActivity() {
    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var controller: TasksController

    private val googleSignInLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        controller.handleGoogleSignInResult(result.resultCode, result.data)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        controller = TasksController(
            context = this,
            scope = activityScope,
            launchGoogleSignIn = googleSignInLauncher::launch,
        )

        setContent {
            WearTasksTheme {
                var uiState by remember { mutableStateOf(controller.uiState) }

                DisposableEffect(controller) {
                    controller.onStateChanged = { uiState = it }
                    onDispose { controller.onStateChanged = null }
                }

                TasksScreen(
                    state = uiState,
                    onLogin = controller::connect,
                    onRefresh = controller::refresh,
                    onShowCompleted = controller::showCompletedView,
                    onBackToActive = controller::showActiveView,
                    onSignOut = controller::disconnect,
                    onAddTask = controller::addTask,
                    onToggleTask = controller::toggleTask,
                )
            }
        }
    }

    override fun onDestroy() {
        activityScope.cancel()
        super.onDestroy()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TasksScreen(
    state: TasksUiState,
    onLogin: () -> Unit,
    onRefresh: () -> Unit,
    onShowCompleted: () -> Unit,
    onBackToActive: () -> Unit,
    onSignOut: () -> Unit,
    onAddTask: (String?) -> Unit,
    onToggleTask: (GoogleTask) -> Unit,
) {
    val listState = rememberTransformingLazyColumnState()
    val configuration = LocalConfiguration.current
    val isRound = configuration.isScreenRound
    val locale = remember(configuration) { Locale.getDefault() }
    val today = remember { LocalDate.now() }
    val pullToRefreshState = rememberPullToRefreshState()
    val colors = taskColors()
    var showAddField by remember { mutableStateOf(false) }
    var draftTitle by remember { mutableStateOf("") }

    fun submitTask() {
        val title = draftTitle.trim()
        if (title.isNotEmpty()) {
            draftTitle = ""
            showAddField = false
            onAddTask(title)
        }
    }

    LaunchedEffect(state.selectedTaskListId) {
        listState.scrollToItem(0)
    }

    LaunchedEffect(state.isShowingCompleted) {
        showAddField = false
        draftTitle = ""
        listState.scrollToItem(0)
    }

    LaunchedEffect(state.isShowingCompleted, state.tasks.firstOrNull()?.id) {
        if (state.isShowingCompleted) {
            listState.scrollToItem(0)
        }
    }

    BackHandler(enabled = state.isShowingCompleted) {
        onBackToActive()
    }

    Box(
        modifier = Modifier.fillMaxSize().background(Color.Black),
    ) {
        if (!state.isSignedIn) {
            LoginScreen(
                isAuthorizing = state.isAuthorizing,
                message = state.message,
                colors = colors,
                onLogin = onLogin,
            )
            return@Box
        }

        val rows = remember(state.tasks, today, locale) {
            state.tasks.toTaskListRows(today, locale)
        }

        PullToRefreshBox(
            isRefreshing = state.isLoading,
            onRefresh = onRefresh,
            state = pullToRefreshState,
            modifier = Modifier.fillMaxSize(),
            indicator = {
                PullToRefreshDefaults.Indicator(
                    state = pullToRefreshState,
                    isRefreshing = state.isLoading,
                    modifier = Modifier.align(Alignment.TopCenter),
                    containerColor = colors.surface,
                    color = colors.primary,
                )
            },
        ) {
            TransformingLazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = if (isRound) 24.dp else 16.dp,
                    top = if (isRound) 16.dp else 12.dp,
                    end = if (isRound) 24.dp else 16.dp,
                    bottom = if (isRound) 28.dp else 18.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                if (!state.isShowingCompleted) {
                    item("add") {
                        AddTaskArea(
                            showField = showAddField,
                            draftTitle = draftTitle,
                            isLoading = state.isLoading,
                            colors = colors,
                            onShowField = { showAddField = true },
                            onDraftChange = { draftTitle = it },
                            onSubmit = ::submitTask,
                        )
                    }
                }

                items(
                    items = rows,
                    key = { row -> "${row.task.id}-${row.isSubtask}" },
                    contentType = { row -> if (row.isSubtask) "subtask" else "task" },
                ) { row ->
                    TaskRow(
                        title = row.title,
                        subtitle = row.subtitle,
                        isCompleted = row.isCompleted,
                        isSubtask = row.isSubtask,
                        isUpdating = row.task.id in state.updatingTaskIds,
                        colors = colors,
                        onClick = { onToggleTask(row.task) },
                    )
                }

                if (rows.isEmpty() && !state.isLoading) {
                    item("empty") {
                        MutedMessage(if (state.isShowingCompleted) "No completed tasks" else "No tasks", colors)
                    }
                }

                state.message?.let { message ->
                    item("message") {
                        MutedMessage(message, colors)
                    }
                }

                item("actions") {
                    BottomActions(
                        isShowingCompleted = state.isShowingCompleted,
                        isLoading = state.isLoading,
                        colors = colors,
                        onShowCompleted = onShowCompleted,
                        onSignOut = onSignOut,
                    )
                }
            }
        }
    }
}

@Composable
private fun LoginScreen(
    isAuthorizing: Boolean,
    message: String?,
    colors: TaskColors,
    onLogin: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = "WearTasks",
            color = colors.onBackground,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(12.dp))
        PrimaryActionButton(
            text = if (isAuthorizing) "Opening Google..." else "Login with Google",
            enabled = !isAuthorizing,
            colors = colors,
            onClick = onLogin,
        )
        if (!message.isNullOrBlank()) {
            Spacer(Modifier.height(10.dp))
            MutedMessage(message, colors)
        }
    }
}

@Composable
private fun AddTaskArea(
    showField: Boolean,
    draftTitle: String,
    isLoading: Boolean,
    colors: TaskColors,
    onShowField: () -> Unit,
    onDraftChange: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Button(
            onClick = { if (showField) onSubmit() else onShowField() },
            enabled = !isLoading,
            modifier = Modifier.width(82.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.primary,
                contentColor = colors.onPrimary,
            ),
        ) {
            Text(
                text = "+",
                fontSize = 26.sp,
                fontWeight = FontWeight.Medium,
            )
        }

        if (showField) {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(colors.surface)
                    .padding(start = 18.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicTextField(
                    value = draftTitle,
                    onValueChange = onDraftChange,
                    singleLine = true,
                    textStyle = TextStyle(
                        color = colors.onSurface,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { onSubmit() }),
                    cursorBrush = SolidColor(colors.primary),
                    modifier = Modifier.weight(1f),
                    decorationBox = { innerTextField ->
                        if (draftTitle.isBlank()) {
                            Text(
                                text = "New task",
                                color = colors.onSurfaceVariant,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        innerTextField()
                    },
                )
                Spacer(Modifier.width(8.dp))
                SecondaryActionButton("Add", colors, enabled = !isLoading, onClick = onSubmit)
            }
        }
    }
}

@Composable
private fun TaskRow(
    title: String,
    subtitle: String?,
    isCompleted: Boolean,
    isSubtask: Boolean,
    isUpdating: Boolean,
    colors: TaskColors,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth(),
        contentAlignment = if (isSubtask) Alignment.CenterEnd else Alignment.Center,
    ) {
        CheckboxButton(
            checked = isCompleted,
            onCheckedChange = { onClick() },
            enabled = !isUpdating,
            modifier = Modifier
                .fillMaxWidth(if (isSubtask) 0.86f else 1f)
                .heightIn(min = if (isSubtask) 42.dp else 54.dp),
            colors = CheckboxButtonDefaults.checkboxButtonColors(
                checkedContainerColor = colors.completedSurface,
                checkedContentColor = colors.onSurfaceVariant,
                checkedSecondaryContentColor = colors.onSurfaceVariant,
                checkedBoxColor = colors.primary,
                checkedCheckmarkColor = colors.onPrimary,
                uncheckedContainerColor = if (isSubtask) colors.subtaskSurface else colors.surface,
                uncheckedContentColor = colors.onSurface,
                uncheckedSecondaryContentColor = colors.primary,
                uncheckedBoxColor = colors.primary,
                disabledCheckedContainerColor = colors.completedSurface,
                disabledCheckedContentColor = colors.onSurfaceVariant,
                disabledUncheckedContainerColor = if (isSubtask) colors.subtaskSurface else colors.surface,
                disabledUncheckedContentColor = colors.onSurfaceVariant,
            ),
            contentPadding = PaddingValues(
                start = if (isSubtask) 13.dp else 18.dp,
                top = if (isSubtask) 7.dp else 9.dp,
                end = if (isSubtask) 13.dp else 18.dp,
                bottom = if (isSubtask) 7.dp else 9.dp,
            ),
            secondaryLabel = subtitle?.let { text ->
                {
                    Text(
                        text = text,
                        color = colors.primary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
            label = {
                Text(
                    text = title,
                    color = if (isCompleted) colors.onSurfaceVariant else colors.onSurface,
                    fontSize = if (isSubtask) 11.sp else 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    textDecoration = if (isCompleted) {
                        TextDecoration.LineThrough
                    } else {
                        TextDecoration.None
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            },
        )
    }
}

@Composable
private fun BottomActions(
    isShowingCompleted: Boolean,
    isLoading: Boolean,
    colors: TaskColors,
    onShowCompleted: () -> Unit,
    onSignOut: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        if (!isShowingCompleted) {
            SecondaryActionButton(
                text = "Completed",
                colors = colors,
                enabled = !isLoading,
                onClick = onShowCompleted,
            )
        }
        SecondaryActionButton("Sign out", colors, onClick = onSignOut)
    }
}

@Composable
private fun PrimaryActionButton(
    text: String,
    enabled: Boolean = true,
    colors: TaskColors,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.primary,
            contentColor = colors.onPrimary,
        ),
    ) {
        Text(
            text = text,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SecondaryActionButton(
    text: String,
    colors: TaskColors,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    CompactButton(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = colors.surface,
            contentColor = colors.onSurface,
        ),
        label = {
            Text(
                text = text,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
    )
}

@Composable
private fun MutedMessage(text: String, colors: TaskColors) {
    Text(
        text = text,
        color = colors.onSurfaceVariant,
        fontSize = 10.sp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 4.dp),
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun taskColors(): TaskColors {
    val materialPrimary = MaterialTheme.colorScheme.primary
    return remember(materialPrimary) {
        val primary = materialPrimary.let { color ->
            if (color.luminance() < 0.35f) Color(0xFFAFCBFF) else color
        }
        TaskColors(
            onBackground = Color.White,
            surface = Color(0xFF20242B),
            onSurface = Color.White,
            onSurfaceVariant = Color(0xFFBCC6D6),
            subtaskSurface = Color(0xFF171B21),
            completedSurface = Color(0xFF17202A),
            primary = primary,
            onPrimary = if (primary.luminance() > 0.55f) Color(0xFF10233F) else Color.White,
        )
    }
}

@Immutable
private data class TaskColors(
    val onBackground: Color,
    val surface: Color,
    val onSurface: Color,
    val onSurfaceVariant: Color,
    val subtaskSurface: Color,
    val completedSurface: Color,
    val primary: Color,
    val onPrimary: Color,
)

@Immutable
private data class TaskListRow(
    val task: GoogleTask,
    val title: String,
    val subtitle: String?,
    val isCompleted: Boolean,
    val isSubtask: Boolean,
)

private fun List<GoogleTask>.toTaskListRows(today: LocalDate, locale: Locale): List<TaskListRow> {
    val subtasksByParent = LinkedHashMap<String, MutableList<GoogleTask>>()
    val topLevelTasks = ArrayList<GoogleTask>(size)

    for (task in this) {
        val parent = task.parent
        if (parent == null) {
            topLevelTasks += task
        } else {
            subtasksByParent.getOrPut(parent) { mutableListOf() } += task
        }
    }

    val parentIds = topLevelTasks.mapTo(HashSet(topLevelTasks.size)) { it.id }
    return buildList(size) {
        topLevelTasks.forEach { task ->
            add(task.toTaskListRow(isSubtask = false, today = today, locale = locale))
            subtasksByParent[task.id].orEmpty().forEach { subtask ->
                add(subtask.toTaskListRow(isSubtask = true, today = today, locale = locale))
            }
        }

        subtasksByParent.forEach { (parentId, orphanedSubtasks) ->
            if (parentId !in parentIds) {
                orphanedSubtasks.forEach { orphan ->
                    add(orphan.toTaskListRow(isSubtask = true, today = today, locale = locale))
                }
            }
        }
    }
}

private fun GoogleTask.toTaskListRow(isSubtask: Boolean, today: LocalDate, locale: Locale): TaskListRow =
    TaskListRow(
        task = this,
        title = title,
        subtitle = subtitle(today, locale),
        isCompleted = isCompleted,
        isSubtask = isSubtask,
    )

private fun GoogleTask.subtitle(today: LocalDate, locale: Locale): String? =
    due?.let { formatDueDate(it, today, locale) } ?: notes

private fun formatDueDate(due: String, today: LocalDate, locale: Locale): String? {
    val dueDate = runCatching { OffsetDateTime.parse(due).toLocalDate() }.getOrNull() ?: return null
    val language = locale.language
    return when (dueDate) {
        today -> if (language == "zh") "今天" else "Today"
        today.plusDays(1) -> if (language == "zh") "明天" else "Tomorrow"
        else -> {
            val pattern = if (language == "zh") "M月d日" else "MMM d"
            dueDate.format(DateTimeFormatter.ofPattern(pattern, locale))
        }
    }
}
