package app.e6reels.data

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/** Shapes taken from real e621 responses (trimmed). */
class SocialDtoTest {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    @Test
    fun `comments decode`() {
        val body = """[{"id":9253095,"created_at":"2025-08-14T00:03:58.326-04:00","post_id":3294,"creator_id":635558,
            "body":"The first pool is from18 years ago? Damn","score":0,"is_hidden":false,"is_sticky":false,
            "warning_type":null,"creator_name":"Gummy_Bear","vote":0}]"""
        val c = json.decodeFromString(ListSerializer(CommentDto.serializer()), body).single()
        assertEquals("Gummy_Bear", c.creatorName)
        assertEquals(3294, c.postId)
        assertEquals("2025-08-14", c.createdAt.take(10))
    }

    @Test
    fun `pools and aliases decode`() {
        val pool = json.decodeFromString(
            PoolDto.serializer(),
            """{"id":1,"name":"Furry_Boys","is_active":false,"category":"series","post_ids":[3294,3295,3296],"post_count":3}""",
        )
        assertEquals(listOf(3294, 3295, 3296), pool.postIds)
        val alias = json.decodeFromString(
            ListSerializer(TagAliasDto.serializer()),
            """[{"id":18310,"antecedent_name":"dog","consequent_name":"domestic_dog","status":"active"}]""",
        ).single()
        assertEquals("dog" to "domestic_dog", alias.antecedent to alias.consequent)
    }

    @Test
    fun `a post keeps its pools and comment count`() {
        val dto = PostDto(
            id = 3294,
            files = FilesDto(meta = FileMetaDto(ext = "jpg", size = 1000), original = OriginalDto(10, 10, "https://x/a.jpg")),
            stats = StatsDto(commentCount = 8),
            pools = listOf(1),
        )
        val post = dto.toPost()!!
        assertEquals(listOf(1), post.pools)
        assertEquals(8, post.commentCount)
    }
}
