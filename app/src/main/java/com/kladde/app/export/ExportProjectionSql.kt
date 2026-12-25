package com.kladde.app.export

internal object ExportProjectionSql {
    private const val PAGE_SIZE = 48

    // The initial cursor has an empty day and minimum instant. Keep a single lower
    // bound so SQLite can seek the full feed index tuple on subsequent pages.
    val ENTRIES =
        """
        SELECT e.id, e.local_day, e.occurred_ms, e.zone_id, e.body, e.mood,
               p.id, p.local_day, place.label
        FROM entry e
        LEFT JOIN entry p ON p.id=e.parent_id AND p.local_day BETWEEN ?1 AND ?2
        LEFT JOIN entry_place place ON place.entry_id=e.id AND e.manual_place=1 AND place.source='manual'
        WHERE e.local_day <= ?2
          AND (e.local_day,e.occurred_ms,e.id) > (max(?1,?3),?4,?5)
        ORDER BY e.local_day,e.occurred_ms,e.id
        LIMIT $PAGE_SIZE
        """.trimIndent()

    fun people(pageSize: Int) =
        """
        SELECT mention.entry_id,p.handle,p.display_name
        FROM mention
        JOIN person p ON p.id=mention.person_id
        WHERE mention.entry_id IN (${pageMarkers(pageSize)})
        GROUP BY mention.entry_id,p.id
        ORDER BY mention.entry_id,min(mention.start_u16),p.id
        """.trimIndent()

    fun tags(pageSize: Int) =
        """
        SELECT link.entry_id,t.name,t.emoji
        FROM entry_tag link
        JOIN tag t ON t.id=link.tag_id
        WHERE link.entry_id IN (${pageMarkers(pageSize)})
        ORDER BY link.entry_id,link.position,t.id
        """.trimIndent()

    private fun pageMarkers(size: Int): String {
        require(size in 1..PAGE_SIZE)
        return List(size) { "?" }.joinToString(",")
    }

    private const val ENTRY_IN_RANGE = """
        SELECT 1 FROM mention
        JOIN entry e ON e.id=mention.entry_id
        WHERE e.local_day BETWEEN ?1 AND ?2
    """

    val NOTES =
        """
        SELECT n.id,n.person_id,p.handle,p.display_name,n.body
        FROM person_note n
        JOIN person p ON p.id=n.person_id
        WHERE n.id > ?3 AND EXISTS ($ENTRY_IN_RANGE AND mention.person_id=n.person_id)
        ORDER BY n.id
        LIMIT $PAGE_SIZE
        """.trimIndent()

    val IS_MENTIONED = "$ENTRY_IN_RANGE AND mention.person_id=?3 LIMIT 1"

    val MENTIONED_PEOPLE =
        """
        SELECT DISTINCT mention.person_id FROM mention
        JOIN entry e ON e.id=mention.entry_id
        WHERE e.local_day BETWEEN ?1 AND ?2
        """.trimIndent()

    private const val OWNED = "m.purpose='attachment' AND m.kind IN ('audio','image')"

    fun media(pageSize: Int) =
        """
        SELECT link.entry_id,m.id,m.kind,m.mime
        FROM entry_media link
        JOIN media m ON m.id=link.media_id
        WHERE link.entry_id IN (${pageMarkers(pageSize)}) AND $OWNED
        ORDER BY link.entry_id,link.position,m.id
        """.trimIndent()

    private const val PUBLISHED_RANGE_JOIN = """
        FROM media m
        JOIN entry_media link ON link.media_id=m.id
        JOIN entry e ON e.id=link.entry_id
        WHERE e.local_day BETWEEN ?1 AND ?2
    """

    val ATTACHMENTS =
        """
        SELECT m.id,m.kind,m.mime,m.byte_count,min(e.local_day)
        $PUBLISHED_RANGE_JOIN AND m.id > ?3 AND $OWNED
        GROUP BY m.id
        ORDER BY m.id
        LIMIT $PAGE_SIZE
        """.trimIndent()

    val IS_ATTACHMENT =
        """
        SELECT 1 $PUBLISHED_RANGE_JOIN AND m.id=?3 AND m.kind=?4 AND m.mime=?5 AND $OWNED
        LIMIT 1
        """.trimIndent()

    val SELECTED_ATTACHMENTS =
        """
        SELECT DISTINCT m.id,m.kind,m.mime
        $PUBLISHED_RANGE_JOIN AND $OWNED
        """.trimIndent()
}
