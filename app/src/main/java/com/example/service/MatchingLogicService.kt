package com.example.service

import android.content.Context
import com.example.data.KindredD1ApiClient
import com.example.data.OperationType
import com.example.data.handleD1Error
import com.example.model.DiscoveryCandidate
import com.example.model.MatchingCriteria
import com.example.model.PrivateUser
import com.example.model.PublicProfile
import com.example.util.GeoHashUtils
import com.example.util.LocationAndGeoHelper
import com.example.util.ResolvedDeviceLocation
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlin.math.roundToInt

data class UserLocationAndPreferences(
    val userId: String,
    val privateUser: PrivateUser?,
    val publicProfile: PublicProfile?,
    val effectiveLatitude: Double?,
    val effectiveLongitude: Double?,
    val interestedIn: String,
    val minAge: Int,
    val maxAge: Int,
    val maxDistanceKm: Double,
    val myInterests: List<String>
)

data class MatchedFeedResult(
    val criteria: MatchingCriteria,
    val queriedGeoCells: List<String>,
    val candidates: List<DiscoveryCandidate>
)

/**
 * Cloudflare D1-backed matching logic service that loads the authenticated user's stored location
 * and preferences (`/api/v1/profile/me`), excludes swiped/blocked users (`/api/v1/discovery` + `/api/v1/blocks`),
 * and ranks candidates by geodesic distance, shared interests, and GeoHash proximity.
 */
class MatchingLogicService(
    private val d1Api: KindredD1ApiClient = KindredD1ApiClient(),
    private val geoService: GeoHashMatchingService = GeoHashMatchingService(d1Api),
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(@Suppress("UNUSED_PARAMETER") context: Context) : this()

    private fun requireUserId(): String {
        return auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in before running matching.")
    }

    fun observeUserLocationAndPreferences(userId: String): Flow<UserLocationAndPreferences> = flow {
        if (userId.isBlank()) {
            emit(resolveUserPreferences(userId = "", privateUser = null, myProfile = null))
            return@flow
        }
        while (currentCoroutineContext().isActive) {
            if (auth.currentUser == null) break
            val res = d1Api.getMyProfileAndPreferences()
            val (pub, priv) = res.getOrElse { err ->
                if (err is CancellationException) throw err
                handleD1Error(err, OperationType.GET, "/api/v1/profile/me")
                throw err
            }
            emit(resolveUserPreferences(userId = userId, privateUser = priv, myProfile = pub, liveLocation = null))
            delay(PREFS_POLL_INTERVAL_MS)
        }
    }

    suspend fun fetchFilteredMatches(
        liveLocationOverride: ResolvedDeviceLocation? = null,
        extraProfiles: List<PublicProfile> = emptyList()
    ): Result<MatchedFeedResult> {
        return try {
            val uid = requireUserId()
            val (profilePair, discoveryPair, blocksList) = coroutineScope {
                val meDeferred = async { d1Api.getMyProfileAndPreferences().getOrThrow() }
                val discDeferred = async { d1Api.getDiscovery(limit = 100, geohashCell = null).getOrThrow() }
                val blocksDeferred = async { d1Api.getBlocks().getOrDefault(emptyList()) }
                Triple(meDeferred.await(), discDeferred.await(), blocksDeferred.await())
            }

            val myProfile = profilePair.first
            val privateUser = profilePair.second
            val prefs = resolveUserPreferences(
                userId = uid,
                privateUser = privateUser,
                myProfile = myProfile,
                liveLocation = liveLocationOverride
            )

            val swipedIds = discoveryPair.second.map { it.toUserId }.toSet()
            val blockedIds = blocksList.flatMap { listOf(it.blockedUid, it.blockerUid) }.toSet()
            val allDiscoverable = discoveryPair.first

            val geoProfiles: List<PublicProfile>
            val queriedCells: List<String>
            val centerGeoHash: String

            if (prefs.effectiveLatitude != null && prefs.effectiveLongitude != null) {
                val proximityResult = geoService.findNearbyMatches(
                    latitude = prefs.effectiveLatitude,
                    longitude = prefs.effectiveLongitude,
                    maxDistanceKm = prefs.maxDistanceKm,
                    minAge = prefs.minAge,
                    maxAge = prefs.maxAge,
                    interestedIn = prefs.interestedIn,
                    myInterests = prefs.myInterests,
                    excludedUserIds = swipedIds,
                    blockedUserIds = blockedIds
                ).getOrNull()

                geoProfiles = proximityResult?.candidates?.map { it.profile }.orEmpty()
                queriedCells = proximityResult?.queriedCells.orEmpty()
                centerGeoHash = proximityResult?.centerGeoHash
                    ?: GeoHashUtils.encode(prefs.effectiveLatitude, prefs.effectiveLongitude, 7)
            } else {
                geoProfiles = emptyList()
                queriedCells = emptyList()
                centerGeoHash = ""
            }

            val mergedProfiles = LinkedHashMap<String, PublicProfile>().apply {
                geoProfiles.forEach { put(it.userId, it) }
                allDiscoverable.forEach { if (!containsKey(it.userId)) put(it.userId, it) }
                extraProfiles.forEach { if (!containsKey(it.userId)) put(it.userId, it) }
            }.values.toList()

            val criteria = MatchingCriteria(
                currentUserId = uid,
                latitude = prefs.effectiveLatitude,
                longitude = prefs.effectiveLongitude,
                geoHash = centerGeoHash,
                maxDistanceKm = prefs.maxDistanceKm,
                minAge = prefs.minAge,
                maxAge = prefs.maxAge,
                interestedIn = prefs.interestedIn,
                myInterests = prefs.myInterests,
                excludedUserIds = swipedIds,
                blockedUserIds = blockedIds
            )

            val ranked = filterAndRankCandidates(mergedProfiles, criteria)
            Result.success(
                MatchedFeedResult(
                    criteria = criteria,
                    queriedGeoCells = queriedCells,
                    candidates = ranked
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleD1Error(e, OperationType.LIST, "/api/v1/discovery")
            Result.failure(e)
        }
    }

    fun filterAndRankCandidates(
        rawProfiles: List<PublicProfile>,
        criteria: MatchingCriteria
    ): List<DiscoveryCandidate> = Companion.filterAndRankCandidates(rawProfiles, criteria)

    companion object {
        private const val PREFS_POLL_INTERVAL_MS = 30_000L

        fun resolveUserPreferences(
            userId: String,
            privateUser: PrivateUser?,
            myProfile: PublicProfile?,
            liveLocation: ResolvedDeviceLocation? = null
        ): UserLocationAndPreferences {
            val effectiveLat = liveLocation?.exactLatitude
                ?: privateUser?.exactLatitude
                ?: myProfile?.coarseLatitude
            val effectiveLng = liveLocation?.exactLongitude
                ?: privateUser?.exactLongitude
                ?: myProfile?.coarseLongitude
            val minAge = (privateUser?.minAgePref ?: 18L).toInt().coerceIn(18, 99)
            val maxAge = (privateUser?.maxAgePref ?: 99L).toInt().coerceIn(minAge, 99)
            val maxDistanceKm = (privateUser?.maxDistanceKm ?: 100L).toDouble().coerceIn(5.0, 500.0)

            return UserLocationAndPreferences(
                userId = userId,
                privateUser = privateUser,
                publicProfile = myProfile,
                effectiveLatitude = effectiveLat,
                effectiveLongitude = effectiveLng,
                interestedIn = privateUser?.interestedIn ?: "Everyone",
                minAge = minAge,
                maxAge = maxAge,
                maxDistanceKm = maxDistanceKm,
                myInterests = myProfile?.interests.orEmpty()
            )
        }

        fun matchesGenderPreference(candidateGender: String, interestedIn: String): Boolean {
            return when (interestedIn.trim()) {
                "Women" -> candidateGender.equals("Woman", ignoreCase = true)
                "Men" -> candidateGender.equals("Man", ignoreCase = true)
                "Non-binary" -> candidateGender.equals("Non-binary", ignoreCase = true)
                else -> true
            }
        }

        fun filterByInterestTag(
            candidates: List<DiscoveryCandidate>,
            interestTag: String?
        ): List<DiscoveryCandidate> {
            val tag = interestTag?.trim().orEmpty()
            if (tag.isBlank() || tag.equals("All", ignoreCase = true)) {
                return candidates
            }
            return candidates.filter { candidate ->
                candidate.profile.interests.any { it.equals(tag, ignoreCase = true) }
            }
        }

        fun filterAndRankCandidates(
            rawProfiles: List<PublicProfile>,
            criteria: MatchingCriteria
        ): List<DiscoveryCandidate> {
            val myInterestByLower = criteria.myInterests
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .associateBy { it.lowercase() }

            val myLat = criteria.latitude
            val myLng = criteria.longitude
            val resolvedGeoHash = criteria.geoHash.ifBlank {
                if (myLat != null && myLng != null) GeoHashUtils.encode(myLat, myLng, 7) else ""
            }

            return rawProfiles
                .asSequence()
                .filter { it.userId.isNotBlank() && it.userId != criteria.currentUserId }
                .filter { it.discoverable }
                .filter { !it.suspended }
                .filter { it.userId !in criteria.excludedUserIds }
                .filter { it.userId !in criteria.blockedUserIds }
                .map { candidate ->
                    val distKm = if (myLat != null && myLng != null) {
                        LocationAndGeoHelper.calculateDistanceKm(
                            myLat,
                            myLng,
                            candidate.coarseLatitude,
                            candidate.coarseLongitude
                        )
                    } else {
                        0.0
                    }

                    val candidateHash = candidate.geohash.ifBlank {
                        GeoHashUtils.encode(candidate.coarseLatitude, candidate.coarseLongitude, 7)
                    }
                    val sharedPrefix = if (resolvedGeoHash.isNotBlank()) {
                        GeoHashUtils.sharedPrefixLength(resolvedGeoHash, candidateHash)
                    } else {
                        0
                    }

                    val sharedInterests = candidate.interests
                        .map { it.trim() }
                        .filter { it.lowercase() in myInterestByLower }
                        .distinctBy { it.lowercase() }

                    val safeRadius = criteria.maxDistanceKm.coerceAtLeast(1.0)
                    val distanceRatio = (1.0 - (distKm / safeRadius)).coerceIn(0.0, 1.0)
                    val distancePoints = (distanceRatio * 50.0).roundToInt()

                    val interestPoints = if (myInterestByLower.isEmpty()) {
                        10
                    } else {
                        sharedInterests.size.coerceAtMost(5) * 5
                    }

                    val geoCellPoints = when {
                        sharedPrefix >= 5 -> 15
                        sharedPrefix == 4 -> 10
                        sharedPrefix == 3 -> 7
                        else -> 3
                    }

                    val totalScore = (distancePoints + interestPoints + geoCellPoints)
                        .coerceIn(1, 100)

                    val reasons = buildList {
                        if (myLat != null && myLng != null) {
                            when {
                                distKm < 5.0 -> add("Nearby (< 5 km)")
                                distKm <= 20.0 -> add("${distKm.roundToInt()} km away")
                            }
                        }
                        if (sharedInterests.isNotEmpty()) {
                            add("${sharedInterests.size} shared ${if (sharedInterests.size == 1) "interest" else "interests"}")
                        }
                    }

                    DiscoveryCandidate(
                        profile = candidate.copy(geohash = candidateHash),
                        distanceKm = distKm,
                        sharedGeoPrefixLength = sharedPrefix,
                        proximityMatchScore = totalScore,
                        sharedInterests = sharedInterests,
                        matchReasons = reasons,
                        distanceScore = distancePoints,
                        interestScore = interestPoints
                    )
                }
                .sortedWith(
                    compareByDescending<DiscoveryCandidate> { it.proximityMatchScore }
                        .thenBy { it.distanceKm }
                )
                .toList()
        }
    }
}
