package tachiyomi.domain.category.repository

import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.NewCategory

interface CategoryRepository {

    suspend fun get(id: Long): Category?

    suspend fun getAll(): List<Category>

    fun getAllAsFlow(): Flow<List<Category>>

    suspend fun getCategoriesByMangaId(mangaId: Long): List<Category>

    /**
     * Batch form of [getCategoriesByMangaId] returning category IDs keyed by manga ID.
     * Uncategorized manga may be omitted from the returned map; callers should use `.orEmpty()`.
     */
    suspend fun getCategoryIdsByMangaIds(mangaIds: List<Long>): Map<Long, List<Long>> =
        mangaIds.distinct()
            .mapNotNull { mangaId ->
                getCategoriesByMangaId(mangaId)
                    .map { category -> category.id }
                    .takeIf { it.isNotEmpty() }
                    ?.let { mangaId to it }
            }
            .toMap()

    fun getCategoriesByMangaIdAsFlow(mangaId: Long): Flow<List<Category>>

    suspend fun insert(category: NewCategory)

    suspend fun insertAll(categories: List<NewCategory>)

    suspend fun updateName(categoryId: Long, name: String)

    suspend fun updateFlags(categoryId: Long, flags: Long)

    suspend fun updateAllFlags(flags: Long)

    suspend fun updateAllOrders(orderedIds: List<Long>)

    suspend fun delete(categoryId: Long)
}
