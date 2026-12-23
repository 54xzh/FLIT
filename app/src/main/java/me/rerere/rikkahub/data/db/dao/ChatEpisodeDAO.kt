package me.rerere.rikkahub.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import me.rerere.rikkahub.data.db.entity.ChatEpisodeEntity

data class ChatEpisodeUiEntity(
    val id: Int,
    val assistantId: String,
    val content: String,
    val embeddingModelId: String?,
    val startTime: Long,
    val endTime: Long,
    val significance: Int,
    val conversationId: String?,
    val hasEmbedding: Boolean,
)

data class ChatEpisodeOverviewStats(
    val totalEpisodes: Int,
    val averageSignificance: Double?,
)

/** Lightweight episode projection that omits the embedding payload and computes hasEmbedding in SQL. */
data class ChatEpisodeProjectionRow(
    val id: Int,
    val content: String,
    val hasEmbedding: Boolean,
    val embeddingModelId: String?,
    val startTime: Long,
    val endTime: Long,
    val significance: Int,
    val projectId: String?,
)

/** Lightweight episode projection for building memory summary sources without reading embeddings. */
data class ChatEpisodeSummarySourceRow(
    val id: Int,
    val content: String,
    val endTime: Long,
    val updatedAt: Long?,
)

/** Minimal episode metadata for reconciling pending summary changes without reading content or embeddings. */
data class ChatEpisodeSyncMetadataRow(
    val id: Int,
    val endTime: Long,
    val updatedAt: Long?,
)

@Dao
interface ChatEpisodeDAO {
    @Query("SELECT * FROM ChatEpisodeEntity WHERE assistant_id = :assistantId ORDER BY end_time DESC")
    suspend fun getEpisodesOfAssistant(assistantId: String): List<ChatEpisodeEntity>

    /** The same visibility predicate used by every automatic memory injection mode. */
    @Query("""
        SELECT * FROM chatepisodeentity
        WHERE assistant_id = :assistantId AND (
            (:projectId IS NOT NULL AND (project_id = :projectId OR (:readExternal = 1 AND (project_id IS NULL OR project_id IN (SELECT id FROM projects WHERE expose_to_external = 1)))))
            OR (:projectId IS NULL AND (project_id IS NULL OR project_id IN (SELECT id FROM projects WHERE expose_to_external = 1)))
        )
        ORDER BY end_time DESC
    """)
    suspend fun getEpisodesInRetrievalScope(
        assistantId: String,
        projectId: String?,
        readExternal: Boolean,
    ): List<ChatEpisodeEntity>

    @Query("""
        SELECT * FROM ChatEpisodeEntity 
        WHERE assistant_id = :assistantId 
          AND (project_id IS NULL OR project_id IN (SELECT id FROM projects WHERE expose_to_external = 1))
        ORDER BY end_time DESC
    """)
    suspend fun getExposedEpisodesOfAssistant(assistantId: String): List<ChatEpisodeEntity>

    @Query("SELECT * FROM chatepisodeentity WHERE assistant_id = :assistantId AND project_id = :projectId ORDER BY end_time DESC")
    suspend fun getEpisodesOfProject(assistantId: String, projectId: String): List<ChatEpisodeEntity>

    @Query("""
        SELECT * FROM ChatEpisodeEntity 
        WHERE id = :id 
          AND (project_id IS NULL OR project_id IN (SELECT id FROM projects WHERE expose_to_external = 1))
    """)
    suspend fun getExposedEpisodeById(id: Int): ChatEpisodeEntity?

    @Query("SELECT * FROM ChatEpisodeEntity WHERE assistant_id = :assistantId ORDER BY end_time DESC LIMIT :limit")
    suspend fun getRecentEpisodesOfAssistant(assistantId: String, limit: Int): List<ChatEpisodeEntity>

    @Query("SELECT * FROM ChatEpisodeEntity WHERE assistant_id = :assistantId ORDER BY end_time DESC")
    fun getEpisodesOfAssistantFlow(assistantId: String): Flow<List<ChatEpisodeEntity>>

    @Query(
        """
        SELECT
            id AS id,
            content AS content,
            embedding IS NOT NULL AS hasEmbedding,
            embedding_model_id AS embeddingModelId,
            start_time AS startTime,
            end_time AS endTime,
            significance AS significance,
            project_id AS projectId
        FROM ChatEpisodeEntity
        WHERE assistant_id = :assistantId
        ORDER BY end_time DESC
        """
    )
    fun getEpisodeProjectionsOfAssistantFlow(assistantId: String): Flow<List<ChatEpisodeProjectionRow>>

    @Query(
        """
        SELECT
            id AS id,
            content AS content,
            embedding IS NOT NULL AS hasEmbedding,
            embedding_model_id AS embeddingModelId,
            start_time AS startTime,
            end_time AS endTime,
            significance AS significance,
            project_id AS projectId
        FROM ChatEpisodeEntity
        WHERE assistant_id = :assistantId
        ORDER BY end_time DESC
        LIMIT :limit
        """
    )
    suspend fun getRecentEpisodeProjectionsOfAssistant(assistantId: String, limit: Int): List<ChatEpisodeProjectionRow>

    @Query(
        """
        SELECT COUNT(*) FROM ChatEpisodeEntity
        WHERE assistant_id = :assistantId
          AND (project_id IS NULL OR project_id IN (SELECT id FROM projects WHERE expose_to_external = 1))
        """
    )
    suspend fun getExposedEpisodeCountOfAssistant(assistantId: String): Int

    @Query("SELECT COUNT(*) FROM chatepisodeentity WHERE assistant_id = :assistantId AND project_id = :projectId")
    suspend fun getEpisodeCountOfProject(assistantId: String, projectId: String): Int

    @Query(
        """
        SELECT
            id AS id,
            content AS content,
            end_time AS endTime,
            updated_at AS updatedAt
        FROM ChatEpisodeEntity
        WHERE assistant_id = :assistantId
          AND (project_id IS NULL OR project_id IN (SELECT id FROM projects WHERE expose_to_external = 1))
        ORDER BY end_time DESC
        """
    )
    suspend fun getExposedEpisodeSummarySourcesOfAssistant(assistantId: String): List<ChatEpisodeSummarySourceRow>

    @Query(
        """
        SELECT
            id AS id,
            content AS content,
            end_time AS endTime,
            updated_at AS updatedAt
        FROM chatepisodeentity
        WHERE assistant_id = :assistantId AND project_id = :projectId
        ORDER BY end_time DESC
        """
    )
    suspend fun getProjectEpisodeSummarySources(assistantId: String, projectId: String): List<ChatEpisodeSummarySourceRow>

    @Query(
        """
        SELECT
            id AS id,
            end_time AS endTime,
            updated_at AS updatedAt
        FROM ChatEpisodeEntity
        WHERE assistant_id = :assistantId
          AND (project_id IS NULL OR project_id IN (SELECT id FROM projects WHERE expose_to_external = 1))
        ORDER BY end_time DESC
        """
    )
    suspend fun getExposedEpisodeSyncMetadataOfAssistant(assistantId: String): List<ChatEpisodeSyncMetadataRow>

    @Query(
        """
        SELECT
            id AS id,
            end_time AS endTime,
            updated_at AS updatedAt
        FROM chatepisodeentity
        WHERE assistant_id = :assistantId AND project_id = :projectId
        ORDER BY end_time DESC
        """
    )
    suspend fun getProjectEpisodeSyncMetadata(assistantId: String, projectId: String): List<ChatEpisodeSyncMetadataRow>

    @Query("SELECT id FROM ChatEpisodeEntity WHERE assistant_id = :assistantId ORDER BY end_time DESC")
    suspend fun getEpisodeIdsOfAssistant(assistantId: String): List<Int>

    @Query(
        """
        SELECT
            id,
            assistant_id AS assistantId,
            substr(content, 1, :contentPreviewLimit) AS content,
            embedding_model_id AS embeddingModelId,
            start_time AS startTime,
            end_time AS endTime,
            significance,
            conversation_id AS conversationId,
            CASE
                WHEN embedding_model_id IS NULL OR embedding_model_id = '' THEN 0
                ELSE 1
            END AS hasEmbedding
        FROM ChatEpisodeEntity
        WHERE assistant_id = :assistantId
        ORDER BY end_time DESC
        LIMIT :limit
        """
    )
    fun getEpisodesForUiFlow(
        assistantId: String,
        limit: Int,
        contentPreviewLimit: Int,
    ): Flow<List<ChatEpisodeUiEntity>>

    @Query(
        """
        SELECT
            COUNT(*) AS totalEpisodes,
            AVG(significance) AS averageSignificance
        FROM ChatEpisodeEntity
        WHERE assistant_id = :assistantId
        """
    )
    fun getEpisodeOverviewStatsFlow(assistantId: String): Flow<ChatEpisodeOverviewStats>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEpisode(episode: ChatEpisodeEntity): Long

    @Query(
        """
        UPDATE ChatEpisodeEntity
        SET embedding = :embedding, embedding_model_id = :modelId
        WHERE id = :id
          AND content = :expectedContent
          AND (
              embedding_model_id = :expectedModelId
              OR (embedding_model_id IS NULL AND :expectedModelId IS NULL)
          )
        """
    )
    suspend fun updateEmbeddingIfContentMatches(
        id: Int,
        expectedContent: String,
        expectedModelId: String?,
        embedding: String,
        modelId: String,
    ): Int

    /**
     * 批量写回访问时间，避免为改一个字段逐行重写整行（含 embedding 大列）。
     */
    @Query("UPDATE ChatEpisodeEntity SET last_accessed_at = :timestamp WHERE id IN (:ids)")
    suspend fun updateLastAccessedAt(ids: List<Int>, timestamp: Long)

    @Query("DELETE FROM ChatEpisodeEntity WHERE id = :id")
    suspend fun deleteEpisode(id: Int)

    @Query("DELETE FROM ChatEpisodeEntity WHERE id IN (:ids)")
    suspend fun deleteEpisodesByIds(ids: List<Int>)

    @Query("DELETE FROM ChatEpisodeEntity WHERE assistant_id = :assistantId")
    suspend fun deleteEpisodesOfAssistant(assistantId: String)

    @Query("DELETE FROM ChatEpisodeEntity WHERE assistant_id = :assistantId AND start_time >= :startTime AND end_time <= :endTime")
    suspend fun deleteEpisodeByTimeRange(assistantId: String, startTime: Long, endTime: Long)

    @Query("SELECT * FROM ChatEpisodeEntity WHERE assistant_id = :assistantId AND start_time >= :startTime AND end_time <= :endTime")
    suspend fun getEpisodesByTimeRange(assistantId: String, startTime: Long, endTime: Long): List<ChatEpisodeEntity>

    @Query("SELECT COUNT(*) FROM ChatEpisodeEntity")
    suspend fun getCount(): Int

    @Query("SELECT COUNT(*) FROM ChatEpisodeEntity")
    fun getCountFlow(): Flow<Int>
    @Query("DELETE FROM chatepisodeentity WHERE conversation_id = :conversationId")
    suspend fun deleteEpisodeByConversationId(conversationId: String): Int

    @Query("SELECT * FROM chatepisodeentity WHERE conversation_id = :conversationId LIMIT 1")
    suspend fun getEpisodeByConversationId(conversationId: String): ChatEpisodeEntity?

    @Query("SELECT * FROM chatepisodeentity WHERE conversation_id = :conversationId")
    suspend fun getEpisodesByConversationId(conversationId: String): List<ChatEpisodeEntity>

    @Query("SELECT * FROM chatepisodeentity WHERE conversation_id = :conversationId AND assistant_id = :assistantId LIMIT 1")
    suspend fun getEpisodeByConversationIdAndAssistantId(conversationId: String, assistantId: String): ChatEpisodeEntity?

    @Query("SELECT * FROM ChatEpisodeEntity WHERE end_time < :cutoffMillis ORDER BY end_time ASC")
    suspend fun getEpisodesEndingBefore(cutoffMillis: Long): List<ChatEpisodeEntity>

    @Query("SELECT * FROM chatepisodeentity WHERE id = :id")
    suspend fun getEpisodeById(id: Int): ChatEpisodeEntity?

    @Query("UPDATE chatepisodeentity SET project_id = NULL WHERE project_id = :projectId")
    suspend fun clearProjectId(projectId: String)
}
