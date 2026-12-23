package com.kladde.app.search

internal const val SEARCH_SOURCES = """
    SELECT e.id AS entry_id, 0 AS kind, NULL AS source_id, e.body AS text, 0 AS position, 0 AS part
    FROM target CROSS JOIN entry AS e ON e.id = target.id
    UNION ALL
    SELECT m.entry_id, 1, p.id, CASE variant.part WHEN 0 THEN p.handle ELSE p.display_name END,
           MIN(m.start_u16), variant.part
    FROM target CROSS JOIN mention AS m ON m.entry_id = target.id CROSS JOIN person AS p ON p.id = m.person_id
    CROSS JOIN (SELECT 0 AS part UNION ALL SELECT 1) AS variant
    WHERE variant.part = 0 OR p.display_name IS NOT NULL
    GROUP BY m.entry_id, p.id, variant.part
    UNION ALL
    SELECT t.entry_id, 2, tag.id, tag.name, t.position, 0
    FROM target CROSS JOIN entry_tag AS t ON t.entry_id = target.id CROSS JOIN tag ON tag.id = t.tag_id
    UNION ALL
    SELECT a.entry_id, 3, t.media_id, t.text, a.position, 0
    FROM target CROSS JOIN entry_media AS a ON a.entry_id = target.id
    CROSS JOIN media AS m ON m.id = a.media_id AND m.kind = 'audio'
    CROSS JOIN transcript AS t ON t.media_id = a.media_id AND t.state = 'complete' AND t.text IS NOT NULL
"""

internal const val SEARCH_SOURCE_ORDER = "source.entry_id, source.kind, source.position, source.part, source.source_id"

internal const val INDEX_DOCUMENT = """
    WITH target(id) AS (SELECT ?), source AS ($SEARCH_SOURCES)
    SELECT group_concat(text, char(10) ORDER BY $SEARCH_SOURCE_ORDER) FROM source
"""

internal const val INDEX_DOCUMENTS_BATCH = """
    WITH target(id) AS (SELECT id FROM entry WHERE id IN (%IDS%)), source AS ($SEARCH_SOURCES)
    SELECT source.entry_id, s.rowid, group_concat(source.text, char(10) ORDER BY $SEARCH_SOURCE_ORDER)
    FROM source LEFT JOIN search_map AS s ON s.entry_id = source.entry_id
    GROUP BY source.entry_id
"""

internal const val REBUILD_ALL_SEARCH_FTS = """
    WITH target(id) AS (SELECT entry_id FROM search_map), source AS ($SEARCH_SOURCES)
    INSERT OR REPLACE INTO entry_fts(rowid, content)
    SELECT s.rowid, group_concat(source.text, char(10) ORDER BY $SEARCH_SOURCE_ORDER)
    FROM source JOIN search_map AS s ON s.entry_id = source.entry_id
    GROUP BY source.entry_id
"""

internal const val EXCERPT_ROWS = """
    WITH hits AS MATERIALIZED (
        SELECT s.entry_id AS id, entry_fts.content, offsets(entry_fts) AS ranges
        FROM entry_fts CROSS JOIN search_map AS s
        WHERE entry_fts MATCH ?
          AND entry_fts.rowid IN (SELECT rowid FROM search_map WHERE entry_id IN (%IDS%))
          AND entry_fts.rowid = s.rowid
    ), target AS (SELECT id FROM hits), source AS MATERIALIZED ($SEARCH_SOURCES), document AS (
        SELECT entry_id, group_concat(text, char(10) ORDER BY $SEARCH_SOURCE_ORDER) AS content
        FROM source GROUP BY entry_id
    )
    SELECT source.entry_id, source.kind, source.source_id, source.text, length(CAST(source.text AS BLOB)),
           CASE WHEN source.kind = 0 THEN hits.ranges END
    FROM source JOIN hits ON hits.id = source.entry_id
    JOIN document ON document.entry_id = hits.id AND document.content = hits.content
    ORDER BY $SEARCH_SOURCE_ORDER
"""
