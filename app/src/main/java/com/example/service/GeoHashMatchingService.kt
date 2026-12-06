package com.example.service

import android.content.Context
import com.example.data.KindredD1ApiClient
import com.example.data.OperationType
import com.example.data.handleD1Error
import com.example.model.DiscoveryCandidate
import com.example.model.PublicProfile
import com.example.util.GeoHashUtils
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive

data class GeoHashSpatialSnapshot(
    val centerGeoHash: String,
    val queryPrecision: Int,
    val queriedCells: List<String>,
    val profiles: List<PublicProfile>
)

data class GeoProximitySearchResult(
    val centerGeoHash: String,
    val queriedCells: List<String>,
    val candidates: List<DiscoveryCandidate>
)

/**
 * Cloudflare D1-backed spatial proximity matching service using GeoHash cell prefixes
 * (`/api/v1/discovery?geohashCell=...`) and client-side Haversine refinement.
 */
class GeoHashMatchingService(
    private val d1Api: KindredD1ApiClient = KindredD1ApiClient(),
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(@Suppress("UNUSED_PARAMETER") context: Context) : this()

    private fun requireUserId(): String {
        return auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in before querying discovery profiles.")
    }

    /**
     * Emits spatial proximity snapshots from Cloudflare D1 for [latitude], [longitude]
     * at the precision bucket selected for [maxDistanceKm].
     */
    fun observeSpatialNeighborhood(
        userId: String,
        latitude: Double,
        longitude: Double,
        maxDistanceKm: Double
    ): Flow<GeoHashSpatialSnapshot> {
        val centerGeoHash = GeoHashUtils.encode(latitude, longitude, precision = 7)
        val precision = GeoHashUtils.precisionForRadiusKm(maxDistanceKm)
        val centerCell = centerGeoHash.take(precision)
        val cells = GeoHashUtils.neighborhood(centerCell)

        if (userId.isBlank() || cells.isEmpty()) {
            return flow {
                emit(
                    GeoHashSpatialSnapshot(
                        centerGeoHash = centerGeoHash,
                        queryPrecision = precision,
                        queriedCells = emptyList(),
                        profiles = emptyList()
                    )
                )
            }
        }

        return flow {
            while (currentCoroutineContext().isActive) {
                if (auth.currentUser == null) {
                    emit(
                        GeoHashSpatialSnapshot(
                            centerGeoHash = centerGeoHash,
                            queryPrecision = precision,
                            queriedCells = cells,
                            profiles = emptyList()
                        )
                    )
                    return@flow
                }
                val res = d1Api.getDiscovery(limit = 60, geohashCell = centerCell.take(4))
                val profiles = res.fold(
                    onSuccess = { (list, _) ->
                        if (list.isNotEmpty()) list
                        else d1Api.getDiscovery(limit = 60, geohashCell = null)
                            .getOrNull()?.first.orEmpty()
                    },
                    onFailure = { err ->
                        if (err is CancellationException) throw err
                        handleD1Error(err, OperationType.LIST, "/api/v1/discovery")
                        throw err
                    }
                )
                val deduplicated = LinkedHashMap<String, PublicProfile>()
                profiles.forEach { profile ->
                    if (profile.userId.isNotBlank()) {
                        deduplicated[profile.userId] = profile
                    }
                }
                emit(
                    GeoHashSpatialSnapshot(
                        centerGeoHash = centerGeoHash,
                        queryPrecision = precision,
                        queriedCells = cells,
                        profiles = deduplicated.values.toList()
                    )
                )
                delay(SPATIAL_POLL_INTERVAL_MS)
            }
        }
    }

    /**
     * One-shot GeoHash proximity search against Cloudflare D1 `/api/v1/discovery`.
     */
    suspend fun findNearbyMatches(
        latitude: Double,
        longitude: Double,
        maxDistanceKm: Double,
        minAge: Int,
        maxAge: Int,
        interestedIn: String,
        myInterests: List<String>,
        excludedUserIds: Set<String>,
        blockedUserIds: Set<String> = emptySet()
    ): Result<GeoProximitySearchResult> {
        val centerGeoHash = GeoHashUtils.encode(latitude, longitude, precision = 7)
        val precision = GeoHashUtils.precisionForRadiusKm(maxDistanceKm)
        val centerCell = centerGeoHash.take(precision)
        val cells = GeoHashUtils.neighborhood(centerCell)

        return try {
            val uid = requireUserId()
            val cellRes = d1Api.getDiscovery(limit = 80, geohashCell = centerCell.take(4)).getOrThrow()
            val rawProfiles = if (cellRes.first.isNotEmpty()) {
                cellRes.first
            } else {
                d1Api.getDiscovery(limit = 80, geohashCell = null).getOrThrow().first
            }
            val deduplicated = LinkedHashMap<String, PublicProfile>()
            rawProfiles.forEach { profile ->
                if (profile.userId.isNotBlank()) {
                    deduplicated[profile.userId] = profile
                }
            }
            val candidates = rankAndFilterCandidates(
                rawProfiles = deduplicated.values.toList(),
                currentUserId = uid,
                myLat = latitude,
                myLng = longitude,
                myGeoHash = centerGeoHash,
                maxDistanceKm = maxDistanceKm,
                minAge = minAge,
                maxAge = maxAge,
                interestedIn = interestedIn,
                myInterests = myInterests,
                excludedUserIds = excludedUserIds,
                blockedUserIds = blockedUserIds
            )
            Result.success(
                GeoProximitySearchResult(
                    centerGeoHash = centerGeoHash,
                    queriedCells = cells,
                    candidates = candidates
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.LIST, "/api/v1/discovery")
            Result.failure(e)
        }
    }

    fun rankAndFilterCandidates(
        rawProfiles: List<PublicProfile>,
        currentUserId: String,
        myLat: Double?,
        myLng: Double?,
        myGeoHash: String,
        maxDistanceKm: Double,
        minAge: Int,
        maxAge: Int,
        interestedIn: String,
        myInterests: List<String>,
        excludedUserIds: Set<String>,
        blockedUserIds: Set<String> = emptySet()
    ): List<DiscoveryCandidate> = Companion.rankAndFilterCandidates(
        rawProfiles = rawProfiles,
        currentUserId = currentUserId,
        myLat = myLat,
        myLng = myLng,
        myGeoHash = myGeoHash,
        maxDistanceKm = maxDistanceKm,
        minAge = minAge,
        maxAge = maxAge,
        interestedIn = interestedIn,
        myInterests = myInterests,
        excludedUserIds = excludedUserIds,
        blockedUserIds = blockedUserIds
    )

    companion object {
        private const val SPATIAL_POLL_INTERVAL_MS = 25_000L

        fun rankAndFilterCandidates(
            rawProfiles: List<PublicProfile>,
            currentUserId: String,
            myLat: Double?,
            myLng: Double?,
            myGeoHash: String,
            maxDistanceKm: Double,
            minAge: Int,
            maxAge: Int,
            interestedIn: String,
            myInterests: List<String>,
            excludedUserIds: Set<String>,
            blockedUserIds: Set<String> = emptySet()
        ): List<DiscoveryCandidate> = MatchingLogicService.filterAndRankCandidates(
            rawProfiles = rawProfiles,
            criteria = com.example.model.MatchingCriteria(
                currentUserId = currentUserId,
                latitude = myLat,
                longitude = myLng,
                geoHash = myGeoHash,
                maxDistanceKm = maxDistanceKm,
                minAge = minAge,
                maxAge = maxAge,
                interestedIn = interestedIn,
                myInterests = myInterests,
                excludedUserIds = excludedUserIds,
                blockedUserIds = blockedUserIds
            )
        )
    }
}
