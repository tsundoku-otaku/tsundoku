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
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.source.isNovelSource
import kotlinx.coroutines.CancellationException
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
import logcat.LogPriority
import mihon.core.metro.AppCoroutineScope
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.CreateCategoryWithName
import tachiyomi.domain.category.interactor.DeleteCategory
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.RenameCategory
import tachiyomi.domain.category.interactor.ReorderCategory
import tachiyomi.domain.category.interactor.SetCategoryContentType
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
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
    private val setCategoryContentType: SetCategoryContentType,
    private val getLibraryManga: GetLibraryManga,
    private val categoryRepository: CategoryRepository,
    private val mangaRepository: MangaRepository,
    private val updateManga: UpdateManga,
    private val sourceManager: SourceManager,
) : ViewModel() {

    private val dialog = MutableStateFlow<CategoryDialog?>(null)

    val state: StateFlow<CategoryScreenState> = combine(
        getCategories.subscribe(),
        dialog,
    ) { categories, dialog ->
        CategoryScreenState.Success(
            categories = categories.filterNot(Category::isSystemCategory),
            dialog = dialog,
        )
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), CategoryScreenState.Loading)

    private val _events: Channel<CategoryEvent> = Channel()
    val events = _events.receiveAsFlow()

    fun createCategory(name: String, contentType: Int = Category.CONTENT_TYPE_ALL) {
        viewModelScope.launch {
            when (createCategoryWithName.await(name, contentType)) {
                is CreateCategoryWithName.Result.InternalError -> _events.send(CategoryEvent.InternalError)
                else -> {}
            }
        }
    }

    fun deleteCategory(categoryId: Long) {
        viewModelScope.launch {
            val allPairs = categoryRepository.getAllMangaCategoryPairs()
            val mangaIds = allPairs
                .filter { it.second == categoryId }
                .map { it.first }
                .distinct()

            // The deletion finishes even if the screen is left while it runs
            when (appScope.async { deleteCategory.await(categoryId = categoryId) }.await()) {
                is DeleteCategory.Result.InternalError -> _events.send(CategoryEvent.InternalError)
                else -> {
                    // Refresh the manga that were in this category to update their category lists
                    if (mangaIds.isNotEmpty()) {
                        getLibraryManga.applyCategoryUpdates(
                            mangaIds = mangaIds,
                            addCategories = emptyList(),
                            removeCategories = listOf(categoryId),
                        )
                    }
                }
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

    fun editCategory(category: Category, name: String, contentType: Int) {
        viewModelScope.launch {
            if (contentType != category.contentType) {
                val mismatched = try {
                    if (contentType != Category.CONTENT_TYPE_ALL) {
                        backfillNovelFlags(
                            setCategoryContentType.getMismatchedMangaIds(category.id, Category.CONTENT_TYPE_NOVEL),
                        )
                    }
                    setCategoryContentType.getMismatchedMangaIds(category.id, contentType)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR, e)
                    _events.send(CategoryEvent.InternalError)
                    return@launch
                }
                if (mismatched.isNotEmpty()) {
                    showDialog(CategoryDialog.ConfirmContentType(category, name, contentType, mismatched.size))
                    return@launch
                }
            }
            saveEdit(category, name, contentType)
        }
    }

    // is_novel is only backfilled on library load, so a novel whose source loaded late can still read as manga
    private suspend fun backfillNovelFlags(ids: List<Long>) {
        val updates = mangaRepository.getMangasByIds(ids)
            .groupBy { it.source }
            .filterKeys { sourceManager.get(it)?.isNovelSource() == true }
            .values.flatten()
            .map { MangaUpdate(it.id) { isNovel = true } }
        if (updates.isEmpty()) return
        check(updateManga.awaitAll(updates)) { "Could not mark ${updates.size} entries as novels" }
        getLibraryManga.applyBatchMangaDetailUpdates(updates.associate { it.id to { m -> m.copy(isNovel = true) } })
    }

    fun confirmEdit(dialog: CategoryDialog.ConfirmContentType) {
        viewModelScope.launch { saveEdit(dialog.category, dialog.name, dialog.contentType) }
    }

    private suspend fun saveEdit(category: Category, name: String, contentType: Int) {
        val newName = name.takeIf { it != category.name }
        if (contentType != category.contentType) {
            changeContentType(category, contentType, newName)
        } else if (newName != null && renameCategory.await(category, newName) is RenameCategory.Result.InternalError) {
            _events.send(CategoryEvent.InternalError)
        }
    }

    private suspend fun changeContentType(category: Category, contentType: Int, name: String?) {
        when (val result = setCategoryContentType.await(category.id, contentType, name)) {
            is SetCategoryContentType.Result.InternalError -> _events.send(CategoryEvent.InternalError)
            is SetCategoryContentType.Result.Success -> getLibraryManga.applyCategoryUpdates(
                mangaIds = result.removedMangaIds,
                addCategories = emptyList(),
                removeCategories = listOf(category.id),
            )
        }
    }

    fun showDialog(dialog: CategoryDialog) {
        this.dialog.update { dialog }
    }

    fun dismissDialog() {
        dialog.update { null }
    }
}

sealed interface CategoryDialog {
    data object Create : CategoryDialog
    data class Edit(val category: Category) : CategoryDialog
    data class ConfirmContentType(
        val category: Category,
        val name: String,
        val contentType: Int,
        val mismatchedCount: Int,
    ) : CategoryDialog
    data class Delete(val category: Category) : CategoryDialog
}

sealed interface CategoryEvent {
    sealed class LocalizedMessage(val stringRes: StringResource) : CategoryEvent
    data object InternalError : LocalizedMessage(MR.strings.internal_error)
}

sealed interface CategoryScreenState {

    @Immutable
    data object Loading : CategoryScreenState

    @Immutable
    data class Success(
        val categories: List<Category>,
        val dialog: CategoryDialog? = null,
    ) : CategoryScreenState {

        val isEmpty: Boolean
            get() = categories.isEmpty()
    }
}
