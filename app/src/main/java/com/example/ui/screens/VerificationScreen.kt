package com.example.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.net.Uri
import android.view.ViewGroup
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.model.BlueTickPlan
import com.example.model.ProfileVerificationRecord
import com.example.model.PublicProfile
import com.example.ui.components.KindredMediaImage
import com.example.ui.components.KindredVerifiedBlue
import com.example.ui.components.ProfileAvatarImage
import com.example.ui.components.VerifiedBadgeIcon
import com.example.ui.theme.EmeraldMint
import com.example.util.MediaImageHelper
import com.example.verification.CountryDialCode
import com.example.verification.KindredBillingManager
import com.example.verification.KindredBillingUiState
import com.example.verification.PhoneOtpSendResult
import com.example.verification.PhoneVerificationHelper
import com.google.firebase.Firebase
import com.google.firebase.auth.PhoneAuthProvider
import com.google.firebase.auth.auth
import kotlinx.coroutines.launch
import java.io.File

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VerificationScreen(
    myProfile: PublicProfile?,
    verification: ProfileVerificationRecord?,
    isBusy: Boolean,
    isUploadingMedia: Boolean,
    onBack: () -> Unit,
    onPhoneVerified: (rawPhoneE164: String, onDone: (Boolean, String?) -> Unit) -> Unit,
    onSubmitSelfie: (selfieDataUrl: String, onDone: (Boolean, String?) -> Unit) -> Unit,
    onActivateSubscription: (
        plan: BlueTickPlan,
        priceDisplay: String,
        purchaseToken: String,
        orderId: String,
        onDone: (Boolean, String?) -> Unit
    ) -> Unit,
    onStatusMessage: (String) -> Unit = {},
    enableBillingClient: Boolean = true,
    initialLinkedAccountPhone: String? = null,
    isModerator: Boolean = false
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val scope = rememberCoroutineScope()

    val billingManager = remember(enableBillingClient) {
        if (!enableBillingClient) {
            null
        } else {
            runCatching {
                KindredBillingManager(context) { payload ->
                    onActivateSubscription(
                        payload.plan,
                        payload.formattedPrice,
                        payload.purchaseToken,
                        payload.orderId
                    ) { success, err ->
                        if (!success && !err.isNullOrBlank()) {
                            onStatusMessage(err)
                        }
                    }
                }
            }.getOrNull()
        }
    }

    LaunchedEffect(billingManager) {
        billingManager?.startConnectionAndLoadPlans()
    }
    DisposableEffect(billingManager) {
        onDispose {
            billingManager?.release()
        }
    }

    val billingState by (billingManager?.uiState?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(KindredBillingUiState()) })

    val firebasePhoneNumber = remember(initialLinkedAccountPhone) {
        initialLinkedAccountPhone ?: runCatching { Firebase.auth.currentUser?.phoneNumber }.getOrNull()
    }

    val isPhoneVerified = verification?.phoneVerified == true
    val isSelfieCaptured = verification?.selfieCaptured == true
    val isFullyVerified = myProfile?.isVerified == true || verification?.isFullyVerified == true
    val isPendingReview = !isFullyVerified &&
        verification?.verificationStatus == "IN_PROGRESS" &&
        verification?.paymentStatus == "ACTIVE"

    // Auto-sync linked Firebase phone number if the user already verified via Firebase Auth
    LaunchedEffect(firebasePhoneNumber, isPhoneVerified) {
        val cleanLinked = firebasePhoneNumber?.trim().orEmpty()
        if (cleanLinked.isNotBlank() && !isPhoneVerified) {
            onPhoneVerified(cleanLinked) { _, _ -> }
        }
    }

    // Step 1 state (Phone OTP)
    var selectedCountry by remember { mutableStateOf(PhoneVerificationHelper.COMMON_COUNTRY_CODES.first()) }
    var showCountryMenu by remember { mutableStateOf(false) }
    var phoneInput by remember { mutableStateOf("") }
    var otpCodeInput by remember { mutableStateOf("") }
    var sentVerificationId by remember { mutableStateOf<String?>(null) }
    var resendToken by remember { mutableStateOf<PhoneAuthProvider.ForceResendingToken?>(null) }
    var isSendingOtp by remember { mutableStateOf(false) }
    var isVerifyingOtp by remember { mutableStateOf(false) }
    var phoneError by remember { mutableStateOf<String?>(null) }

    // Step 2 state (Selfie capture)
    var showCameraXSelfieDialog by remember { mutableStateOf(false) }
    var pendingCameraAction by remember { mutableStateOf(false) }
    var systemCameraOutputUri by remember { mutableStateOf<Uri?>(null) }
    var pendingPreviewDataUrl by remember { mutableStateOf<String?>(null) }
    var selfieError by remember { mutableStateOf<String?>(null) }

    // Step 3 state (Blue Tick plans)
    var selectedPlan by remember(verification?.planId) {
        mutableStateOf(
            if (!verification?.planId.isNullOrBlank()) {
                BlueTickPlan.fromPlanId(verification?.planId)
            } else {
                BlueTickPlan.QUARTERLY_BLUE
            }
        )
    }

    fun processCapturedUri(uri: Uri) {
        scope.launch {
            selfieError = null
            val bitmap = MediaImageHelper.decodeUriToBitmap(context, uri, maxDim = 960)
            if (bitmap == null) {
                selfieError = "Could not read captured selfie image. Please try again."
            } else {
                pendingPreviewDataUrl = MediaImageHelper.compressBitmapToDataUrl(
                    bitmap = bitmap,
                    maxDim = 768,
                    maxRawBytes = 240_000
                )
            }
        }
    }

    val systemCameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { saved ->
        val uri = systemCameraOutputUri
        if (saved && uri != null) {
            processCapturedUri(uri)
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            if (pendingCameraAction) {
                showCameraXSelfieDialog = true
            }
        } else {
            selfieError = "Camera permission is required to capture a live verification selfie."
        }
        pendingCameraAction = false
    }

    fun requestFrontSelfieCapture() {
        selfieError = null
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            showCameraXSelfieDialog = true
        } else {
            pendingCameraAction = true
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    fun launchSystemCameraFallback() {
        selfieError = null
        val dir = File(context.cacheDir, "verification_selfies").apply { if (!exists()) mkdirs() }
        val file = File(dir, "selfie_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        systemCameraOutputUri = uri
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            systemCameraLauncher.launch(uri)
        } else {
            pendingCameraAction = false
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.verification_title),
                            fontWeight = FontWeight.Bold
                        )
                        VerifiedBadgeIcon(size = 18.dp)
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("verification_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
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
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .testTag("verification_screen"),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Hero preview card showing how the Blue Tick appears on user's profile
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isFullyVerified) {
                            KindredVerifiedBlue.copy(alpha = 0.10f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainer
                        }
                    ),
                    border = BorderStroke(
                        1.dp,
                        if (isFullyVerified) KindredVerifiedBlue.copy(alpha = 0.45f)
                        else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            ProfileAvatarImage(
                                photoDataUrl = myProfile?.activeProfilePhotoUrl(),
                                displayName = myProfile?.displayName?.ifBlank { "Kindred Member" } ?: "Kindred Member",
                                seed = myProfile?.avatarSeed ?: myProfile?.userId ?: "kindred",
                                modifier = Modifier.size(56.dp),
                                shape = CircleShape,
                                initialsFontSizeSp = 22
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = myProfile?.displayName?.ifBlank { "Your Profile" } ?: "Your Profile",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    VerifiedBadgeIcon(size = 18.dp)
                                }
                                val handle = myProfile?.username?.trim()?.takeIf { it.isNotBlank() }?.let { "@$it" }
                                if (!handle.isNullOrBlank()) {
                                    Text(
                                        text = handle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    text = if (isFullyVerified) {
                                        val activeTier = verification?.planTitle?.takeIf { it.isNotBlank() }
                                            ?: BlueTickPlan.fromTier(myProfile?.verifiedTier).title
                                        "Verified Blue Tick Active • $activeTier"
                                    } else if (isPendingReview) {
                                        "Blue Tick payment received • Awaiting admin review"
                                    } else {
                                        stringResource(R.string.verification_subtitle)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (isFullyVerified) KindredVerifiedBlue else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        // 3-step progress bar
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            VerificationStepPill(
                                label = "1. Phone",
                                completed = isPhoneVerified,
                                modifier = Modifier.weight(1f)
                            )
                            VerificationStepPill(
                                label = "2. Selfie",
                                completed = isSelfieCaptured,
                                modifier = Modifier.weight(1f)
                            )
                            VerificationStepPill(
                                label = "3. Blue Tick",
                                completed = isFullyVerified,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                // STEP 1: PHONE VERIFICATION
                Card(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = if (isPhoneVerified) Icons.Filled.CheckCircle else Icons.Filled.PhoneAndroid,
                                contentDescription = null,
                                tint = if (isPhoneVerified) EmeraldMint else KindredVerifiedBlue
                            )
                            Text(
                                text = stringResource(R.string.verification_step_phone),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f)
                            )
                            if (isPhoneVerified) {
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = EmeraldMint.copy(alpha = 0.16f)
                                ) {
                                    Text(
                                        text = "Verified",
                                        color = EmeraldMint,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }

                        if (isPhoneVerified) {
                            val masked = verification?.phoneNumberMasked?.takeIf { it.isNotBlank() }
                                ?: firebasePhoneNumber?.let { PhoneVerificationHelper.maskPhoneNumber(it) }
                                ?: "Verified"
                            Text(
                                text = "Linked mobile number: $masked",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("verification_phone_verified_label")
                            )
                        } else {
                            Text(
                                text = "Verify your mobile number via SMS one-time passcode.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box {
                                    OutlinedButton(
                                        onClick = { showCountryMenu = true },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp),
                                        modifier = Modifier
                                            .height(56.dp)
                                            .testTag("verification_country_code_button")
                                    ) {
                                        Text("${selectedCountry.flagEmoji} ${selectedCountry.dialCode}")
                                        Icon(
                                            imageVector = Icons.Filled.KeyboardArrowDown,
                                            contentDescription = "Select country code",
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    DropdownMenu(
                                        expanded = showCountryMenu,
                                        onDismissRequest = { showCountryMenu = false }
                                    ) {
                                        PhoneVerificationHelper.COMMON_COUNTRY_CODES.forEach { entry: CountryDialCode ->
                                            DropdownMenuItem(
                                                text = { Text("${entry.flagEmoji} ${entry.countryName} (${entry.dialCode})") },
                                                onClick = {
                                                    selectedCountry = entry
                                                    showCountryMenu = false
                                                }
                                            )
                                        }
                                    }
                                }

                                OutlinedTextField(
                                    value = phoneInput,
                                    onValueChange = {
                                        phoneInput = it.filter { ch -> ch.isDigit() || ch == '+' || ch == ' ' || ch == '-' }
                                        phoneError = null
                                    },
                                    label = { Text("Mobile number") },
                                    placeholder = { Text("555 010 9988") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("verification_phone_input")
                                )
                            }

                            if (!phoneError.isNullOrBlank()) {
                                Text(
                                    text = phoneError!!,
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }

                            if (sentVerificationId == null) {
                                Button(
                                    onClick = {
                                        val formatted = PhoneVerificationHelper.formatAndValidateE164(
                                            selectedCountry.dialCode,
                                            phoneInput
                                        )
                                        formatted.onFailure { err ->
                                            phoneError = err.message
                                        }.onSuccess { e164 ->
                                            val hostActivity = activity
                                            if (hostActivity == null) {
                                                phoneError = "Activity context unavailable for SMS verification."
                                            } else {
                                                isSendingOtp = true
                                                phoneError = null
                                                PhoneVerificationHelper.sendOtpCode(
                                                    activity = hostActivity,
                                                    e164Phone = e164,
                                                    resendToken = resendToken
                                                ) { result ->
                                                    isSendingOtp = false
                                                    when (result) {
                                                        is PhoneOtpSendResult.CodeSent -> {
                                                            sentVerificationId = result.verificationId
                                                            resendToken = result.resendToken
                                                            onStatusMessage("SMS verification code sent to ${PhoneVerificationHelper.maskPhoneNumber(e164)}")
                                                        }
                                                        is PhoneOtpSendResult.AutoVerified -> {
                                                            onPhoneVerified(result.e164Phone) { _, err ->
                                                                if (!err.isNullOrBlank()) phoneError = err
                                                            }
                                                        }
                                                        is PhoneOtpSendResult.Error -> {
                                                            phoneError = result.message
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    },
                                    enabled = !isSendingOtp && phoneInput.isNotBlank(),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .minimumInteractiveComponentSize()
                                        .testTag("verification_send_code_button")
                                ) {
                                    if (isSendingOtp) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            color = Color.White,
                                            strokeWidth = 2.dp
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                    }
                                    Text(stringResource(R.string.verification_send_code))
                                }
                            } else {
                                OutlinedTextField(
                                    value = otpCodeInput,
                                    onValueChange = {
                                        otpCodeInput = it.filter { ch -> ch.isDigit() }.take(6)
                                        phoneError = null
                                    },
                                    label = { Text("6-digit SMS code") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("verification_otp_input")
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            sentVerificationId = null
                                            otpCodeInput = ""
                                            phoneError = null
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Change number")
                                    }
                                    Button(
                                        onClick = {
                                            val verifId = sentVerificationId.orEmpty()
                                            scope.launch {
                                                isVerifyingOtp = true
                                                phoneError = null
                                                val linkRes = PhoneVerificationHelper.verifyAndLinkOtpCode(verifId, otpCodeInput)
                                                linkRes.onSuccess { verifiedE164 ->
                                                    val fallbackE164 = verifiedE164.ifBlank {
                                                        PhoneVerificationHelper.formatAndValidateE164(
                                                            selectedCountry.dialCode,
                                                            phoneInput
                                                        ).getOrNull().orEmpty()
                                                    }
                                                    onPhoneVerified(fallbackE164) { ok, err ->
                                                        isVerifyingOtp = false
                                                        if (!ok) phoneError = err
                                                    }
                                                }.onFailure { err ->
                                                    isVerifyingOtp = false
                                                    phoneError = err.message
                                                }
                                            }
                                        },
                                        enabled = !isVerifyingOtp && otpCodeInput.length == 6,
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("verification_verify_otp_button")
                                    ) {
                                        if (isVerifyingOtp) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(16.dp),
                                                color = Color.White,
                                                strokeWidth = 2.dp
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                        }
                                        Text(stringResource(R.string.verification_verify_code))
                                    }
                                }
                            }
                        }
                    }
                }

                // STEP 2: LIVE SELFIE VERIFICATION
                Card(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = if (isSelfieCaptured) Icons.Filled.CheckCircle else Icons.Filled.CameraAlt,
                                contentDescription = null,
                                tint = if (isSelfieCaptured) EmeraldMint else KindredVerifiedBlue
                            )
                            Text(
                                text = stringResource(R.string.verification_step_selfie),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f)
                            )
                            if (isSelfieCaptured) {
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = EmeraldMint.copy(alpha = 0.16f)
                                ) {
                                    Text(
                                        text = "Captured",
                                        color = EmeraldMint,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }

                        Text(
                            text = "Take a clear front-facing selfie inside the oval guide to confirm you match your profile.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        val savedSelfieUrl = verification?.selfieDataUrl
                        if (!savedSelfieUrl.isNullOrBlank()) {
                            val inlineBmp = remember(savedSelfieUrl) {
                                if (savedSelfieUrl.startsWith("data:image")) {
                                    MediaImageHelper.decodeBase64DataUrl(savedSelfieUrl)
                                } else null
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(64.dp)
                                        .clip(CircleShape)
                                        .border(2.dp, EmeraldMint, CircleShape)
                                ) {
                                    if (inlineBmp != null) {
                                        Image(
                                            bitmap = inlineBmp,
                                            contentDescription = "Submitted verification selfie",
                                            contentScale = ContentScale.Crop,
                                            filterQuality = FilterQuality.High,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    } else {
                                        KindredMediaImage(
                                            url = savedSelfieUrl,
                                            contentDescription = "Submitted verification selfie",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                }
                                Text(
                                    text = "Live selfie stored privately for identity confirmation.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }

                        if (!selfieError.isNullOrBlank()) {
                            Text(
                                text = selfieError!!,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { requestFrontSelfieCapture() },
                                enabled = !isUploadingMedia,
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("verification_capture_selfie_button")
                            ) {
                                if (isUploadingMedia) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        color = Color.White,
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                } else {
                                    Icon(
                                        imageVector = Icons.Filled.CameraAlt,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                }
                                Text(
                                    if (isSelfieCaptured) stringResource(R.string.verification_retake_selfie)
                                    else stringResource(R.string.verification_take_selfie)
                                )
                            }
                            OutlinedButton(
                                onClick = { launchSystemCameraFallback() },
                                enabled = !isUploadingMedia,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("verification_system_camera_button")
                            ) {
                                Text("Camera App")
                            }
                        }
                    }
                }

                // STEP 3: BLUE TICK PAYMENT PLAN (GOOGLE PLAY BILLING)
                Card(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Verified,
                                contentDescription = null,
                                tint = if (isFullyVerified) EmeraldMint else KindredVerifiedBlue
                            )
                            Text(
                                text = stringResource(R.string.verification_step_plan),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f)
                            )
                            if (isFullyVerified) {
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = KindredVerifiedBlue.copy(alpha = 0.16f)
                                ) {
                                    Text(
                                        text = "Active",
                                        color = KindredVerifiedBlue,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }

                        if (isModerator) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = KindredVerifiedBlue.copy(alpha = 0.12f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Verified,
                                        contentDescription = null,
                                        tint = KindredVerifiedBlue
                                    )
                                    Text(
                                        text = "Moderator Account: Blue Tick verification is granted automatically and free of charge.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = KindredVerifiedBlue,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        } else {
                            Text(
                                text = "Choose a subscription plan processed through Google Play Billing (€1.99) to activate your Blue Tick badge.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            BlueTickPlan.entries.forEach { plan ->
                                val offer = billingState.offers[plan]
                                val priceDisplay = offer?.formattedPrice ?: plan.defaultPriceDisplay
                                val isSelected = selectedPlan == plan
                                BlueTickPlanCard(
                                    plan = plan,
                                    priceDisplay = priceDisplay,
                                    selected = isSelected,
                                    onSelect = { selectedPlan = plan }
                                )
                            }
                        }

                        val billingInfoMessage = billingState.lastError ?: billingState.storeAvailabilityMessage
                        if (!isModerator && !billingInfoMessage.isNullOrBlank()) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("verification_billing_status_banner")
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Info,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = billingInfoMessage,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }

                        if (!isPhoneVerified || !isSelfieCaptured) {
                            Text(
                                text = "Complete Step 1 (Phone OTP) and Step 2 (Live Selfie) above to unlock verification activation.",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("verification_prerequisites_hint")
                            )
                        }

                        if (isPendingReview) {
                            Text(
                                text = "Your Blue Tick request has been submitted for admin review. You will receive the badge once it is approved.",
                                style = MaterialTheme.typography.labelMedium,
                                color = KindredVerifiedBlue,
                                modifier = Modifier.testTag("verification_pending_review_hint")
                            )
                        }

                        Button(
                            onClick = {
                                if (isModerator) {
                                    onActivateSubscription(
                                        selectedPlan,
                                        "Free",
                                        "MODERATOR_AUTO_VERIFIED",
                                        "MODERATOR_FREE"
                                    ) { success, err ->
                                        if (!success && !err.isNullOrBlank()) {
                                            onStatusMessage(err)
                                        }
                                    }
                                } else {
                                    val hostActivity = activity
                                    if (hostActivity == null || billingManager == null) {
                                        onStatusMessage("Google Play Billing requires an active Android device session.")
                                    } else {
                                        billingManager.clearError()
                                        billingManager.launchSubscriptionPurchase(hostActivity, selectedPlan)
                                    }
                                }
                            },
                            enabled = isPhoneVerified &&
                                isSelfieCaptured &&
                                !isBusy &&
                                !billingState.isLaunchingPurchase &&
                                !isFullyVerified &&
                                !isPendingReview,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = KindredVerifiedBlue,
                                contentColor = Color.White
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .testTag("verification_subscribe_button")
                        ) {
                            if (billingState.isLaunchingPurchase || isBusy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    color = Color.White,
                                    strokeWidth = 2.dp
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                            Text(
                                text = if (isFullyVerified) {
                                    "Blue Tick Active (${verification?.planTitle?.ifBlank { selectedPlan.title } ?: selectedPlan.title})"
                                } else if (isPendingReview) {
                                    "Blue Tick Pending Review"
                                } else if (isModerator) {
                                    "Activate Moderator Blue Tick (Free)"
                                } else {
                                    val price = billingState.offers[selectedPlan]?.formattedPrice ?: selectedPlan.defaultPriceDisplay
                                    "${stringResource(R.string.verification_subscribe_cta)} • $price"
                                },
                                fontWeight = FontWeight.Bold
                            )
                        }

                        if (!isModerator) {
                            OutlinedButton(
                                onClick = { billingManager?.restoreSubscriptions() },
                                enabled = billingManager != null && !isBusy,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .testTag("verification_restore_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.verification_restore_cta))
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }

    // Fullscreen CameraX front-facing live selfie capture dialog
    if (showCameraXSelfieDialog) {
        LiveSelfieCameraDialog(
            onDismiss = { showCameraXSelfieDialog = false },
            onCapturedUri = { uri ->
                showCameraXSelfieDialog = false
                processCapturedUri(uri)
            },
            onCameraUnavailable = { errMsg ->
                showCameraXSelfieDialog = false
                selfieError = errMsg
            }
        )
    }

    // Captured selfie preview + confirm dialog
    pendingPreviewDataUrl?.let { previewDataUrl ->
        val bmp = remember(previewDataUrl) { MediaImageHelper.decodeBase64DataUrl(previewDataUrl) }
        Dialog(onDismissRequest = { pendingPreviewDataUrl = null }) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surface
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text(
                        text = "Confirm Live Selfie",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    if (bmp != null) {
                        Image(
                            bitmap = bmp,
                            contentDescription = "Captured selfie preview",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(220.dp)
                                .clip(CircleShape)
                                .border(3.dp, KindredVerifiedBlue, CircleShape)
                        )
                    }
                    Text(
                        text = "Make sure your face is clearly visible and well-lit before submitting.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                pendingPreviewDataUrl = null
                                requestFrontSelfieCapture()
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Retake")
                        }
                        Button(
                            onClick = {
                                val data = previewDataUrl
                                pendingPreviewDataUrl = null
                                onSubmitSelfie(data) { ok, err ->
                                    if (!ok && !err.isNullOrBlank()) {
                                        selfieError = err
                                    }
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = KindredVerifiedBlue),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("verification_confirm_selfie_button")
                        ) {
                            Text("Use Selfie")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VerificationStepPill(
    label: String,
    completed: Boolean,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (completed) EmeraldMint.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (completed) EmeraldMint.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (completed) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = EmeraldMint,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (completed) EmeraldMint else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun BlueTickPlanCard(
    plan: BlueTickPlan,
    priceDisplay: String,
    selected: Boolean,
    onSelect: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (selected) KindredVerifiedBlue.copy(alpha = 0.10f) else MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) KindredVerifiedBlue else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onSelect)
            .testTag("verification_plan_card_${plan.planId}")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = plan.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = KindredVerifiedBlue.copy(alpha = 0.16f)
                        ) {
                            Text(
                                text = plan.savingsBadge,
                                style = MaterialTheme.typography.labelSmall,
                                color = KindredVerifiedBlue,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Text(
                        text = plan.billingPeriodLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    text = priceDisplay,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (selected) KindredVerifiedBlue else MaterialTheme.colorScheme.onSurface
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
            plan.features.forEach { feature ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = null,
                        tint = KindredVerifiedBlue,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = feature,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveSelfieCameraDialog(
    onDismiss: () -> Unit,
    onCapturedUri: (Uri) -> Unit,
    onCameraUnavailable: (String) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }
    var isCapturing by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { ProcessCameraProvider.getInstance(context).get().unbindAll() }
        }
    }

    LaunchedEffect(previewViewRef, lifecycleOwner) {
        val pv = previewViewRef ?: return@LaunchedEffect
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            runCatching {
                val provider = future.get()
                val preview = Preview.Builder().build().also {
                    it.surfaceProvider = pv.surfaceProvider
                }
                val capture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .build()
                val selector = if (provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) {
                    CameraSelector.DEFAULT_FRONT_CAMERA
                } else {
                    CameraSelector.DEFAULT_BACK_CAMERA
                }
                provider.unbindAll()
                provider.bindToLifecycle(lifecycleOwner, selector, preview, capture)
                imageCapture = capture
            }.onFailure { err ->
                onCameraUnavailable(err.localizedMessage ?: "Front camera unavailable. Try 'Camera App'.")
            }
        }, ContextCompat.getMainExecutor(context))
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            AndroidView(
                factory = { ctx ->
                    PreviewView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                        previewViewRef = this
                    }
                },
                modifier = Modifier.fillMaxSize()
            )

            // Oval face guide overlay
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            ) {
                drawRect(color = Color.Black.copy(alpha = 0.55f))
                val ovalW = size.width * 0.68f
                val ovalH = ovalW * 1.32f
                val left = (size.width - ovalW) / 2f
                val top = (size.height - ovalH) / 2f - size.height * 0.05f
                drawOval(
                    color = Color.Transparent,
                    topLeft = Offset(left, top),
                    size = Size(ovalW, ovalH),
                    blendMode = BlendMode.Clear
                )
                drawOval(
                    color = KindredVerifiedBlue,
                    topLeft = Offset(left, top),
                    size = Size(ovalW, ovalH),
                    style = Stroke(width = 6f)
                )
            }

            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(16.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Close camera",
                    tint = Color.White
                )
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 36.dp, start = 24.dp, end = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text(
                    text = "Center your face inside the oval",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White
                )
                Button(
                    onClick = {
                        val cap = imageCapture ?: return@Button
                        isCapturing = true
                        val dir = File(context.cacheDir, "verification_selfies").apply { if (!exists()) mkdirs() }
                        val photoFile = File(dir, "live_${System.currentTimeMillis()}.jpg")
                        val outputOptions = ImageCapture.OutputFileOptions.Builder(photoFile).build()
                        cap.takePicture(
                            outputOptions,
                            ContextCompat.getMainExecutor(context),
                            object : ImageCapture.OnImageSavedCallback {
                                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                                    isCapturing = false
                                    onCapturedUri(Uri.fromFile(photoFile))
                                }

                                override fun onError(exception: ImageCaptureException) {
                                    isCapturing = false
                                    onCameraUnavailable(exception.localizedMessage ?: "Failed to capture selfie.")
                                }
                            }
                        )
                    },
                    enabled = !isCapturing && imageCapture != null,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = KindredVerifiedBlue),
                    modifier = Modifier
                        .size(72.dp)
                        .testTag("camera_shutter_button")
                ) {
                    if (isCapturing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            color = Color.White,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.CameraAlt,
                            contentDescription = "Take selfie",
                            modifier = Modifier.size(30.dp)
                        )
                    }
                }
            }
        }
    }
}
