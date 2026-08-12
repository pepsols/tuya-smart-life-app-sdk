package com.example.facerecognition.matching

import timber.log.Timber
import kotlin.math.sqrt

/**
 * Vergelijkt gezichtsembeddings met bekende personen.
 * Ondersteunt meerdere matching-algoritmen.
 */
class FaceMatcher {

    /**
     * Match een gegenereerde embedding tegen bekende embeddings.
     *
     * @param queryEmbedding Embedding van gezicht in snapshot
     * @param knownPersons List van bekende personen met hun embeddings
     * @param method Matching-algoritme (COSINE_SIMILARITY of L2_DISTANCE)
     * @param threshold Minimale overeenkomst-score (drempel)
     * @return MatchResult met beste match (of null als geen match boven drempel)
     */
    fun match(
        queryEmbedding: FloatArray,
        knownPersons: List<KnownPerson>,
        method: MatchingMethod = MatchingMethod.COSINE_SIMILARITY,
        threshold: Float = 0.5f
    ): MatchResult? {
        if (knownPersons.isEmpty()) {
            Timber.w("Geen bekende personen beschikbaar voor matching")
            return null
        }

        val scores = knownPersons.map { person ->
            val score = when (method) {
                MatchingMethod.COSINE_SIMILARITY -> cosineSimilarity(
                    queryEmbedding,
                    person.embedding
                )

                MatchingMethod.L2_DISTANCE -> {
                    // L2-afstand omzetten naar similarity (hoger = beter)
                    val distance = l2Distance(queryEmbedding, person.embedding)
                    1.0f / (1.0f + distance)
                }

                MatchingMethod.EUCLIDEAN_DISTANCE -> {
                    val distance = euclideanDistance(queryEmbedding, person.embedding)
                    1.0f / (1.0f + distance)
                }
            }

            person to score
        }

        val bestMatch = scores.maxByOrNull { it.second } ?: return null

        return if (bestMatch.second >= threshold) {
            MatchResult(
                personName = bestMatch.first.name,
                score = bestMatch.second,
                method = method,
                allScores = scores.sortedByDescending { it.second }
                    .map { it.first.name to it.second }
            )
        } else {
            Timber.d(
                "Geen match gevonden. Beste score: ${bestMatch.first.name} (${bestMatch.second}) " +
                        "onder drempel $threshold"
            )
            null
        }
    }

    /**
     * Cosine similarity tussen twee embeddings.
     * Range: [-1, 1], meestal [0, 1] voor gezichtsembeddings.
     * Hoger = meer gelijk.
     */
    fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        require(a.size == b.size) { "Embeddings moeten dezelfde lengte hebben" }

        val dotProduct = a.zip(b.asIterable()).sumOf { (x, y) ->
            (x * y).toDouble()
        }

        val normA = sqrt(a.sumOf { (it * it).toDouble() })
        val normB = sqrt(b.sumOf { (it * it).toDouble() })

        if (normA == 0.0 || normB == 0.0) {
            return 0.0f // Voorkomen deling door nul
        }

        return (dotProduct / (normA * normB)).toFloat()
    }

    /**
     * L2-afstand (Euclidische afstand) tussen twee embeddings.
     * Range: [0, ∞)
     * Lager = meer gelijk.
     */
    fun l2Distance(a: FloatArray, b: FloatArray): Float {
        require(a.size == b.size) { "Embeddings moeten dezelfde lengte hebben" }

        val sumSquareDiff = a.zip(b.asIterable()).sumOf { (x, y) ->
            val diff = (x - y).toDouble()
            (diff * diff)
        }

        return sqrt(sumSquareDiff).toFloat()
    }

    /**
     * Euclidische afstand (alias voor L2).
     */
    fun euclideanDistance(a: FloatArray, b: FloatArray): Float = l2Distance(a, b)

    /**
     * Bereken een "confidence"-score op basis van top-2 scores.
     * Idee: hoe verder eerste plaats van tweede plaats, hoe meer vertrouwen.
     *
     * @param scores Alle similarity-scores (gesorteerd, aflopend)
     * @return Confidence-score [0, 1]
     */
    fun computeConfidence(scores: List<Float>): Float {
        if (scores.size < 2) return 1.0f
        val gap = scores[0] - scores[1]
        return (gap / scores[0]).coerceIn(0.0f, 1.0f)
    }
}

/**
 * Matching-algoritmen.
 */
enum class MatchingMethod {
    COSINE_SIMILARITY,  // Aanbevolen
    L2_DISTANCE,
    EUCLIDEAN_DISTANCE
}

/**
 * Resultaat van gezichtsherkenning.
 */
data class MatchResult(
    val personName: String,
    val score: Float,
    val method: MatchingMethod,
    val allScores: List<Pair<String, Float>> = emptyList() // Voor debugging/logging
) {
    override fun toString(): String {
        return "$personName (score: %.3f, methode: $method)".format(score)
    }
}

/**
 * Bekende persoon met embedding.
 */
data class KnownPerson(
    val id: String,
    val name: String,
    val embedding: FloatArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is KnownPerson) return false
        return id == other.id && name == other.name && embedding.contentEquals(other.embedding)
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + name.hashCode()
        result = 31 * result + embedding.contentHashCode()
        return result
    }
}
