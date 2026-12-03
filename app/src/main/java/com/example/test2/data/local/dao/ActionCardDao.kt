package com.example.test2.data.local.dao

import com.example.test2.shared.models.ActionCard
import com.example.test2.shared.models.ActionCardType

/**
 * Data Access Object contract for Smart Action Cards extracted from screenshots.
 */
interface ActionCardDao {
    fun replaceActionCardsForPhoto(photoId: String, cards: List<ActionCard>)

    fun getActionCardsForPhoto(photoId: String): List<ActionCard>

    fun getPhotoIdsByActionCardType(type: ActionCardType): Set<String>

    fun getActionCardsPhotoCountByType(): Map<ActionCardType, Int>

    /** Counts per type without [excludedPhotoIds] (photos not shared with the app right now). */
    fun getActionCardsPhotoCountByType(excludedPhotoIds: Set<String>): Map<ActionCardType, Int> =
        if (excludedPhotoIds.isEmpty()) {
            getActionCardsPhotoCountByType()
        } else {
            getActionCardsPhotoCountByType().mapValues { (type, _) ->
                (getPhotoIdsByActionCardType(type) - excludedPhotoIds).size
            }
        }

    fun deleteActionCardsForPhoto(photoId: String): Boolean

    fun cleanOrphanedActionCards(validPhotoIds: Set<String>? = null)
}
