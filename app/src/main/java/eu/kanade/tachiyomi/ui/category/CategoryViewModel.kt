package eu.kanade.tachiyomi.ui.category

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.icerock.moko.resources.StringResource
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import mihon.core.metro.AppCoroutineScope
import tachiyomi.domain.category.interactor.ApplySmartCategories
import tachiyomi.domain.category.interactor.CreateCategoryWithName
import tachiyomi.domain.category.interactor.DeleteCategory
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.RenameCategory
import tachiyomi.domain.category.interactor.ReorderCategory
import tachiyomi.domain.category.interactor.SetCategoryHidden
import tachiyomi.domain.category.interactor.SetCategoryPinned
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.smart.SmartCategorizePlan
import tachiyomi.domain.category.smart.SmartCategorizer
import tachiyomi.domain.category.smart.SmartCategoryRule
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import kotlin.time.Duration.Companion.seconds

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class CategoryViewModel(
    @AppCoroutineScope private val appScope: CoroutineScope,
    private val getCategories: GetCategories,
    private val createCategoryWithName: CreateCategoryWithName,
    private val deleteCategory: DeleteCategory,
    private val reorderCategory: ReorderCategory,
    private val renameCategory: RenameCategory,
    private val setCategoryHidden: SetCategoryHidden,
    private val setCategoryPinned: SetCategoryPinned,
    private val applySmartCategories: ApplySmartCategories,
    private val sourceManager: SourceManager,
) : ViewModel() {

    private val _events: Channel<CategoryEvent> = Channel()
    val events = _events.receiveAsFlow()

    private val dialog = MutableStateFlow<CategoryDialog?>(null)
    private val smartRules = MutableStateFlow(SmartCategorizer.defaultRules())
    private val smartPreview = MutableStateFlow<SmartPreviewState>(SmartPreviewState())

    val state: StateFlow<CategoryScreenState> = combine(
        getCategories.subscribe(),
        dialog,
        applySmartCategories.lastSnapshot,
        smartRules,
        smartPreview,
    ) { categories, dialog, lastSnapshot, rules, preview ->
        CategoryScreenState.Success(
            categories = categories.filterNot(Category::isSystemCategory),
            dialog = dialog,
            canUndoSmartCategorize = lastSnapshot != null,
            smartRules = rules,
            smartPreview = preview,
        )
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), CategoryScreenState.Loading)

    fun createCategory(name: String) {
        viewModelScope.launch {
            when (createCategoryWithName.await(name)) {
                is CreateCategoryWithName.Result.InternalError -> _events.send(CategoryEvent.InternalError)
                else -> {}
            }
        }
    }

    fun deleteCategory(categoryId: Long) {
        viewModelScope.launch {
            // The deletion finishes even if the screen is left while it runs
            when (appScope.async { deleteCategory.await(categoryId = categoryId) }.await()) {
                is DeleteCategory.Result.InternalError -> _events.send(CategoryEvent.InternalError)
                else -> {}
            }
        }
    }

    fun changeOrder(category: Category, newIndex: Int) {
        viewModelScope.launch {
            when (reorderCategory.await(category, newIndex)) {
                is ReorderCategory.Result.InternalError -> _events.send(CategoryEvent.InternalError)
                else -> {}
            }
        }
    }

    fun renameCategory(category: Category, name: String) {
        viewModelScope.launch {
            when (renameCategory.await(category, name)) {
                is RenameCategory.Result.InternalError -> _events.send(CategoryEvent.InternalError)
                else -> {}
            }
        }
    }

    fun toggleHidden(category: Category) {
        viewModelScope.launch {
            setCategoryHidden.await(category, hidden = !category.isHidden)
        }
    }

    fun togglePinned(category: Category) {
        viewModelScope.launch {
            setCategoryPinned.await(category, pinned = !category.isPinned)
        }
    }

    fun openSmartCategorize() {
        dialog.update { CategoryDialog.SmartCategorize }
        recomputeSmartPreview(smartRules.value)
    }

    fun toggleSmartRule(ruleId: String) {
        val updated = smartRules.value.map { rule ->
            if (rule.id == ruleId) rule.copy(enabled = !rule.enabled) else rule
        }
        smartRules.value = updated
        recomputeSmartPreview(updated)
    }

    private fun recomputeSmartPreview(rules: List<SmartCategoryRule>) {
        smartPreview.update { it.copy(isComputing = true) }
        viewModelScope.launch {
            val sourceNames = sourceManager.getAll().associate { it.id to it.name }
            val plan = applySmartCategories.preview(
                rules = rules,
                sourceNamesById = sourceNames,
            )
            smartPreview.value = SmartPreviewState(isComputing = false, plan = plan)
        }
    }

    fun confirmSmartCategorize() {
        val plan = smartPreview.value.plan ?: return
        dismissDialog()
        viewModelScope.launch {
            when (appScope.async { applySmartCategories.apply(plan) }.await()) {
                is ApplySmartCategories.ApplyResult.Applied ->
                    _events.send(CategoryEvent.SmartCategorizeApplied)
                is ApplySmartCategories.ApplyResult.Error ->
                    _events.send(CategoryEvent.InternalError)
                ApplySmartCategories.ApplyResult.NothingToApply -> {}
            }
        }
    }

    fun undoSmartCategorize() {
        viewModelScope.launch {
            when (appScope.async { applySmartCategories.undo() }.await()) {
                is ApplySmartCategories.UndoResult.Undone ->
                    _events.send(CategoryEvent.SmartCategorizeUndone)
                is ApplySmartCategories.UndoResult.Error ->
                    _events.send(CategoryEvent.InternalError)
                ApplySmartCategories.UndoResult.NothingToUndo -> {}
            }
        }
    }

    fun showDialog(dialog: CategoryDialog) {
        this.dialog.update { dialog }
    }

    fun dismissDialog() {
        dialog.update { null }
    }
}

@Immutable
data class SmartPreviewState(
    val isComputing: Boolean = false,
    val plan: SmartCategorizePlan? = null,
)

sealed interface CategoryDialog {
    data object Create : CategoryDialog
    data class Rename(val category: Category) : CategoryDialog
    data class Delete(val category: Category) : CategoryDialog
    data object SmartCategorize : CategoryDialog
}

sealed interface CategoryEvent {
    sealed class LocalizedMessage(val stringRes: StringResource) : CategoryEvent
    data object InternalError : LocalizedMessage(MR.strings.internal_error)
    data object SmartCategorizeApplied : LocalizedMessage(MR.strings.smart_categorize_applied_toast)
    data object SmartCategorizeUndone : LocalizedMessage(MR.strings.smart_categorize_undone_toast)
}

sealed interface CategoryScreenState {

    @Immutable
    data object Loading : CategoryScreenState

    @Immutable
    data class Success(
        val categories: List<Category>,
        val dialog: CategoryDialog? = null,
        val canUndoSmartCategorize: Boolean = false,
        val smartRules: List<SmartCategoryRule> = emptyList(),
        val smartPreview: SmartPreviewState = SmartPreviewState(),
    ) : CategoryScreenState {

        val isEmpty: Boolean
            get() = categories.isEmpty()
    }
}
