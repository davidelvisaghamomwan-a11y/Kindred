package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.KindredConstants
import com.example.model.ProfileVideoItem
import com.example.model.PublicProfile
import com.example.ui.components.ProfileAvatarImage
import com.example.util.MediaImageHelper
import com.example.util.PreparedVideoUpload
import com.example.util.UsernameUtils
import com.example.util.UsernameValidationResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val BrandAccentBlue = Color(0xFF0095F6)
private val VerifiedAvailableGreen = Color(0xFF1B873F)

private sealed interface UsernameAvailabilityState {
    data object Idle : UsernameAvailabilityState
    data object Checking : UsernameAvailabilityState
    data object Available : UsernameAvailabilityState
    data class Unavailable(val message: String) : UsernameAvailabilityState
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditProfileScreen(
    myProfile: PublicProfile?,
    defaultDisplayName: String?,
    isBusy: Boolean,
    videos: List<ProfileVideoItem> = emptyList(),
    uploadProgress: Float? = null,
    onUploadVideo: (caption: String, prepared: PreparedVideoUpload) -> Unit = { _, _ -> },
    onUploadVideoWithResult: ((caption: String, prepared: PreparedVideoUpload, onComplete: (Boolean, String?) -> Unit) -> Unit)? = null,
    onDeleteVideo: (videoId: String) -> Unit = {},
    onBack: () -> Unit,
    onSaveChanges: (
        bio: String,
        interests: List<String>,
        profilePhotos: List<String>
    ) -> Unit,
    onSaveDetailedChanges: (
        (
            displayName: String,
            gender: String,
            dateOfBirth: String,
            computedAge: Int?,
            bio: String,
            interests: List<String>,
            profilePhotos: List<String>
        ) -> Unit
    )? = null,
    onSaveDetailedChangesWithResult: (
        (
            displayName: String,
            gender: String,
            dateOfBirth: String,
            computedAge: Int?,
            bio: String,
            interests: List<String>,
            profilePhotos: List<String>,
            onComplete: (Boolean, String?) -> Unit
        ) -> Unit
    )? = null,
    onCheckUsernameAvailable: (suspend (username: String) -> Result<Boolean>)? = null,
    onSaveProfileChanges: (
        (
            displayName: String,
            username: String,
            pronouns: String,
            bio: String,
            profileLink: String,
            gender: String,
            profilePhotos: List<String>,
            clearPhoto: Boolean,
            onComplete: (Boolean, String?) -> Unit
        ) -> Unit
    )? = null,
    onUploadProfilePicture: ((photoDataUrl: String, onComplete: (Boolean, String?) -> Unit) -> Unit)? = null,
    onOpenVerification: () -> Unit = {},
    onTogglePrivateAccount: ((Boolean) -> Unit)? = null,
    onStatusMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val initialName = remember(myProfile, defaultDisplayName) {
        (myProfile?.displayName?.takeIf { it.isNotBlank() } ?: defaultDisplayName).orEmpty()
    }
    val initialUsername = remember(myProfile) {
        myProfile?.username.orEmpty().trim()
    }
    val initialPronouns = remember(myProfile) {
        myProfile?.pronouns.orEmpty()
    }
    val initialBio = remember(myProfile) {
        myProfile?.bio.orEmpty()
    }
    val initialLink = remember(myProfile) {
        myProfile?.profileLink.orEmpty()
    }
    val initialGender = remember(myProfile) {
        val raw = myProfile?.gender.orEmpty()
        if (raw.isBlank()) "Woman" else UsernameUtils.normalizeGender(raw, "Woman")
    }
    val initialPhotos = remember(myProfile) {
        myProfile?.activeProfilePhotos().orEmpty()
    }

    val currentMonthKey = remember { UsernameUtils.currentMonthKey() }
    val usedUsernameChanges = remember(myProfile, currentMonthKey) {
        UsernameUtils.usedChangesInMonth(
            existingMonth = myProfile?.usernameChangeMonth.orEmpty(),
            existingCount = myProfile?.usernameChangesInMonth ?: 0L,
            currentMonth = currentMonthKey
        )
    }
    val remainingUsernameChanges = remember(usedUsernameChanges) {
        (UsernameUtils.MAX_CHANGES_PER_MONTH - usedUsernameChanges).coerceIn(
            0,
            UsernameUtils.MAX_CHANGES_PER_MONTH
        )
    }
    val canEditUsername = remember(initialUsername, remainingUsernameChanges) {
        initialUsername.isBlank() || remainingUsernameChanges > 0
    }

    val profileStateKey = myProfile?.userId
    var editableName by remember(profileStateKey) { mutableStateOf(initialName) }
    var editableUsername by remember(profileStateKey) { mutableStateOf(initialUsername) }
    var editablePronouns by remember(profileStateKey) { mutableStateOf(initialPronouns) }
    var bio by remember(profileStateKey) { mutableStateOf(initialBio) }
    var editableLink by remember(profileStateKey) { mutableStateOf(initialLink) }
    var editableGender by remember(profileStateKey) { mutableStateOf(initialGender) }
    var profilePhotos by remember(profileStateKey) { mutableStateOf(initialPhotos) }
    // Set only by the explicit delete-picture dialog. A save must never clear a saved picture just
    // because the profile was momentarily unresolved or empty.
    var userRemovedPhoto by remember(profileStateKey) { mutableStateOf(false) }
    var isUploadingDirectPhoto by remember { mutableStateOf(false) }
    // True once the picked picture was uploaded and saved by the Cloudflare/Cloudinary pipeline.
    // Until then the local preview stays in profilePhotos so a retry can still use it.
    var directUploadSucceeded by remember(profileStateKey) { mutableStateOf(false) }

    LaunchedEffect(initialPhotos, isUploadingDirectPhoto) {
        if (!isUploadingDirectPhoto && initialPhotos.isNotEmpty()) {
            profilePhotos = initialPhotos
            userRemovedPhoto = false
            directUploadSucceeded = false
        }
    }
    var isSavingProfile by remember { mutableStateOf(false) }
    var directUploadError by remember { mutableStateOf<String?>(null) }
    var profileSaveError by remember { mutableStateOf<String?>(null) }
    var usernameAvailability by remember {
        mutableStateOf<UsernameAvailabilityState>(UsernameAvailabilityState.Idle)
    }

    var showPictureSheet by remember { mutableStateOf(false) }
    var showGenderDialog by remember { mutableStateOf(false) }
    var showLinkDialog by remember { mutableStateOf(false) }
    var showDeleteConfirmDialog by remember { mutableStateOf(false) }
    var videoToDelete by remember { mutableStateOf<ProfileVideoItem?>(null) }

    // Live validation & uniqueness check when username changes
    LaunchedEffect(editableUsername, initialUsername, canEditUsername) {
        val normalizedCurrent = UsernameUtils.normalize(editableUsername)
        val normalizedInitial = UsernameUtils.normalize(initialUsername)

        if (normalizedCurrent.isEmpty()) {
            usernameAvailability = if (normalizedInitial.isNotEmpty()) {
                UsernameAvailabilityState.Unavailable("Username cannot be cleared once set.")
            } else {
                UsernameAvailabilityState.Idle
            }
            return@LaunchedEffect
        }

        if (normalizedCurrent == normalizedInitial) {
            usernameAvailability = UsernameAvailabilityState.Idle
            return@LaunchedEffect
        }

        if (!canEditUsername) {
            usernameAvailability = UsernameAvailabilityState.Unavailable(
                "Monthly limit reached (${UsernameUtils.MAX_CHANGES_PER_MONTH}/${UsernameUtils.MAX_CHANGES_PER_MONTH} used this month)."
            )
            return@LaunchedEffect
        }

        when (val validation = UsernameUtils.validateFormat(normalizedCurrent)) {
            UsernameValidationResult.Empty -> {
                usernameAvailability = UsernameAvailabilityState.Idle
            }
            is UsernameValidationResult.Invalid -> {
                usernameAvailability = UsernameAvailabilityState.Unavailable(validation.message)
            }
            is UsernameValidationResult.Valid -> {
                val checker = onCheckUsernameAvailable
                if (checker != null) {
                    usernameAvailability = UsernameAvailabilityState.Checking
                    delay(350)
                    val checkResult = checker(validation.normalized)
                    usernameAvailability = checkResult.fold(
                        onSuccess = { available ->
                            if (available) {
                                UsernameAvailabilityState.Available
                            } else {
                                UsernameAvailabilityState.Unavailable(
                                    "That username is already taken."
                                )
                            }
                        },
                        onFailure = { err ->
                            UsernameAvailabilityState.Unavailable(
                                err.localizedMessage ?: "Unable to verify username availability."
                            )
                        }
                    )
                } else {
                    usernameAvailability = UsernameAvailabilityState.Idle
                }
            }
        }
    }

    // Zero-permission Android Photo Picker (Google Play compliant)
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                isUploadingDirectPhoto = true
                directUploadError = null
                val compressed = MediaImageHelper.compressUriToDataUrl(context, uri)
                if (compressed != null) {
                    val updatedPhotosList = listOf(compressed)
                    profilePhotos = updatedPhotosList
                    userRemovedPhoto = false
                    directUploadSucceeded = false

                    val uploadFn = onUploadProfilePicture
                    if (uploadFn != null) {
                        uploadFn(compressed) { success, err ->
                            isUploadingDirectPhoto = false
                            if (success) {
                                // The permanent Cloudinary URL is already saved on Firestore; a
                                // later profile save must not re-upload or persist the local copy.
                                directUploadSucceeded = true
                                onStatusMessage("Profile picture updated")
                            } else {
                                // Keep the local preview so 'Save' can retry instead of losing it.
                                directUploadError = err ?: "Failed to upload photo"
                                onStatusMessage(err ?: "Failed to upload photo")
                            }
                        }
                    } else {
                        isUploadingDirectPhoto = false
                        onStatusMessage("Photo selected. Tap checkmark to save changes.")
                    }
                } else {
                    isUploadingDirectPhoto = false
                    directUploadError = "Unable to process selected image."
                    onStatusMessage("Unable to process selected image.")
                }
            }
        }
    }

    fun openPhotoPicker() {
        photoPickerLauncher.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        )
    }

    fun saveAllProfileChanges() {
        profileSaveError = null
        // Saving while the profile is still unresolved would write empty defaults over real data.
        if (myProfile == null) {
            profileSaveError = "Your profile is still loading. Please try again in a moment."
            return
        }
        val cleanName = editableName.trim().ifBlank {
            initialName.ifBlank { "Kindred Member" }
        }
        val cleanPron = editablePronouns.trim()
        val cleanBio = bio.trim()
        val cleanLink = editableLink.trim()
        val cleanGen = UsernameUtils.normalizeGender(editableGender, "Woman")

        val usernameEval = UsernameUtils.evaluateChange(
            rawUsername = editableUsername,
            existingUsername = initialUsername,
            existingMonth = myProfile?.usernameChangeMonth.orEmpty(),
            existingCount = myProfile?.usernameChangesInMonth ?: 0L,
            currentMonth = currentMonthKey
        ).getOrElse { err ->
            val msg = err.localizedMessage ?: "Invalid username"
            profileSaveError = msg
            usernameAvailability = UsernameAvailabilityState.Unavailable(msg)
            return
        }

        val cleanUser = usernameEval.normalizedUsername
        val normalizedInitial = UsernameUtils.normalize(initialUsername)
        val usernameChangedOrNew = cleanUser.isNotBlank() && cleanUser != normalizedInitial

        scope.launch {
            if (usernameChangedOrNew && onCheckUsernameAvailable != null) {
                isSavingProfile = true
                usernameAvailability = UsernameAvailabilityState.Checking
                val availableResult = onCheckUsernameAvailable(cleanUser)
                val isAvailable = availableResult.getOrElse { err ->
                    isSavingProfile = false
                    val msg = err.localizedMessage ?: "Unable to verify username availability."
                    profileSaveError = msg
                    usernameAvailability = UsernameAvailabilityState.Unavailable(msg)
                    return@launch
                }
                if (!isAvailable) {
                    isSavingProfile = false
                    val msg = "That username is already taken. Please choose another."
                    profileSaveError = msg
                    usernameAvailability = UsernameAvailabilityState.Unavailable(msg)
                    return@launch
                }
                usernameAvailability = UsernameAvailabilityState.Available
            }

            val saveProfile = onSaveProfileChanges
            val saveDetailedResult = onSaveDetailedChangesWithResult
            val saveDetailed = onSaveDetailedChanges
            // After a successful direct upload the permanent URL already lives on Firestore; an
            // empty list means "keep the saved picture", never "erase it".
            val photosToSave = if (directUploadSucceeded) emptyList() else profilePhotos

            when {
                saveProfile != null -> {
                    isSavingProfile = true
                    saveProfile(
                        cleanName,
                        cleanUser,
                        cleanPron,
                        cleanBio,
                        cleanLink,
                        cleanGen,
                        photosToSave,
                        userRemovedPhoto && photosToSave.isEmpty()
                    ) { success, errMsg ->
                        isSavingProfile = false
                        if (!success) {
                            profileSaveError = errMsg ?: "Failed to save profile changes"
                        }
                    }
                }
                saveDetailedResult != null -> {
                    isSavingProfile = true
                    saveDetailedResult(
                        cleanName,
                        cleanGen,
                        myProfile?.dateOfBirth.orEmpty(),
                        myProfile?.age?.toInt(),
                        cleanBio,
                        myProfile?.interests ?: emptyList(),
                        photosToSave
                    ) { success, errMsg ->
                        isSavingProfile = false
                        if (!success) {
                            profileSaveError = errMsg ?: "Failed to save profile changes"
                        }
                    }
                }
                saveDetailed != null -> {
                    saveDetailed(
                        cleanName,
                        cleanGen,
                        myProfile?.dateOfBirth.orEmpty(),
                        myProfile?.age?.toInt(),
                        cleanBio,
                        myProfile?.interests ?: emptyList(),
                        photosToSave
                    )
                }
                else -> {
                    onSaveChanges(
                        cleanBio,
                        myProfile?.interests ?: emptyList(),
                        photosToSave
                    )
                }
            }
        }
    }

    val avatarSeed = myProfile?.avatarSeed ?: myProfile?.userId ?: "kindred"
    val primaryPhotoUrl = profilePhotos.firstOrNull() ?: myProfile?.activeProfilePhotoUrl()
    val isWorking = isBusy || isUploadingDirectPhoto || isSavingProfile

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Edit profile",
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = MaterialTheme.colorScheme.onBackground
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("edit_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = MaterialTheme.colorScheme.onBackground
                        )
                    }
                },
                actions = {
                    if (isWorking) {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .padding(end = 16.dp)
                                .size(22.dp),
                            color = BrandAccentBlue,
                            strokeWidth = 2.dp
                        )
                    } else {
                        IconButton(
                            onClick = { saveAllProfileChanges() },
                            modifier = Modifier.testTag("edit_save_profile_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = "Save Changes",
                                tint = BrandAccentBlue,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding(),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                val activeError = directUploadError ?: profileSaveError
                if (!activeError.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp)
                            .testTag("edit_profile_error_banner")
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = activeError,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = {
                                    directUploadError = null
                                    profileSaveError = null
                                },
                                modifier = Modifier.size(24.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Dismiss error",
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }

                // Clean Profile Picture Header
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier.size(104.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(96.dp)
                                .clip(CircleShape)
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                                .clickable { showPictureSheet = true },
                            contentAlignment = Alignment.Center
                        ) {
                            ProfileAvatarImage(
                                photoDataUrl = primaryPhotoUrl,
                                displayName = editableName.ifBlank { "K" },
                                seed = avatarSeed,
                                modifier = Modifier.fillMaxSize(),
                                shape = CircleShape,
                                initialsFontSizeSp = 32
                            )

                            if (isUploadingDirectPhoto) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(Color.Black.copy(alpha = 0.45f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(30.dp),
                                        color = Color.White,
                                        strokeWidth = 3.dp
                                    )
                                }
                            }
                        }

                        if (profilePhotos.isNotEmpty()) {
                            IconButton(
                                onClick = { showDeleteConfirmDialog = true },
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .size(32.dp)
                                    .testTag("edit_remove_photo_0")
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.surface,
                                    tonalElevation = 2.dp,
                                    shadowElevation = 2.dp,
                                    modifier = Modifier.size(24.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Filled.Close,
                                            contentDescription = "Remove profile picture",
                                            tint = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    TextButton(
                        onClick = { showPictureSheet = true },
                        modifier = Modifier.testTag("edit_picture_or_avatar_button")
                    ) {
                        Text(
                            text = "Edit picture",
                            color = BrandAccentBlue,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp
                            )
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Name
                CleanProfileFormField(
                    label = "Name",
                    value = editableName,
                    onValueChange = { editableName = it.take(40) },
                    testTag = "edit_name_input"
                )

                // Username (no default text; max 3 changes/month; unique)
                CleanProfileFormField(
                    label = "Username",
                    value = editableUsername,
                    onValueChange = { raw ->
                        if (canEditUsername) {
                            editableUsername = raw
                                .replace(Regex("\\s+"), "")
                                .lowercase()
                                .take(UsernameUtils.MAX_LENGTH)
                        }
                    },
                    readOnly = !canEditUsername,
                    supportingText = {
                        when (val status = usernameAvailability) {
                            is UsernameAvailabilityState.Checking -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(12.dp),
                                        strokeWidth = 1.5.dp,
                                        color = BrandAccentBlue
                                    )
                                    Text(
                                        text = "Checking availability...",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            is UsernameAvailabilityState.Available -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.CheckCircle,
                                        contentDescription = null,
                                        tint = VerifiedAvailableGreen,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = "Username is available",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = VerifiedAvailableGreen
                                    )
                                }
                            }
                            is UsernameAvailabilityState.Unavailable -> {
                                Text(
                                    text = status.message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.testTag("edit_username_error")
                                )
                            }
                            UsernameAvailabilityState.Idle -> {}
                        }

                        val limitText = when {
                            initialUsername.isNotBlank() && remainingUsernameChanges == 0 ->
                                "Monthly username limit reached (3/3 used this month)."
                            initialUsername.isNotBlank() ->
                                "$remainingUsernameChanges of ${UsernameUtils.MAX_CHANGES_PER_MONTH} username changes left this month"
                            else ->
                                "Unique handle (up to ${UsernameUtils.MAX_CHANGES_PER_MONTH} changes per month)"
                        }
                        Text(
                            text = limitText,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (initialUsername.isNotBlank() && remainingUsernameChanges == 0) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.testTag("edit_username_limit_hint")
                        )
                    },
                    testTag = "edit_username_input"
                )

                // Pronouns
                CleanProfileFormField(
                    label = "Pronouns",
                    value = editablePronouns,
                    onValueChange = { editablePronouns = it.take(30) },
                    testTag = "edit_pronouns_input"
                )

                // Bio (completely empty by default, no placeholder write-up)
                CleanProfileFormField(
                    label = "Bio",
                    value = bio,
                    onValueChange = { bio = it.take(400) },
                    singleLine = false,
                    trailingLabelText = "${bio.length}/400",
                    testTag = "edit_bio_input"
                )

                // Add link
                CleanProfileClickableRow(
                    label = "Add link",
                    value = editableLink,
                    onClick = { showLinkDialog = true },
                    testTag = "edit_link_row"
                )

                // Gender
                CleanProfileClickableRow(
                    label = "Gender",
                    value = editableGender,
                    onClick = { showGenderDialog = true },
                    showChevron = true,
                    testTag = "edit_gender_row"
                )

                // Verified Blue Tick
                CleanProfileClickableRow(
                    label = "Blue Tick verification",
                    value = if (myProfile?.isVerified == true) "Verified" else "Get verified",
                    onClick = onOpenVerification,
                    showChevron = true,
                    testTag = "edit_verification_row"
                )

                // Account Privacy quick toggle
                if (onTogglePrivateAccount != null) {
                    var isPrivateDraft by remember(myProfile) {
                        mutableStateOf(myProfile?.isPrivateAccount() == true)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !isWorking) {
                                val next = !isPrivateDraft
                                isPrivateDraft = next
                                onTogglePrivateAccount(next)
                            }
                            .padding(vertical = 12.dp)
                            .testTag("edit_account_privacy_row"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Private profile",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            Text(
                                text = if (isPrivateDraft) "Only followers can see your posts & bio" else "Public — anyone can view your posts",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        androidx.compose.material3.Switch(
                            checked = isPrivateDraft,
                            enabled = !isWorking,
                            onCheckedChange = { makePrivate ->
                                isPrivateDraft = makePrivate
                                onTogglePrivateAccount(makePrivate)
                            },
                            modifier = Modifier.testTag("edit_private_profile_switch")
                        )
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                }

                // Showcase Videos (if any)
                if (videos.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(20.dp))
                    Text(
                        text = "Showcase Videos (${videos.size})",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )

                    LazyRow(
                        contentPadding = PaddingValues(vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        itemsIndexed(videos, key = { _, v -> v.id }) { idx, video ->
                            val thumb = remember(video.thumbnailDataUrl) {
                                video.thumbnailDataUrl?.let { MediaImageHelper.decodeBase64DataUrl(it) }
                            }
                            Box(
                                modifier = Modifier
                                    .size(width = 110.dp, height = 150.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                    .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                                    .testTag("edit_video_item_$idx")
                            ) {
                                if (thumb != null) {
                                    Image(
                                        bitmap = thumb,
                                        contentDescription = video.caption.ifBlank { "Profile video" },
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Filled.PlayArrow,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier
                                        .size(30.dp)
                                        .align(Alignment.Center)
                                )
                                IconButton(
                                    onClick = { videoToDelete = video },
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .minimumInteractiveComponentSize()
                                ) {
                                    Surface(
                                        shape = CircleShape,
                                        color = Color.Black.copy(alpha = 0.65f),
                                        modifier = Modifier.size(26.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = Icons.Filled.DeleteOutline,
                                                contentDescription = "Delete video",
                                                tint = Color.White,
                                                modifier = Modifier.size(15.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(40.dp))
            }
        }
    }

    // Modal Bottom Sheet: "Edit picture"
    if (showPictureSheet) {
        ModalBottomSheet(
            onDismissRequest = { showPictureSheet = false },
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Profile picture",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(bottom = 8.dp)
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            showPictureSheet = false
                            openPhotoPicker()
                        }
                        .padding(vertical = 12.dp, horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Image,
                        contentDescription = null,
                        tint = BrandAccentBlue,
                        modifier = Modifier.size(24.dp)
                    )
                    Text(
                        text = "New profile picture",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                if (profilePhotos.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                showPictureSheet = false
                                showDeleteConfirmDialog = true
                            }
                            .padding(vertical = 12.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Delete,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(24.dp)
                        )
                        Text(
                            text = "Remove current picture",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    // Gender Selection Dialog
    if (showGenderDialog) {
        AlertDialog(
            onDismissRequest = { showGenderDialog = false },
            title = { Text("Select Gender") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    KindredConstants.GENDER_OPTIONS.forEach { choice ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    editableGender = choice
                                    showGenderDialog = false
                                }
                                .padding(vertical = 12.dp, horizontal = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = choice,
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    fontWeight = if (editableGender == choice) FontWeight.Bold else FontWeight.Normal,
                                    color = if (editableGender == choice) BrandAccentBlue else MaterialTheme.colorScheme.onSurface
                                )
                            )
                            if (editableGender == choice) {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = null,
                                    tint = BrandAccentBlue,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showGenderDialog = false }) { Text("Done") }
            }
        )
    }

    // Add Link Dialog
    if (showLinkDialog) {
        var tempLink by remember(editableLink) { mutableStateOf(editableLink) }
        AlertDialog(
            onDismissRequest = { showLinkDialog = false },
            title = { Text("Add Link") },
            text = {
                OutlinedTextField(
                    value = tempLink,
                    onValueChange = { tempLink = it },
                    label = { Text("URL") },
                    placeholder = { Text("https://example.com") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("edit_link_dialog_input")
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        editableLink = tempLink.trim()
                        showLinkDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = BrandAccentBlue)
                ) {
                    Text("Save", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { showLinkDialog = false }) { Text("Cancel") }
            }
        )
    }

    // Delete Picture Confirmation Dialog
    if (showDeleteConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirmDialog = false },
            title = { Text("Delete Picture?") },
            text = { Text("Remove this picture from your profile?") },
            confirmButton = {
                Button(
                    onClick = {
                        profilePhotos = emptyList()
                        userRemovedPhoto = true
                        directUploadSucceeded = false
                        showDeleteConfirmDialog = false
                        onStatusMessage("Picture removed")
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("confirm_delete_profile_photo_0")
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDeleteConfirmDialog = false },
                    modifier = Modifier.testTag("cancel_delete_profile_photo_0")
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    // Delete Showcase Video Confirmation Dialog
    videoToDelete?.let { targetVideo ->
        AlertDialog(
            onDismissRequest = { videoToDelete = null },
            title = { Text("Delete Video?") },
            text = { Text("Remove this showcase video from your Kindred profile? This action cannot be undone.") },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteVideo(targetVideo.id)
                        videoToDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("confirm_delete_showcase_video_${targetVideo.id}")
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { videoToDelete = null },
                    modifier = Modifier.testTag("cancel_delete_showcase_video_${targetVideo.id}")
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun CleanProfileFormField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    singleLine: Boolean = true,
    readOnly: Boolean = false,
    trailingLabelText: String? = null,
    supportingText: (@Composable () -> Unit)? = null,
    testTag: String
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (!trailingLabelText.isNullOrBlank()) {
                Text(
                    text = trailingLabelText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = singleLine,
            readOnly = readOnly,
            textStyle = MaterialTheme.typography.bodyLarge.copy(
                fontSize = 15.5.sp,
                color = if (readOnly) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onBackground
                }
            ),
            cursorBrush = SolidColor(BrandAccentBlue),
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
                .testTag(testTag)
        )
        Spacer(modifier = Modifier.height(6.dp))
        HorizontalDivider(thickness = 0.75.dp, color = MaterialTheme.colorScheme.outlineVariant)
        if (supportingText != null) {
            Spacer(modifier = Modifier.height(6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                supportingText()
            }
        }
    }
}

@Composable
private fun CleanProfileClickableRow(
    label: String,
    value: String,
    onClick: () -> Unit,
    showChevron: Boolean = false,
    testTag: String
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp)
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = value.ifBlank { label },
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.5.sp),
                    color = if (value.isNotBlank()) {
                        MaterialTheme.colorScheme.onBackground
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
            if (showChevron) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        HorizontalDivider(thickness = 0.75.dp, color = MaterialTheme.colorScheme.outlineVariant)
    }
}
