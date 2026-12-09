package tachiyomi.domain.category.model

data class NewCategory(
    val name: String,
    val flags: Long,
    val contentType: Int = Category.CONTENT_TYPE_ALL,
)
