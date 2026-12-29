/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.mongodb.read.cdc

import com.mongodb.client.model.Aggregates
import com.mongodb.client.model.Field
import io.airbyte.cdk.StreamIdentifier
import org.bson.Document
import org.bson.conversions.Bson

/**
 * The server-side pipeline of the change stream: only data-changing events of the configured
 * collections leave the server, and a pre-image only when a record is built from it.
 */
object MongoDbChangeStreamPipeline {

    fun build(streams: Collection<StreamIdentifier>, preImages: Boolean): List<Bson> =
        listOfNotNull(
            Aggregates.match(
                namespaces(streams).append("operationType", Document("\$in", DATA_OPERATIONS)),
            ),
            if (preImages) KEEP_NEEDED_PRE_IMAGES else null,
        )

    /**
     * Groups watched streams by database so MongoDB can evaluate `{ "ns.db": db, "ns.coll": { $in:
     * [...] } }` with O(1) set matching and oplog `$match` pushdown instead of an N-branch `$or`.
     * With none, returns a filter no event matches (`$or: []` is rejected).
     */
    private fun namespaces(streams: Collection<StreamIdentifier>): Document {
        if (streams.isEmpty()) return Document("ns.coll", "")
        val perDatabase: List<Document> =
            streams
                .groupBy { it.namespace }
                .map { (db, dbStreams) ->
                    val collections: List<String> = dbStreams.map { it.name }.distinct()
                    val collCondition: Any =
                        if (collections.size == 1) collections.single()
                        else Document("\$in", collections)
                    Document("ns.db", db).append("ns.coll", collCondition)
                }
        return if (perDatabase.size == 1) perDatabase.single() else Document("\$or", perDatabase)
    }

    private val DATA_OPERATIONS: List<String> = listOf("insert", "update", "replace", "delete")
    private const val PRE_IMAGE_FIELD = "fullDocumentBeforeChange"

    /**
     * Requesting pre-images makes the server fetch one for every event; this drops it from the
     * events that are emitted from `fullDocument` so it never crosses the network for an ordinary
     * update. It stays on deletes and on updates whose lookup found the document already gone,
     * which are emitted from it.
     */
    private val KEEP_NEEDED_PRE_IMAGES: Bson =
        Aggregates.addFields(
            Field(
                PRE_IMAGE_FIELD,
                Document(
                    "\$cond",
                    listOf(
                        Document(
                            "\$or",
                            listOf(
                                Document("\$eq", listOf("\$operationType", "delete")),
                                Document(
                                    "\$in",
                                    listOf(
                                        Document("\$type", "\$fullDocument"),
                                        listOf("null", "missing"),
                                    ),
                                ),
                            ),
                        ),
                        "\$$PRE_IMAGE_FIELD",
                        "\$\$REMOVE",
                    ),
                ),
            ),
        )
}
