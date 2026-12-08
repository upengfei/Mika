package com.wangzan101.mika.ui

import androidx.compose.runtime.key
import com.wangzan101.mika.ui.components.PageIntro
import com.wangzan101.mika.ui.components.FoldContent
import com.wangzan101.mika.ui.components.PageEnter
import android.content.Context
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.imePadding
import com.wangzan101.mika.core.record.RunSummary
import com.wangzan101.mika.testworkspace.TestCaseDraft
import com.wangzan101.mika.testworkspace.TestCaseRevision
import com.wangzan101.mika.testworkspace.TestRunEnvironment
import com.wangzan101.mika.testworkspace.TestRunMode
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.wangzan101.mika.R
import com.wangzan101.mika.cap.phone.a11y.launchableApps
import com.wangzan101.mika.core.automation.TestModelPolicy
import com.wangzan101.mika.core.automation.TestAssertionKind
import com.wangzan101.mika.core.automation.TestAssertionSpec
import com.wangzan101.mika.core.automation.TestStepSpec
import com.wangzan101.mika.core.automation.TestTaskContract
import com.wangzan101.mika.core.automation.TestTaskContracts
import com.wangzan101.mika.core.automation.TestTaskFormat
import com.wangzan101.mika.record.RunStore
import com.wangzan101.mika.testworkspace.TestCaseReplayStatus
import com.wangzan101.mika.testworkspace.TestCaseReplayState
import com.wangzan101.mika.testworkspace.rememberTestCaseReplayStates
import com.wangzan101.mika.testworkspace.testRunResult
import com.wangzan101.mika.testworkspace.displayTestGoal
import com.wangzan101.mika.testworkspace.displayTestText
import com.wangzan101.mika.testworkspace.ManagedTestCase
import com.wangzan101.mika.testworkspace.TestCaseImportPolicy
import com.wangzan101.mika.testworkspace.TestCaseProject
import com.wangzan101.mika.testworkspace.TestCaseRepository
import com.wangzan101.mika.testworkspace.TestCaseSuite
import com.wangzan101.mika.testworkspace.TestExecutionService
import com.wangzan101.mika.testworkspace.TestRunRepository
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.ButtonSize
import com.wangzan101.mika.ui.components.EmptyNote
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.MikaSwitch
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.StateCard
import com.wangzan101.mika.ui.components.SubPage
import com.wangzan101.mika.ui.components.TileTone
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.wangzan101.mika.task.TriggerRuntime
import com.wangzan101.mika.task.TaskCenterState
import com.wangzan101.mika.task.TaskService
import com.wangzan101.mika.takeover.TakeoverQueue
import com.wangzan101.mika.testworkspace.DEFAULT_EXPLORATION_STEP_LIMIT
import com.wangzan101.mika.testworkspace.EXPLORATION_STEP_LIMIT_RANGE

private enum class TestWorkspaceSection { Projects, Suites, Cases, History, Reports }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TestWorkspaceScreen(
    context: Context,
    taskState: TaskCenterState,
    takeoverQueue: TakeoverQueue,
    phoneReady: Boolean,
    modelReady: Boolean,
    requestedExploration: String?,
    onExplorationOpened: () -> Unit,
    onBack: () -> Unit,
    onChat: () -> Unit,
    onSettings: () -> Unit,
    onModels: () -> Unit,
    onPhoneSetup: () -> Unit,
    onRunTimeline: (String) -> Unit,
    onPlans: () -> Unit = {},
    initialReportId: String? = null,
) {
    var section by rememberSaveable { mutableStateOf<TestWorkspaceSection?>(null) }
    var reportId by rememberSaveable(initialReportId) { mutableStateOf(initialReportId) }
    var observedExecution by rememberSaveable { mutableStateOf<String?>(null) }
    fun back() {
        when {
            observedExecution != null -> observedExecution = null
            initialReportId != null -> onBack()
            reportId != null -> reportId = null
            section != null -> section = null
            else -> onBack()
        }
    }
    BackHandler(section != null || reportId != null || observedExecution != null, onBack = ::back)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val activeTasks by taskState.runs.collectAsState()
    val hasActiveTask = activeTasks.isNotEmpty()
    val repository = remember(context) { TestCaseRepository.shared(context) }
    val runRepository = remember(context) {
        TestRunRepository(RunStore(context), File(context.filesDir, "test-reports"), repository::execution)
    }
    val observedTasks = remember(activeTasks, runRepository) {
        activeTasks.mapNotNull { task ->
            runRepository.identity(task.goal)?.takeIf { it.mode != null }?.executionId?.let { it to task }
        }.toMap()
    }
    fun isRunning(run: RunSummary): Boolean = taskState.runs.value.any { task ->
        task.runId.value == run.id || (task.runId.value == null && task.goal == run.goal)
    }
    fun stop(executionId: String) {
        taskState.runs.value.firstOrNull { runRepository.identity(it.goal)?.executionId == executionId }
            ?.let { TaskService.cancel(context, it.key) }
    }
    val executor = remember(context) { TestExecutionService(context) }
    val scope = rememberCoroutineScope()
    var projects by remember { mutableStateOf(repository.projects()) }
    var selectedProjectId by rememberSaveable {
        mutableStateOf(projects.firstOrNull()?.id ?: TestCaseRepository.DEFAULT_PROJECT)
    }
    var suites by remember { mutableStateOf(repository.suites(selectedProjectId)) }
    var selectedSuiteId by rememberSaveable { mutableStateOf<String?>(null) }
    var cases by remember { mutableStateOf(repository.search(projectId = selectedProjectId)) }
    val replayStates = rememberTestCaseReplayStates(if (section == TestWorkspaceSection.Cases) cases else emptyList())
    var runs by remember(initialReportId) { mutableStateOf(if (initialReportId == null) runRepository.testRuns() else emptyList()) }
    var loadingScheduledReport by remember(initialReportId) { mutableStateOf(initialReportId != null) }
    LaunchedEffect(initialReportId) {
        if (initialReportId != null) {
            runs = withContext(Dispatchers.IO) { listOfNotNull(runRepository.finishedRun(initialReportId)) }
            loadingScheduledReport = false
        }
    }
    var pendingRunDelete by rememberSaveable { mutableStateOf<String?>(null) }
    var deletingRun by remember { mutableStateOf(false) }
    var runDeleteError by remember { mutableStateOf<Int?>(null) }
    var historyRevision by remember { mutableStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var showArchived by rememberSaveable { mutableStateOf(false) }
    var showArchivedProjects by remember { mutableStateOf(false) }
    var expandedCaseId by rememberSaveable { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var suiteMenu by remember { mutableStateOf(false) }
    var projectEditorOpen by remember { mutableStateOf(false) }
    var projectEditorId by remember { mutableStateOf<String?>(null) }
    var projectEditorName by remember { mutableStateOf("") }
    var projectEditorDescription by remember { mutableStateOf("") }
    var projectEditorTargetApp by remember { mutableStateOf("") }
    var pendingProjectDelete by remember { mutableStateOf<String?>(null) }
    var suiteEditorId by remember { mutableStateOf<String?>(null) }
    var suiteEditorName by remember { mutableStateOf("") }
    var pendingSuiteDelete by remember { mutableStateOf<String?>(null) }
    var editorId by remember { mutableStateOf<String?>(null) }
    var editorOpen by remember { mutableStateOf(false) }
    var editorName by remember { mutableStateOf("") }
    var editorCommand by remember { mutableStateOf("") }
    var editorTargetApp by remember { mutableStateOf("") }
    var editorSuiteName by remember { mutableStateOf("") }
    var editorLabels by remember { mutableStateOf("") }
    var editorAssertions by remember { mutableStateOf<List<TestAssertionSpec>>(emptyList()) }
    var pendingImport by remember { mutableStateOf<TestTaskContract?>(null) }
    var pendingDelete by remember { mutableStateOf<String?>(null) }
    var pendingMove by remember { mutableStateOf<ManagedTestCase?>(null) }
    var moveProjectId by remember { mutableStateOf("") }
    var moveSuiteId by remember { mutableStateOf("") }
    var pendingSuiteRun by remember { mutableStateOf<List<ManagedTestCase>?>(null) }
    var historyProjectFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingExport by remember { mutableStateOf("") }
    var pendingExportName by remember { mutableStateOf("") }
    var pendingReportFile by remember { mutableStateOf<File?>(null) }
    var chatRecommendations by remember { mutableStateOf(TestWorkspacePreferences.chatRecommendations(context)) }

    fun refreshCases() {
        projects = repository.projects()
        suites = repository.suites(selectedProjectId)
        val found = repository.search(projectId = selectedProjectId, suiteId = selectedSuiteId, query = query)
            .filter { it.archived == showArchived }
        cases = if (selectedSuiteId != null && !showArchived) {
            val order = repository.orderedCases(selectedProjectId, selectedSuiteId!!).mapIndexed { index, case -> case.id to index }.toMap()
            found.sortedBy { order[it.id] ?: Int.MAX_VALUE }
        } else found
    }

    var pendingRevision by remember { mutableStateOf<Pair<ManagedTestCase, TestCaseRevision>?>(null) }
    var explorationOpen by rememberSaveable { mutableStateOf(false) }
    var explorationGoal by rememberSaveable { mutableStateOf("") }
    var explorationTarget by rememberSaveable { mutableStateOf("") }
    var explorationFallbackTarget by rememberSaveable { mutableStateOf("") }
    var explorationLimitInput by rememberSaveable { mutableStateOf(DEFAULT_EXPLORATION_STEP_LIMIT.toString()) }
    var explorationPickerOpen by rememberSaveable { mutableStateOf(false) }
    var explorationScan by remember { mutableStateOf(0) }
    var explorationApps by remember { mutableStateOf<Result<List<Pair<String, String>>>?>(null) }
    LaunchedEffect(context, explorationOpen, explorationScan) {
        explorationApps = null
        if (explorationOpen) {
            explorationApps = withContext(Dispatchers.IO) {
                runCatching { launchableApps(context.packageManager, context.packageName) }
            }
        }
    }
    var awaitingExecution by rememberSaveable { mutableStateOf<String?>(null) }
    var reviewDraft by remember { mutableStateOf<TestTaskContract?>(null) }
    var draftInitialText by remember { mutableStateOf("") }

    var batchRunning by remember { mutableStateOf(false) }
    val runActive = hasActiveTask || awaitingExecution != null || batchRunning
    val selectedProject = projects.firstOrNull { it.id == selectedProjectId }
    fun selectProject(id: String) {
        selectedProjectId = id
        selectedSuiteId = null
        query = ""
        expandedCaseId = null
        showArchived = false
        historyProjectFilter = id
        refreshCases()
    }

    fun observe(executionId: String) {
        reportId = null
        section = TestWorkspaceSection.History
        observedExecution = executionId
        error = null
    }

    fun startRun(contract: TestTaskContract, case: ManagedTestCase?, version: Int, mode: TestRunMode, explorationStepLimit: Int? = null) {
        runCatching {
            val environment = TestRunEnvironment.read(context, contract.targetApp)
            require(environment.appVersion != null) { "请先安装指定的测试 App。" }
            executor.start(contract, caseId = case?.id ?: contract.id, caseVersion = version, mode = mode,
                explorationStepLimit = explorationStepLimit) { receipt ->
                if (case == null) {
                    repository.recordExploration(selectedProjectId, contract, receipt, environment)
                } else {
                    repository.recordExecution(case.id, version, receipt.executionId, receipt.startedAtMs, environment, mode,
                        explorationStepLimit = receipt.explorationStepLimit)
                }
            }
        }.onSuccess { receipt ->
            error = null
            pendingRevision = null
            explorationOpen = false
            historyProjectFilter = case?.projectId ?: selectedProjectId
            runs = runRepository.testRuns()
            reportId = null
            section = TestWorkspaceSection.History
            awaitingExecution = receipt.executionId
            observe(receipt.executionId)
        }.onFailure { error = it.message ?: "无法开始测试" }
    }

    fun openExploration(goal: String = "", target: String? = null) {
        explorationGoal = goal
        explorationTarget = target ?: TestWorkspacePreferences.lastExplorationApp(context).orEmpty()
        explorationFallbackTarget = if (target == null) selectedProject?.targetApp.orEmpty() else ""
        explorationLimitInput = DEFAULT_EXPLORATION_STEP_LIMIT.toString()
        explorationApps = null
        explorationPickerOpen = false
        error = null
        explorationOpen = true
    }

    LaunchedEffect(Unit) {
        if (selectedProjectId !in projects.map { it.id }) {
            selectedProjectId = projects.firstOrNull()?.id ?: TestCaseRepository.DEFAULT_PROJECT
            selectedSuiteId = null
        }
        refreshCases()
    }
    LaunchedEffect(requestedExploration) {
        requestedExploration?.let { id ->
            explorationOpen = false
            repository.execution(id)?.let { historyProjectFilter = it.projectId }
            observe(id)
            onExplorationOpened()
        }
    }
    LaunchedEffect(section, awaitingExecution, observedExecution, activeTasks, batchRunning, historyRevision) {
        val execution = awaitingExecution
        val observing = observedExecution
        val revision = historyRevision
        if (execution == null && observing == null && section != null &&
            section != TestWorkspaceSection.History && section != TestWorkspaceSection.Reports) return@LaunchedEffect
        val deadline = System.currentTimeMillis() + 20_000
        do {
            val latest = withContext(Dispatchers.IO) { runRepository.testRuns() }
            if (revision != historyRevision) return@LaunchedEffect
            runs = latest
            if (observing != null && observedExecution == observing) {
                val mine = runs.firstOrNull { runRepository.identity(it.goal)?.executionId == observing }
                if (mine?.endedAtMs != null) {
                    observedExecution = null
                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) reportId = mine.id
                    if (awaitingExecution == observing) awaitingExecution = null
                    break
                }
                if (observedTasks[observing] == null && System.currentTimeMillis() >= deadline) {
                    observedExecution = null
                    if (awaitingExecution == observing) awaitingExecution = null
                    error = if (mine == null) "未收到测试运行记录，请检查设备与模型设置。" else "测试已中断，可以在运行记录中查看已采集的信息。"
                    break
                }
            }
            if (execution != null) {
                val mine = runs.firstOrNull { runRepository.identity(it.goal)?.executionId == execution }
                val isExploration = repository.execution(execution)?.mode == TestRunMode.Exploration
                if (mine?.endedAtMs != null) {
                    awaitingExecution = null
                    if (!isExploration && observedExecution == null) reportId = mine.id
                    break
                }
                val taskStillRunning = if (isExploration) observedTasks[execution] != null else hasActiveTask
                if (!taskStillRunning && System.currentTimeMillis() >= deadline) {
                    awaitingExecution = null
                    error = "未收到测试运行记录，请检查设备与模型设置。"
                    break
                }
            }
            delay(1_000)
        } while (execution != null || observing != null || hasActiveTask || batchRunning)
    }

    fun beginEdit(record: ManagedTestCase?) {
        editorOpen = true
        editorId = record?.id
        editorName = record?.current?.contract?.name.orEmpty()
        editorCommand = record?.current?.contract?.command.orEmpty()
        editorAssertions = record?.current?.contract?.assertions.orEmpty()
        editorTargetApp = record?.current?.contract?.targetApp.orEmpty()
        editorSuiteName = record?.let { repository.suites(it.projectId).firstOrNull { suite -> suite.id == it.suiteId }?.name }.orEmpty()
        editorLabels = record?.labels?.joinToString(", ").orEmpty()
        error = null
    }

    fun importSuiteId(): String = selectedSuiteId ?: suites.firstOrNull()?.id ?: repository.createSuite(selectedProjectId, "General").id

    val importFile = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { TestTaskContracts.parse(it.readText()) }
                ?: error("empty file")
        }.onSuccess { importedContract ->
            val contract = importedContract.copy(targetApp = importedContract.targetApp ?: repository.project(selectedProjectId)?.targetApp)
            error = null
            if (repository.case(contract.id) == null) {
                repository.importCase(contract, TestCaseImportPolicy.REQUIRE_CHOICE, selectedProjectId, importSuiteId())
                refreshCases()
            } else pendingImport = contract
        }.onFailure { error = it.message ?: context.getString(R.string.test_workspace_import_failed) }
    }
    val exportJson = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let { context.contentResolver.openOutputStream(it)?.bufferedWriter()?.use { writer -> writer.write(pendingExport) } }
    }
    val exportYaml = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/yaml")) { uri ->
        uri?.let { context.contentResolver.openOutputStream(it)?.bufferedWriter()?.use { writer -> writer.write(pendingExport) } }
    }
    val exportHtmlReport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/html")) { uri ->
        val source = pendingReportFile
        if (uri != null && source != null) context.contentResolver.openOutputStream(uri)?.use { output -> source.inputStream().use { it.copyTo(output) } }
        pendingReportFile = null
    }
    val exportZipReport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val source = pendingReportFile
        if (uri != null && source != null) context.contentResolver.openOutputStream(uri)?.use { output -> source.inputStream().use { it.copyTo(output) } }
        pendingReportFile = null
    }
    val exportPdfReport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val source = pendingReportFile
        if (uri != null && source != null) context.contentResolver.openOutputStream(uri)?.use { output -> source.inputStream().use { it.copyTo(output) } }
        pendingReportFile = null
    }

    observedExecution?.let { id ->
        val snapshot = remember(id) { repository.execution(id) }
        key(id) {
            ExplorationObservationScreen(snapshot, observedTasks[id], takeoverQueue, onBack = ::back)
        }
        return
    }

    val pageTitle = when (section) {
        TestWorkspaceSection.Projects -> stringResource(R.string.test_workspace_project)
        TestWorkspaceSection.Suites -> stringResource(R.string.test_workspace_suite)
        TestWorkspaceSection.Cases -> stringResource(R.string.test_workspace_cases)
        TestWorkspaceSection.History -> stringResource(R.string.mp_home_history)
        TestWorkspaceSection.Reports -> stringResource(R.string.mp_home_reports)
        null -> stringResource(R.string.drawer_test_workspace)
    }
    val openedReport = runs.firstOrNull { it.id == reportId }
    fun requestRunDelete(id: String) {
        runDeleteError = null
        pendingRunDelete = id
    }
    PageEnter(section to reportId) {
    SubPage(
        if (openedReport == null && initialReportId == null) pageTitle else stringResource(R.string.mp_home_report),
        onBack = if (section == null && reportId == null) null else ::back,
        modifier = Modifier.imePadding(),
        right = if (section == null && reportId == null) ({
            TextButton(onClick = onSettings) { Text(stringResource(R.string.mp_home_settings)) }
        }) else null,
    ) {
        val intro = when {
            openedReport != null -> R.string.shike_intro_report
            initialReportId != null -> null
            else -> when (section) {
                TestWorkspaceSection.Projects -> R.string.shike_intro_projects
                TestWorkspaceSection.Suites -> R.string.shike_intro_suites
                TestWorkspaceSection.Cases -> R.string.shike_intro_cases
                TestWorkspaceSection.History -> R.string.shike_intro_history
                TestWorkspaceSection.Reports -> R.string.shike_intro_reports
                null -> R.string.shike_intro_workspace
            }
        }
        intro?.let { PageIntro(stringResource(it)) }
        if (openedReport != null) {
            val identity = runRepository.identity(openedReport.goal)
            val snapshot = identity?.executionId?.let(repository::execution)
            val original = identity?.caseId?.let(repository::case)
            val revision = original?.revisions?.firstOrNull { it.version == identity?.caseVersion }
            val evidence = remember(openedReport) { runRepository.failureEvidence(openedReport.id) }
            WorkspaceReport(
                openedReport, snapshot?.contract?.name ?: original?.current?.contract?.name,
                snapshot?.environment ?: runRepository.environment(openedReport),
                identity?.caseVersion?.takeUnless { identity.mode == TestRunMode.Exploration && original == null },
                remember(openedReport) { runRepository.assertions(openedReport.id) },
                evidence,
                onTimeline = { onRunTimeline(openedReport.id) },
                onRetest = if (initialReportId == null && original != null && revision != null && !original.archived && !runActive &&
                    repository.project(original.projectId)?.archived == false) ({
                    pendingRevision = original to revision
                    error = null
                }) else null,
                onExplore = if (initialReportId != null || runActive || identity?.mode != TestRunMode.Regression) null else ({
                    openExploration(snapshot?.contract?.command.orEmpty(), snapshot?.contract?.targetApp)
                }),
                onDraft = if (identity?.mode != TestRunMode.Exploration || openedReport.endedAtMs == null || snapshot == null) null else ({
                    reviewDraft = TestCaseDraft.fromExploration(snapshot.contract, runRepository.events(openedReport.id), "case-${UUID.randomUUID()}")
                    draftInitialText = ""
                    error = null
                    if (reviewDraft == null) error = "这次探索没有可保存的有效操作。"
                }),
            )
            if (!isRunning(openedReport)) {
                TextButton(onClick = { requestRunDelete(openedReport.id) }) {
                    Text(stringResource(R.string.mp_history_delete), color = MikaTheme.colors.bad)
                }
            }
            error?.let { Text(it, style = MikaType.Caption, color = MikaTheme.colors.bad) }
        } else if (initialReportId != null) {
            if (!loadingScheduledReport) EmptyNote(stringResource(R.string.mp_plan_report_unavailable))
        } else
        when (section) {
        null -> {
            GroupLabel(stringResource(R.string.mp_home_current_project))
            GroupCard {
                ProjectSelector(projects, selectedProjectId, ::selectProject)
                selectedProject?.targetApp?.let {
                    Text(it, Modifier.padding(start = 16.dp, bottom = 12.dp), style = MikaType.Caption, color = MikaTheme.colors.ink3)
                }
            }
            GroupLabel(stringResource(R.string.mp_home_prepare))
            GroupCard {
                ListRow(MikaIcons.Apps, stringResource(R.string.mp_home_manage_projects), first = true, onClick = { section = TestWorkspaceSection.Projects }) { RowChevron() }
                ListRow(MikaIcons.Lines, stringResource(R.string.mp_home_suites), onClick = { section = TestWorkspaceSection.Suites }) { RowChevron() }
                ListRow(MikaIcons.Check, stringResource(R.string.mp_home_cases), onClick = { refreshCases(); section = TestWorkspaceSection.Cases }) { RowChevron() }
            }
            GroupLabel(stringResource(R.string.mp_home_execute))
            MikaButton(stringResource(R.string.mp_home_explore), { openExploration() }, Modifier.fillMaxWidth(), size = ButtonSize.Medium,
                enabled = selectedProject != null && !runActive)
            TextButton(onClick = onPlans) { Text(stringResource(R.string.drawer_plans)) }
            TextButton(onClick = onPhoneSetup) {
                Text(stringResource(if (phoneReady) R.string.mp_home_phone_settings else R.string.mp_home_phone_setup))
            }
            if (!modelReady) TextButton(onClick = onModels) { Text(stringResource(R.string.mp_home_model_setup)) }
            GroupLabel(stringResource(R.string.mp_home_results))
            GroupCard {
                ListRow(MikaIcons.Clock, stringResource(R.string.mp_home_history), first = true, onClick = {
                    historyProjectFilter = selectedProjectId
                    section = TestWorkspaceSection.History
                }) { RowChevron() }
                ListRow(MikaIcons.Check, stringResource(R.string.mp_home_reports), onClick = {
                    historyProjectFilter = selectedProjectId
                    section = TestWorkspaceSection.Reports
                }) { RowChevron() }
            }
            TextButton(onClick = onChat) { Text(stringResource(R.string.mp_home_chat)) }
            GroupCard {
                ListRow(
                    null,
                    stringResource(R.string.test_workspace_chat_recommendations),
                    stringResource(R.string.test_workspace_chat_recommendations_subtitle),
                    first = true,
                ) {
                    MikaSwitch(chatRecommendations, { enabled ->
                        chatRecommendations = enabled
                        TestWorkspacePreferences.setChatRecommendations(context, enabled)
                    })
                }
            }
        }
        TestWorkspaceSection.Projects -> {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MikaButton(stringResource(R.string.test_workspace_new_project), onClick = {
                    projectEditorOpen = true; projectEditorId = null; projectEditorName = ""; projectEditorDescription = ""; projectEditorTargetApp = ""; error = null
                }, modifier = Modifier.weight(1f), size = ButtonSize.Medium)
                TextButton(onClick = { showArchivedProjects = !showArchivedProjects }) {
                    Text(if (showArchivedProjects) stringResource(R.string.test_workspace_show_active) else stringResource(R.string.test_workspace_show_archived))
                }
            }
            val visibleProjects = repository.projects(includeArchived = showArchivedProjects).filter { it.archived == showArchivedProjects }
            val knownTestRuns = runRepository.testRuns()
            GroupLabel(if (showArchivedProjects) stringResource(R.string.test_workspace_archived) else stringResource(R.string.test_workspace_project))
            if (visibleProjects.isEmpty()) EmptyNote(stringResource(R.string.test_workspace_no_projects))
            visibleProjects.forEach { project ->
                val projectCases = repository.search(projectId = project.id, includeArchived = true)
                val projectSuites = repository.suites(project.id)
                val projectRuns = projectCases.flatMap { repository.executions(it.id) }
                    .filter { it.projectId == project.id }
                    .mapNotNull { snapshot -> knownTestRuns.firstOrNull { runRepository.identity(it.goal)?.executionId == snapshot.executionId } }
                    .distinctBy { it.id }.sortedByDescending { it.startedAtMs }.take(5)
                GroupCard {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text(project.name, style = MikaType.BodyStrong, color = MikaTheme.colors.ink)
                        project.description.takeIf(String::isNotBlank)?.let { Text(it, Modifier.padding(top = 4.dp), style = MikaType.Caption, color = MikaTheme.colors.ink3) }
                        Text("${projectSuites.size} 个套件 · ${projectCases.count { !it.archived }} 个有效用例${project.targetApp?.let { " · $it" }.orEmpty()}", Modifier.padding(top = 6.dp), style = MikaType.Hint, color = MikaTheme.colors.ink3)
                        if (projectRuns.isNotEmpty()) {
                            GroupLabel("最近运行")
                            projectRuns.forEach { run ->
                                val result = run.judged ?: run.outcome ?: if (run.endedAtMs == null) "运行中" else "结果未知"
                                TextButton(onClick = { historyProjectFilter = project.id; runs = knownTestRuns; section = TestWorkspaceSection.Reports; reportId = run.id }) {
                                    Text("${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(run.startedAtMs))} · $result · 报告")
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!project.archived) TextButton(onClick = {
                                projectEditorOpen = true; projectEditorId = project.id; projectEditorName = project.name
                                projectEditorDescription = project.description; projectEditorTargetApp = project.targetApp.orEmpty(); error = null
                            }) { Text(stringResource(R.string.test_workspace_edit)) }
                            TextButton(enabled = !project.archived, onClick = { selectedProjectId = project.id; section = TestWorkspaceSection.Suites }) { Text("打开项目") }
                            TextButton(enabled = !project.archived && projectCases.any { !it.archived }, onClick = {
                                pendingSuiteRun = projectSuites.flatMap { repository.orderedCases(project.id, it.id) }
                            }) { Text("运行项目") }
                            if (project.id != TestCaseRepository.DEFAULT_PROJECT) {
                        TextButton(onClick = {
                                    runCatching {
                                        if (!project.archived) {
                                            val linked = repository.search(projectId = project.id, includeArchived = true)
                                            val activeScheduleIds = TriggerRuntime.list(context).filter { it.enabled }.mapTo(mutableSetOf()) { it.id }
                                            linked.map { "test-${it.id}" }.filter { it in activeScheduleIds }.forEach { id ->
                                                check(TriggerRuntime.setEnabled(context, id, false)) { "Could not pause test schedule $id" }
                                            }
                                        }
                                        repository.archiveProject(project.id, !project.archived)
                                        if (selectedProjectId == project.id && !project.archived) selectedProjectId = repository.projects().firstOrNull()?.id ?: TestCaseRepository.DEFAULT_PROJECT
                                        refreshCases()
                                    }.onFailure { error = it.message }
                                }) { Text(stringResource(if (project.archived) R.string.test_workspace_restore else R.string.test_workspace_archive)) }
                            if (project.archived) TextButton(onClick = { pendingProjectDelete = project.id }) { Text(stringResource(R.string.test_workspace_delete)) }
                            }
                        }
                    }
                }
            }
            error?.let { Text(it, Modifier.padding(top = 8.dp), style = MikaType.Caption, color = MikaTheme.colors.bad) }
        }
        TestWorkspaceSection.Suites -> {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ProjectSelector(
                    projects = projects,
                    selectedProjectId = selectedProjectId,
                    onSelect = ::selectProject,
                )
            MikaButton(stringResource(R.string.test_workspace_new_suite), onClick = { suiteEditorId = ""; suiteEditorName = ""; error = null }, size = ButtonSize.Small)
            }
            GroupLabel(stringResource(R.string.test_workspace_suite))
            val visibleSuites = repository.suites(selectedProjectId)
            if (visibleSuites.isEmpty()) EmptyNote(stringResource(R.string.test_workspace_no_suites))
            visibleSuites.forEach { suite ->
                val suiteCases = repository.orderedCases(selectedProjectId, suite.id)
                val suiteCaseCount = repository.search(projectId = selectedProjectId, suiteId = suite.id, includeArchived = true).size
                GroupCard {
                    Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) {
                            Text(suite.name, style = MikaType.BodyStrong, color = MikaTheme.colors.ink)
                            Text(stringResource(R.string.test_workspace_suite_case_count, suiteCaseCount), style = MikaType.Hint, color = MikaTheme.colors.ink3)
                        }
                        TextButton(onClick = { suiteEditorId = suite.id; suiteEditorName = suite.name; error = null }) { Text(stringResource(R.string.test_workspace_edit)) }
                        TextButton(enabled = suiteCases.isNotEmpty() && !runActive, onClick = { pendingSuiteRun = suiteCases }) { Text("运行整套") }
                        if (suite.id != TestCaseRepository.DEFAULT_SUITE) TextButton(enabled = suiteCaseCount == 0, onClick = { pendingSuiteDelete = suite.id }) { Text(stringResource(R.string.test_workspace_delete)) }
                    }
                }
            }
            error?.let { Text(it, Modifier.padding(top = 8.dp), style = MikaType.Caption, color = MikaTheme.colors.bad) }
        }
        TestWorkspaceSection.Cases -> {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    ProjectSelector(
                        projects = projects,
                        selectedProjectId = selectedProjectId,
                        onSelect = ::selectProject,
                    )
                }
                Column(Modifier.weight(1f)) {
                    TextButton(onClick = { suiteMenu = true }) {
                        Text("${stringResource(R.string.test_workspace_suite)}: ${suites.firstOrNull { it.id == selectedSuiteId }?.name ?: stringResource(R.string.test_workspace_all)} ▾")
                    }
                    DropdownMenu(expanded = suiteMenu, onDismissRequest = { suiteMenu = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.test_workspace_all)) }, onClick = {
                            selectedSuiteId = null; suiteMenu = false; refreshCases()
                        })
                        suites.forEach { suite -> DropdownMenuItem(text = { Text(suite.name) }, onClick = {
                            selectedSuiteId = suite.id; suiteMenu = false; refreshCases()
                        }) }
                    }
                }
            }
            StateCard(
                MikaIcons.Apps,
                stringResource(R.string.test_workspace_saved),
                "${cases.size} · ${stringResource(R.string.test_workspace_local)}",
                tone = TileTone.Accent,
            )
            OutlinedTextField(
                value = query,
                onValueChange = { query = it; refreshCases() },
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                label = { Text(stringResource(R.string.test_workspace_search)) },
                singleLine = true,
            )
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MikaButton(stringResource(R.string.test_workspace_create), onClick = { beginEdit(null) }, modifier = Modifier.weight(1f), size = ButtonSize.Medium)
                MikaButton(stringResource(R.string.test_workspace_import), onClick = { importFile.launch("*/*") }, modifier = Modifier.weight(1f), kind = ButtonKind.Secondary, size = ButtonSize.Medium)
            }
            TextButton(onClick = { showArchived = !showArchived; refreshCases() }) {
                Text(if (showArchived) stringResource(R.string.test_workspace_show_active) else stringResource(R.string.test_workspace_show_archived))
            }
            error?.let { Text(it, Modifier.padding(top = 8.dp), style = MikaType.Caption, color = MikaTheme.colors.bad) }
            GroupLabel(if (showArchived) stringResource(R.string.test_workspace_archived) else stringResource(R.string.test_workspace_cases))
            if (cases.isEmpty()) EmptyNote(stringResource(if (showArchived) R.string.test_workspace_no_archived else R.string.test_workspace_no_cases))
            else cases.forEach { record ->
                val contract = record.current.contract
                GroupCard {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text(contract.name, style = MikaType.BodyStrong, color = MikaTheme.colors.ink)
                        Text(contract.command, style = MikaType.Caption, color = MikaTheme.colors.ink3, modifier = Modifier.padding(top = 4.dp))
                        Text(
                            "${stringResource(R.string.test_workspace_revision)} ${record.currentVersion} · ${record.labels.joinToString(", ").ifBlank { "—" }}",
                            style = MikaType.Hint,
                            color = MikaTheme.colors.ink3,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                        TestCaseReplayStatus(replayStates[record.id] ?: TestCaseReplayState.SAVED, Modifier.padding(top = 4.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
                            TextButton(onClick = { expandedCaseId = if (expandedCaseId == record.id) null else record.id }) {
                                Text(if (expandedCaseId == record.id) stringResource(R.string.test_workspace_hide_details) else stringResource(R.string.test_workspace_details))
                            }
                            if (!record.archived) {
                                TextButton(onClick = { beginEdit(record) }) { Text(stringResource(R.string.test_workspace_edit)) }
                                TextButton(onClick = { pendingMove = record; moveProjectId = record.projectId; moveSuiteId = record.suiteId }) { Text("移动") }
                                TextButton(enabled = !runActive, onClick = { pendingRevision = record to record.current; error = null }) {
                                    Text(stringResource(R.string.test_workspace_run))
                                }
                            }
                            TextButton(onClick = { repository.duplicate(record.id); refreshCases() }) { Text(stringResource(R.string.test_workspace_duplicate)) }
                            TextButton(onClick = { repository.archive(record.id, !record.archived); refreshCases() }) {
                                Text(stringResource(if (record.archived) R.string.test_workspace_restore else R.string.test_workspace_archive))
                            }
                            if (!record.archived) TextButton(onClick = { pendingDelete = record.id }) { Text(stringResource(R.string.test_workspace_delete)) }
                            TextButton(onClick = {
                                pendingExport = repository.export(record.id, format = TestTaskFormat.JSON)
                                pendingExportName = "${contract.id}.json"
                                exportJson.launch(pendingExportName)
                            }) { Text(stringResource(R.string.test_workspace_export_json)) }
                            TextButton(onClick = {
                                pendingExport = repository.export(record.id, format = TestTaskFormat.YAML)
                                pendingExportName = "${contract.id}.yaml"
                                exportYaml.launch(pendingExportName)
                            }) { Text(stringResource(R.string.test_workspace_export_yaml)) }
                        }
                        FoldContent(expandedCaseId == record.id) {
                            GroupLabel(stringResource(R.string.test_workspace_suite))
                            Text(suites.firstOrNull { it.id == record.suiteId }?.name.orEmpty(), style = MikaType.Caption, color = MikaTheme.colors.ink2)
                            val ordered = repository.orderedCases(record.projectId, record.suiteId)
                            val orderIndex = ordered.indexOfFirst { it.id == record.id }
                            Row {
                                TextButton(enabled = query.isBlank() && orderIndex > 0, onClick = {
                                    val ids = ordered.map { it.id }.toMutableList(); java.util.Collections.swap(ids, orderIndex, orderIndex - 1)
                                    repository.reorderSuiteCases(record.suiteId, ids); refreshCases()
                                }) { Text("上移") }
                                TextButton(enabled = query.isBlank() && orderIndex >= 0 && orderIndex < ordered.lastIndex, onClick = {
                                    val ids = ordered.map { it.id }.toMutableList(); java.util.Collections.swap(ids, orderIndex, orderIndex + 1)
                                    repository.reorderSuiteCases(record.suiteId, ids); refreshCases()
                                }) { Text("下移") }
                            }
                            GroupLabel(stringResource(R.string.test_workspace_steps))
                            if (contract.steps.isEmpty()) Text("—", style = MikaType.Caption, color = MikaTheme.colors.ink3)
                            else contract.steps.forEachIndexed { index, step ->
                                Text("${index + 1}. ${step.instruction}", style = MikaType.Caption, color = MikaTheme.colors.ink2, modifier = Modifier.padding(vertical = 3.dp))
                                contract.assertions.filter { it.afterStepId == step.id }.forEach {
                                    Text("断言 · ${it.description}", Modifier.padding(start = 12.dp), style = MikaType.Caption)
                                }
                            }
                            GroupLabel(stringResource(R.string.test_workspace_assertions))
                            val finalAssertions = contract.assertions.filter { it.afterStepId == null }
                            if (finalAssertions.isEmpty()) Text("—", style = MikaType.Caption, color = MikaTheme.colors.ink3)
                            else finalAssertions.forEach { assertion ->
                                Text("${assertion.kind.name} · ${assertion.description}", style = MikaType.Caption, color = MikaTheme.colors.ink2, modifier = Modifier.padding(vertical = 3.dp))
                                if (assertion.kind == com.wangzan101.mika.core.automation.TestAssertionKind.HARD) {
                                    Text(assertion.expectedText?.let { "预期文字：$it" } ?: "待配置客观校验条件", style = MikaType.Hint, color = MikaTheme.colors.ink3)
                                }
                            }
                            GroupLabel(stringResource(R.string.test_workspace_target_app))
                            Text(contract.targetApp ?: stringResource(R.string.test_workspace_target_unspecified), style = MikaType.Caption, color = MikaTheme.colors.ink2)
                            GroupLabel(stringResource(R.string.test_workspace_revisions))
                            record.revisions.asReversed().forEach { revision ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("v${revision.version} · ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(revision.savedAtMs))}", style = MikaType.Hint, color = MikaTheme.colors.ink3)
                                    TextButton(enabled = !runActive && !record.archived, onClick = { pendingRevision = record to revision; error = null }) {
                                        Text(stringResource(R.string.test_workspace_run))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        TestWorkspaceSection.History, TestWorkspaceSection.Reports -> {
            val visibleRuns = runs.filter { run ->
                val projectId = runRepository.identity(run.goal)?.executionId?.let(repository::execution)?.projectId
                    ?: TestCaseRepository.DEFAULT_PROJECT
                (historyProjectFilter == null || projectId == historyProjectFilter) &&
                    (section != TestWorkspaceSection.Reports || run.endedAtMs != null)
            }
            TextButton(onClick = { historyProjectFilter = if (historyProjectFilter == null) selectedProjectId else null }) {
                Text(if (historyProjectFilter == null) stringResource(R.string.mp_home_project_only) else stringResource(R.string.mp_home_all_projects))
            }
            GroupLabel(if (section == TestWorkspaceSection.Reports) stringResource(R.string.mp_home_finished_runs) else stringResource(R.string.mp_home_history))
            if (awaitingExecution != null && visibleRuns.none { runRepository.identity(it.goal)?.executionId == awaitingExecution }) {
                Text(stringResource(R.string.mp_home_awaiting), style = MikaType.Caption)
            }
            historyProjectFilter?.let { id -> Text("项目：${repository.project(id)?.name ?: "已删除项目"}", style = MikaType.Caption, color = MikaTheme.colors.ink3) }
            if (visibleRuns.isEmpty()) EmptyNote(stringResource(R.string.test_workspace_no_runs))
            else visibleRuns.forEach { run ->
                val identity = runRepository.identity(run.goal)
                val snapshot = identity?.executionId?.let(repository::execution)
                val caseRecord = identity?.caseId?.let(repository::case)
                val status = workspaceRunStatus(run)
                GroupCard {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        val title = snapshot?.contract?.name ?: caseRecord?.current?.contract?.name
                            ?: displayTestGoal(run.goal).lineSequence().firstOrNull { it.isNotBlank() } ?: "测试运行"
                        Text(displayTestText(title).take(88), style = MikaType.BodyStrong, color = MikaTheme.colors.ink)
                        Text("${stringResource(R.string.test_workspace_run_id)} ${run.id}", style = MikaType.Caption, color = MikaTheme.colors.ink3, modifier = Modifier.padding(top = 4.dp))
                        Text(
                            "${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(run.startedAtMs))} · $status · ${run.steps} ${stringResource(R.string.test_workspace_steps)}",
                            style = MikaType.Caption,
                            color = if (run.endedAtMs == null) MikaTheme.colors.warn else MikaTheme.colors.ink2,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                        snapshot?.let { Text("项目：${it.projectName}", style = MikaType.Hint, color = MikaTheme.colors.ink3, modifier = Modifier.padding(top = 3.dp)) }
                        if (identity != null) Text(
                            "${stringResource(R.string.test_workspace_case_id)} ${identity.caseId} · v${identity.caseVersion ?: "?"}",
                            style = MikaType.Hint,
                            color = MikaTheme.colors.ink3,
                            modifier = Modifier.padding(top = 3.dp),
                        )
                        TextButton(onClick = { reportId = run.id; error = null }) { Text(stringResource(R.string.mp_home_view_report)) }
                        if (run.endedAtMs == null && identity?.executionId != null) {
                            if (observedTasks[identity.executionId] != null) {
                                TextButton(onClick = { observe(identity.executionId) }) { Text(stringResource(R.string.mp_explore_watch)) }
                            }
                            TextButton(onClick = { stop(identity.executionId) }) { Text(stringResource(R.string.mp_home_stop)) }
                        }
                        FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(enabled = run.endedAtMs != null, onClick = {
                                runCatching {
                                    val archived = runRepository.archive(run.id)
                                    pendingReportFile = File(archived, "report.html")
                                    exportHtmlReport.launch("test-${run.id}.html")
                                }.onFailure { error = "无法导出 HTML 报告。" }
                            }) { Text("HTML") }
                            TextButton(enabled = run.endedAtMs != null, onClick = {
                                runCatching {
                                    val output = File(context.cacheDir, "test-${run.id}.zip")
                                    runRepository.archive(run.id)
                                    pendingReportFile = runRepository.exportZip(run.id, output)
                                    exportZipReport.launch("test-${run.id}.zip")
                                }.onFailure { error = "无法导出报告压缩包。" }
                            }) { Text("ZIP") }
                            TextButton(enabled = run.endedAtMs != null, onClick = {
                                runCatching {
                                    runRepository.archive(run.id)
                                    val output = File(context.cacheDir, "test-${run.id}.pdf")
                                    pendingReportFile = runRepository.exportPdf(run.id, output)
                                    exportPdfReport.launch("test-${run.id}.pdf")
                                }.onFailure { error = "无法导出 PDF 报告。" }
                            }) { Text("PDF") }
                            if (!isRunning(run)) {
                                TextButton(onClick = { requestRunDelete(run.id) }) {
                                    Text(stringResource(R.string.mp_history_delete), color = MikaTheme.colors.bad)
                                }
                            }
                        }
                    }
                }
            }
            error?.let { Text(it, style = MikaType.Caption, color = MikaTheme.colors.bad) }
            MikaButton(stringResource(R.string.test_workspace_refresh), onClick = { runs = runRepository.testRuns() }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.Secondary, size = ButtonSize.Medium)
        }
        }
    }

    }

    pendingRevision?.let { (record, revision) ->
        val contract = revision.contract
        val environment = TestRunEnvironment.read(context, contract.targetApp)
        var limitInput by rememberSaveable(record.id, revision.version) { mutableStateOf(DEFAULT_EXPLORATION_STEP_LIMIT.toString()) }
        val explorationLimit = limitInput.toIntOrNull()?.takeIf { it in EXPLORATION_STEP_LIMIT_RANGE }
        AlertDialog(
            onDismissRequest = { pendingRevision = null },
            title = { Text("运行 ${contract.name} · v${revision.version}") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("目标 App  ${environment.appPackage ?: "未设置"}")
                    Text("已安装版本  ${environment.appVersion ?: "不可用"}")
                    Text(environment.device)
                    Text(if (phoneReady) "手机操作已就绪" else "手机操作未就绪")
                    if (!modelReady) TextButton(onClick = { pendingRevision = null; onModels() }) { Text(stringResource(R.string.mp_home_model_setup)) }
                    if (contract.assertions.isNotEmpty()) Text("断言  " + contract.assertions.joinToString("、") { it.description })
                    if (contract.assertions.any { it.afterStepId != null }) {
                        Text("步骤断言随固定回归执行。", style = MikaType.Caption, color = MikaTheme.colors.ink3)
                    }
                    ExplorationStepLimitField(limitInput, { limitInput = it }, explorationLimit != null)
                    error?.let { Text(it, color = MikaTheme.colors.bad) }
                }
            },
            confirmButton = {
                TextButton(enabled = phoneReady && modelReady && environment.appVersion != null && !runActive, onClick = {
                    startRun(contract, record, revision.version, TestRunMode.Regression)
                }) { Text(stringResource(R.string.mp_home_fixed_run)) }
            },
            dismissButton = {
                TextButton(enabled = phoneReady && modelReady && environment.appVersion != null && !runActive && explorationLimit != null, onClick = {
                    startRun(contract, record, revision.version, TestRunMode.Exploration, explorationLimit)
                }) { Text(stringResource(R.string.mp_home_ai_run)) }
            },
        )
    }

    val installedExplorationApps = explorationApps?.getOrNull().orEmpty()
    val selectedExplorationApp = installedExplorationApps.firstOrNull { it.first == explorationTarget }
        ?: installedExplorationApps.firstOrNull { it.first == explorationFallbackTarget }
    if (explorationOpen && explorationPickerOpen) {
        ExplorationAppPicker(
            installedApps = explorationApps,
            selectedPackage = selectedExplorationApp?.first.orEmpty(),
            onSelect = { packageName ->
                explorationTarget = packageName
                explorationFallbackTarget = ""
                TestWorkspacePreferences.setLastExplorationApp(context, packageName)
                explorationPickerOpen = false
                error = null
            },
            onRetry = { explorationScan++ },
            onDismiss = { explorationPickerOpen = false },
        )
    } else if (explorationOpen) {
        val selectedApp = selectedExplorationApp
        val explorationLimit = explorationLimitInput.toIntOrNull()?.takeIf { it in EXPLORATION_STEP_LIMIT_RANGE }
        AlertDialog(
            onDismissRequest = { explorationOpen = false },
            title = { Text(stringResource(R.string.mp_home_explore)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ListRow(
                        MikaIcons.Apps,
                        selectedApp?.second?.ifBlank { selectedApp.first } ?: stringResource(R.string.mp_explore_choose_app),
                        subtitle = selectedApp?.first,
                        onClick = { explorationPickerOpen = true },
                    ) { RowChevron() }
                    if (selectedApp == null && explorationTarget.isNotBlank() && explorationApps?.isSuccess == true) {
                        Text(stringResource(R.string.mp_explore_target_unavailable, explorationTarget), color = MikaTheme.colors.warn)
                    }
                    OutlinedTextField(explorationGoal, { explorationGoal = it }, label = { Text(stringResource(R.string.mp_home_explore_goal)) }, minLines = 3)
                    ExplorationStepLimitField(explorationLimitInput, { explorationLimitInput = it }, explorationLimit != null)
                    if (!phoneReady) TextButton(onClick = { explorationOpen = false; onPhoneSetup() }) { Text(stringResource(R.string.mp_home_phone_setup)) }
                    if (!modelReady) TextButton(onClick = { explorationOpen = false; onModels() }) { Text(stringResource(R.string.mp_home_model_setup)) }
                    error?.let { Text(it, color = MikaTheme.colors.bad) }
                }
            },
            confirmButton = {
                TextButton(enabled = phoneReady && modelReady && !runActive && explorationGoal.isNotBlank() && selectedApp != null && explorationLimit != null, onClick = {
                    val packageName = selectedApp?.first ?: return@TextButton
                    val id = "explore-${UUID.randomUUID()}"
                    val contract = TestTaskContract(
                        id = id, name = explorationGoal.trim().take(80), command = explorationGoal.trim(),
                        targetApp = packageName, modelPolicy = TestModelPolicy("mika-current", "mp-explore-v1"),
                    )
                    startRun(contract, null, 1, TestRunMode.Exploration, explorationLimit)
                }) { Text(stringResource(R.string.mp_home_start_exploration)) }
            },
            dismissButton = { TextButton(onClick = { explorationOpen = false }) { Text("取消") } },
        )
    }

    reviewDraft?.let { draft ->
        val selected = remember(draft) { androidx.compose.runtime.mutableStateListOf(*draft.steps.map { it.id }.toTypedArray()) }
        var assertions by remember(draft) { mutableStateOf(draft.assertions) }
        AlertDialog(
            onDismissRequest = { reviewDraft = null },
            title = { Text(stringResource(R.string.mp_home_draft_review)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    draft.steps.forEach { step ->
                        Row {
                            androidx.compose.material3.Checkbox(step.id in selected, { chosen ->
                                if (chosen) selected.add(step.id) else selected.remove(step.id)
                            })
                            Text(step.instruction, Modifier.padding(top = 12.dp))
                        }
                    }
                    if (draft.steps.any { it.uiAction == null }) {
                        Text(stringResource(R.string.mp_home_draft_missing_selectors))
                    }
                    OutlinedTextField(draftInitialText, { draftInitialText = it }, label = { Text(stringResource(R.string.mp_home_draft_start)) })
                    CaseAssertionEditor(draft.steps.filter { it.id in selected }, assertions, { assertions = it })
                    error?.let { Text(it, color = MikaTheme.colors.bad) }
                }
            },
            confirmButton = { TextButton(enabled = selected.isNotEmpty(), onClick = {
                runCatching {
                    val sourceProject = openedReport?.let { runRepository.identity(it.goal)?.executionId }?.let(repository::execution)?.projectId ?: selectedProjectId
                    val destination = repository.suites(sourceProject).firstOrNull() ?: repository.createSuite(sourceProject, "常规")
                    val steps = draft.steps.filter { it.id in selected }.toMutableList()
                    val initial = draftInitialText.trim().takeIf(String::isNotEmpty)
                    if (initial != null) {
                        val firstTap = steps.indexOfFirst { it.uiAction == com.wangzan101.mika.core.automation.TestUiAction.Tap }
                        require(firstTap >= 0) { "这次选择没有可配置页面前置条件的固定点击。" }
                        steps[firstTap] = steps[firstTap].copy(beforeText = initial)
                    }
                    val saved = repository.createCase(draft.copy(steps = steps, assertions = assertions), sourceProject, destination.id)
                    reviewDraft = null
                    selectProject(sourceProject)
                    section = TestWorkspaceSection.Cases
                    expandedCaseId = saved.id
                    reportId = null
                }.onFailure { error = it.message ?: "保存用例失败" }
            }) { Text(stringResource(R.string.mp_home_draft_save)) } },
            dismissButton = { TextButton(onClick = { reviewDraft = null }) { Text("取消") } },
        )
    }

    if (editorOpen) {
        val currentSteps = editorId?.let(repository::case)?.current?.contract?.steps.orEmpty()
        AlertDialog(
            onDismissRequest = { editorOpen = false; editorId = null; editorName = ""; editorCommand = "" },
            title = { Text(stringResource(if (editorId == null) R.string.test_workspace_create else R.string.test_workspace_edit)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(editorName, { editorName = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.test_workspace_name)) }, singleLine = true)
                    OutlinedTextField(editorCommand, { editorCommand = it }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text(stringResource(R.string.test_workspace_command)) }, minLines = 3)
                    OutlinedTextField(editorTargetApp, { editorTargetApp = it }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text(stringResource(R.string.test_workspace_target_app)) }, singleLine = true)
                    OutlinedTextField(editorSuiteName, { editorSuiteName = it }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text(stringResource(R.string.test_workspace_suite)) }, singleLine = true)
                    OutlinedTextField(editorLabels, { editorLabels = it }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text(stringResource(R.string.test_workspace_labels)) }, singleLine = true)
                    CaseAssertionEditor(currentSteps, editorAssertions, { editorAssertions = it })
                    error?.let { Text(it, Modifier.padding(top = 8.dp), style = MikaType.Caption, color = MikaTheme.colors.bad) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    runCatching {
                        val existing = editorId?.let(repository::case)
                        val suiteName = editorSuiteName.trim().ifBlank { "General" }
                        val suite = repository.suites(selectedProjectId).firstOrNull { it.name.equals(suiteName, true) }
                            ?: repository.createSuite(selectedProjectId, suiteName)
                        val labels = editorLabels.split(',').map(String::trim).filter(String::isNotEmpty)
                        if (existing == null) {
                            val id = "case-${UUID.randomUUID().toString().replace("-", "").take(12)}"
                            repository.createCase(
                                TestTaskContract(id = id, name = editorName.trim(), command = editorCommand.trim(), targetApp = editorTargetApp.trim().ifBlank { repository.project(selectedProjectId)?.targetApp }, modelPolicy = TestModelPolicy("configured", "workspace-v1"), assertions = editorAssertions),
                                selectedProjectId,
                                suite.id,
                                labels,
                            )
                        } else {
                            repository.revise(
                                existing.id,
                                existing.current.contract.copy(name = editorName.trim(), command = editorCommand.trim(),
                                    targetApp = editorTargetApp.trim().ifBlank { null }, assertions = editorAssertions),
                                selectedProjectId,
                                suite.id,
                                labels,
                            )
                        }
                        selectedSuiteId = suite.id
                        refreshCases()
                        editorOpen = false; editorId = null; editorName = ""; editorCommand = ""; error = null
                    }.onFailure { error = it.message }
                }) { Text(stringResource(R.string.test_workspace_save)) }
            },
            dismissButton = { TextButton(onClick = { editorOpen = false; editorId = null; editorName = ""; editorCommand = "" }) { Text(stringResource(R.string.test_workspace_cancel)) } },
        )
    }

    if (projectEditorOpen) {
        AlertDialog(
            onDismissRequest = { projectEditorOpen = false },
            title = { Text(stringResource(if (projectEditorId == null) R.string.test_workspace_new_project else R.string.test_workspace_edit_project)) },
            text = {
                Column {
                    OutlinedTextField(projectEditorName, { projectEditorName = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.test_workspace_project_name)) }, singleLine = true)
                    OutlinedTextField(projectEditorDescription, { projectEditorDescription = it }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text(stringResource(R.string.test_workspace_project_description)) }, minLines = 2)
                    OutlinedTextField(projectEditorTargetApp, { projectEditorTargetApp = it }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text(stringResource(R.string.test_workspace_target_app) + "（可选，包名）") }, singleLine = true)
                    error?.let { Text(it, Modifier.padding(top = 8.dp), style = MikaType.Caption, color = MikaTheme.colors.bad) }
                }
            },
            confirmButton = { TextButton(onClick = {
                runCatching {
                    val id = projectEditorId
                    if (id == null) {
                        val project = repository.createProject(projectEditorName, projectEditorDescription, projectEditorTargetApp)
                        repository.createSuite(project.id, "General")
                        selectedProjectId = project.id
                        selectedSuiteId = null
                    } else {
                        repository.updateProject(id, projectEditorName, projectEditorDescription, projectEditorTargetApp)
                    }
                    projectEditorOpen = false
                    error = null
                    refreshCases()
                }.onFailure { error = it.message }
            }) { Text(stringResource(R.string.test_workspace_save)) } },
            dismissButton = { TextButton(onClick = { projectEditorOpen = false }) { Text(stringResource(R.string.test_workspace_cancel)) } },
        )
    }

    suiteEditorId?.let { id ->
        AlertDialog(
            onDismissRequest = { suiteEditorId = null },
            title = { Text(stringResource(if (id.isEmpty()) R.string.test_workspace_new_suite else R.string.test_workspace_edit_suite)) },
            text = {
                Column {
                    OutlinedTextField(suiteEditorName, { suiteEditorName = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.test_workspace_suite_name)) }, singleLine = true)
                    error?.let { Text(it, Modifier.padding(top = 8.dp), style = MikaType.Caption, color = MikaTheme.colors.bad) }
                }
            },
            confirmButton = { TextButton(onClick = {
                runCatching {
                    if (id.isEmpty()) repository.createSuite(selectedProjectId, suiteEditorName)
                    else repository.renameSuite(id, suiteEditorName)
                    suiteEditorId = null
                    error = null
                    refreshCases()
                }.onFailure { error = it.message }
            }) { Text(stringResource(R.string.test_workspace_save)) } },
            dismissButton = { TextButton(onClick = { suiteEditorId = null }) { Text(stringResource(R.string.test_workspace_cancel)) } },
        )
    }

    pendingProjectDelete?.let { id ->
        AlertDialog(
            onDismissRequest = { pendingProjectDelete = null },
            title = { Text(stringResource(R.string.test_workspace_delete_project)) },
            text = { Text(stringResource(R.string.test_workspace_delete_project_note)) },
            confirmButton = { TextButton(onClick = {
                runCatching { repository.deleteProject(id) }
                    .onSuccess { pendingProjectDelete = null; refreshCases(); error = null }
                    .onFailure { pendingProjectDelete = null; error = it.message }
            }) { Text(stringResource(R.string.test_workspace_delete)) } },
            dismissButton = { TextButton(onClick = { pendingProjectDelete = null }) { Text(stringResource(R.string.test_workspace_cancel)) } },
        )
    }

    pendingMove?.let { record ->
        val targetSuites = repository.suites(moveProjectId)
        AlertDialog(
            onDismissRequest = { pendingMove = null },
            title = { Text("移动用例") },
            text = {
                Column {
                    var projectMenuOpen by remember { mutableStateOf(false) }
                    var targetSuiteMenuOpen by remember { mutableStateOf(false) }
                    TextButton(onClick = { projectMenuOpen = true }) { Text("项目：${repository.project(moveProjectId)?.name ?: "选择项目"} ▾") }
                    DropdownMenu(expanded = projectMenuOpen, onDismissRequest = { projectMenuOpen = false }) {
                        repository.projects().forEach { project ->
                            DropdownMenuItem(text = { Text(project.name) }, onClick = {
                                moveProjectId = project.id
                                moveSuiteId = repository.suites(project.id).firstOrNull { it.name.equals("General", true) }?.id
                                    ?: repository.suites(project.id).firstOrNull()?.id.orEmpty()
                                projectMenuOpen = false
                            })
                        }
                    }
                    TextButton(onClick = { targetSuiteMenuOpen = true }, enabled = targetSuites.isNotEmpty()) {
                        Text("套件：${targetSuites.firstOrNull { it.id == moveSuiteId }?.name ?: "选择套件"} ▾")
                    }
                    DropdownMenu(expanded = targetSuiteMenuOpen, onDismissRequest = { targetSuiteMenuOpen = false }) {
                        targetSuites.forEach { suite -> DropdownMenuItem(text = { Text(suite.name) }, onClick = { moveSuiteId = suite.id; targetSuiteMenuOpen = false }) }
                    }
                    val targetProject = repository.project(moveProjectId)
                    if (record.current.contract.targetApp != null && targetProject?.targetApp != null && record.current.contract.targetApp != targetProject.targetApp) {
                        Text("目标 App 与项目默认值不同；移动会保留用例中的目标 App。", style = MikaType.Caption, color = MikaTheme.colors.warn)
                    }
                    Text("移动会保留用例版本和历史。", style = MikaType.Caption, color = MikaTheme.colors.ink3)
                }
            },
            confirmButton = { TextButton(enabled = targetSuites.any { it.id == moveSuiteId }, onClick = {
                runCatching { repository.move(record.id, moveProjectId, moveSuiteId) }
                    .onSuccess { pendingMove = null; selectedProjectId = moveProjectId; selectedSuiteId = moveSuiteId; refreshCases() }
                    .onFailure { error = it.message }
            }) { Text("移动") } },
            dismissButton = { TextButton(onClick = { pendingMove = null }) { Text(stringResource(R.string.test_workspace_cancel)) } },
        )
    }

    pendingSuiteRun?.let { suiteCases ->
        AlertDialog(
            onDismissRequest = { pendingSuiteRun = null },
            title = { Text("运行整套用例") },
            text = { Text("将按保存顺序运行 ${suiteCases.size} 个用例。单项明确通过或失败后继续；状态未知或等待超时则停止。真实交易仍会按现有安全机制确认。") },
            confirmButton = { TextButton(enabled = !runActive && phoneReady && modelReady, onClick = {
                val casesToRun = suiteCases.toList()
                pendingSuiteRun = null
                batchRunning = true
                historyProjectFilter = casesToRun.firstOrNull()?.projectId
                section = TestWorkspaceSection.History
                scope.launch {
                    try {
                    for (case in casesToRun) {
                        val current = repository.case(case.id)
                        if (current == null || current.archived || current.projectId != case.projectId ||
                            current.suiteId != case.suiteId || current.currentVersion != case.currentVersion) {
                            error = "用例已变更，请重新选择要运行的套件。"
                            break
                        }
                        val project = repository.project(case.projectId) ?: break
                        if (project.archived) break
                        val revision = case.current
                        val receipt = try {
                            val environment = TestRunEnvironment.read(context, revision.contract.targetApp)
                            require(environment.appVersion != null) { "请先安装指定的测试 App。" }
                            executor.start(revision.contract, caseId = case.id, caseVersion = revision.version, mode = TestRunMode.Regression) { pending ->
                                repository.recordExecution(case.id, revision.version, pending.executionId, pending.startedAtMs, environment, TestRunMode.Regression)
                            }
                        } catch (failure: Exception) {
                            error = failure.message
                            break
                        }
                        var completed: com.wangzan101.mika.core.record.RunSummary? = null
                        val deadline = System.currentTimeMillis() + 10 * 60 * 1000L
                        while (completed == null && System.currentTimeMillis() < deadline) {
                            delay(500)
                            completed = runRepository.testRuns().firstOrNull { runRepository.identity(it.goal)?.executionId == receipt.executionId && it.endedAtMs != null }
                        }
                        val result = completed?.let(::testRunResult)
                        val known = result in setOf("pass", "fail", "no_assertions")
                        if (!known) {
                            error = "整套运行已停止：用例 ${case.current.contract.name} 状态未知或等待超时。"
                            break
                        }
                    }
                    runs = runRepository.testRuns()
                    } finally {
                        batchRunning = false
                    }
                }
            }) { Text("确认运行") } },
            dismissButton = { TextButton(onClick = { pendingSuiteRun = null }) { Text(stringResource(R.string.test_workspace_cancel)) } },
        )
    }

    pendingSuiteDelete?.let { id ->
        AlertDialog(
            onDismissRequest = { pendingSuiteDelete = null },
            title = { Text(stringResource(R.string.test_workspace_delete_suite)) },
            text = { Text(stringResource(R.string.test_workspace_delete_suite_note)) },
            confirmButton = { TextButton(onClick = {
                runCatching { repository.deleteSuite(id) }
                    .onSuccess { pendingSuiteDelete = null; refreshCases(); error = null }
                    .onFailure { pendingSuiteDelete = null; error = it.message }
            }) { Text(stringResource(R.string.test_workspace_delete)) } },
            dismissButton = { TextButton(onClick = { pendingSuiteDelete = null }) { Text(stringResource(R.string.test_workspace_cancel)) } },
        )
    }

    pendingImport?.let { contract ->
        AlertDialog(
            onDismissRequest = { pendingImport = null },
            title = { Text(stringResource(R.string.test_workspace_import_conflict)) },
            text = { Text("${contract.name} · ${contract.id}") },
            confirmButton = { TextButton(onClick = {
                runCatching { repository.importCase(contract, TestCaseImportPolicy.OVERWRITE_AS_REVISION, selectedProjectId, importSuiteId()) }
                    .onSuccess { pendingImport = null; refreshCases() }.onFailure { error = it.message }
            }) { Text(stringResource(R.string.test_workspace_import_overwrite)) } },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        runCatching { repository.importCase(contract, TestCaseImportPolicy.COPY, selectedProjectId, importSuiteId()) }
                            .onSuccess { pendingImport = null; refreshCases() }.onFailure { error = it.message }
                    }) { Text(stringResource(R.string.test_workspace_import_copy)) }
                    TextButton(onClick = { pendingImport = null }) { Text(stringResource(R.string.test_workspace_import_skip)) }
                }
            },
        )
    }

    pendingRunDelete?.let { id ->
        val run = runs.firstOrNull { it.id == id }
        fun dismiss() { if (!deletingRun) pendingRunDelete = null }
        AlertDialog(
            onDismissRequest = ::dismiss,
            title = { Text(stringResource(R.string.mp_history_delete_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.test_workspace_run_id) + " " + id, style = MikaType.Caption)
                    Text(stringResource(R.string.mp_history_delete_message))
                    runDeleteError?.let { Text(stringResource(it), color = MikaTheme.colors.bad) }
                }
            },
            confirmButton = {
                TextButton(enabled = !deletingRun, onClick = {
                    if (run != null && isRunning(run)) {
                        runDeleteError = R.string.mp_history_delete_running
                    } else {
                        deletingRun = true
                        runDeleteError = null
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { runRepository.deleteRun(id) }
                                historyRevision++
                                runs = runs.filterNot { it.id == id }
                                if (reportId == id) back()
                                pendingRunDelete = null
                                error = null
                            } catch (_: java.io.IOException) {
                                runDeleteError = R.string.mp_history_delete_failed
                            } finally {
                                deletingRun = false
                            }
                        }
                    }
                }) {
                    Text(stringResource(R.string.test_workspace_delete), color = if (deletingRun) MikaTheme.colors.ink3 else MikaTheme.colors.bad)
                }
            },
            dismissButton = {
                TextButton(onClick = ::dismiss, enabled = !deletingRun) { Text(stringResource(R.string.test_workspace_cancel)) }
            },
        )
    }

    pendingDelete?.let { id ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.test_workspace_delete)) },
            text = { Text(stringResource(R.string.test_workspace_delete_note)) },
            confirmButton = { TextButton(onClick = { repository.deleteCase(id); pendingDelete = null; refreshCases() }) { Text(stringResource(R.string.test_workspace_delete)) } },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text(stringResource(R.string.test_workspace_cancel)) } },
        )
    }
}

@Composable
private fun ExplorationStepLimitField(value: String, onChange: (String) -> Unit, valid: Boolean) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.mp_explore_step_limit)) },
        supportingText = { Text(stringResource(R.string.mp_explore_step_limit_hint)) },
        isError = !valid,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}

object TestWorkspacePreferences {
    private const val FILE = "test-workspace-preferences"
    private const val CHAT_RECOMMENDATIONS = "chat-recommendations"
    private const val LAST_EXPLORATION_APP = "last-exploration-app"

    fun lastExplorationApp(context: Context): String? = context.applicationContext
        .getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(LAST_EXPLORATION_APP, null)

    fun setLastExplorationApp(context: Context, packageName: String) {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString(LAST_EXPLORATION_APP, packageName).apply()
    }

    fun chatRecommendations(context: Context): Boolean = context.applicationContext
        .getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(CHAT_RECOMMENDATIONS, true)

    fun setChatRecommendations(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putBoolean(CHAT_RECOMMENDATIONS, enabled).apply()
    }
}

@Composable
private fun ProjectSelector(
    projects: List<TestCaseProject>,
    selectedProjectId: String,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    TextButton(onClick = { expanded = true }) {
        Text("${stringResource(R.string.test_workspace_project)}: ${projects.firstOrNull { it.id == selectedProjectId }?.name.orEmpty()} ▾")
    }
    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
        projects.forEach { project ->
            DropdownMenuItem(text = { Text(project.name) }, onClick = {
                expanded = false
                onSelect(project.id)
            })
        }
    }
}
