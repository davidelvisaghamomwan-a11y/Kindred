package com.example.viewmodel

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.auth.PendingRegistrationData
import com.example.data.CloudMediaStorageService
import com.example.data.CloudflareWorkerFeedDataSource
import com.example.data.FeedAndDiscoveryConfig
import com.example.data.FeedAndDiscoveryDataSource
import com.example.data.FirestoreFeedAndDiscoveryDataSource
import com.example.data.KindredRepository
import com.example.data.KindredMediaApiClient
import com.example.data.ProfileBootstrapGuard
import com.example.data.SocialAndMediaRepository
import com.example.data.TestCommunityRepository
import com.example.model.AdminActivityLogRecord
import com.example.model.ActiveMemberPresenceItem
import com.example.model.BlockRecord
import com.example.model.BlockedUserItem
import com.example.model.BlueTickPlan
import com.example.model.CallAudioChunk
import com.example.model.CallSession
import com.example.model.CallVideoFrame
import com.example.model.ChatMessage
import com.example.model.DiscoveryCandidate
import com.example.model.FavoriteRecord
import com.example.model.FeedComment
import com.example.model.FeedPost
import com.example.model.FollowRecord
import com.example.model.GenuineAnalyticsSummary
import com.example.model.GiftWalletUiState
import com.example.model.GiftWalletTransaction
import com.example.model.GiftWithdrawalRecord
import com.example.model.KindredConstants
import com.example.model.MatchRecord
import com.example.model.MatchThreadItem
import com.example.model.ModerationNoticeRecord
import com.example.model.PrivateUser
import com.example.model.ProfileLikeRecord
import com.example.model.ProfileVerificationRecord
import com.example.model.ProfileVideoItem
import com.example.model.ProfileViewRecord
import com.example.model.PublicProfile
import com.example.model.ReportRecord
import com.example.model.SocialActivityItem
import com.example.model.StoryHighlight
import com.example.model.StoryItem
import com.example.model.SuggestedFriendItem
import com.example.model.TestCommunityOverview
import com.example.model.TestCommunitySummary
import com.example.model.TestDeletionJobSummary
import com.example.model.TypingStatus
import com.example.model.UiState
import com.example.model.UserPresence
import com.example.model.VideoPost
import com.example.model.VisibilityLevel
import com.example.model.filterOutDismissedActivity
import com.example.verification.PhoneVerificationHelper
import com.example.notifications.ActivityNotificationPrefs
import com.example.service.GeoHashMatchingService
import com.example.service.GeoHashSpatialSnapshot
import com.example.util.GeoHashUtils
import com.example.util.LocationAndGeoHelper
import com.example.util.PreparedVideoUpload
import com.example.util.PresenceUtils
import com.example.util.ProfileCompletionUtils
import com.example.util.ProfilePhotoPersistence
import com.example.util.ResolvedDeviceLocation
import com.example.util.TestCommunityAnalytics
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuthRecentLoginRequiredException
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.io.File
import java.util.UUID
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

sealed interface KindredPushAlert {
    data class NewMessage(val matchId: String, val senderName: String, val messageText: String) : KindredPushAlert
    data class IncomingCall(
        val matchId: String,
        val callId: String,
        val callerName: String,
        val callType: String
    ) : KindredPushAlert
    data class NewFollowerAlert(val fromUid: String, val fromName: String) : KindredPushAlert
    data class ModerationNoticeAlert(val notice: ModerationNoticeRecord) : KindredPushAlert
}

data class IncomingCallAlert(
    val session: CallSession,
    val thread: MatchThreadItem
)

data class GeoHashContextMeta(
    val centerGeoHash: String,
    val queryPrecision: Int,
    val queriedCells: List<String>
)

data class DashboardSnapshot(
    val privateUser: PrivateUser?,
    val myProfile: PublicProfile?,
    val discoveryCandidates: List<DiscoveryCandidate>,
    val searchableProfiles: List<DiscoveryCandidate> = emptyList(),
    val matches: List<MatchThreadItem>,
    val geoHashMeta: GeoHashContextMeta?,
    val blockedUsers: List<BlockedUserItem> = emptyList(),
    /** True once the public profile document has actually been observed from Firestore. */
    val profileLoaded: Boolean = false,
    /** True once the private user document has actually been observed from Firestore. */
    val privateUserLoaded: Boolean = false
)

private data class SpatialQueryKey(
    val lat: Double,
    val lng: Double,
    val maxDistanceKm: Double
)

private data class BlockingSnapshot(
    val usersIBlocked: List<BlockRecord>,
    val usersWhoBlockedMe: List<BlockRecord>
) {
    val allBlockedIds: Set<String>
        get() = usersIBlocked.map { it.blockedUid }.toSet() +
            usersWhoBlockedMe.map { it.blockerUid }.toSet()
}

private data class OptimisticProfilePhotoOverride(
    val token: Long,
    val photoUrl: String,
    val allPhotos: List<String>? = null
)

private data class OptimisticLikeEntry(
    val token: Long,
    val liked: Boolean
)

@OptIn(ExperimentalCoroutinesApi::class)
class KindredViewModel(
    private val repository: KindredRepository,
    private val geoService: GeoHashMatchingService,
    val currentUserId: String,
    val userEmail: String?,
    val defaultDisplayName: String?,
    private val socialRepo: SocialAndMediaRepository = repository.socialRepository,
    private val profilePhotoCache: ProfilePhotoPersistence.Cache? = null,
    private val testCommunityRepo: TestCommunityRepository = TestCommunityRepository(),
    private val feedAndDiscoverySource: FeedAndDiscoveryDataSource = CloudflareWorkerFeedDataSource(
        fallbackSource = FirestoreFeedAndDiscoveryDataSource(
            socialRepo = socialRepo,
            kindRepo = repository
        ),
        socialRepo = socialRepo
    )
) : ViewModel() {

    private val _dashboardRetryNonce = MutableStateFlow(0)

    fun retryDashboardSync() {
        _dashboardRetryNonce.value++
        refreshFeed()
    }

    private fun <T> Flow<T>.asFirestoreUiState(label: String): StateFlow<UiState<T>> =
        this.map<T, UiState<T>> { UiState.Success(it) }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val rootError = firestoreError ?: error
                Log.w(TAG, "Error observing $label", rootError)
                emit(UiState.Error(rootError.message ?: "Failed to load $label"))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
                initialValue = UiState.Loading
            )

    private val privateUserSnapshotLoaded = MutableStateFlow(false)
    private val privateUserFlow = repository.observePrivateUser(currentUserId)
        .onEach { privateUserSnapshotLoaded.value = true }
        .catch { error -> Log.w(TAG, "Private user stream interrupted; keeping last known data", error) }
        .onStart { emit(null) }
    private val profileSnapshotLoaded = MutableStateFlow(false)

    // A transient read/network failure must never blank a saved profile (or its picture). Keep the
    // last known profile instead of emitting null, and record that a real snapshot was observed so
    // bootstrap logic cannot mistake "not loaded yet" for "no profile".
    private val myProfileFlow = repository.observeMyPublicProfile(currentUserId)
        .onEach { profile ->
            profileSnapshotLoaded.value = true
            // Remember the confirmed permanent URL so a restart or a slow first snapshot can show
            // the picture instead of a blank avatar until Firestore re-delivers it.
            ProfilePhotoPersistence.resolvePersistedUrl(profile)?.let { url ->
                profilePhotoCache?.remember(currentUserId, url)
            }
        }
        .catch { error -> Log.w(TAG, "Profile stream interrupted; keeping last known profile", error) }
        .onStart { emit(null) }
    private val allProfilesFlow = repository.observeDiscoverableProfiles(currentUserId)
        .catch { emit(emptyList()) }
        .onStart { emit(emptyList()) }
    private val matchesFlow = repository.observeMyMatches(currentUserId)
        .catch { emit(emptyList()) }
        .onStart { emit(emptyList()) }
    private val usersIBlockedFlow = repository.observeUsersIBlocked(currentUserId)
        .catch { emit(emptyList()) }
        .onStart { emit(emptyList()) }
    private val usersWhoBlockedMeFlow = repository.observeUsersWhoBlockedMe(currentUserId)
        .catch { emit(emptyList()) }
        .onStart { emit(emptyList()) }

    private val _latestLocation = MutableStateFlow<ResolvedDeviceLocation?>(null)
    val latestLocation: StateFlow<ResolvedDeviceLocation?> = _latestLocation.asStateFlow()

    private var lastPersistedGeoLat: Double? = null
    private var lastPersistedGeoLng: Double? = null
    private var lastPersistedCity: String? = null
    private var lastPersistedCountry: String? = null
    private var lastGeoPersistMs: Long = 0L

    private val effectiveLocationFlow: Flow<Triple<PrivateUser?, PublicProfile?, ResolvedDeviceLocation?>> = combine(
        privateUserFlow,
        myProfileFlow,
        _latestLocation
    ) { priv, pub, live ->
        Triple(priv, pub, live)
    }

    private val optimisticTokenGenerator = AtomicLong(0L)
    private val _optimisticProfilePhotoOverride = MutableStateFlow<OptimisticProfilePhotoOverride?>(null)

    private val effectiveProfileLocationFlow = combine(
        effectiveLocationFlow,
        _optimisticProfilePhotoOverride
    ) { locationTriple, photoOverride ->
        val cachedPhoto = profilePhotoCache?.lastKnown(currentUserId)
        val baseProfile = locationTriple.second?.let { profile ->
            // A valid saved URL always wins; a missing/temporary one falls back to the last
            // confirmed URL instead of blanking the avatar.
            val resolved = ProfilePhotoPersistence.resolvePersistedUrl(profile, cachedPhoto)
            if (resolved != null && resolved != profile.photoDataUrl) {
                profile.copy(photoDataUrl = resolved, profilePhotos = listOf(resolved))
            } else {
                profile
            }
        }
        val effectiveProfile = if (photoOverride != null) {
            val mergedPhotos = (photoOverride.allPhotos ?: listOf(photoOverride.photoUrl))
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .take(1)
            (baseProfile ?: PublicProfile(
                userId = currentUserId,
                displayName = defaultDisplayName?.takeIf { it.isNotBlank() } ?: "Kindred Member"
            )).copy(
                photoDataUrl = photoOverride.photoUrl,
                profilePhotos = mergedPhotos
            )
        } else {
            baseProfile
        }
        Triple(locationTriple.first, effectiveProfile, locationTriple.third)
    }

    // Real-time GeoHash cell stream keyed by the user's live/stored location and search radius
    private val spatialGeoCellsFlow: Flow<GeoHashSpatialSnapshot?> = effectiveLocationFlow
        .map { (priv, pub, live) ->
            val lat = live?.exactLatitude ?: priv?.exactLatitude ?: pub?.coarseLatitude
            val lng = live?.exactLongitude ?: priv?.exactLongitude ?: pub?.coarseLongitude
            val dist = (priv?.maxDistanceKm ?: 100L).toDouble()
            if (lat != null && lng != null) {
                SpatialQueryKey(
                    lat = LocationAndGeoHelper.roundToCoarse(lat),
                    lng = LocationAndGeoHelper.roundToCoarse(lng),
                    maxDistanceKm = dist
                )
            } else null
        }
        .distinctUntilChanged()
        .flatMapLatest { key ->
            if (key == null) {
                flowOf(null)
            } else {
                geoService.observeSpatialNeighborhood(
                    userId = currentUserId,
                    latitude = key.lat,
                    longitude = key.lng,
                    maxDistanceKm = key.maxDistanceKm
                )
                    .map<GeoHashSpatialSnapshot, GeoHashSpatialSnapshot?> { it }
                    .catch { error ->
                        if (error is CancellationException) throw error
                        Log.w(TAG, "Spatial neighborhood stream fallback", error)
                        emit(null)
                    }
            }
        }

    private val blockingStateFlow: Flow<BlockingSnapshot> = combine(
        usersIBlockedFlow,
        usersWhoBlockedMeFlow
    ) { iBlocked, blockedMe ->
        BlockingSnapshot(
            usersIBlocked = iBlocked,
            usersWhoBlockedMe = blockedMe
        )
    }

    private val sortedMatchesFlow: Flow<List<MatchRecord>> = matchesFlow
        .map { remoteMatches ->
            remoteMatches
                .distinctBy { it.id }
                .sortedByDescending { it.lastMessageAt ?: it.updatedAt ?: it.createdAt ?: Timestamp(0, 0) }
        }

    val dashboardState: StateFlow<UiState<DashboardSnapshot>> = _dashboardRetryNonce.flatMapLatest {
        combine(
            effectiveProfileLocationFlow,
            allProfilesFlow,
            spatialGeoCellsFlow,
            sortedMatchesFlow,
            blockingStateFlow
        ) { locationTriple, allProfiles, spatialSnapshot, matches, blocking ->
        val privateUser = locationTriple.first
        val myProfile = locationTriple.second
        val liveLocation = locationTriple.third

        val blockedIds = blocking.allBlockedIds
        val myLat = liveLocation?.exactLatitude ?: privateUser?.exactLatitude ?: myProfile?.coarseLatitude
        val myLng = liveLocation?.exactLongitude ?: privateUser?.exactLongitude ?: myProfile?.coarseLongitude
        val myInterests = myProfile?.interests ?: emptyList()

        val myGeoHash = spatialSnapshot?.centerGeoHash ?: if (myLat != null && myLng != null) {
            GeoHashUtils.encode(myLat, myLng, 7)
        } else {
            ""
        }

        val firestoreProfiles = if (spatialSnapshot != null && spatialSnapshot.profiles.isNotEmpty()) {
            val cellMap = spatialSnapshot.profiles.associateBy { it.userId }.toMutableMap()
            allProfiles.forEach { legacy ->
                if (legacy.userId !in cellMap && legacy.geohash.isBlank()) {
                    cellMap[legacy.userId] = legacy
                }
            }
            cellMap.values.filter { !it.suspended }
        } else {
            (spatialSnapshot?.profiles ?: allProfiles).filter { !it.suspended }
        }

        val candidates = geoService.rankAndFilterCandidates(
            rawProfiles = firestoreProfiles,
            currentUserId = currentUserId,
            myLat = myLat,
            myLng = myLng,
            myGeoHash = myGeoHash,
            maxDistanceKm = 500.0,
            minAge = 18,
            maxAge = 99,
            interestedIn = "Everyone",
            myInterests = myInterests,
            excludedUserIds = emptySet(),
            blockedUserIds = blockedIds
        )

        val allSearchableMap = LinkedHashMap<String, PublicProfile>().apply {
            allProfiles.forEach { put(it.userId, it) }
            firestoreProfiles.forEach { if (!containsKey(it.userId)) put(it.userId, it) }
        }
        val searchableCandidates = allSearchableMap.values
            .filter { profile ->
                profile.userId.isNotBlank() &&
                    profile.userId != currentUserId &&
                    profile.discoverable &&
                    !profile.suspended &&
                    profile.userId !in blockedIds
            }
            .map { profile ->
                val distKm = if (myLat != null && myLng != null) {
                    LocationAndGeoHelper.calculateDistanceKm(
                        myLat,
                        myLng,
                        profile.coarseLatitude,
                        profile.coarseLongitude
                    )
                } else 0.0
                val sharedInterests = profile.interests.filter { interest ->
                    myInterests.any { mine -> mine.equals(interest, ignoreCase = true) }
                }
                DiscoveryCandidate(
                    profile = profile,
                    distanceKm = distKm,
                    sharedInterests = sharedInterests
                )
            }
            .sortedBy { it.distanceKm }

        val profileById = allSearchableMap
        val matchItems = matches
            .filter { match ->
                val partnerId = match.participantUids.firstOrNull { it != currentUserId } ?: ""
                partnerId.isNotBlank() && partnerId !in blockedIds
            }
            .map { match ->
                val partnerId = match.participantUids.firstOrNull { it != currentUserId } ?: ""
                val partnerProfile = profileById[partnerId]
                val dist = if (myLat != null && myLng != null && partnerProfile != null) {
                    LocationAndGeoHelper.calculateDistanceKm(
                        myLat,
                        myLng,
                        partnerProfile.coarseLatitude,
                        partnerProfile.coarseLongitude
                    )
                } else null
                MatchThreadItem(
                    match = match,
                    partnerId = partnerId,
                    partnerProfile = partnerProfile,
                    distanceKm = dist
                )
            }

        val blockedUserItems = blocking.usersIBlocked.map { block ->
            val name = profileById[block.blockedUid]?.displayName ?: "Kindred Member"
            BlockedUserItem(
                blockedUid = block.blockedUid,
                displayName = name,
                reason = block.reason
            )
        }

        val geoMeta = spatialSnapshot?.let {
            GeoHashContextMeta(
                centerGeoHash = it.centerGeoHash,
                queryPrecision = it.queryPrecision,
                queriedCells = it.queriedCells
            )
        }

        DashboardSnapshot(
            privateUser = privateUser,
            myProfile = myProfile,
            discoveryCandidates = candidates,
            searchableProfiles = searchableCandidates,
            matches = matchItems,
            geoHashMeta = geoMeta,
            blockedUsers = blockedUserItems,
            profileLoaded = profileSnapshotLoaded.value,
            privateUserLoaded = privateUserSnapshotLoaded.value
        )
    }
}.asFirestoreUiState("kindred data")

    private val _selectedMatchId = MutableStateFlow<String?>(null)
    val selectedMatchId: StateFlow<String?> = _selectedMatchId.asStateFlow()

    private val _chatRetryNonce = MutableStateFlow(0)

    val activeChatMessages: StateFlow<UiState<List<ChatMessage>>> = combine(
        _selectedMatchId,
        _chatRetryNonce
    ) { matchId, _ -> matchId }
        .flatMapLatest { matchId ->
            if (matchId.isNullOrBlank()) {
                flowOf(emptyList())
            } else {
                repository.observeMessages(matchId, currentUserId)
            }
        }
        .asFirestoreUiState("chat messages")

    val activePartnerPresence: StateFlow<UserPresence?> = combine(
        _selectedMatchId,
        matchesFlow
    ) { selectedId, matches ->
        val match = matches.firstOrNull { it.id == selectedId }
        match?.participantUids?.firstOrNull { it != currentUserId }.orEmpty()
    }
        .distinctUntilChanged()
        .flatMapLatest { partnerId ->
            if (partnerId.isBlank()) {
                flowOf(null)
            } else {
                repository.observeUserPresence(partnerId, currentUserId)
                    .catch { error ->
                        val firestoreError = generateSequence(error) { it.cause }
                            .filterIsInstance<FirebaseFirestoreException>()
                            .firstOrNull()
                        if (firestoreError == null && error is CancellationException) throw error
                        Log.w(TAG, "Error observing presence for $partnerId", firestoreError ?: error)
                        emit(null)
                    }
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = null
        )

    val activePartnerTyping: StateFlow<TypingStatus?> = combine(
        _selectedMatchId,
        matchesFlow
    ) { selectedId, matches ->
        val match = matches.firstOrNull { it.id == selectedId }
        val partnerId = match?.participantUids?.firstOrNull { it != currentUserId }.orEmpty()
        (selectedId ?: "") to partnerId
    }
        .distinctUntilChanged()
        .flatMapLatest { (matchId, partnerId) ->
            if (matchId.isBlank() || partnerId.isBlank()) {
                flowOf(null)
            } else {
                repository.observePartnerTyping(matchId, partnerId, currentUserId)
                    .catch { error ->
                        val firestoreError = generateSequence(error) { it.cause }
                            .filterIsInstance<FirebaseFirestoreException>()
                            .firstOrNull()
                        if (firestoreError == null && error is CancellationException) throw error
                        Log.w(TAG, "Error observing typing for $partnerId", firestoreError ?: error)
                        emit(null)
                    }
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = null
        )

    val activeMatchCallSession: StateFlow<CallSession?> = _selectedMatchId
        .flatMapLatest { matchId ->
            if (matchId.isNullOrBlank()) {
                flowOf(null)
            } else {
                repository.observeMatchCalls(matchId, currentUserId)
                    .map { calls ->
                        calls.firstOrNull { it.status == "ACTIVE" || it.status == "RINGING" }
                    }
                    .catch { error ->
                        val firestoreError = generateSequence(error) { it.cause }
                            .filterIsInstance<FirebaseFirestoreException>()
                            .firstOrNull()
                        if (firestoreError == null && error is CancellationException) throw error
                        Log.w(TAG, "Error observing calls for match=$matchId", firestoreError ?: error)
                        emit(null)
                    }
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = null
        )

    private val allMatchCallSessionsFlow: Flow<List<CallSession>> = matchesFlow
        .map { matches -> matches.map { it.id }.distinct().sorted() }
        .distinctUntilChanged()
        .flatMapLatest { matchIds ->
            if (matchIds.isEmpty()) {
                flowOf(emptyList())
            } else {
                val perMatchFlows = matchIds.map { matchId ->
                    repository.observeMatchCalls(matchId, currentUserId)
                        .catch { error ->
                            if (error is CancellationException) throw error
                            emit(emptyList())
                        }
                }
                combine(perMatchFlows) { arrays ->
                    arrays.flatMap { it }
                        .filter { it.status == "RINGING" || it.status == "ACTIVE" }
                        .sortedByDescending { it.updatedAt ?: it.createdAt ?: Timestamp(0, 0) }
                }
            }
        }

    val globalCallSession: StateFlow<CallSession?> = allMatchCallSessionsFlow
        .map { sessions ->
            sessions.firstOrNull { it.status == "ACTIVE" }
                ?: sessions.firstOrNull { it.status == "RINGING" }
        }
        .catch { error ->
            if (error is CancellationException) throw error
            emit(null)
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = null
        )

    val globalIncomingCallAlert: StateFlow<IncomingCallAlert?> = combine(
        allMatchCallSessionsFlow,
        matchesFlow,
        allProfilesFlow
    ) { sessions, matches, profiles ->
        val ringing = sessions.firstOrNull { it.status == "RINGING" && it.calleeUid == currentUserId }
            ?: return@combine null
        val match = matches.firstOrNull { it.id == ringing.matchId }
            ?: MatchRecord(
                id = ringing.matchId,
                participantUids = ringing.participantUids,
                createdBy = ringing.callerUid
            )
        val partnerId = ringing.callerUid.takeIf { it.isNotBlank() }
            ?: match.participantUids.firstOrNull { it != currentUserId }
            ?: ""
        val partnerProfile = profiles.firstOrNull { it.userId == partnerId }
        val thread = MatchThreadItem(
            match = match,
            partnerId = partnerId,
            partnerProfile = partnerProfile,
            distanceKm = null
        )
        IncomingCallAlert(session = ringing, thread = thread)
    }
        .catch { error ->
            if (error is CancellationException) throw error
            emit(null)
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = null
        )

    val activeCallAudioChunks: StateFlow<List<CallAudioChunk>> = combine(
        activeMatchCallSession,
        globalCallSession
    ) { selectedCall, globalCall ->
        val call = selectedCall ?: globalCall
        call?.takeIf { it.status == "ACTIVE" }
    }
        .distinctUntilChanged { a, b -> a?.id == b?.id && a?.status == b?.status }
        .flatMapLatest { session ->
            if (session == null) {
                flowOf(emptyList())
            } else {
                repository.observeCallAudioChunks(session.matchId, session.id, currentUserId)
                    .map { chunks -> chunks.filter { it.senderUid != currentUserId } }
                    .catch { error ->
                        if (error is CancellationException) throw error
                        emit(emptyList())
                    }
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = emptyList()
        )

    val activeCallVideoFrames: StateFlow<List<CallVideoFrame>> = combine(
        activeMatchCallSession,
        globalCallSession
    ) { selectedCall, globalCall ->
        val call = selectedCall ?: globalCall
        call?.takeIf { it.status == "ACTIVE" }
    }
        .distinctUntilChanged { a, b -> a?.id == b?.id && a?.status == b?.status }
        .flatMapLatest { session ->
            if (session == null) {
                flowOf(emptyList())
            } else {
                repository.observeCallVideoFrames(session.matchId, session.id, currentUserId)
                    .map { frames -> frames.filter { it.senderUid != currentUserId } }
                    .catch { error ->
                        if (error is CancellationException) throw error
                        emit(emptyList())
                    }
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = emptyList()
        )

    // --- Live Presence Directory (Online Now & Recently Left) ---

    val allPresenceState: StateFlow<List<UserPresence>> = socialRepo.observeAllPresence(currentUserId)
        .catch { error ->
            if (error is CancellationException) throw error
            emit(emptyList())
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = emptyList()
        )

    val activeMembersState: StateFlow<List<ActiveMemberPresenceItem>> = combine(
        allPresenceState,
        allProfilesFlow,
        blockingStateFlow
    ) { presences, profiles, blocking ->
        val blockedIds = blocking.allBlockedIds
        val presenceByUid = presences.associateBy { it.userId }
        val now = System.currentTimeMillis()
        profiles
            .filter { p ->
                p.userId.isNotBlank() &&
                    p.userId != currentUserId &&
                    p.discoverable &&
                    !p.suspended &&
                    p.userId !in blockedIds
            }
            .mapNotNull { profile ->
                val presence = presenceByUid[profile.userId] ?: return@mapNotNull null
                if (profile.hideOnlineStatus || presence.hideOnlineStatus) return@mapNotNull null
                val display = PresenceUtils.resolvePresenceDisplay(presence, now)
                ActiveMemberPresenceItem(
                    profile = profile,
                    presence = presence,
                    isOnline = display.isOnline,
                    isRecentlyLeft = display.isRecentlyLeft,
                    statusLabel = display.label
                )
            }
            .sortedWith(
                compareByDescending<ActiveMemberPresenceItem> { it.isOnline }
                    .thenByDescending { it.isRecentlyLeft }
                    .thenByDescending { it.presence.lastSeenAt?.toDate()?.time ?: 0L }
            )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = emptyList()
    )

    private val profileFeedPostsFlows = ConcurrentHashMap<String, StateFlow<List<FeedPost>>>()
    private val profileVideoPostsFlows = ConcurrentHashMap<String, StateFlow<List<VideoPost>>>()

    fun observeUserProfileFeedPosts(userId: String): Flow<List<FeedPost>> {
        val cleanUid = userId.trim()
        if (cleanUid.isBlank() || currentUserId.isBlank()) return flowOf(emptyList())
        return profileFeedPostsFlows.getOrPut(cleanUid) {
            combine(
                socialRepo.observeUserProfileFeedPosts(cleanUid)
                    .catch { error ->
                        if (error is CancellationException) throw error
                        emit(emptyList())
                    },
                _pendingDeletedFeedPostIds,
                _optimisticFeedPostLikes
            ) { posts, deletedPostIds, likeOverrides ->
                posts
                    .filter { post ->
                        val resolvedId = post.id.ifBlank { post.postId }
                        resolvedId !in deletedPostIds
                    }
                    .map { post ->
                        val resolvedId = post.id.ifBlank { post.postId }
                        val entry = likeOverrides[resolvedId]
                        if (entry == null) post
                        else post.copy(likedByUids = applyOptimisticLikeList(post.likedByUids, entry))
                    }
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
                initialValue = emptyList()
            )
        }
    }

    fun observeUserProfileVideoPosts(userId: String): Flow<List<VideoPost>> {
        val cleanUid = userId.trim()
        if (cleanUid.isBlank() || currentUserId.isBlank()) return flowOf(emptyList())
        return profileVideoPostsFlows.getOrPut(cleanUid) {
            combine(
                socialRepo.observeUserProfileVideoPosts(cleanUid)
                    .catch { error ->
                        if (error is CancellationException) throw error
                        emit(emptyList())
                    },
                _pendingDeletedVideoPostIds,
                _optimisticVideoPostLikes
            ) { posts, deletedVideoIds, likeOverrides ->
                posts
                    .filter { it.id !in deletedVideoIds }
                    .map { post ->
                        val entry = likeOverrides[post.id]
                        if (entry == null) post
                        else post.copy(likedByUids = applyOptimisticLikeList(post.likedByUids, entry))
                    }
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
                initialValue = emptyList()
            )
        }
    }

    // --- Social Graph: Follows, Followers, Following & Suggested Profiles ---

    val allFollowsState: StateFlow<List<FollowRecord>> = combine(
        socialRepo.observeAllFollows(currentUserId).catch { emit(emptyList()) },
        blockingStateFlow
    ) { follows, blocking ->
        val blocked = blocking.allBlockedIds
        follows.filter { it.followerUid !in blocked && it.followingUid !in blocked }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = emptyList()
    )

    private val _optimisticFollowingOverrides = MutableStateFlow<Map<String, Boolean>>(emptyMap())

    val followingIdsState: StateFlow<Set<String>> = combine(
        allFollowsState,
        _optimisticFollowingOverrides
    ) { list, overrides ->
        if (currentUserId.isBlank()) return@combine emptySet()
        val base = list
            .filter { it.followerUid == currentUserId && it.followingUid.isNotBlank() }
            .map { it.followingUid }
            .toMutableSet()
        overrides.forEach { (uid, isFollowing) ->
            if (isFollowing) {
                base.add(uid)
            } else {
                base.remove(uid)
            }
        }
        base
    }
    .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = emptySet()
    )

    val followerIdsState: StateFlow<Set<String>> = allFollowsState
        .map { list ->
            list.filter { it.followingUid == currentUserId }.map { it.followerUid }.toSet()
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = emptySet()
        )

    fun isFollowingUid(uid: String): Boolean = uid in followingIdsState.value

    val suggestedProfilesState: StateFlow<List<SuggestedFriendItem>> = combine(
        dashboardState,
        followingIdsState,
        blockingStateFlow
    ) { dashUi, followingIds, blocking ->
        val snap = (dashUi as? UiState.Success)?.data ?: return@combine emptyList()
        val myProfile = snap.myProfile
        val myInterests = myProfile?.interests.orEmpty()
        val myCity = myProfile?.cityLabel.orEmpty()
        val myCountry = myProfile?.country.orEmpty()
        val blockedIds = blocking.allBlockedIds
        val friendIds = snap.matches.map { it.partnerId }.filter { it.isNotBlank() }.toSet()

        snap.searchableProfiles
            .filter { c ->
                val uid = c.profile.userId
                uid.isNotBlank() &&
                    uid != currentUserId &&
                    uid !in followingIds &&
                    uid !in blockedIds &&
                    uid !in friendIds &&
                    c.profile.discoverable &&
                    !c.profile.suspended
            }
            .distinctBy { it.profile.userId }
            .map { candidate ->
                val p = candidate.profile
                val shared = p.interests.filter { i -> myInterests.any { m -> m.equals(i, ignoreCase = true) } }
                val sameCity = myCity.isNotBlank() && p.cityLabel.equals(myCity, ignoreCase = true)
                val sameCountry = myCountry.isNotBlank() && p.country.equals(myCountry, ignoreCase = true)
                val score = (shared.size * 20) +
                    (if (sameCity) 25 else 0) +
                    (if (sameCountry) 10 else 0) +
                    (50 - candidate.distanceKm.toInt().coerceIn(0, 50))
                SuggestedFriendItem(
                    profile = p,
                    sharedInterests = shared,
                    sameCity = sameCity,
                    sameCountry = sameCountry,
                    distanceKm = candidate.distanceKm,
                    score = score
                )
            }
            .sortedByDescending { it.score }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = emptyList()
    )

    // --- Profile Views & Favorites ---

    val profileViewsState: StateFlow<List<ProfileViewRecord>> = socialRepo.observeIncomingProfileViews(currentUserId)
        .catch { error ->
            if (error is CancellationException) throw error
            emit(emptyList())
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = emptyList()
        )

    private val _optimisticFeedPostLikes = MutableStateFlow<Map<String, OptimisticLikeEntry>>(emptyMap())
    private val _optimisticVideoPostLikes = MutableStateFlow<Map<String, OptimisticLikeEntry>>(emptyMap())
    private val _optimisticProfileLikes = MutableStateFlow<Map<String, OptimisticLikeEntry>>(emptyMap())
    private val _optimisticCommentLikes = MutableStateFlow<Map<String, OptimisticLikeEntry>>(emptyMap())

    private fun applyOptimisticLikeList(
        likedByUids: List<String>,
        overrideEntry: OptimisticLikeEntry?
    ): List<String> {
        if (overrideEntry == null || currentUserId.isBlank()) return likedByUids
        return if (overrideEntry.liked) {
            if (currentUserId in likedByUids) likedByUids else likedByUids + currentUserId
        } else {
            if (currentUserId !in likedByUids) likedByUids else likedByUids.filterNot { it == currentUserId }
        }
    }

    val profileLikesState: StateFlow<List<ProfileLikeRecord>> = combine(
        socialRepo.observeProfileLikes(currentUserId).catch { error ->
            if (error is CancellationException) throw error
            emit(emptyList())
        },
        _optimisticProfileLikes
    ) { likes, overrides ->
        if (overrides.isEmpty() || currentUserId.isBlank()) {
            likes
        } else {
            val filtered = likes.filter { record ->
                if (record.fromUid != currentUserId) true
                else overrides[record.toUid]?.liked ?: true
            }.toMutableList()
            overrides.forEach { (targetUid, entry) ->
                if (entry.liked && filtered.none { it.fromUid == currentUserId && it.toUid == targetUid }) {
                    filtered.add(
                        ProfileLikeRecord(
                            id = "${currentUserId}_$targetUid",
                            fromUid = currentUserId,
                            toUid = targetUid
                        )
                    )
                }
            }
            filtered
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = emptyList()
    )

    val favoritesState: StateFlow<List<FavoriteRecord>> = socialRepo.observeFavorites(currentUserId)
        .catch { error ->
            if (error is CancellationException) throw error
            emit(emptyList())
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = emptyList()
        )

    // --- 24h Stories & Video Feed ---

    private val _pendingDeletedStoryIds = MutableStateFlow<Set<String>>(emptySet())
    private val _pendingDeletedVideoPostIds = MutableStateFlow<Set<String>>(emptySet())
    private val _pendingDeletedProfileVideoIds = MutableStateFlow<Set<String>>(emptySet())
    private val _pendingDeletedFeedPostIds = MutableStateFlow<Set<String>>(emptySet())
    private val _storyExpiryTickMs = MutableStateFlow(System.currentTimeMillis())

    private data class VisibilityContext(
        val profilesByUid: Map<String, PublicProfile>,
        val followingIds: Set<String>,
        val friendIds: Set<String>
    )

    private val visibilityContextFlow: Flow<VisibilityContext> = combine(
        allProfilesFlow,
        myProfileFlow,
        followingIdsState,
        matchesFlow
    ) { profiles, myProfile, followingIds, matches ->
        val profilesByUid = buildMap<String, PublicProfile> {
            profiles.forEach { put(it.userId, it) }
            myProfile?.let { put(it.userId, it) }
        }
        val friendIds = matches.flatMap { it.participantUids }.filter { it.isNotBlank() && it != currentUserId }.toSet()
        VisibilityContext(
            profilesByUid = profilesByUid,
            followingIds = followingIds,
            friendIds = friendIds
        )
    }

    val activeStoriesState: StateFlow<List<StoryItem>> = combine(
        socialRepo.observeActiveStories(currentUserId).catch { emit(emptyList()) },
        blockingStateFlow,
        _pendingDeletedStoryIds,
        _storyExpiryTickMs,
        visibilityContextFlow
    ) { stories, blocking, deletedStoryIds, nowMs, vis ->
        val blocked = blocking.allBlockedIds
        stories.filter { story ->
            story.userId !in blocked &&
                story.id !in deletedStoryIds &&
                !story.isExpiredAt(nowMs) &&
                ProfileCompletionUtils.canViewerSeeStory(
                    authorProfile = vis.profilesByUid[story.userId],
                    viewerId = currentUserId,
                    isFollowing = story.userId in vis.followingIds,
                    isFriend = story.userId in vis.friendIds
                )
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = emptyList()
    )

    val videoFeedState: StateFlow<List<VideoPost>> = combine(
        socialRepo.observeVideoFeed(currentUserId).catch { emit(emptyList()) },
        blockingStateFlow,
        _pendingDeletedVideoPostIds,
        _optimisticVideoPostLikes,
        visibilityContextFlow
    ) { posts, blocking, deletedVideoIds, likeOverrides, vis ->
        val blocked = blocking.allBlockedIds
        posts
            .filter { post ->
                post.userId !in blocked &&
                    post.id !in deletedVideoIds &&
                    ProfileCompletionUtils.canViewerSeeProfileReel(
                        authorProfile = vis.profilesByUid[post.userId],
                        viewerId = currentUserId,
                        isFollowing = post.userId in vis.followingIds,
                        isFriend = post.userId in vis.friendIds
                    )
            }
            .map { post ->
                val entry = likeOverrides[post.id]
                if (entry == null) post else post.copy(likedByUids = applyOptimisticLikeList(post.likedByUids, entry))
            }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = emptyList()
    )

    // --- Social Timeline Feed Posts & Comments ---

    private val _isFeedRefreshing = MutableStateFlow(false)
    val isFeedRefreshing: StateFlow<Boolean> = _isFeedRefreshing.asStateFlow()
    private val _feedErrorMessage = MutableStateFlow<String?>(null)
    val feedErrorMessage: StateFlow<String?> = _feedErrorMessage.asStateFlow()
    val hasMoreFeedPosts: StateFlow<Boolean> = socialRepo.hasMoreFeedPosts
    val isLoadingMoreFeedPosts: StateFlow<Boolean> = socialRepo.isLoadingMoreFeedPosts
    private val isAutoFeedRefreshing = AtomicBoolean(false)

    fun loadMoreFeedPosts() {
        if (currentUserId.isBlank()) return
        if (!hasMoreFeedPosts.value || isLoadingMoreFeedPosts.value) return
        viewModelScope.launch {
            socialRepo.loadMoreFeedPosts(currentUserId)
        }
    }

    /**
     * Turns raw Firestore/network errors into a message fit for the feed UI.
     * The raw text (for example "RESOURCE_EXHAUSTED ... quota") is logged, never shown.
     */
    private fun friendlyFeedError(error: Throwable): String {
        val raw = error.message.orEmpty()
        return when {
            raw.contains("RESOURCE_EXHAUSTED", ignoreCase = true) ||
                raw.contains("quota", ignoreCase = true) ->
                "Kindred is temporarily unavailable because the daily data limit was reached. Please try again later."
            raw.contains("UNAVAILABLE", ignoreCase = true) ||
                raw.contains("network", ignoreCase = true) ->
                "No connection right now. Check your internet and try again."
            else -> "Unable to refresh feed from server"
        }
    }

    fun refreshFeed() {
        if (currentUserId.isBlank()) return
        if (_isFeedRefreshing.value) return
        viewModelScope.launch {
            _isFeedRefreshing.value = true
            _feedErrorMessage.value = null
            try {
                kotlinx.coroutines.supervisorScope {
                    val uid = currentUserId
                    val postsJob = async { feedAndDiscoverySource.fetchFeedPosts(uid) }
                    val storiesJob = async { socialRepo.fetchLatestActiveStories(uid) }
                    val videosJob = async { feedAndDiscoverySource.fetchVideoFeed(uid) }
                    val postsRes = postsJob.await()
                    runCatching { storiesJob.await() }
                    runCatching { videosJob.await() }
                    postsRes.onFailure { err ->
                        Log.w(TAG, "Feed refresh failed: ${err.message}")
                        val message = friendlyFeedError(err)
                        _feedErrorMessage.value = message
                        _actionStatusMessage.value = message
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Feed refresh failed gracefully", e)
                val message = friendlyFeedError(e)
                _feedErrorMessage.value = message
                _actionStatusMessage.value = message
            } finally {
                delay(250L)
                _isFeedRefreshing.value = false
            }
        }
    }

    fun autoRefreshFeed() {
        if (currentUserId.isBlank()) return
        if (!isAutoFeedRefreshing.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                withTimeoutOrNull(8_000L) {
                    val uid = currentUserId
                    val postsJob = async { feedAndDiscoverySource.fetchFeedPosts(uid) }
                    val storiesJob = async { socialRepo.fetchLatestActiveStories(uid) }
                    val videosJob = async { feedAndDiscoverySource.fetchVideoFeed(uid) }
                    postsJob.await()
                    storiesJob.await()
                    videosJob.await()
                    _feedErrorMessage.value = null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Silent background auto-refresh: never disturb the user on transient offline checks
            } finally {
                isAutoFeedRefreshing.set(false)
            }
        }
    }

    val feedPostsState: StateFlow<List<FeedPost>> = combine(
        socialRepo.observeFeedPosts(currentUserId).catch { emit(emptyList()) },
        blockingStateFlow,
        _pendingDeletedFeedPostIds,
        _optimisticFeedPostLikes,
        visibilityContextFlow
    ) { posts, blocking, deletedPostIds, likeOverrides, vis ->
        val blocked = blocking.allBlockedIds
        posts
            .filter { post ->
                val resolvedId = post.id.ifBlank { post.postId }
                post.userId !in blocked &&
                    resolvedId !in deletedPostIds &&
                    ProfileCompletionUtils.canViewerSeeProfilePost(
                        authorProfile = vis.profilesByUid[post.userId],
                        postMediaType = post.mediaType,
                        viewerId = currentUserId,
                        isFollowing = post.userId in vis.followingIds,
                        isFriend = post.userId in vis.friendIds
                    )
            }
            .map { post ->
                val resolvedId = post.id.ifBlank { post.postId }
                val entry = likeOverrides[resolvedId]
                if (entry == null) post else post.copy(likedByUids = applyOptimisticLikeList(post.likedByUids, entry))
            }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = emptyList()
    )

    val followingFeedPostsState: StateFlow<List<FeedPost>> = combine(
        feedPostsState,
        followingIdsState
    ) { posts, followingIds ->
        val visibleIds = followingIds + currentUserId
        posts.filter { it.userId in visibleIds }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = emptyList()
    )

    private val myPostCommentsActivityFlow: Flow<List<Pair<FeedPost, List<FeedComment>>>> = feedPostsState
        .map { posts -> posts.filter { it.userId == currentUserId }.take(10) }
        .distinctUntilChanged { a, b -> a.map { it.id } == b.map { it.id } }
        .flatMapLatest { myPosts ->
            if (myPosts.isEmpty()) {
                flowOf(emptyList())
            } else {
                val perPost = myPosts.map { post ->
                    socialRepo.observePostComments(post.id, currentUserId)
                        .catch { emit(emptyList()) }
                        .map { comments -> post to comments }
                }
                combine(perPost) { it.toList() }
            }
        }

    private val myReelCommentsActivityFlow: Flow<List<Pair<VideoPost, List<FeedComment>>>> = videoFeedState
        .map { reels -> reels.filter { it.userId == currentUserId }.take(10) }
        .distinctUntilChanged { a, b -> a.map { it.id } == b.map { it.id } }
        .flatMapLatest { myReels ->
            if (myReels.isEmpty()) {
                flowOf(emptyList())
            } else {
                val perReel = myReels.map { reel ->
                    socialRepo.observeVideoPostComments(reel.id, currentUserId)
                        .catch { emit(emptyList()) }
                        .map { comments -> reel to comments }
                }
                combine(perReel) { it.toList() }
            }
        }

    val moderationNoticesState: StateFlow<List<ModerationNoticeRecord>> = socialRepo.observeModerationNotices(currentUserId)
        .catch { error ->
            if (error is CancellationException) throw error
            emit(emptyList())
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = emptyList()
        )

    private val locallyDismissedActivityIds = MutableStateFlow<Set<String>>(emptySet())
    private val _seenActivityIds = MutableStateFlow<Set<String>>(emptySet())
    val seenActivityIdsState: StateFlow<Set<String>> = _seenActivityIds.asStateFlow()

    fun hydrateActivityPrefs(context: Context) {
        if (currentUserId.isBlank()) return
        val persistedSeen = ActivityNotificationPrefs.getSeenIds(context, currentUserId)
        val persistedDismissed = ActivityNotificationPrefs.getDismissedIds(context, currentUserId)
        if (persistedSeen.isNotEmpty()) {
            _seenActivityIds.update { it + persistedSeen }
        }
        if (persistedDismissed.isNotEmpty()) {
            locallyDismissedActivityIds.update { it + persistedDismissed }
            _seenActivityIds.update { it + persistedDismissed }
        }
    }

    fun markActivitiesSeen(context: Context, activityIds: Collection<String>) {
        val cleanIds = activityIds.map { it.trim() }.filter { it.isNotBlank() }
        if (cleanIds.isEmpty()) return
        _seenActivityIds.update { it + cleanIds }
        ActivityNotificationPrefs.markSeen(context, currentUserId, cleanIds)
    }

    private val dismissedActivityIdsFlow: Flow<Set<String>> = combine(
        socialRepo.observeDismissedActivityIds(currentUserId)
            .catch { error ->
                if (error is CancellationException) throw error
                emit(emptySet())
            }
            .onStart { emit(emptySet()) },
        locallyDismissedActivityIds
    ) { serverIds, localIds -> serverIds + localIds }

    val socialActivityState: StateFlow<List<SocialActivityItem>> = combine(
        allFollowsState,
        feedPostsState,
        videoFeedState,
        myPostCommentsActivityFlow,
        myReelCommentsActivityFlow,
        allProfilesFlow,
        blockingStateFlow,
        moderationNoticesState,
        dismissedActivityIdsFlow
    ) { values ->
        runCatching {
            @Suppress("UNCHECKED_CAST")
            val follows = values[0] as List<FollowRecord>
            @Suppress("UNCHECKED_CAST")
            val posts = values[1] as List<FeedPost>
            @Suppress("UNCHECKED_CAST")
            val reels = values[2] as List<VideoPost>
            @Suppress("UNCHECKED_CAST")
            val postCommentPairs = values[3] as List<Pair<FeedPost, List<FeedComment>>>
            @Suppress("UNCHECKED_CAST")
            val reelCommentPairs = values[4] as List<Pair<VideoPost, List<FeedComment>>>
            @Suppress("UNCHECKED_CAST")
            val profiles = values[5] as List<PublicProfile>
            val blocking = values[6] as BlockingSnapshot
            @Suppress("UNCHECKED_CAST")
            val modNotices = values[7] as List<ModerationNoticeRecord>
            @Suppress("UNCHECKED_CAST")
            val dismissedActivityIds = values[8] as Set<String>

            val blocked = blocking.allBlockedIds
            val profileMap = profiles.associateBy { it.userId }
            val items = mutableListOf<SocialActivityItem>()

            // New followers
            follows.filter { it.followingUid == currentUserId && it.followerUid != currentUserId && it.followerUid !in blocked }
                .forEach { follow ->
                    val actor = profileMap[follow.followerUid]
                    items += SocialActivityItem.NewFollower(
                        id = "follow_${follow.id}",
                        timestampMs = follow.createdAt?.toDate()?.time ?: 0L,
                        actorUid = follow.followerUid,
                        actorName = actor?.displayName ?: follow.followerName.ifBlank { "Kindred Member" },
                        actorPhoto = actor?.activeProfilePhotoUrl() ?: follow.followerPhoto,
                        follow = follow
                    )
                }

            // Likes on user's posts
            posts.filter { it.userId == currentUserId }
                .forEach { post ->
                    val baseTs = post.createdAt?.toDate()?.time ?: 0L
                    post.likedByUids.filter { it != currentUserId && it !in blocked }
                        .forEach { likerUid ->
                            val actor = profileMap[likerUid]
                            items += SocialActivityItem.PostLike(
                                id = "postlike_${post.id}_$likerUid",
                                timestampMs = baseTs,
                                actorUid = likerUid,
                                actorName = actor?.displayName ?: "Kindred Member",
                                actorPhoto = actor?.activeProfilePhotoUrl(),
                                post = post
                            )
                        }
                }

            // Likes on user's reels
            reels.filter { it.userId == currentUserId }
                .forEach { reel ->
                    val baseTs = reel.createdAt?.toDate()?.time ?: 0L
                    reel.likedByUids.filter { it != currentUserId && it !in blocked }
                        .forEach { likerUid ->
                            val actor = profileMap[likerUid]
                            items += SocialActivityItem.ReelLike(
                                id = "reellike_${reel.id}_$likerUid",
                                timestampMs = baseTs,
                                actorUid = likerUid,
                                actorName = actor?.displayName ?: "Kindred Member",
                                actorPhoto = actor?.activeProfilePhotoUrl(),
                                reel = reel
                            )
                        }
                }

            // Comments on user's posts
            postCommentPairs.forEach { (post, comments) ->
                comments.filter { it.userId != currentUserId && it.userId !in blocked }
                    .forEach { comment ->
                        val actor = profileMap[comment.userId]
                        items += SocialActivityItem.PostComment(
                            id = "postcomment_${post.id}_${comment.id}",
                            timestampMs = comment.createdAt?.toDate()?.time ?: (post.createdAt?.toDate()?.time ?: 0L),
                            actorUid = comment.userId,
                            actorName = actor?.displayName ?: comment.authorName.ifBlank { "Kindred Member" },
                            actorPhoto = actor?.activeProfilePhotoUrl() ?: comment.authorPhoto,
                            post = post,
                            comment = comment
                        )
                    }
            }

            // Comments on user's reels
            reelCommentPairs.forEach { (reel, comments) ->
                comments.filter { it.userId != currentUserId && it.userId !in blocked }
                    .forEach { comment ->
                        val actor = profileMap[comment.userId]
                        items += SocialActivityItem.ReelComment(
                            id = "reelcomment_${reel.id}_${comment.id}",
                            timestampMs = comment.createdAt?.toDate()?.time ?: (reel.createdAt?.toDate()?.time ?: 0L),
                            actorUid = comment.userId,
                            actorName = actor?.displayName ?: comment.authorName.ifBlank { "Kindred Member" },
                            actorPhoto = actor?.activeProfilePhotoUrl() ?: comment.authorPhoto,
                            reel = reel,
                            comment = comment
                        )
                    }
            }

            // Moderator content removal notices
            modNotices.forEach { notice ->
                items += SocialActivityItem.ModerationRemoval(
                    id = "modnotice_${notice.id}",
                    timestampMs = notice.createdAt?.toDate()?.time ?: System.currentTimeMillis(),
                    actorUid = notice.moderatorUid,
                    actorName = "Kindred Moderation",
                    actorPhoto = null,
                    notice = notice
                )
            }

            items.filterOutDismissedActivity(dismissedActivityIds).sortedByDescending { it.timestampMs }
        }.getOrDefault(emptyList())
    }
        .catch { error ->
            if (error is CancellationException) throw error
            emit(emptyList())
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = emptyList()
        )

    fun observeFeedComments(postId: String): Flow<List<FeedComment>> {
        val cleanPostId = postId.trim()
        if (cleanPostId.isBlank()) return flowOf(emptyList())
        return combine(
            socialRepo.observePostComments(cleanPostId, currentUserId).catch { emit(emptyList()) },
            _optimisticCommentLikes
        ) { comments, overrides ->
            comments.map { comment ->
                val entry = overrides["feed:$cleanPostId:${comment.id}"]
                if (entry == null) comment else comment.copy(likedByUids = applyOptimisticLikeList(comment.likedByUids, entry))
            }
        }
    }

    // --- Admin Moderation ---

    private val _isAdminUser = MutableStateFlow(
        userEmail?.equals(KindredConstants.ADMIN_EMAIL, ignoreCase = true) == true
    )
    val isAdminUser: StateFlow<Boolean> = _isAdminUser.asStateFlow()

    val adminReportsState: StateFlow<List<ReportRecord>> = _isAdminUser
        .flatMapLatest { isAdmin ->
            socialRepo.observeAdminReports(currentUserId, isAdmin)
        }
        .catch { error ->
            if (error is CancellationException) throw error
            emit(emptyList())
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = emptyList()
        )

    val adminAllProfilesState: StateFlow<List<PublicProfile>> = _isAdminUser
        .flatMapLatest { isAdmin ->
            socialRepo.observeAllProfilesForAdmin(currentUserId, isAdmin)
        }
        .catch { error ->
            if (error is CancellationException) throw error
            emit(emptyList())
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = emptyList()
        )

    val myVerificationState: StateFlow<ProfileVerificationRecord?> =
        socialRepo.observeMyVerification(currentUserId)
            .catch { error ->
                if (error is CancellationException) throw error
                emit(null)
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
                initialValue = null
            )

    val adminVerificationsState: StateFlow<List<ProfileVerificationRecord>> = _isAdminUser
        .flatMapLatest { isAdmin ->
            socialRepo.observeAllVerificationsForAdmin(currentUserId, isAdmin)
        }
        .catch { error ->
            if (error is CancellationException) throw error
            emit(emptyList())
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = emptyList()
        )

    val adminActivityLogState: StateFlow<List<AdminActivityLogRecord>> = _isAdminUser
        .flatMapLatest { isAdmin ->
            socialRepo.observeAdminActivityLog(currentUserId, isAdmin)
        }
        .catch { error ->
            if (error is CancellationException) throw error
            emit(emptyList())
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = emptyList()
        )

    val genuineAnalyticsState: StateFlow<GenuineAnalyticsSummary> = combine(
        combine(allProfilesFlow, adminAllProfilesState) { discoverable, adminProfiles ->
            adminProfiles.ifEmpty { discoverable }
        },
        feedPostsState,
        activeStoriesState,
        allFollowsState,
        adminVerificationsState
    ) { profiles, posts, stories, follows, verifications ->
        TestCommunityAnalytics.summarizeGenuineAnalytics(
            allProfiles = profiles,
            feedPosts = posts,
            stories = stories,
            follows = follows,
            verifications = verifications
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = GenuineAnalyticsSummary()
    )

    private val _testCommunityOverview = MutableStateFlow(TestCommunityOverview())
    val testCommunityOverviewState: StateFlow<TestCommunityOverview> = _testCommunityOverview.asStateFlow()

    private val _testCommunityBusy = MutableStateFlow(false)
    val testCommunityBusy: StateFlow<Boolean> = _testCommunityBusy.asStateFlow()

    private val _testCommunityError = MutableStateFlow<String?>(null)
    val testCommunityErrorState: StateFlow<String?> = _testCommunityError.asStateFlow()

    private val _testCommunityDeletionReport = MutableStateFlow<TestDeletionJobSummary?>(null)
    val testCommunityDeletionReport: StateFlow<TestDeletionJobSummary?> = _testCommunityDeletionReport.asStateFlow()

    fun clearTestCommunityError() {
        _testCommunityError.value = null
    }

    fun clearTestCommunityDeletionReport() {
        _testCommunityDeletionReport.value = null
    }

    fun refreshTestCommunityOverview(
        communityId: String = TestCommunitySummary.DEFAULT_COMMUNITY_ID
    ) {
        if (!_isAdminUser.value) return
        viewModelScope.launch {
            _testCommunityBusy.value = true
            _testCommunityError.value = null
            testCommunityRepo.fetchOverview(communityId)
                .onSuccess { overview ->
                    _testCommunityOverview.value = overview
                }
                .onFailure { err ->
                    _testCommunityError.value = err.localizedMessage ?: "Failed to load Test Community status."
                }
            _testCommunityBusy.value = false
        }
    }

    fun generateTestCommunity(
        communityId: String = TestCommunitySummary.DEFAULT_COMMUNITY_ID
    ) {
        if (!_isAdminUser.value || _testCommunityBusy.value) return
        viewModelScope.launch {
            _testCommunityBusy.value = true
            _testCommunityError.value = null
            testCommunityRepo.generateCommunity(communityId = communityId, seedInitialActivity = true)
                .onSuccess { (createdCount, totalCount) ->
                    _actionStatusMessage.value = if (createdCount > 0) {
                        "Generated $createdCount test accounts ($totalCount total)."
                    } else {
                        "All $totalCount test accounts are already present."
                    }
                    testCommunityRepo.fetchOverview(communityId).onSuccess { overview ->
                        _testCommunityOverview.value = overview
                    }
                    autoRefreshFeed()
                }
                .onFailure { err ->
                    val message = err.localizedMessage ?: "Failed to generate test accounts."
                    _testCommunityError.value = message
                    _actionStatusMessage.value = message
                }
            _testCommunityBusy.value = false
        }
    }

    fun controlTestCommunity(
        action: String,
        communityId: String = TestCommunitySummary.DEFAULT_COMMUNITY_ID,
        maxActions: Int = 6
    ) {
        if (!_isAdminUser.value || _testCommunityBusy.value) return
        viewModelScope.launch {
            _testCommunityBusy.value = true
            _testCommunityError.value = null
            testCommunityRepo.controlAutomation(action = action, communityId = communityId, maxActions = maxActions)
                .onSuccess {
                    _actionStatusMessage.value = when (action.uppercase()) {
                        "PAUSE" -> "Test Community automation paused."
                        "RESUME" -> "Test Community automation resumed."
                        "STOP" -> "Test Community automation stopped."
                        "TICK" -> "Completed automated social activity cycle."
                        else -> "Updated Test Community state."
                    }
                    testCommunityRepo.fetchOverview(communityId).onSuccess { overview ->
                        _testCommunityOverview.value = overview
                    }
                    autoRefreshFeed()
                }
                .onFailure { err ->
                    val message = err.localizedMessage ?: "Failed to control Test Community automation."
                    _testCommunityError.value = message
                    _actionStatusMessage.value = message
                }
            _testCommunityBusy.value = false
        }
    }

    fun deleteSelectedTestAccounts(
        uids: List<String>,
        communityId: String = TestCommunitySummary.DEFAULT_COMMUNITY_ID
    ) {
        val cleanUids = uids.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (!_isAdminUser.value || cleanUids.isEmpty() || _testCommunityBusy.value) return
        viewModelScope.launch {
            _testCommunityBusy.value = true
            _testCommunityError.value = null
            testCommunityRepo.deleteSelectedAccounts(cleanUids, communityId)
                .onSuccess { report ->
                    _testCommunityDeletionReport.value = report
                    _actionStatusMessage.value =
                        "Removed ${report.completedCount}/${report.totalTargets} test accounts (${report.deletedMediaCount} media assets)."
                    testCommunityRepo.fetchOverview(communityId).onSuccess { overview ->
                        _testCommunityOverview.value = overview
                    }
                    autoRefreshFeed()
                }
                .onFailure { err ->
                    val message = err.localizedMessage ?: "Failed to delete selected test accounts."
                    _testCommunityError.value = message
                    _actionStatusMessage.value = message
                }
            _testCommunityBusy.value = false
        }
    }

    fun deleteEntireTestCommunity(
        confirmationText: String,
        communityId: String = TestCommunitySummary.DEFAULT_COMMUNITY_ID,
        resumeJobId: String? = null
    ) {
        if (!_isAdminUser.value || _testCommunityBusy.value) return
        viewModelScope.launch {
            _testCommunityBusy.value = true
            _testCommunityError.value = null
            testCommunityRepo.deleteCommunity(
                confirmationText = confirmationText,
                communityId = communityId,
                resumeJobId = resumeJobId
            ).onSuccess { report ->
                _testCommunityDeletionReport.value = report
                _actionStatusMessage.value = if (report.failedCount == 0) {
                    "Deleted Test Community (${report.completedCount} accounts, ${report.deletedMediaCount} media assets)."
                } else {
                    "Deletion finished with ${report.failedCount} failed account(s). Tap Resume Failed Batch."
                }
                testCommunityRepo.fetchOverview(communityId).onSuccess { overview ->
                    _testCommunityOverview.value = overview
                }
                autoRefreshFeed()
            }.onFailure { err ->
                val message = err.localizedMessage ?: "Bulk deletion failed."
                _testCommunityError.value = message
                _actionStatusMessage.value = message
            }
            _testCommunityBusy.value = false
        }
    }

    private val giftWalletApi = KindredMediaApiClient()
    private val _giftWalletState = MutableStateFlow(GiftWalletUiState())
    val giftWalletState: StateFlow<GiftWalletUiState> = _giftWalletState.asStateFlow()

    fun refreshGiftWallet() {
        if (currentUserId.isBlank()) return
        viewModelScope.launch {
            _giftWalletState.update { it.copy(isLoading = true, error = null) }
            giftWalletApi.fetchD1GiftWallet().fold(
                onSuccess = { response ->
                    val wallet = response.optJSONObject("wallet") ?: JSONObject()
                    val transactions = buildList {
                        val array = response.optJSONArray("transactions")
                        if (array != null) for (index in 0 until array.length()) {
                            val item = array.optJSONObject(index) ?: continue
                            add(
                                GiftWalletTransaction(
                                    id = item.optString("id"),
                                    entryType = item.optString("entry_type"),
                                    coinDelta = item.optLong("coin_delta"),
                                    giftDelta = item.optLong("gift_delta"),
                                    counterpartyUid = item.optString("counterparty_uid"),
                                    message = item.optString("message"),
                                    createdAt = item.optString("created_at")
                                )
                            )
                        }
                    }
                    val withdrawals = buildList {
                        val array = response.optJSONArray("withdrawals")
                        if (array != null) for (index in 0 until array.length()) {
                            val item = array.optJSONObject(index) ?: continue
                            add(
                                GiftWithdrawalRecord(
                                    id = item.optString("id"),
                                    amountCoins = item.optLong("amount_coins"),
                                    status = item.optString("status"),
                                    createdAt = item.optString("created_at")
                                )
                            )
                        }
                    }
                    _giftWalletState.value = GiftWalletUiState(
                        coinBalance = wallet.optLong("coinBalance"),
                        giftBalance = wallet.optLong("giftBalance"),
                        pendingWithdrawalBalance = wallet.optLong("pendingWithdrawalBalance"),
                        transactions = transactions,
                        withdrawals = withdrawals,
                        coinPurchasesEnabled = response.optBoolean("coinPurchasesEnabled", false),
                        withdrawalsEnabled = response.optBoolean("withdrawalsEnabled", false)
                    )
                },
                onFailure = { error ->
                    _giftWalletState.update {
                        it.copy(isLoading = false, error = error.localizedMessage ?: "Could not load your gift wallet.")
                    }
                }
            )
        }
    }

    fun sendGiftCoins(
        recipientUid: String,
        amountCoins: Long,
        message: String,
        onComplete: (Boolean, String?) -> Unit
    ) {
        if (recipientUid.isBlank() || recipientUid == currentUserId) {
            onComplete(false, "Choose another member to receive your gift.")
            return
        }
        viewModelScope.launch {
            _giftWalletState.update { it.copy(isSending = true, error = null) }
            giftWalletApi.sendD1GiftCoins(
                recipientUid = recipientUid,
                amountCoins = amountCoins,
                message = message,
                requestId = UUID.randomUUID().toString().replace("-", "")
            ).fold(
                onSuccess = {
                    _actionStatusMessage.value = "Gift sent successfully"
                    refreshGiftWallet()
                    onComplete(true, null)
                },
                onFailure = { error ->
                    val messageText = error.localizedMessage ?: "Could not send this gift."
                    _giftWalletState.update { it.copy(isSending = false, error = messageText) }
                    onComplete(false, messageText)
                }
            )
        }
    }

    fun requestGiftWithdrawal(amountCoins: Long, onComplete: (Boolean, String?) -> Unit) {
        viewModelScope.launch {
            giftWalletApi.requestD1GiftWithdrawal(
                amountCoins = amountCoins,
                requestId = UUID.randomUUID().toString().replace("-", "")
            ).fold(
                onSuccess = {
                    _actionStatusMessage.value = "Withdrawal request submitted for review"
                    refreshGiftWallet()
                    onComplete(true, null)
                },
                onFailure = { error ->
                    val messageText = error.localizedMessage ?: "Could not submit withdrawal request."
                    _giftWalletState.update { it.copy(error = messageText) }
                    onComplete(false, messageText)
                }
            )
        }
    }

    private val _actionStatusMessage = MutableStateFlow<String?>(null)
    val actionStatusMessage: StateFlow<String?> = _actionStatusMessage.asStateFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    private val _isVideoUploading = MutableStateFlow(false)
    val isVideoUploading: StateFlow<Boolean> = _isVideoUploading.asStateFlow()

    private val _isUploadingMedia = MutableStateFlow(false)
    val isUploadingMedia: StateFlow<Boolean> = _isUploadingMedia.asStateFlow()

    private val _uploadProgress = MutableStateFlow<Float?>(null)
    val uploadProgress: StateFlow<Float?> = _uploadProgress.asStateFlow()

    private var activeMediaUploadJob: Job? = null

    fun cancelActiveMediaUpload() {
        val job = activeMediaUploadJob ?: return
        activeMediaUploadJob = null
        if (job.isActive) {
            job.cancel(CancellationException(USER_CANCELLED_UPLOAD_REASON))
        }
        _uploadProgress.value = null
        _isUploadingMedia.value = false
        _isVideoUploading.value = false
        _isBusy.value = false
        _actionStatusMessage.value = "Upload cancelled"
    }

    private val profileBootstrapAttempted = AtomicBoolean(false)

    private val _pushAlerts = MutableSharedFlow<KindredPushAlert>(extraBufferCapacity = 16)
    val pushAlerts: SharedFlow<KindredPushAlert> = _pushAlerts.asSharedFlow()

    init {
        viewModelScope.launch {
            runCatching {
                _isAdminUser.value = socialRepo.checkIsAdmin(userEmail)
                startExpiredStoryCleanupLoop()
            }.onFailure { err ->
                if (err is CancellationException) throw err
                Log.w(TAG, "KindredViewModel init setup failed gracefully", err)
            }
        }
        refreshFeed()

        val sessionStartTimeMs = System.currentTimeMillis()

        viewModelScope.launch {
            var initialized = false
            val knownMatchIds = mutableSetOf<String>()
            val knownLastMessageAt = mutableMapOf<String, Long>()

            combine(
                matchesFlow,
                allProfilesFlow,
                blockingStateFlow
            ) { matches, profiles, blocking ->
                Triple(matches, profiles.associateBy { it.userId }, blocking.allBlockedIds)
            }
                .catch { error ->
                    if (error is CancellationException) throw error
                    Log.w(TAG, "Push alert stream paused", error)
                }
                .collect { (matches, profileMap, blockedIds) ->
                    val visibleMatches = matches.filter { match ->
                        val partnerId = match.participantUids.firstOrNull { it != currentUserId } ?: ""
                        partnerId.isNotBlank() && partnerId !in blockedIds
                    }

                    if (!initialized) {
                        visibleMatches.forEach { m ->
                            knownMatchIds += m.id
                            knownLastMessageAt[m.id] = m.lastMessageAt?.toDate()?.time ?: 0L
                        }
                        if (matches.isNotEmpty()) {
                            initialized = true
                        }
                        return@collect
                    }

                    visibleMatches.forEach { match ->
                        val partnerId = match.participantUids.firstOrNull { it != currentUserId } ?: ""
                        val partnerName = profileMap[partnerId]?.displayName ?: "Kindred Member"
                        knownMatchIds.add(match.id)

                        val latestMsgMs = match.lastMessageAt?.toDate()?.time ?: 0L
                        val previousMsgMs = knownLastMessageAt[match.id] ?: 0L
                        if (latestMsgMs <= sessionStartTimeMs) {
                            knownLastMessageAt[match.id] = maxOf(previousMsgMs, latestMsgMs)
                            return@forEach
                        }
                        if (latestMsgMs > previousMsgMs) {
                            knownLastMessageAt[match.id] = latestMsgMs
                            val senderId = match.lastMessageSenderId
                            if (!senderId.isNullOrBlank() &&
                                senderId != currentUserId &&
                                _selectedMatchId.value != match.id
                            ) {
                                _pushAlerts.tryEmit(
                                    KindredPushAlert.NewMessage(
                                        matchId = match.id,
                                        senderName = partnerName,
                                        messageText = match.lastMessageText ?: "Sent you a new message"
                                    )
                                )
                            }
                        }
                    }
                }
        }

        // Real-time incoming call notification emitter across all conversations
        viewModelScope.launch {
            val notifiedIncomingCallIds = mutableSetOf<String>()
            combine(
                allMatchCallSessionsFlow,
                allProfilesFlow
            ) { sessions, profiles ->
                sessions to profiles.associateBy { it.userId }
            }
                .catch { error ->
                    if (error is CancellationException) throw error
                    Log.w(TAG, "Incoming call notification watcher paused", error)
                }
                .collect { (sessions, profileMap) ->
                    val now = System.currentTimeMillis()
                    sessions
                        .filter { call ->
                            if (call.status != "RINGING" || call.calleeUid != currentUserId) return@filter false
                            val callCreatedAtMs = call.createdAt?.toDate()?.time ?: 0L
                            if (callCreatedAtMs > 0L && (now - callCreatedAtMs) > 60_000L) {
                                false
                            } else {
                                true
                            }
                        }
                        .forEach { ringingCall ->
                            if (notifiedIncomingCallIds.add(ringingCall.id)) {
                                val callerName = profileMap[ringingCall.callerUid]?.displayName ?: "Kindred Member"
                                _pushAlerts.tryEmit(
                                    KindredPushAlert.IncomingCall(
                                        matchId = ringingCall.matchId,
                                        callId = ringingCall.id,
                                        callerName = callerName,
                                        callType = ringingCall.callType
                                    )
                                )
                            }
                        }
                }
        }

        // New follower real-time alert emitter
        viewModelScope.launch {
            var initializedFollows = false
            val seenFollowIds = mutableSetOf<String>()
            combine(
                allFollowsState,
                allProfilesFlow
            ) { follows, profiles ->
                follows to profiles.associateBy { it.userId }
            }
                .catch { error ->
                    if (error is CancellationException) throw error
                    Log.w(TAG, "New follower notification watcher paused", error)
                }
                .collect { (follows, profileMap) ->
                val incomingFollows = follows.filter {
                    it.followingUid == currentUserId && it.followerUid != currentUserId
                }
                if (!initializedFollows) {
                    incomingFollows.forEach { follow ->
                        seenFollowIds += follow.id
                    }
                    if (follows.isNotEmpty()) {
                        initializedFollows = true
                    }
                    return@collect
                }
                incomingFollows.forEach { follow ->
                    val createdAtMs = follow.createdAt?.toDate()?.time ?: 0L
                    if (createdAtMs <= sessionStartTimeMs) {
                        seenFollowIds += follow.id
                        return@forEach
                    }
                    if (seenFollowIds.add(follow.id)) {
                        val name = profileMap[follow.followerUid]?.displayName
                            ?: follow.followerName.ifBlank { "Kindred Member" }
                        _pushAlerts.tryEmit(KindredPushAlert.NewFollowerAlert(follow.followerUid, name))
                    }
                }
            }
        }

        // Real-time moderation removal notice alert emitter
        viewModelScope.launch {
            val notifiedNoticeIds = mutableSetOf<String>()
            moderationNoticesState
                .catch { error ->
                    if (error is CancellationException) throw error
                    Log.w(TAG, "Moderation notice watcher paused", error)
                }
                .collect { notices ->
                    notices.filter { !it.read && it.id.isNotBlank() }
                        .forEach { notice ->
                            if (notifiedNoticeIds.add(notice.id)) {
                                _pushAlerts.tryEmit(KindredPushAlert.ModerationNoticeAlert(notice))
                            }
                        }
                }
        }
    }

    fun selectMatch(matchId: String?) {
        _selectedMatchId.value = matchId
    }

    fun syncFcmToken() {
        viewModelScope.launch {
            try {
                @Suppress("DEPRECATION")
                val token = FirebaseMessaging.getInstance().token.await()
                if (!token.isNullOrBlank()) {
                    repository.saveFcmToken(token)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "FCM token retrieval skipped/failed", e)
            }
        }
    }

    suspend fun unregisterFcmTokenOnSignOut() {
        try {
            withTimeoutOrNull(800L) {
                @Suppress("DEPRECATION")
                val token = FirebaseMessaging.getInstance().token.await()
                if (!token.isNullOrBlank()) {
                    repository.deleteFcmToken(token)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "FCM token cleanup skipped on sign-out", e)
        }
    }

    fun retryChatObservation() {
        _chatRetryNonce.value += 1
    }

    private fun isHideOnlinePreferred(): Boolean {
        val snap = (dashboardState.value as? UiState.Success)?.data
        return (snap?.myProfile?.hideOnlineStatus == true) || (snap?.privateUser?.hideOnlineStatus == true)
    }

    suspend fun updatePresenceNow(online: Boolean) {
        val hidden = isHideOnlinePreferred()
        withTimeoutOrNull(900L) {
            repository.updatePresence(online = online && !hidden, hideOnlineStatus = hidden)
        }
    }

    fun setPresenceOnline(online: Boolean) {
        viewModelScope.launch {
            val hidden = isHideOnlinePreferred()
            repository.updatePresence(online = online && !hidden, hideOnlineStatus = hidden)
        }
    }

    fun clearStatusMessage() {
        _actionStatusMessage.value = null
    }

    fun postStatusMessage(message: String) {
        _actionStatusMessage.value = message
    }

    fun bootstrapProfileIfMissing(
        existingProfile: PublicProfile?,
        existingPrivateUser: PrivateUser?,
        pending: PendingRegistrationData?,
        onConsumed: () -> Unit = {}
    ) {
        if (!profileBootstrapAttempted.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                val loc = _latestLocation.value
                val lat = loc?.exactLatitude ?: existingPrivateUser?.exactLatitude ?: existingProfile?.coarseLatitude ?: 37.7749
                val lng = loc?.exactLongitude ?: existingPrivateUser?.exactLongitude ?: existingProfile?.coarseLongitude ?: -122.4194
                val city = loc?.cityLabel?.takeIf { it.isNotBlank() }
                    ?: existingProfile?.cityLabel?.takeIf { it.isNotBlank() }
                    ?: "Nearby"
                val country = loc?.countryName?.takeIf { it.isNotBlank() }
                    ?: existingProfile?.country?.takeIf { it.isNotBlank() }
                    ?: "United States"
                val resolvedName = pending?.displayName?.trim()?.takeIf { it.length >= 2 }
                    ?: existingProfile?.displayName?.trim()?.takeIf { it.length >= 2 }
                    ?: defaultDisplayName?.trim()?.takeIf { it.length >= 2 }
                    ?: userEmail?.substringBefore('@')?.trim()?.takeIf { it.length >= 2 }
                    ?: "Kindred Member"
                val resolvedAge = pending?.age?.takeIf { it in 18..99 }
                    ?: existingProfile?.age?.toInt()?.takeIf { it in 18..99 }
                    ?: 24
                val resolvedGender = pending?.gender?.takeIf { it.isNotBlank() }
                    ?: existingProfile?.gender?.takeIf { it.isNotBlank() }
                    ?: "Woman"

                // A null snapshot can be a transient stream restart, not an empty account. Confirm
                // against the server before writing anything, so an established profile is never
                // rewritten from registration defaults (which would clear bio, gender and photo).
                if (!ProfileBootstrapGuard.shouldWrite(
                        existingProfile = existingProfile,
                        profileExistsOnServer = if (existingProfile == null) {
                            repository.publicProfileExistsOnServer()
                        } else {
                            true
                        }
                    )
                ) {
                    return@launch
                }
                val result = repository.saveProfileAndPreferences(
                    email = userEmail,
                    displayName = resolvedName.take(40),
                    age = resolvedAge,
                    gender = resolvedGender,
                    bio = existingProfile?.bio.orEmpty(),
                    cityLabel = city,
                    country = country,
                    latitude = lat,
                    longitude = lng,
                    interests = existingProfile?.interests.orEmpty(),
                    photoDataUrl = existingProfile?.activeProfilePhotoUrl(),
                    profilePhotos = existingProfile?.activeProfilePhotos().orEmpty(),
                    discoverable = existingProfile?.discoverable ?: true,
                    interestedIn = existingPrivateUser?.interestedIn ?: "Everyone",
                    minAgePref = (existingPrivateUser?.minAgePref ?: 18L).toInt(),
                    maxAgePref = (existingPrivateUser?.maxAgePref ?: 99L).toInt(),
                    maxDistanceKm = (existingPrivateUser?.maxDistanceKm ?: 100L).toInt(),
                    dateOfBirth = existingProfile?.dateOfBirth.orEmpty(),
                    profileCompleted = true
                )
                if (result.isSuccess) {
                    onConsumed()
                } else {
                    profileBootstrapAttempted.set(false)
                }
            } catch (e: CancellationException) {
                profileBootstrapAttempted.set(false)
                throw e
            } catch (_: Exception) {
                profileBootstrapAttempted.set(false)
            }
        }
    }

    fun onLiveLocationTick(resolved: ResolvedDeviceLocation) {
        _latestLocation.value = resolved
        val now = System.currentTimeMillis()
        val anchorLat = lastPersistedGeoLat
        val anchorLng = lastPersistedGeoLng
        val movedKm = if (anchorLat != null && anchorLng != null) {
            LocationAndGeoHelper.calculateDistanceKm(
                anchorLat,
                anchorLng,
                resolved.exactLatitude,
                resolved.exactLongitude
            )
        } else {
            Double.MAX_VALUE
        }
        val cityOrCountryChanged = (lastPersistedCity != resolved.cityLabel) ||
            (resolved.countryName.isNotBlank() && lastPersistedCountry != resolved.countryName)
        val shouldPersist = anchorLat == null ||
            cityOrCountryChanged ||
            (movedKm >= 0.5 && (now - lastGeoPersistMs) >= 30_000L)

        if (shouldPersist) {
            lastPersistedGeoLat = resolved.exactLatitude
            lastPersistedGeoLng = resolved.exactLongitude
            lastPersistedCity = resolved.cityLabel
            if (resolved.countryName.isNotBlank()) {
                lastPersistedCountry = resolved.countryName
            }
            lastGeoPersistMs = now
            viewModelScope.launch {
                repository.updateLocationCoordinates(
                    latitude = resolved.exactLatitude,
                    longitude = resolved.exactLongitude,
                    cityLabel = resolved.cityLabel,
                    countryName = resolved.countryName,
                    email = userEmail
                )
            }
        }
    }

    fun applyResolvedLocation(resolved: ResolvedDeviceLocation) {
        _latestLocation.value = resolved
        lastPersistedGeoLat = resolved.exactLatitude
        lastPersistedGeoLng = resolved.exactLongitude
        lastPersistedCity = resolved.cityLabel
        if (resolved.countryName.isNotBlank()) {
            lastPersistedCountry = resolved.countryName
        }
        lastGeoPersistMs = System.currentTimeMillis()
        viewModelScope.launch {
            val result = repository.updateLocationCoordinates(
                latitude = resolved.exactLatitude,
                longitude = resolved.exactLongitude,
                cityLabel = resolved.cityLabel,
                countryName = resolved.countryName,
                email = userEmail
            )
            result.onSuccess {
                val cell = GeoHashUtils.encode(resolved.coarseLatitude, resolved.coarseLongitude, 4)
                val locLabel = if (resolved.countryName.isNotBlank()) {
                    "${resolved.cityLabel}, ${resolved.countryName}"
                } else {
                    resolved.cityLabel
                }
                _actionStatusMessage.value = "Location verified: $locLabel (GeoHash $cell)"
            }.onFailure { err ->
                _actionStatusMessage.value = err.localizedMessage ?: "Failed to update location"
            }
        }
    }

    fun startDirectConversation(
        targetProfile: PublicProfile,
        onOpened: (matchId: String) -> Unit = {}
    ) {
        val targetId = targetProfile.userId
        if (targetId.isBlank() || targetId == currentUserId) return

        viewModelScope.launch {
            _isBusy.value = true
            val result = repository.createOrOpenDirectMatch(targetId)
            _isBusy.value = false
            result.onSuccess { matchId ->
                _selectedMatchId.value = matchId
                onOpened(matchId)
            }.onFailure { err ->
                _actionStatusMessage.value = err.localizedMessage ?: "Unable to start conversation"
            }
        }
    }

    fun sendMessage(
        matchId: String,
        participantUids: List<String>,
        text: String,
        messageType: String = "TEXT",
        mediaDataUrl: String? = null,
        mediaGifId: String? = null,
        mediaDurationSec: Long = 0L,
        disappearingSeconds: Long = 0L,
        viewOnce: Boolean = false,
        preparedVideo: PreparedVideoUpload? = null,
        replyToMessageId: String? = null,
        replyToSenderId: String? = null,
        replyToText: String? = null,
        replyToType: String? = null
    ) {
        val hasMediaAttachment = preparedVideo != null || !mediaDataUrl.isNullOrBlank()
        val job = viewModelScope.launch {
            if (hasMediaAttachment) {
                _isUploadingMedia.value = true
                _uploadProgress.value = 0f
            }
            try {
                withTimeout(CloudMediaStorageService.UPLOAD_TIMEOUT_MS + 5_000L) {
                    val result = repository.sendMessage(
                        matchId = matchId,
                        participantUids = participantUids,
                        text = text,
                        messageType = messageType,
                        mediaDataUrl = mediaDataUrl,
                        mediaGifId = mediaGifId,
                        mediaDurationSec = mediaDurationSec,
                        disappearingSeconds = disappearingSeconds,
                        viewOnce = viewOnce,
                        preparedVideo = preparedVideo,
                        replyToMessageId = replyToMessageId,
                        replyToSenderId = replyToSenderId,
                        replyToText = replyToText,
                        replyToType = replyToType,
                        onProgress = { progress ->
                            if (hasMediaAttachment) _uploadProgress.value = progress
                        }
                    )
                    result.onFailure { err ->
                        val msg = CloudMediaStorageService.formatUploadError(err)
                        Log.e(CloudMediaStorageService.TAG, "sendMessage failed: $msg", err)
                        _actionStatusMessage.value = msg
                    }
                }
            } catch (e: TimeoutCancellationException) {
                val msg = CloudMediaStorageService.formatUploadError(e)
                Log.e(CloudMediaStorageService.TAG, "sendMessage timed out", e)
                _actionStatusMessage.value = msg
            } catch (e: CancellationException) {
                if (e.message == USER_CANCELLED_UPLOAD_REASON) {
                    _actionStatusMessage.value = "Upload cancelled"
                }
                throw e
            } catch (e: Exception) {
                val msg = CloudMediaStorageService.formatUploadError(e)
                Log.e(CloudMediaStorageService.TAG, "sendMessage unexpected error: $msg", e)
                _actionStatusMessage.value = msg
            } finally {
                if (hasMediaAttachment) {
                    if (activeMediaUploadJob === coroutineContext[Job]) {
                        activeMediaUploadJob = null
                    }
                    _uploadProgress.value = null
                    _isUploadingMedia.value = false
                }
            }
        }
        if (hasMediaAttachment) {
            activeMediaUploadJob = job
        }
    }

    fun markMessagesAsRead(matchId: String, messageIds: List<String>) {
        if (matchId.isBlank() || messageIds.isEmpty()) return
        viewModelScope.launch {
            repository.markMessagesAsRead(matchId, messageIds)
        }
    }

    fun markViewOnceOpened(matchId: String, messageId: String) {
        viewModelScope.launch {
            repository.markViewOnceOpened(matchId, messageId)
        }
    }

    fun deleteExpiredMessage(matchId: String, messageId: String) {
        viewModelScope.launch {
            repository.deleteMessage(matchId, messageId)
        }
    }

    fun deleteMessageForMe(matchId: String, messageId: String) {
        viewModelScope.launch {
            repository.deleteMessageForMe(matchId, messageId)
                .onSuccess { _actionStatusMessage.value = "Message deleted for you" }
                .onFailure { err -> _actionStatusMessage.value = err.localizedMessage ?: "Delete failed" }
        }
    }

    fun unsendMessage(matchId: String, messageId: String, isLastMessage: Boolean = false) {
        viewModelScope.launch {
            repository.unsendMessage(matchId, messageId, isLastMessage)
                .onSuccess { _actionStatusMessage.value = "Message unsent" }
                .onFailure { err -> _actionStatusMessage.value = err.localizedMessage ?: "Unsend failed" }
        }
    }

    suspend fun searchMessagesAcrossMatches(query: String): List<Pair<String, ChatMessage>> {
        val snap = (dashboardState.value as? UiState.Success)?.data ?: return emptyList()
        val matchIds = snap.matches.map { it.match.id }
        return repository.searchMessagesAcrossMatches(currentUserId, matchIds, query)
    }

    suspend fun resolveChatVideoFile(context: Context, message: ChatMessage): Result<File> {
        return socialRepo.resolveVideoToFile(
            context = context,
            cacheKey = message.id.ifBlank { "msg_video" },
            inlineDataUrl = message.mediaDataUrl,
            chunkCount = message.mediaChunkCount,
            chunksCollection = socialRepo.messageMediaChunksRef(message.matchId, message.id),
            storagePath = message.mediaStoragePath
        )
    }

    fun updateDisappearingTimer(matchId: String, ttlSeconds: Long) {
        viewModelScope.launch {
            val result = repository.updateMatchDisappearingTimer(matchId, ttlSeconds)
            result.onSuccess {
                val label = when (ttlSeconds) {
                    30L -> "30 seconds"
                    300L -> "5 minutes"
                    86400L -> "24 hours"
                    else -> "Off"
                }
                _actionStatusMessage.value = "Disappearing messages: $label"
            }.onFailure { err ->
                _actionStatusMessage.value = err.localizedMessage ?: "Failed to update disappearing timer"
            }
        }
    }

    fun setTypingStatus(matchId: String, isTyping: Boolean) {
        if (matchId.isBlank()) return
        viewModelScope.launch {
            repository.setTypingStatus(matchId, isTyping)
        }
    }

    fun startCall(
        matchId: String,
        calleeUid: String,
        participantUids: List<String>,
        callType: String
    ) {
        viewModelScope.launch {
            val result = repository.startCall(matchId, calleeUid, participantUids, callType)
            result.onFailure { err ->
                _actionStatusMessage.value = err.localizedMessage ?: "Unable to start call"
            }
        }
    }

    fun answerCall(session: CallSession) {
        viewModelScope.launch {
            repository.updateCallSession(
                matchId = session.matchId,
                callId = session.id,
                status = "ACTIVE"
            )
        }
    }

    fun declineCall(session: CallSession) {
        viewModelScope.launch {
            repository.endCallAndLogMessage(
                matchId = session.matchId,
                callId = session.id,
                participantUids = session.participantUids,
                callType = session.callType,
                durationSeconds = 0L,
                declined = true
            )
        }
    }

    fun toggleCallMute(session: CallSession) {
        val isCaller = session.callerUid == currentUserId
        viewModelScope.launch {
            repository.updateCallSession(
                matchId = session.matchId,
                callId = session.id,
                callerMuted = if (isCaller) !session.callerMuted else null,
                calleeMuted = if (!isCaller) !session.calleeMuted else null
            )
        }
    }

    fun toggleCallCamera(session: CallSession) {
        val isCaller = session.callerUid == currentUserId
        viewModelScope.launch {
            repository.updateCallSession(
                matchId = session.matchId,
                callId = session.id,
                callerCameraOn = if (isCaller) !session.callerCameraOn else null,
                calleeCameraOn = if (!isCaller) !session.calleeCameraOn else null
            )
        }
    }

    fun sendCallAudioChunk(session: CallSession, seq: Long, sampleRateHz: Int, audioBase64: String) {
        viewModelScope.launch {
            repository.sendCallAudioChunk(
                matchId = session.matchId,
                callId = session.id,
                participantUids = session.participantUids,
                seq = seq,
                sampleRateHz = sampleRateHz,
                audioBase64 = audioBase64
            )
        }
    }

    fun sendCallVideoFrame(session: CallSession, seq: Long, frameBase64: String) {
        viewModelScope.launch {
            repository.sendCallVideoFrame(
                matchId = session.matchId,
                callId = session.id,
                participantUids = session.participantUids,
                seq = seq,
                frameBase64 = frameBase64
            )
        }
    }

    fun endCall(session: CallSession, durationSeconds: Long) {
        viewModelScope.launch {
            repository.endCallAndLogMessage(
                matchId = session.matchId,
                callId = session.id,
                participantUids = session.participantUids,
                callType = session.callType,
                durationSeconds = durationSeconds,
                declined = false
            )
        }
    }

    fun unmatch(matchId: String) {
        viewModelScope.launch {
            _isBusy.value = true
            val result = repository.unmatch(matchId)
            _isBusy.value = false
            result.onSuccess {
                if (_selectedMatchId.value == matchId) {
                    _selectedMatchId.value = null
                }
                _actionStatusMessage.value = "Conversation removed"
            }.onFailure { err ->
                _actionStatusMessage.value = err.localizedMessage ?: "Failed to remove conversation"
            }
        }
    }

    fun blockUser(
        targetUserId: String,
        displayName: String,
        reason: String? = null,
        onBlocked: () -> Unit = {}
    ) {
        viewModelScope.launch {
            _isBusy.value = true
            val result = repository.blockUser(targetUserId, reason)
            _isBusy.value = false
            result.onSuccess {
                val sorted = listOf(currentUserId, targetUserId).sorted()
                val potentialMatchId = "${sorted[0]}_${sorted[1]}"
                if (_selectedMatchId.value == potentialMatchId) {
                    _selectedMatchId.value = null
                }
                _actionStatusMessage.value = "Blocked $displayName"
                onBlocked()
            }.onFailure { err ->
                _actionStatusMessage.value = err.localizedMessage ?: "Failed to block user"
            }
        }
    }

    fun unblockUser(targetUserId: String) {
        viewModelScope.launch {
            _isBusy.value = true
            val result = repository.unblockUser(targetUserId)
            _isBusy.value = false
            result.onSuccess {
                _actionStatusMessage.value = "User unblocked"
            }.onFailure { err ->
                _actionStatusMessage.value = err.localizedMessage ?: "Failed to unblock user"
            }
        }
    }

    fun reportUser(
        reportedUid: String,
        displayName: String,
        reason: String,
        details: String = "",
        sourceSurface: String = "PROFILE",
        matchId: String? = null,
        alsoBlock: Boolean = false,
        onReported: () -> Unit = {}
    ) {
        viewModelScope.launch {
            _isBusy.value = true
            val result = repository.submitReport(
                reportedUid = reportedUid,
                reason = reason,
                details = details,
                sourceSurface = sourceSurface,
                matchId = matchId
            )
            if (result.isSuccess && alsoBlock) {
                repository.blockUser(reportedUid, "Reported: $reason")
                val sorted = listOf(currentUserId, reportedUid).sorted()
                val potentialMatchId = "${sorted[0]}_${sorted[1]}"
                if (_selectedMatchId.value == potentialMatchId) {
                    _selectedMatchId.value = null
                }
            }
            _isBusy.value = false
            result.onSuccess {
                _actionStatusMessage.value = if (alsoBlock) {
                    "Reported and blocked $displayName. Thank you for keeping Kindred safe."
                } else {
                    "Report submitted for $displayName. Our safety team will review it."
                }
                onReported()
            }.onFailure { err ->
                _actionStatusMessage.value = err.localizedMessage ?: "Failed to submit report"
            }
        }
    }

    fun saveProfile(
        displayName: String,
        age: Int,
        gender: String,
        bio: String,
        cityLabel: String,
        country: String = "United States",
        latitude: Double,
        longitude: Double,
        interests: List<String>,
        photoDataUrl: String?,
        profilePhotos: List<String> = emptyList(),
        discoverable: Boolean,
        interestedIn: String,
        minAgePref: Int,
        maxAgePref: Int,
        maxDistanceKm: Int,
        dateOfBirth: String = "",
        profileCompleted: Boolean = true,
        onComplete: () -> Unit = {}
    ) {
        val hasMedia = profilePhotos.isNotEmpty() || !photoDataUrl.isNullOrBlank()
        val job = viewModelScope.launch {
            _isBusy.value = true
            _isUploadingMedia.value = true
            if (hasMedia) {
                _uploadProgress.value = 0f
            }
            try {
                withTimeout(CloudMediaStorageService.UPLOAD_TIMEOUT_MS + 5_000L) {
                    val result = repository.saveProfileAndPreferences(
                        email = userEmail,
                        displayName = displayName,
                        age = age,
                        gender = gender,
                        bio = bio,
                        cityLabel = cityLabel,
                        country = country,
                        latitude = latitude,
                        longitude = longitude,
                        interests = interests,
                        photoDataUrl = photoDataUrl,
                        profilePhotos = profilePhotos,
                        discoverable = discoverable,
                        interestedIn = interestedIn,
                        minAgePref = minAgePref,
                        maxAgePref = maxAgePref,
                        maxDistanceKm = maxDistanceKm,
                        dateOfBirth = dateOfBirth,
                        profileCompleted = profileCompleted,
                        onProgress = { _uploadProgress.value = it }
                    )
                    result.onSuccess {
                        _actionStatusMessage.value = "Profile & GeoHash index saved"
                        onComplete()
                    }.onFailure { err ->
                        val msg = CloudMediaStorageService.formatUploadError(err)
                        Log.e(CloudMediaStorageService.TAG, "saveProfile failed: $msg", err)
                        _actionStatusMessage.value = msg
                    }
                }
            } catch (e: TimeoutCancellationException) {
                val msg = CloudMediaStorageService.formatUploadError(e)
                Log.e(CloudMediaStorageService.TAG, "saveProfile timed out", e)
                _actionStatusMessage.value = msg
            } catch (e: CancellationException) {
                if (e.message == USER_CANCELLED_UPLOAD_REASON) {
                    _actionStatusMessage.value = "Upload cancelled"
                }
                throw e
            } catch (e: Exception) {
                val msg = CloudMediaStorageService.formatUploadError(e)
                Log.e(CloudMediaStorageService.TAG, "saveProfile error: $msg", e)
                _actionStatusMessage.value = msg
            } finally {
                if (hasMedia && activeMediaUploadJob === coroutineContext[Job]) {
                    activeMediaUploadJob = null
                }
                _uploadProgress.value = null
                _isUploadingMedia.value = false
                _isBusy.value = false
            }
        }
        if (hasMedia) {
            activeMediaUploadJob = job
        }
    }

    suspend fun checkUsernameAvailable(username: String): Result<Boolean> {
        return repository.isUsernameAvailable(username)
    }

    fun updateProfileContent(
        bio: String,
        interests: List<String>,
        profilePhotos: List<String>,
        cityLabel: String? = null,
        country: String? = null,
        displayName: String? = null,
        gender: String? = null,
        dateOfBirth: String? = null,
        computedAge: Int? = null,
        username: String? = null,
        pronouns: String? = null,
        profileLink: String? = null,
        pageInfo: String? = null,
        category: String? = null,
        clearProfilePhoto: Boolean = false,
        onComplete: () -> Unit = {},
        onCompleteResult: ((Boolean, String?) -> Unit)? = null
    ) {
        val cleanedPhotos = profilePhotos.map { it.trim() }.filter { it.isNotBlank() }
        val photoToken = if (cleanedPhotos.isNotEmpty()) {
            optimisticTokenGenerator.incrementAndGet().also { token ->
                _optimisticProfilePhotoOverride.value = OptimisticProfilePhotoOverride(
                    token = token,
                    photoUrl = cleanedPhotos.first(),
                    allPhotos = cleanedPhotos
                )
            }
        } else null
        activeMediaUploadJob = viewModelScope.launch {
            _isBusy.value = true
            _isUploadingMedia.value = true
            if (profilePhotos.isNotEmpty()) {
                _uploadProgress.value = 0f
            }
            try {
                withTimeout(CloudMediaStorageService.UPLOAD_TIMEOUT_MS + 5_000L) {
                    val result = repository.updateProfileContent(
                        email = userEmail,
                        fallbackDisplayName = defaultDisplayName,
                        bio = bio,
                        interests = interests,
                        profilePhotos = profilePhotos,
                        cityLabel = cityLabel,
                        country = country,
                        displayName = displayName,
                        gender = gender,
                        dateOfBirth = dateOfBirth,
                        computedAge = computedAge,
                        username = username,
                        pronouns = pronouns,
                        profileLink = profileLink,
                        pageInfo = pageInfo,
                        category = category,
                        clearProfilePhoto = clearProfilePhoto,
                        onProgress = { _uploadProgress.value = it }
                    )
                    result.onSuccess {
                        _actionStatusMessage.value = "Profile updated"
                        onComplete()
                        onCompleteResult?.invoke(true, null)
                        if (photoToken != null) {
                            viewModelScope.launch {
                                delay(1_500L)
                                if (_optimisticProfilePhotoOverride.value?.token == photoToken) {
                                    _optimisticProfilePhotoOverride.value = null
                                }
                            }
                        }
                    }.onFailure { err ->
                        if (photoToken != null && _optimisticProfilePhotoOverride.value?.token == photoToken) {
                            _optimisticProfilePhotoOverride.value = null
                        }
                        val msg = if (err is IllegalArgumentException || err is IllegalStateException) {
                            err.localizedMessage?.takeIf { it.isNotBlank() }
                                ?: CloudMediaStorageService.formatUploadError(err)
                        } else {
                            CloudMediaStorageService.formatUploadError(err)
                        }
                        Log.e(CloudMediaStorageService.TAG, "updateProfileContent failed: $msg", err)
                        _actionStatusMessage.value = msg
                        onCompleteResult?.invoke(false, msg)
                    }
                }
            } catch (e: TimeoutCancellationException) {
                if (photoToken != null && _optimisticProfilePhotoOverride.value?.token == photoToken) {
                    _optimisticProfilePhotoOverride.value = null
                }
                val msg = CloudMediaStorageService.formatUploadError(e)
                Log.e(CloudMediaStorageService.TAG, "updateProfileContent timed out", e)
                _actionStatusMessage.value = msg
                onCompleteResult?.invoke(false, msg)
            } catch (e: CancellationException) {
                if (photoToken != null && _optimisticProfilePhotoOverride.value?.token == photoToken) {
                    _optimisticProfilePhotoOverride.value = null
                }
                if (e.message == USER_CANCELLED_UPLOAD_REASON) {
                    _actionStatusMessage.value = "Upload cancelled"
                    onCompleteResult?.invoke(false, "Upload cancelled")
                }
                throw e
            } catch (e: Exception) {
                if (photoToken != null && _optimisticProfilePhotoOverride.value?.token == photoToken) {
                    _optimisticProfilePhotoOverride.value = null
                }
                val msg = CloudMediaStorageService.formatUploadError(e)
                Log.e(CloudMediaStorageService.TAG, "updateProfileContent error: $msg", e)
                _actionStatusMessage.value = msg
                onCompleteResult?.invoke(false, msg)
            } finally {
                if (activeMediaUploadJob === coroutineContext[Job]) {
                    activeMediaUploadJob = null
                }
                _uploadProgress.value = null
                _isUploadingMedia.value = false
                _isBusy.value = false
            }
        }
    }

    fun uploadProfilePicture(
        photoDataUrl: String,
        onComplete: (Boolean, String?) -> Unit
    ) {
        val cleanPhoto = photoDataUrl.trim()
        val uid = currentUserId
        if (uid.isBlank() || cleanPhoto.isBlank()) {
            _actionStatusMessage.value = "Please sign in before uploading profile picture."
            onComplete(false, "User is not signed in.")
            return
        }
        val photoToken = optimisticTokenGenerator.incrementAndGet()
        _optimisticProfilePhotoOverride.value = OptimisticProfilePhotoOverride(
            token = photoToken,
            photoUrl = cleanPhoto
        )
        activeMediaUploadJob = viewModelScope.launch {
            _isBusy.value = true
            _isUploadingMedia.value = true
            _uploadProgress.value = 0.05f
            try {
                withTimeout(CloudMediaStorageService.UPLOAD_TIMEOUT_MS + 5_000L) {
                    val result = repository.uploadSingleProfilePicture(
                        uid = uid,
                        photoDataUrl = cleanPhoto,
                        onProgress = { fraction ->
                            _uploadProgress.value = fraction
                        }
                    )
                    result.onSuccess { meta ->
                        if (_optimisticProfilePhotoOverride.value?.token == photoToken) {
                            _optimisticProfilePhotoOverride.value = OptimisticProfilePhotoOverride(
                                token = photoToken,
                                photoUrl = meta.downloadUrl
                            )
                        }
                        ProfilePhotoPersistence.permanentOrNull(meta.downloadUrl)?.let { url ->
                            profilePhotoCache?.remember(uid, url)
                        }
                        _uploadProgress.value = 1f
                        _actionStatusMessage.value = "Profile picture updated!"
                        onComplete(true, null)
                        // Keep the optimistic picture until the persisted URL is observed. A fixed
                        // timer would let a slow snapshot revert the avatar to the old picture.
                        viewModelScope.launch {
                            val persistedUrl = ProfilePhotoPersistence.permanentOrNull(meta.downloadUrl)
                            withTimeoutOrNull(20_000L) {
                                myProfileFlow
                                    .filterNotNull()
                                    .first { profile ->
                                        profile.userId == uid &&
                                            ProfilePhotoPersistence.resolvePersistedUrl(profile) == persistedUrl
                                    }
                            }
                            if (_optimisticProfilePhotoOverride.value?.token == photoToken) {
                                _optimisticProfilePhotoOverride.value = null
                            }
                        }
                    }.onFailure { err ->
                        if (_optimisticProfilePhotoOverride.value?.token == photoToken) {
                            _optimisticProfilePhotoOverride.value = null
                        }
                        val msg = CloudMediaStorageService.formatUploadError(
                            error = err,
                            operation = "profile picture update",
                            documentPath = "publicProfiles/$uid"
                        )
                        Log.e(CloudMediaStorageService.TAG, "uploadProfilePicture error: $msg", err)
                        _actionStatusMessage.value = msg
                        onComplete(false, msg)
                    }
                }
            } catch (e: TimeoutCancellationException) {
                if (_optimisticProfilePhotoOverride.value?.token == photoToken) {
                    _optimisticProfilePhotoOverride.value = null
                }
                val msg = "Upload timed out. Please check your internet connection."
                _actionStatusMessage.value = msg
                onComplete(false, msg)
            } catch (e: CancellationException) {
                if (_optimisticProfilePhotoOverride.value?.token == photoToken) {
                    _optimisticProfilePhotoOverride.value = null
                }
                if (e.message == USER_CANCELLED_UPLOAD_REASON) {
                    _actionStatusMessage.value = "Upload cancelled"
                    onComplete(false, "Upload cancelled")
                }
                throw e
            } catch (e: Exception) {
                if (_optimisticProfilePhotoOverride.value?.token == photoToken) {
                    _optimisticProfilePhotoOverride.value = null
                }
                val msg = CloudMediaStorageService.formatUploadError(
                    error = e,
                    operation = "profile picture update",
                    documentPath = "publicProfiles/$uid"
                )
                _actionStatusMessage.value = msg
                onComplete(false, msg)
            } finally {
                if (activeMediaUploadJob === coroutineContext[Job]) {
                    activeMediaUploadJob = null
                }
                _isUploadingMedia.value = false
                _isBusy.value = false
                _uploadProgress.value = null
            }
        }
    }

    fun updateDiscoverable(discoverable: Boolean, onComplete: () -> Unit = {}) {
        viewModelScope.launch {
            _isBusy.value = true
            val result = repository.updateDiscoverable(discoverable)
            _isBusy.value = false
            result.onSuccess {
                _actionStatusMessage.value = if (discoverable) {
                    "Your profile is visible in Explore"
                } else {
                    "Profile hidden from Explore"
                }
                onComplete()
            }.onFailure { err ->
                _actionStatusMessage.value = err.localizedMessage ?: "Failed to update visibility"
            }
        }
    }

    // --- Privacy & Online Visibility ---

    fun updatePrivacyAndHideOnline(
        hideOnlineStatus: Boolean,
        photosVisibility: String,
        videosVisibility: String,
        infoVisibility: String
    ) {
        viewModelScope.launch {
            _isBusy.value = true
            val result = repository.updatePrivacyAndHideOnline(
                hideOnlineStatus = hideOnlineStatus,
                photosVisibility = photosVisibility,
                videosVisibility = videosVisibility,
                infoVisibility = infoVisibility
            )
            _isBusy.value = false
            result.onSuccess {
                _actionStatusMessage.value = "Privacy & online settings updated"
            }.onFailure { err ->
                _actionStatusMessage.value = err.localizedMessage ?: "Failed to update privacy"
            }
        }
    }

    fun setAccountPrivacy(isPrivate: Boolean) {
        val snap = (dashboardState.value as? UiState.Success)?.data
        val hideOnline = snap?.myProfile?.hideOnlineStatus ?: snap?.privateUser?.hideOnlineStatus ?: false
        val targetVis = if (isPrivate) VisibilityLevel.FOLLOWERS_ONLY else VisibilityLevel.EVERYONE
        viewModelScope.launch {
            _isBusy.value = true
            val result = repository.updatePrivacyAndHideOnline(
                hideOnlineStatus = hideOnline,
                photosVisibility = targetVis,
                videosVisibility = targetVis,
                infoVisibility = targetVis
            )
            _isBusy.value = false
            result.onSuccess {
                _actionStatusMessage.value = if (isPrivate) {
                    "Your profile is now private. Only followers can see your posts, videos, stories, and bio."
                } else {
                    "Your profile is now public."
                }
            }.onFailure { err ->
                _actionStatusMessage.value = err.localizedMessage ?: "Failed to update account privacy"
            }
        }
    }

    // --- Followers / Following Social Graph ---

    fun toggleFollow(targetUid: String) {
        if (targetUid.isBlank() || targetUid == currentUserId) return
        val snap = (dashboardState.value as? UiState.Success)?.data
        val currentlyFollowing = targetUid in followingIdsState.value
        val desiredFollowing = !currentlyFollowing
        _optimisticFollowingOverrides.update { it + (targetUid to desiredFollowing) }
        viewModelScope.launch {
            if (currentlyFollowing) {
                socialRepo.unfollowUser(targetUid)
                    .onSuccess {
                        _actionStatusMessage.value = "Unfollowed"
                        _optimisticFollowingOverrides.update { it - targetUid }
                    }
                    .onFailure {
                        _actionStatusMessage.value = it.localizedMessage ?: "Could not unfollow"
                        _optimisticFollowingOverrides.update { it - targetUid }
                    }
            } else {
                socialRepo.followUser(targetUid, snap?.myProfile, defaultDisplayName)
                    .onSuccess {
                        _actionStatusMessage.value = "Following"
                        _optimisticFollowingOverrides.update { it - targetUid }
                    }
                    .onFailure {
                        _actionStatusMessage.value = it.localizedMessage ?: "Could not follow user"
                        _optimisticFollowingOverrides.update { it - targetUid }
                    }
            }
        }
    }

    fun removeFollower(followerUid: String) {
        if (followerUid.isBlank() || followerUid == currentUserId) return
        viewModelScope.launch {
            socialRepo.removeFollower(followerUid)
                .onSuccess { _actionStatusMessage.value = "Removed follower" }
                .onFailure { _actionStatusMessage.value = it.localizedMessage ?: "Could not remove follower" }
        }
    }

    // --- Favorites & Profile Views ---

    fun toggleProfileLike(targetUid: String) {
        val cleanTarget = targetUid.trim()
        if (cleanTarget.isBlank() || currentUserId.isBlank() || cleanTarget == currentUserId) return
        val currentlyLiked = profileLikesState.value.any { it.fromUid == currentUserId && it.toUid == cleanTarget }
        val desiredLiked = !currentlyLiked
        val token = optimisticTokenGenerator.incrementAndGet()
        _optimisticProfileLikes.update { it + (cleanTarget to OptimisticLikeEntry(token, desiredLiked)) }
        viewModelScope.launch {
            socialRepo.toggleProfileLike(cleanTarget)
                .onSuccess { liked ->
                    _actionStatusMessage.value = if (liked) "Profile liked" else "Removed profile like"
                    delay(800L)
                    _optimisticProfileLikes.update { current ->
                        if (current[cleanTarget]?.token == token) current - cleanTarget else current
                    }
                }
                .onFailure { err ->
                    _optimisticProfileLikes.update { current ->
                        if (current[cleanTarget]?.token == token) current - cleanTarget else current
                    }
                    _actionStatusMessage.value = err.localizedMessage ?: "Could not update like"
                }
        }
    }

    fun toggleFavorite(profile: PublicProfile) {
        viewModelScope.launch {
            socialRepo.toggleFavorite(profile)
                .onSuccess { saved ->
                    _actionStatusMessage.value = if (saved) {
                        "Saved ${profile.displayName} to Favorites"
                    } else {
                        "Removed ${profile.displayName} from Favorites"
                    }
                }
                .onFailure { _actionStatusMessage.value = it.localizedMessage ?: "Could not update favorites" }
        }
    }

    fun recordProfileView(targetUid: String) {
        if (targetUid.isBlank() || targetUid == currentUserId) return
        val snap = (dashboardState.value as? UiState.Success)?.data
        val myName = snap?.myProfile?.displayName ?: defaultDisplayName ?: "Kindred Member"
        val myPhoto = snap?.myProfile?.activeProfilePhotoUrl()
        viewModelScope.launch {
            socialRepo.recordProfileView(targetUid, myName, myPhoto)
        }
    }

    private val legacyPhotoCleanupAttempted = AtomicBoolean(false)

    fun observePublicProfile(targetUserId: String): Flow<PublicProfile?> =
        if (targetUserId.isBlank()) flowOf(null)
        else repository.observeMyPublicProfile(targetUserId).catch { emit(null) }

    fun auditAndCleanLegacyProfilePhotosIfNeeded(context: Context, profile: PublicProfile?) {
        if (profile == null || profile.userId != currentUserId) return
        if (!profile.auditProfilePhotos().needsFirestoreCleanup) return
        if (!legacyPhotoCleanupAttempted.compareAndSet(false, true)) return
        val backupDir = File(context.applicationContext.filesDir, "legacy_photo_backups")
        viewModelScope.launch {
            repository.cleanupLegacyProfilePhotosForCurrentUser(backupDir = backupDir)
                .onFailure { err ->
                    Log.w(TAG, "Deferred legacy profile photo cleanup skipped: ${err.message}")
                    legacyPhotoCleanupAttempted.set(false)
                }
        }
    }

    // --- Profile Showcase Videos ---

    fun observeUserVideos(targetUserId: String): Flow<List<ProfileVideoItem>> = combine(
        socialRepo.observeUserVideos(targetUserId, currentUserId).catch { emit(emptyList()) },
        _pendingDeletedProfileVideoIds
    ) { videos, deletedIds ->
        if (deletedIds.isEmpty()) videos else videos.filter { it.id !in deletedIds }
    }

    fun uploadProfileVideo(
        caption: String,
        prepared: PreparedVideoUpload,
        onComplete: () -> Unit = {}
    ) {
        uploadProfileVideoWithResult(caption, prepared) { success, _ ->
            if (success) onComplete()
        }
    }

    fun uploadProfileVideoWithResult(
        caption: String,
        prepared: PreparedVideoUpload,
        onComplete: (Boolean, String?) -> Unit
    ) {
        activeMediaUploadJob = viewModelScope.launch {
            _isBusy.value = true
            _isVideoUploading.value = true
            _isUploadingMedia.value = true
            _uploadProgress.value = 0f
            try {
                withTimeout(CloudMediaStorageService.UPLOAD_TIMEOUT_MS + 5_000L) {
                    val res = socialRepo.uploadProfileVideo(caption, prepared) { progress ->
                        _uploadProgress.value = progress
                    }
                    res.onSuccess {
                        _actionStatusMessage.value = "Showcase video uploaded and saved to your profile"
                        onComplete(true, null)
                    }.onFailure { err ->
                        val msg = CloudMediaStorageService.formatUploadError(err)
                        Log.e(CloudMediaStorageService.TAG, "uploadProfileVideo failed: $msg", err)
                        _actionStatusMessage.value = msg
                        onComplete(false, msg)
                    }
                }
            } catch (e: TimeoutCancellationException) {
                val msg = CloudMediaStorageService.formatUploadError(e)
                Log.e(CloudMediaStorageService.TAG, "uploadProfileVideo timed out", e)
                _actionStatusMessage.value = msg
                onComplete(false, msg)
            } catch (e: CancellationException) {
                if (e.message == USER_CANCELLED_UPLOAD_REASON) {
                    _actionStatusMessage.value = "Upload cancelled"
                    onComplete(false, "Upload cancelled")
                }
                throw e
            } catch (e: Exception) {
                val msg = CloudMediaStorageService.formatUploadError(e)
                Log.e(CloudMediaStorageService.TAG, "uploadProfileVideo error: $msg", e)
                _actionStatusMessage.value = msg
                onComplete(false, msg)
            } finally {
                if (activeMediaUploadJob === coroutineContext[Job]) {
                    activeMediaUploadJob = null
                }
                _uploadProgress.value = null
                _isUploadingMedia.value = false
                _isVideoUploading.value = false
                _isBusy.value = false
            }
        }
    }

    fun deleteProfileVideo(ownerUid: String, videoId: String) {
        val cleanVideoId = videoId.trim()
        if (cleanVideoId.isBlank()) return
        _pendingDeletedProfileVideoIds.update { it + cleanVideoId }
        viewModelScope.launch {
            socialRepo.deleteProfileVideo(ownerUid, cleanVideoId)
                .onSuccess { _actionStatusMessage.value = "Video deleted" }
                .onFailure { err ->
                    _pendingDeletedProfileVideoIds.update { it - cleanVideoId }
                    _actionStatusMessage.value = err.localizedMessage ?: "Delete failed"
                }
        }
    }

    suspend fun resolveProfileVideoFile(context: Context, ownerUid: String, video: ProfileVideoItem): Result<File> {
        return socialRepo.resolveVideoToFile(
            context = context,
            cacheKey = "pvid_${ownerUid}_${video.id}",
            inlineDataUrl = video.mediaDataUrl,
            chunkCount = video.chunkCount,
            chunksCollection = socialRepo.profileVideoChunksRef(ownerUid, video.id),
            storagePath = video.mediaStoragePath
        )
    }

    // --- 24-Hour Stories ---

    fun postPhotoStory(
        photoDataUrl: String,
        caption: String,
        onComplete: (Boolean) -> Unit = {}
    ) {
        postPhotoStoryWithResult(photoDataUrl, caption) { success, _ ->
            onComplete(success)
        }
    }

    fun postPhotoStoryWithResult(
        photoDataUrl: String,
        caption: String,
        onComplete: (Boolean, String?) -> Unit
    ) {
        val snap = (dashboardState.value as? UiState.Success)?.data
        activeMediaUploadJob = viewModelScope.launch {
            _isBusy.value = true
            _isUploadingMedia.value = true
            _uploadProgress.value = 0f
            try {
                withTimeout(CloudMediaStorageService.UPLOAD_TIMEOUT_MS + 5_000L) {
                    val res = socialRepo.postPhotoStory(
                        authorProfile = snap?.myProfile,
                        fallbackName = defaultDisplayName,
                        photoDataUrl = photoDataUrl,
                        caption = caption,
                        onProgress = { _uploadProgress.value = it }
                    )
                    res.onSuccess {
                        _actionStatusMessage.value = "Story shared for 24 hours!"
                        autoRefreshFeed()
                        onComplete(true, null)
                    }.onFailure { err ->
                        val msg = CloudMediaStorageService.formatUploadError(err)
                        Log.e(CloudMediaStorageService.TAG, "postPhotoStory failed: $msg", err)
                        _actionStatusMessage.value = msg
                        onComplete(false, msg)
                    }
                }
            } catch (e: TimeoutCancellationException) {
                val msg = CloudMediaStorageService.formatUploadError(e)
                Log.e(CloudMediaStorageService.TAG, "postPhotoStory timed out", e)
                _actionStatusMessage.value = msg
                onComplete(false, msg)
            } catch (e: CancellationException) {
                if (e.message == USER_CANCELLED_UPLOAD_REASON) {
                    _actionStatusMessage.value = "Upload cancelled"
                    onComplete(false, "Upload cancelled")
                }
                throw e
            } catch (e: Exception) {
                val msg = CloudMediaStorageService.formatUploadError(e)
                Log.e(CloudMediaStorageService.TAG, "postPhotoStory error: $msg", e)
                _actionStatusMessage.value = msg
                onComplete(false, msg)
            } finally {
                if (activeMediaUploadJob === coroutineContext[Job]) {
                    activeMediaUploadJob = null
                }
                _uploadProgress.value = null
                _isUploadingMedia.value = false
                _isBusy.value = false
            }
        }
    }

    fun postVideoStory(
        prepared: PreparedVideoUpload,
        caption: String,
        onComplete: (Boolean) -> Unit = {}
    ) {
        postVideoStoryWithResult(prepared, caption) { success, _ ->
            onComplete(success)
        }
    }

    fun postVideoStoryWithResult(
        prepared: PreparedVideoUpload,
        caption: String,
        onComplete: (Boolean, String?) -> Unit
    ) {
        val snap = (dashboardState.value as? UiState.Success)?.data
        activeMediaUploadJob = viewModelScope.launch {
            _isBusy.value = true
            _isVideoUploading.value = true
            _isUploadingMedia.value = true
            _uploadProgress.value = 0f
            try {
                withTimeout(CloudMediaStorageService.UPLOAD_TIMEOUT_MS + 5_000L) {
                    val res = socialRepo.postVideoStory(
                        authorProfile = snap?.myProfile,
                        fallbackName = defaultDisplayName,
                        prepared = prepared,
                        caption = caption,
                        onProgress = { _uploadProgress.value = it }
                    )
                    res.onSuccess {
                        _actionStatusMessage.value = "Video story shared for 24 hours!"
                        autoRefreshFeed()
                        onComplete(true, null)
                    }.onFailure { err ->
                        val msg = CloudMediaStorageService.formatUploadError(err)
                        Log.e(CloudMediaStorageService.TAG, "postVideoStory failed: $msg", err)
                        _actionStatusMessage.value = msg
                        onComplete(false, msg)
                    }
                }
            } catch (e: TimeoutCancellationException) {
                val msg = CloudMediaStorageService.formatUploadError(e)
                Log.e(CloudMediaStorageService.TAG, "postVideoStory timed out", e)
                _actionStatusMessage.value = msg
                onComplete(false, msg)
            } catch (e: CancellationException) {
                if (e.message == USER_CANCELLED_UPLOAD_REASON) {
                    _actionStatusMessage.value = "Upload cancelled"
                    onComplete(false, "Upload cancelled")
                }
                throw e
            } catch (e: Exception) {
                val msg = CloudMediaStorageService.formatUploadError(e)
                Log.e(CloudMediaStorageService.TAG, "postVideoStory error: $msg", e)
                _actionStatusMessage.value = msg
                onComplete(false, msg)
            } finally {
                if (activeMediaUploadJob === coroutineContext[Job]) {
                    activeMediaUploadJob = null
                }
                _uploadProgress.value = null
                _isUploadingMedia.value = false
                _isVideoUploading.value = false
                _isBusy.value = false
            }
        }
    }

    private val isPurgingExpiredStories = AtomicBoolean(false)
    private var expiredStoryLoopStarted = AtomicBoolean(false)

    private fun startExpiredStoryCleanupLoop() {
        if (currentUserId.isBlank()) return
        if (!expiredStoryLoopStarted.compareAndSet(false, true)) return
        viewModelScope.launch {
            while (isActive) {
                runCatching { purgeExpiredStoriesSuspend() }
                val now = System.currentTimeMillis()
                val nextExpiryWaitMs = activeStoriesState.value
                    .mapNotNull { it.remainingTtlMs(now).takeIf { rem -> rem < Long.MAX_VALUE } }
                    .minOrNull()
                    ?.coerceIn(5_000L, 60_000L)
                    ?: 60_000L
                delay(nextExpiryWaitMs)
            }
        }
    }

    fun cleanupExpiredStoriesNow() {
        if (currentUserId.isBlank()) return
        viewModelScope.launch {
            runCatching { purgeExpiredStoriesSuspend() }
        }
    }

    private suspend fun purgeExpiredStoriesSuspend() {
        val now = System.currentTimeMillis()
        _storyExpiryTickMs.value = now
        if (!isPurgingExpiredStories.compareAndSet(false, true)) return
        try {
            socialRepo.purgeExpiredStories(
                viewerUid = currentUserId,
                includeAllUsers = _isAdminUser.value,
                nowMs = now
            )
        } finally {
            isPurgingExpiredStories.set(false)
        }
    }

    fun markStoryViewed(storyId: String) {
        viewModelScope.launch { socialRepo.markStoryViewed(storyId) }
    }

    fun deleteStory(storyId: String) {
        val cleanStoryId = storyId.trim()
        if (cleanStoryId.isBlank()) return
        _pendingDeletedStoryIds.update { it + cleanStoryId }
        viewModelScope.launch {
            socialRepo.deleteStory(cleanStoryId)
                .onSuccess {
                    _actionStatusMessage.value = "Story removed"
                    autoRefreshFeed()
                }
                .onFailure { err ->
                    _pendingDeletedStoryIds.update { it - cleanStoryId }
                    _actionStatusMessage.value = err.localizedMessage ?: "Could not remove story"
                }
        }
    }

    fun replyToStory(authorUid: String, replyText: String, onDone: (Boolean) -> Unit = {}) {
        if (authorUid.isBlank() || replyText.isBlank() || authorUid == currentUserId) return
        viewModelScope.launch {
            val matchRes = repository.createOrOpenDirectMatch(authorUid)
            matchRes.onSuccess { matchId ->
                repository.sendMessage(
                    matchId = matchId,
                    participantUids = listOf(currentUserId, authorUid).distinct(),
                    text = "Replied to story: $replyText",
                    messageType = "TEXT"
                )
                _actionStatusMessage.value = "Reply sent to DM"
                onDone(true)
            }.onFailure {
                _actionStatusMessage.value = it.localizedMessage ?: "Failed to send reply"
                onDone(false)
            }
        }
    }

    suspend fun resolveStoryVideoFile(context: Context, story: StoryItem): Result<File> {
        return socialRepo.resolveVideoToFile(
            context = context,
            cacheKey = "story_${story.id}",
            inlineDataUrl = story.mediaDataUrl,
            chunkCount = story.chunkCount,
            chunksCollection = socialRepo.storyChunksRef(story.id),
            storagePath = story.mediaStoragePath
        )
    }

    // --- Story Highlights & Story Archive ---

    fun observeUserHighlights(userId: String): Flow<List<StoryHighlight>> =
        socialRepo.observeUserHighlights(userId)
            .catch { error ->
                if (error is CancellationException) throw error
                emit(emptyList())
            }

    fun observeUserStoriesArchive(userId: String): Flow<List<StoryItem>> = combine(
        socialRepo.observeUserStoriesArchive(userId).catch { emit(emptyList()) },
        _pendingDeletedStoryIds
    ) { stories, deletedIds ->
        if (deletedIds.isEmpty()) stories else stories.filter { it.id !in deletedIds }
    }

    fun createStoryHighlight(
        title: String,
        coverUrl: String,
        items: List<StoryItem>,
        onDone: (Boolean) -> Unit = {}
    ) {
        createStoryHighlightWithResult(title, coverUrl, items) { success, _ ->
            onDone(success)
        }
    }

    fun createStoryHighlightWithResult(
        title: String,
        coverUrl: String,
        items: List<StoryItem>,
        onDone: (Boolean, String?) -> Unit
    ) {
        activeMediaUploadJob = viewModelScope.launch {
            _isBusy.value = true
            _isUploadingMedia.value = true
            _uploadProgress.value = 0f
            try {
                withTimeout(CloudMediaStorageService.UPLOAD_TIMEOUT_MS + 5_000L) {
                    val res = socialRepo.createHighlight(title, coverUrl, items) { progress ->
                        _uploadProgress.value = progress
                    }
                    res.onSuccess {
                        _actionStatusMessage.value = "Highlight created"
                        onDone(true, null)
                    }.onFailure { err ->
                        val msg = CloudMediaStorageService.formatUploadError(err)
                        Log.e(TAG, "createStoryHighlight failed: $msg", err)
                        _actionStatusMessage.value = msg
                        onDone(false, msg)
                    }
                }
            } catch (e: TimeoutCancellationException) {
                val msg = CloudMediaStorageService.formatUploadError(e)
                Log.e(TAG, "createStoryHighlight timed out", e)
                _actionStatusMessage.value = msg
                onDone(false, msg)
            } catch (e: CancellationException) {
                if (e.message == USER_CANCELLED_UPLOAD_REASON) {
                    _actionStatusMessage.value = "Upload cancelled"
                    onDone(false, "Upload cancelled")
                }
                throw e
            } catch (e: Exception) {
                val msg = CloudMediaStorageService.formatUploadError(e)
                Log.e(TAG, "createStoryHighlight error: $msg", e)
                _actionStatusMessage.value = msg
                onDone(false, msg)
            } finally {
                if (activeMediaUploadJob === coroutineContext[Job]) {
                    activeMediaUploadJob = null
                }
                _uploadProgress.value = null
                _isUploadingMedia.value = false
                _isBusy.value = false
            }
        }
    }

    fun deleteStoryHighlight(highlightId: String) {
        viewModelScope.launch {
            socialRepo.deleteHighlight(highlightId)
                .onSuccess { _actionStatusMessage.value = "Highlight removed" }
                .onFailure { _actionStatusMessage.value = it.localizedMessage ?: "Could not remove highlight" }
        }
    }

    // --- Video Feed ---

    fun publishVideoPost(
        caption: String,
        prepared: PreparedVideoUpload,
        onComplete: () -> Unit = {}
    ) {
        publishVideoPostWithResult(caption, prepared) { success, _ ->
            if (success) onComplete()
        }
    }

    fun publishVideoPostWithResult(
        caption: String,
        prepared: PreparedVideoUpload,
        onComplete: (Boolean, String?) -> Unit
    ) {
        val snap = (dashboardState.value as? UiState.Success)?.data
        activeMediaUploadJob = viewModelScope.launch {
            _isBusy.value = true
            _isVideoUploading.value = true
            _isUploadingMedia.value = true
            _uploadProgress.value = 0f
            try {
                withTimeout(CloudMediaStorageService.UPLOAD_TIMEOUT_MS + 5_000L) {
                    val res = socialRepo.publishVideoPost(
                        authorProfile = snap?.myProfile,
                        fallbackName = defaultDisplayName,
                        caption = caption,
                        prepared = prepared,
                        onProgress = { _uploadProgress.value = it }
                    )
                    res.onSuccess {
                        _actionStatusMessage.value = "Video posted to Kindred Reels!"
                        autoRefreshFeed()
                        onComplete(true, null)
                    }.onFailure { err ->
                        val msg = CloudMediaStorageService.formatUploadError(err)
                        Log.e(CloudMediaStorageService.TAG, "publishVideoPost failed: $msg", err)
                        _actionStatusMessage.value = msg
                        onComplete(false, msg)
                    }
                }
            } catch (e: TimeoutCancellationException) {
                val msg = CloudMediaStorageService.formatUploadError(e)
                Log.e(CloudMediaStorageService.TAG, "publishVideoPost timed out", e)
                _actionStatusMessage.value = msg
                onComplete(false, msg)
            } catch (e: CancellationException) {
                if (e.message == USER_CANCELLED_UPLOAD_REASON) {
                    _actionStatusMessage.value = "Upload cancelled"
                    onComplete(false, "Upload cancelled")
                }
                throw e
            } catch (e: Exception) {
                val msg = CloudMediaStorageService.formatUploadError(e)
                Log.e(CloudMediaStorageService.TAG, "publishVideoPost error: $msg", e)
                _actionStatusMessage.value = msg
                onComplete(false, msg)
            } finally {
                if (activeMediaUploadJob === coroutineContext[Job]) {
                    activeMediaUploadJob = null
                }
                _uploadProgress.value = null
                _isUploadingMedia.value = false
                _isVideoUploading.value = false
                _isBusy.value = false
            }
        }
    }

    fun toggleVideoPostLike(postId: String, currentlyLiked: Boolean) {
        val cleanPostId = postId.trim()
        if (cleanPostId.isBlank() || currentUserId.isBlank()) {
            _actionStatusMessage.value = "Unable to update like for this reel."
            return
        }
        val desiredLiked = !currentlyLiked
        val token = optimisticTokenGenerator.incrementAndGet()
        _optimisticVideoPostLikes.update { it + (cleanPostId to OptimisticLikeEntry(token, desiredLiked)) }
        viewModelScope.launch {
            socialRepo.toggleVideoPostLike(cleanPostId, currentlyLiked)
                .onSuccess {
                    delay(800L)
                    _optimisticVideoPostLikes.update { current ->
                        if (current[cleanPostId]?.token == token) current - cleanPostId else current
                    }
                }
                .onFailure { err ->
                    _optimisticVideoPostLikes.update { current ->
                        if (current[cleanPostId]?.token == token) current - cleanPostId else current
                    }
                    _actionStatusMessage.value = err.localizedMessage ?: "Could not update reel like"
                }
        }
    }

    fun toggleVideoPostSave(postId: String, currentlySaved: Boolean) {
        val cleanPostId = postId.trim()
        if (cleanPostId.isBlank()) return
        viewModelScope.launch {
            socialRepo.toggleVideoPostSave(cleanPostId, currentlySaved)
                .onSuccess {
                    _actionStatusMessage.value = if (!currentlySaved) "Saved reel" else "Removed from saved"
                }
                .onFailure { err ->
                    _actionStatusMessage.value = err.localizedMessage ?: "Could not update saved reel"
                }
        }
    }

    fun deleteVideoPost(postId: String) {
        val cleanPostId = postId.trim()
        if (cleanPostId.isBlank()) return
        _pendingDeletedVideoPostIds.update { it + cleanPostId }
        viewModelScope.launch {
            socialRepo.deleteVideoPost(cleanPostId)
                .onSuccess {
                    _actionStatusMessage.value = "Video post deleted"
                    autoRefreshFeed()
                }
                .onFailure { err ->
                    _pendingDeletedVideoPostIds.update { it - cleanPostId }
                    _actionStatusMessage.value = err.localizedMessage ?: "Delete failed"
                }
        }
    }

    suspend fun resolveVideoPostFile(context: Context, post: VideoPost): Result<File> {
        return socialRepo.resolveVideoToFile(
            context = context,
            cacheKey = "vpost_${post.id}",
            inlineDataUrl = post.mediaDataUrl,
            chunkCount = post.chunkCount,
            chunksCollection = socialRepo.videoPostChunksRef(post.id),
            storagePath = post.mediaStoragePath
        )
    }

    fun observeVideoPostComments(postId: String): Flow<List<FeedComment>> {
        val cleanPostId = postId.trim()
        if (cleanPostId.isBlank()) return flowOf(emptyList())
        return combine(
            socialRepo.observeVideoPostComments(cleanPostId, currentUserId)
                .catch { error ->
                    if (error is CancellationException) throw error
                    emit(emptyList())
                },
            _optimisticCommentLikes
        ) { comments, overrides ->
            comments.map { comment ->
                val entry = overrides["video:$cleanPostId:${comment.id}"]
                if (entry == null) comment else comment.copy(likedByUids = applyOptimisticLikeList(comment.likedByUids, entry))
            }
        }
    }

    fun addVideoPostComment(
        postId: String,
        text: String,
        replyToComment: FeedComment? = null,
        onComplete: () -> Unit = {}
    ) {
        val snap = (dashboardState.value as? UiState.Success)?.data
        viewModelScope.launch {
            socialRepo.addVideoPostComment(postId, snap?.myProfile, defaultDisplayName, text, replyToComment)
                .onSuccess { onComplete() }
                .onFailure { _actionStatusMessage.value = it.localizedMessage ?: "Could not add comment" }
        }
    }

    fun deleteVideoPostComment(postId: String, commentId: String) {
        viewModelScope.launch {
            socialRepo.deleteVideoPostComment(postId, commentId)
                .onFailure { _actionStatusMessage.value = it.localizedMessage ?: "Could not delete comment" }
        }
    }

    // --- Social Timeline Feed Posts & Comments ---

    fun publishFeedPost(
        caption: String,
        photoDataUrl: String? = null,
        preparedVideo: PreparedVideoUpload? = null,
        onComplete: () -> Unit = {}
    ) {
        publishFeedPost(caption, photoDataUrl, emptyList(), preparedVideo, onComplete)
    }

    fun publishFeedPost(
        caption: String,
        photoDataUrl: String? = null,
        photoUrls: List<String> = emptyList(),
        preparedVideo: PreparedVideoUpload? = null,
        onComplete: () -> Unit = {}
    ) {
        publishFeedPostWithResult(caption, photoDataUrl, photoUrls, preparedVideo) { success, _ ->
            if (success) onComplete()
        }
    }

    fun publishFeedPostWithResult(
        caption: String,
        photoDataUrl: String? = null,
        photoUrls: List<String> = emptyList(),
        preparedVideo: PreparedVideoUpload? = null,
        onComplete: (Boolean, String?) -> Unit
    ) {
        val snap = (dashboardState.value as? UiState.Success)?.data
        val hasMedia = preparedVideo != null || !photoDataUrl.isNullOrBlank() || photoUrls.isNotEmpty()
        val job = viewModelScope.launch {
            _isBusy.value = true
            _isUploadingMedia.value = true
            if (hasMedia) _uploadProgress.value = 0f
            if (preparedVideo != null) _isVideoUploading.value = true
            try {
                withTimeout(CloudMediaStorageService.UPLOAD_TIMEOUT_MS + 5_000L) {
                    val res = socialRepo.publishFeedPost(
                        authorProfile = snap?.myProfile,
                        fallbackName = defaultDisplayName,
                        caption = caption,
                        photoDataUrl = photoDataUrl,
                        photoUrls = photoUrls,
                        preparedVideo = preparedVideo,
                        onProgress = { progress ->
                            if (hasMedia) _uploadProgress.value = progress
                        }
                    )
                    res.onSuccess {
                        _actionStatusMessage.value = "Shared to your timeline!"
                        autoRefreshFeed()
                        onComplete(true, null)
                    }.onFailure { err ->
                        val msg = CloudMediaStorageService.formatUploadError(err)
                        Log.e(CloudMediaStorageService.TAG, "publishFeedPost failed: $msg", err)
                        _actionStatusMessage.value = msg
                        onComplete(false, msg)
                    }
                }
            } catch (e: TimeoutCancellationException) {
                val msg = CloudMediaStorageService.formatUploadError(e)
                Log.e(CloudMediaStorageService.TAG, "publishFeedPost timed out", e)
                _actionStatusMessage.value = msg
                onComplete(false, msg)
            } catch (e: CancellationException) {
                if (e.message == USER_CANCELLED_UPLOAD_REASON) {
                    _actionStatusMessage.value = "Upload cancelled"
                    onComplete(false, "Upload cancelled")
                }
                throw e
            } catch (e: Exception) {
                val msg = CloudMediaStorageService.formatUploadError(e)
                Log.e(CloudMediaStorageService.TAG, "publishFeedPost error: $msg", e)
                _actionStatusMessage.value = msg
                onComplete(false, msg)
            } finally {
                if (hasMedia && activeMediaUploadJob === coroutineContext[Job]) {
                    activeMediaUploadJob = null
                }
                _uploadProgress.value = null
                _isUploadingMedia.value = false
                _isVideoUploading.value = false
                _isBusy.value = false
            }
        }
        if (hasMedia) {
            activeMediaUploadJob = job
        }
    }

    fun toggleProfilePostPin(postId: String) {
        val cleanPostId = postId.trim()
        if (cleanPostId.isBlank() || currentUserId.isBlank()) return
        viewModelScope.launch {
            socialRepo.toggleProfilePostPin(cleanPostId)
                .onSuccess { isPinned ->
                    _actionStatusMessage.value = if (isPinned) "Post pinned to your profile" else "Post unpinned from your profile"
                }
                .onFailure { error ->
                    _actionStatusMessage.value = error.localizedMessage ?: "Could not update pinned post"
                }
        }
    }

    fun toggleFeedPostLike(postId: String, currentlyLiked: Boolean) {
        val cleanPostId = postId.trim()
        if (cleanPostId.isBlank() || currentUserId.isBlank()) {
            _actionStatusMessage.value = "Unable to update like for this post."
            return
        }
        val desiredLiked = !currentlyLiked
        val token = optimisticTokenGenerator.incrementAndGet()
        _optimisticFeedPostLikes.update { it + (cleanPostId to OptimisticLikeEntry(token, desiredLiked)) }
        viewModelScope.launch {
            socialRepo.toggleFeedPostLike(cleanPostId, currentlyLiked)
                .onSuccess {
                    delay(800L)
                    _optimisticFeedPostLikes.update { current ->
                        if (current[cleanPostId]?.token == token) current - cleanPostId else current
                    }
                }
                .onFailure { err ->
                    _optimisticFeedPostLikes.update { current ->
                        if (current[cleanPostId]?.token == token) current - cleanPostId else current
                    }
                    _actionStatusMessage.value = err.localizedMessage ?: "Could not update post like"
                }
        }
    }

    fun toggleFeedPostSave(postId: String, currentlySaved: Boolean) {
        val cleanPostId = postId.trim()
        if (cleanPostId.isBlank()) return
        viewModelScope.launch {
            socialRepo.toggleFeedPostSave(cleanPostId, currentlySaved)
                .onSuccess {
                    _actionStatusMessage.value = if (!currentlySaved) "Saved post" else "Removed from saved"
                }
                .onFailure { err ->
                    _actionStatusMessage.value = err.localizedMessage ?: "Could not update saved post"
                }
        }
    }

    fun addFeedPostComment(
        postId: String,
        text: String,
        replyToComment: FeedComment? = null,
        onDone: () -> Unit = {}
    ) {
        val snap = (dashboardState.value as? UiState.Success)?.data
        viewModelScope.launch {
            socialRepo.addFeedPostComment(postId, snap?.myProfile, defaultDisplayName, text, replyToComment)
                .onSuccess { onDone() }
                .onFailure { _actionStatusMessage.value = it.localizedMessage ?: "Could not post comment" }
        }
    }

    fun deleteFeedPostComment(postId: String, commentId: String) {
        viewModelScope.launch {
            socialRepo.deleteFeedPostComment(postId, commentId)
                .onFailure { _actionStatusMessage.value = it.localizedMessage ?: "Delete failed" }
        }
    }

    fun toggleCommentLike(postId: String, commentId: String, currentlyLiked: Boolean) {
        val cleanPostId = postId.trim()
        val cleanCommentId = commentId.trim()
        if (cleanPostId.isBlank() || cleanCommentId.isBlank() || currentUserId.isBlank()) return
        val key = "feed:$cleanPostId:$cleanCommentId"
        val desiredLiked = !currentlyLiked
        val token = optimisticTokenGenerator.incrementAndGet()
        _optimisticCommentLikes.update { it + (key to OptimisticLikeEntry(token, desiredLiked)) }
        viewModelScope.launch {
            socialRepo.toggleCommentLike(cleanPostId, cleanCommentId, currentlyLiked)
                .onSuccess {
                    delay(800L)
                    _optimisticCommentLikes.update { current ->
                        if (current[key]?.token == token) current - key else current
                    }
                }
                .onFailure { err ->
                    _optimisticCommentLikes.update { current ->
                        if (current[key]?.token == token) current - key else current
                    }
                    _actionStatusMessage.value = err.localizedMessage ?: "Could not update comment like"
                }
        }
    }

    fun toggleVideoCommentLike(postId: String, commentId: String, currentlyLiked: Boolean) {
        val cleanPostId = postId.trim()
        val cleanCommentId = commentId.trim()
        if (cleanPostId.isBlank() || cleanCommentId.isBlank() || currentUserId.isBlank()) return
        val key = "video:$cleanPostId:$cleanCommentId"
        val desiredLiked = !currentlyLiked
        val token = optimisticTokenGenerator.incrementAndGet()
        _optimisticCommentLikes.update { it + (key to OptimisticLikeEntry(token, desiredLiked)) }
        viewModelScope.launch {
            socialRepo.toggleVideoCommentLike(cleanPostId, cleanCommentId, currentlyLiked)
                .onSuccess {
                    delay(800L)
                    _optimisticCommentLikes.update { current ->
                        if (current[key]?.token == token) current - key else current
                    }
                }
                .onFailure { err ->
                    _optimisticCommentLikes.update { current ->
                        if (current[key]?.token == token) current - key else current
                    }
                    _actionStatusMessage.value = err.localizedMessage ?: "Could not update comment like"
                }
        }
    }

    fun deleteFeedPost(postId: String) {
        val cleanPostId = postId.trim()
        if (cleanPostId.isBlank()) return
        _pendingDeletedFeedPostIds.update { it + cleanPostId }
        viewModelScope.launch {
            socialRepo.deleteFeedPost(cleanPostId)
                .onSuccess {
                    _actionStatusMessage.value = "Post deleted"
                    autoRefreshFeed()
                }
                .onFailure { err ->
                    _pendingDeletedFeedPostIds.update { it - cleanPostId }
                    _actionStatusMessage.value = err.localizedMessage ?: "Delete failed"
                }
        }
    }

    suspend fun resolveFeedPostVideoFile(context: Context, post: FeedPost): Result<File> {
        return socialRepo.resolveVideoToFile(
            context = context,
            cacheKey = "fpost_${post.id}",
            inlineDataUrl = post.mediaDataUrl,
            chunkCount = post.chunkCount,
            chunksCollection = socialRepo.feedPostChunksRef(post.id),
            storagePath = post.mediaStoragePath
        )
    }

    // --- Admin & Account Deletion ---

    fun updateReportStatus(reportId: String, status: String) {
        viewModelScope.launch {
            socialRepo.updateReportStatus(reportId, status)
                .onSuccess { _actionStatusMessage.value = "Report marked $status" }
                .onFailure { _actionStatusMessage.value = it.localizedMessage ?: "Could not update report" }
        }
    }

    fun setUserSuspended(targetUserId: String, suspended: Boolean) {
        viewModelScope.launch {
            socialRepo.setUserSuspendedByAdmin(targetUserId, suspended)
                .onSuccess {
                    _actionStatusMessage.value = if (suspended) "User suspended" else "User reinstated"
                }
                .onFailure { _actionStatusMessage.value = it.localizedMessage ?: "Action failed" }
        }
    }

    // --- Profile Verification & Blue Tick Billing ---

    fun markPhoneVerified(rawPhoneE164: String, onDone: (Boolean, String?) -> Unit = { _, _ -> }) {
        val masked = PhoneVerificationHelper.maskPhoneNumber(rawPhoneE164)
        viewModelScope.launch {
            _isBusy.value = true
            val res = socialRepo.savePhoneVerification(currentUserId, masked)
            _isBusy.value = false
            res.onSuccess {
                _actionStatusMessage.value = "Phone number verified"
                onDone(true, null)
            }.onFailure { err ->
                val msg = err.localizedMessage ?: "Could not save phone verification"
                _actionStatusMessage.value = msg
                onDone(false, msg)
            }
        }
    }

    fun submitVerificationSelfie(selfieDataUrl: String, onDone: (Boolean, String?) -> Unit = { _, _ -> }) {
        activeMediaUploadJob = viewModelScope.launch {
            _isUploadingMedia.value = true
            _uploadProgress.value = 0f
            try {
                val res = socialRepo.uploadAndSaveSelfieVerification(
                    userId = currentUserId,
                    rawSelfieDataUrl = selfieDataUrl,
                    onProgress = { progress -> _uploadProgress.value = progress.coerceIn(0f, 1f) }
                )
                res.onSuccess {
                    _actionStatusMessage.value = "Live selfie saved for verification"
                    onDone(true, null)
                }.onFailure { err ->
                    val msg = err.localizedMessage ?: "Selfie upload failed"
                    _actionStatusMessage.value = msg
                    onDone(false, msg)
                }
            } catch (e: CancellationException) {
                if (e.message == USER_CANCELLED_UPLOAD_REASON) {
                    _actionStatusMessage.value = "Upload cancelled"
                    onDone(false, "Upload cancelled")
                }
                throw e
            } finally {
                if (activeMediaUploadJob === coroutineContext[Job]) {
                    activeMediaUploadJob = null
                }
                _isUploadingMedia.value = false
                _uploadProgress.value = 0f
            }
        }
    }

    fun activateBlueTickSubscription(
        plan: BlueTickPlan,
        priceDisplay: String,
        purchaseToken: String,
        orderId: String,
        onDone: (Boolean, String?) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            _isBusy.value = true
            val res = socialRepo.activateBlueTickSubscription(
                userId = currentUserId,
                plan = plan,
                priceDisplay = priceDisplay,
                purchaseToken = purchaseToken,
                orderId = orderId
            )
            _isBusy.value = false
            res.onSuccess {
                _actionStatusMessage.value = "Blue Tick verification request submitted."
                onDone(true, null)
            }.onFailure { err ->
                val msg = err.localizedMessage ?: "Could not activate Blue Tick verification"
                _actionStatusMessage.value = msg
                onDone(false, msg)
            }
        }
    }

    fun adminSetUserVerification(
        targetUserId: String,
        verified: Boolean,
        tier: String = BlueTickPlan.MONTHLY_BLUE.tier
    ) {
        viewModelScope.launch {
            socialRepo.adminSetUserVerification(targetUserId, verified, tier)
                .onSuccess {
                    _actionStatusMessage.value = if (verified) {
                        "Blue Tick approved for member"
                    } else {
                        "Blue Tick revoked"
                    }
                }
                .onFailure { err ->
                    _actionStatusMessage.value = err.localizedMessage ?: "Verification update failed"
                }
        }
    }

    fun moderatorDeleteFeedPost(
        post: FeedPost,
        reason: String,
        details: String = "",
        relatedReportId: String? = null
    ) {
        val cleanPostId = post.id.ifBlank { post.postId }.trim()
        if (cleanPostId.isBlank()) return
        _pendingDeletedFeedPostIds.update { it + cleanPostId }
        viewModelScope.launch {
            socialRepo.moderatorDeleteFeedPost(post, reason, details, relatedReportId)
                .onSuccess {
                    _actionStatusMessage.value = "Post removed and user notified"
                    autoRefreshFeed()
                }
                .onFailure { err ->
                    _pendingDeletedFeedPostIds.update { it - cleanPostId }
                    _actionStatusMessage.value = err.localizedMessage ?: "Moderation delete failed"
                }
        }
    }

    fun moderatorDeleteVideoPost(
        reel: VideoPost,
        reason: String,
        details: String = "",
        relatedReportId: String? = null
    ) {
        val cleanPostId = reel.id.trim()
        if (cleanPostId.isBlank()) return
        _pendingDeletedVideoPostIds.update { it + cleanPostId }
        viewModelScope.launch {
            socialRepo.moderatorDeleteVideoPost(reel, reason, details, relatedReportId)
                .onSuccess {
                    _actionStatusMessage.value = "Reel removed and user notified"
                    autoRefreshFeed()
                }
                .onFailure { err ->
                    _pendingDeletedVideoPostIds.update { it - cleanPostId }
                    _actionStatusMessage.value = err.localizedMessage ?: "Moderation delete failed"
                }
        }
    }

    fun moderatorDeleteStory(
        story: StoryItem,
        reason: String,
        details: String = ""
    ) {
        val cleanStoryId = story.id.trim()
        if (cleanStoryId.isBlank()) return
        _pendingDeletedStoryIds.update { it + cleanStoryId }
        viewModelScope.launch {
            socialRepo.moderatorDeleteStory(story, reason, details)
                .onSuccess {
                    _actionStatusMessage.value = "Story removed and user notified"
                    autoRefreshFeed()
                }
                .onFailure { err ->
                    _pendingDeletedStoryIds.update { it - cleanStoryId }
                    _actionStatusMessage.value = err.localizedMessage ?: "Moderation delete failed"
                }
        }
    }

    fun markModerationNoticeRead(noticeId: String) {
        val cleanId = noticeId.trim()
        if (cleanId.isBlank()) return
        _seenActivityIds.update { it + "modnotice_$cleanId" }
        viewModelScope.launch {
            withContext(NonCancellable) {
                socialRepo.markModerationNoticeRead(currentUserId, cleanId)
            }
        }
    }

    fun dismissActivity(activityId: String, context: Context? = null) {
        val cleanId = activityId.trim()
        if (cleanId.isBlank()) return
        locallyDismissedActivityIds.update { it + cleanId }
        _seenActivityIds.update { it + cleanId }
        if (context != null) {
            ActivityNotificationPrefs.markDismissed(context, currentUserId, listOf(cleanId))
        }
        viewModelScope.launch {
            withContext(NonCancellable) {
                socialRepo.dismissActivity(currentUserId, cleanId)
            }
        }
    }

    fun clearAllActivityNotifications(context: Context? = null) {
        val currentItems = socialActivityState.value
        val allIds = currentItems.map { it.id.trim() }.filter { it.isNotBlank() }
        val dismissableIds = currentItems
            .filter { it !is SocialActivityItem.ModerationRemoval }
            .map { it.id.trim() }
            .filter { it.isNotBlank() }
        val unreadModIds = moderationNoticesState.value
            .filter { !it.read && it.id.isNotBlank() }
            .map { it.id.trim() }

        val allSeenIds = (allIds + unreadModIds.map { "modnotice_$it" }).distinct()
        if (allSeenIds.isNotEmpty()) {
            _seenActivityIds.update { it + allSeenIds }
            if (context != null) {
                ActivityNotificationPrefs.markSeen(context, currentUserId, allSeenIds)
            }
        }
        if (dismissableIds.isNotEmpty()) {
            locallyDismissedActivityIds.update { it + dismissableIds }
            if (context != null) {
                ActivityNotificationPrefs.markDismissed(context, currentUserId, dismissableIds)
            }
        }
        viewModelScope.launch {
            withContext(NonCancellable) {
                if (dismissableIds.isNotEmpty()) {
                    socialRepo.dismissAllActivities(currentUserId, dismissableIds)
                }
                if (unreadModIds.isNotEmpty()) {
                    socialRepo.markAllModerationNoticesRead(currentUserId, unreadModIds)
                }
            }
        }
    }

    fun markAllModerationNoticesRead() {
        val unreadIds = moderationNoticesState.value.filter { !it.read && it.id.isNotBlank() }.map { it.id }
        if (unreadIds.isEmpty()) return
        _seenActivityIds.update { it + unreadIds.map { id -> "modnotice_$id" } }
        viewModelScope.launch {
            withContext(NonCancellable) {
                socialRepo.markAllModerationNoticesRead(currentUserId, unreadIds)
            }
        }
    }

    fun deleteAccountAndData(
        onDeleted: () -> Unit,
        onRequiresRecentLogin: () -> Unit
    ) {
        viewModelScope.launch {
            _isBusy.value = true
            val res = socialRepo.deleteAccountAndData()
            _isBusy.value = false
            res.onSuccess {
                onDeleted()
            }.onFailure { err ->
                if (err is FirebaseAuthRecentLoginRequiredException) {
                    _actionStatusMessage.value = "For security, please sign out and sign back in right before deleting your account."
                    onRequiresRecentLogin()
                } else {
                    _actionStatusMessage.value = err.localizedMessage ?: "Failed to delete account"
                }
            }
        }
    }

    private companion object {
        const val TAG = "KindredVM"
        const val STOP_TIMEOUT_MILLIS = 5000L
        const val USER_CANCELLED_UPLOAD_REASON = "Media upload cancelled by user."
    }
}
