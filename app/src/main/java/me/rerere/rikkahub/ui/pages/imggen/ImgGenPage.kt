package me.rerere.rikkahub.ui.pages.imggen

import android.content.ClipData
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Collections
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Photo
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemContentType
import androidx.paging.compose.itemKey
import coil3.compose.AsyncImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.rerere.ai.provider.ImageGenerationMethod
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.effectiveImageGenCapabilities
import me.rerere.ai.ui.ImageQuality
import me.rerere.ai.ui.ImageSizeOptions
import me.rerere.ai.ui.ResolutionTier
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import me.rerere.rikkahub.ui.components.ai.ModelSelector
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.FormItem
import me.rerere.rikkahub.ui.components.ui.ImagePreviewDialog
import me.rerere.rikkahub.ui.components.ui.OutlinedNumberInput
import me.rerere.rikkahub.ui.components.ui.ToastType
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.hooks.HapticPattern
import me.rerere.rikkahub.ui.hooks.rememberPremiumHaptics
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import me.rerere.rikkahub.utils.saveMessageImage
import org.koin.androidx.compose.koinViewModel
import java.io.File

private val CUSTOM_SIZE_PRESETS = listOf("auto", "1024x1024", "1536x1024", "1024x1536")

@Composable
fun ImageGenPage(
    modifier: Modifier = Modifier,
    vm: ImgGenVM = koinViewModel()
) {
    val haptics = rememberPremiumHaptics()
    val isGenerating by vm.isGenerating.collectAsStateWithLifecycle()

    // State for switching between Generation and Gallery views
    var showGallery by remember { mutableStateOf(false) }

    // Settings sheet state - lifted to page level for TopBar access
    var showSettingsSheet by remember { mutableStateOf(false) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    // Session history - lifted so switching to Gallery and back preserves the session
    val sessionImages = remember { mutableStateListOf<GeneratedImage>() }
    var sessionResetTick by remember { mutableIntStateOf(0) }

    // Cancel dialog for back handler during generation
    var showCancelDialog by remember { mutableStateOf(false) }

    // Back handler: if in gallery, go back to image gen; if generating, show cancel dialog
    BackHandler(showGallery || isGenerating) {
        when {
            showGallery -> showGallery = false
            isGenerating -> showCancelDialog = true
        }
    }
    if (showCancelDialog) {
        CancelDialog(
            onDismiss = { showCancelDialog = false },
            onConfirm = {
                showCancelDialog = false
                vm.cancelGeneration()
            }
        )
    }

    Scaffold(
        topBar = {
            TopBar(
                showGallery = showGallery,
                onNewSession = {
                    haptics.perform(HapticPattern.Pop)
                    vm.startNewSession()
                    sessionImages.clear()
                    sessionResetTick += 1
                },
                onToggleView = { showGallery = !showGallery },
                onShowSettings = { showSettingsSheet = true }
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { innerPadding ->
        // Crossfade between Generation and Gallery
        AnimatedContent(
            targetState = showGallery,
            transitionSpec = {
                fadeIn(animationSpec = spring(dampingRatio = 0.6f, stiffness = 400f)) togetherWith
                        fadeOut(animationSpec = spring(dampingRatio = 0.6f, stiffness = 400f))
            },
            modifier = modifier.padding(innerPadding),
            label = "view_crossfade"
        ) { isGallery ->
            if (isGallery) {
                ImageGalleryScreen(vm = vm)
            } else {
                ImageGenScreen(
                    vm = vm,
                    sessionImages = sessionImages,
                    sessionResetTick = sessionResetTick,
                    showSettingsSheet = showSettingsSheet,
                    sheetState = sheetState,
                    onDismissSettings = { showSettingsSheet = false }
                )
            }
        }
    }
}

@Composable
private fun TopBar(
    showGallery: Boolean,
    onNewSession: () -> Unit,
    onToggleView: () -> Unit,
    onShowSettings: () -> Unit
) {
    TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
        navigationIcon = {
            BackButton()
        },
        title = {
            // Crossfade title
            AnimatedContent(
                targetState = showGallery,
                transitionSpec = {
                    fadeIn(animationSpec = spring(dampingRatio = 0.6f, stiffness = 400f)) togetherWith
                            fadeOut(animationSpec = spring(dampingRatio = 0.6f, stiffness = 400f))
                },
                label = "title_crossfade"
            ) { isGallery ->
                Text(
                    text = stringResource(
                        if (isGallery) R.string.imggen_page_gallery
                        else R.string.imggen_page_title
                    ),
                    style = MaterialTheme.typography.titleMedium
                )
            }
        },
        actions = {
            if (!showGallery) {
                IconButton(onClick = onNewSession) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = stringResource(R.string.imggen_page_new_session)
                    )
                }
                IconButton(onClick = onShowSettings) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = stringResource(R.string.imggen_page_settings_title)
                    )
                }
            }
            // Crossfade action button (Gallery <-> Generate icons)
            IconButton(onClick = onToggleView) {
                AnimatedContent(
                    targetState = showGallery,
                    transitionSpec = {
                        fadeIn(animationSpec = spring(dampingRatio = 0.6f, stiffness = 400f)) togetherWith
                                fadeOut(animationSpec = spring(dampingRatio = 0.6f, stiffness = 400f))
                    },
                    label = "action_crossfade"
                ) { isGallery ->
                    Icon(
                        imageVector = if (isGallery) Icons.Rounded.Palette else Icons.Rounded.Collections,
                        contentDescription = stringResource(
                            if (isGallery) R.string.imggen_page_title else R.string.imggen_page_gallery
                        )
                    )
                }
            }
        }
    )
}

@Composable
private fun CancelDialog(
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.imggen_page_cancel_generation_title)) },
        text = { Text(stringResource(R.string.imggen_page_cancel_generation_message)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.imggen_page_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.imggen_page_cancel))
            }
        }
    )
}

@Composable
private fun ImageGenScreen(
    vm: ImgGenVM,
    sessionImages: MutableList<GeneratedImage>,
    sessionResetTick: Int,
    showSettingsSheet: Boolean,
    sheetState: SheetState,
    onDismissSettings: () -> Unit
) {
    val prompt by vm.prompt.collectAsStateWithLifecycle()
    val numberOfImages by vm.numberOfImages.collectAsStateWithLifecycle()
    val sizeOptions by vm.sizeOptions.collectAsStateWithLifecycle()
    val referenceImages by vm.referenceImages.collectAsStateWithLifecycle()
    val isGenerating by vm.isGenerating.collectAsStateWithLifecycle()
    val currentGeneratedImages by vm.currentGeneratedImages.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val settings by vm.settingsStore.settingsFlow.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val toaster = LocalToaster.current
    val haptics = rememberPremiumHaptics()

    // Animation phase tracking
    // Phases: 0=Idle, 1=Generating, 2=ImageArrived, 3=Printing, 4=Ejecting, 5=Falling, 6=Settled
    var animationPhase by remember { mutableIntStateOf(if (sessionImages.isNotEmpty()) 6 else 0) }
    val listState = rememberLazyListState()

    LaunchedEffect(sessionResetTick) {
        if (sessionResetTick > 0) {
            animationPhase = 0
        }
    }

    // Track generation state changes
    LaunchedEffect(isGenerating) {
        if (isGenerating) {
            animationPhase = 1 // Generating
        }
    }

    // Track when new images are generated
    LaunchedEffect(currentGeneratedImages) {
        if (currentGeneratedImages.isNotEmpty()) {
            var addedNew = false
            // Add new images to session history (at the beginning for newest-first)
            currentGeneratedImages.forEach { newImage ->
                if (sessionImages.none { it.filePath == newImage.filePath }) {
                    sessionImages.add(0, newImage)
                    addedNew = true
                }
            }

            if (addedNew) {
                // Phase sequence with delays and haptics
                animationPhase = 2 // ImageArrived
                delay(200)

                animationPhase = 3 // Printing - image starts emerging
                haptics.perform(HapticPattern.Tick)
                delay(300)
                haptics.perform(HapticPattern.Tick)
                delay(300)

                animationPhase = 4 // Ejecting
                haptics.perform(HapticPattern.Pop)
                delay(250)

                animationPhase = 5 // Falling
                delay(400)

                animationPhase = 6 // Settled
                haptics.perform(HapticPattern.Thud)

                // Scroll to top to show newest image
                listState.animateScrollToItem(0)
            } else if (sessionImages.isNotEmpty() && animationPhase < 6) {
                animationPhase = 6
            }
        }
    }

    LaunchedEffect(error) {
        error?.let { errorMessage ->
            toaster.show(message = errorMessage, type = ToastType.Error)
            vm.clearError()
            animationPhase = if (sessionImages.isNotEmpty()) 6 else 0
        }
    }

    // Image animation values - simplified direct fall
    // Random rotation for natural look (slight misalignment)
    val randomRotation = remember { kotlin.random.Random.nextFloat() * 6f - 3f } // -3 to 3 degrees

    val imageScale by animateFloatAsState(
        targetValue = when (animationPhase) {
            0, 1, 2 -> 0f  // Hidden during generation
            else -> 1f     // Full size when showing
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "image_scale"
    )

    // Y offset: Image rises from bottom (input bar area) to center
    val imageOffsetY by animateFloatAsState(
        targetValue = when (animationPhase) {
            0, 1, 2 -> 600f   // Hidden below (near input bar)
            else -> 0f         // Final position (center)
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 200f),
        label = "image_offset"
    )

    val imageAlpha by animateFloatAsState(
        targetValue = if (animationPhase >= 3) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 400f),
        label = "image_alpha"
    )

    // Random slight rotation for natural landing
    val imageRotation by animateFloatAsState(
        targetValue = when (animationPhase) {
            0, 1, 2 -> 0f
            else -> randomRotation  // Land with slight random tilt
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 400f),
        label = "image_rotation"
    )

    val customSizeSupported = remember(settings) { supportsCustomSize(settings) }
    LaunchedEffect(customSizeSupported) {
        if (!customSizeSupported && sizeOptions.customSize.isNotBlank()) {
            vm.updateCustomSize("")
        }
    }

    val previewAspectRatio = remember(sizeOptions, customSizeSupported) {
        parsePreviewAspectRatio(sizeOptions, allowCustomSize = customSizeSupported)
    }
    val sessionListSnapshot = sessionImages.toList()

    Box(modifier = Modifier.fillMaxSize()) {
        // Main content area with generated images - scrollable session history
        if (sessionListSnapshot.isEmpty()) {
            // Empty state
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = 200.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        modifier = Modifier.size(64.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = stringResource(R.string.imggen_page_prompt_placeholder),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp)
                    .padding(top = 16.dp)
                    .padding(bottom = 200.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                itemsIndexed(
                    items = sessionListSnapshot,
                    key = { _, image -> image.filePath }
                ) { index, image ->
                    val isNewest = index == 0
                    var showPreview by remember { mutableStateOf(false) }

                    // Only animate the newest image
                    val itemScale = if (isNewest) imageScale else 1f
                    val itemOffsetY = if (isNewest) imageOffsetY else 0f
                    val itemAlpha = if (isNewest) imageAlpha else 1f
                    val itemRotation = if (isNewest) imageRotation else 0f

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .graphicsLayer {
                                scaleX = itemScale
                                scaleY = itemScale
                                translationY = itemOffsetY
                                alpha = itemAlpha
                                rotationZ = itemRotation
                            }
                    ) {
                        AsyncImage(
                            model = File(image.filePath),
                            contentDescription = null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(previewAspectRatio)
                                .clip(RoundedCornerShape(20.dp))
                                .clickable { showPreview = true },
                            contentScale = ContentScale.Crop
                        )

                        if (showPreview) {
                            ImagePreviewDialog(
                                images = listOf("file://${image.filePath}"),
                                onDismissRequest = { showPreview = false },
                                prompt = image.prompt
                            )
                        }
                    }
                }
            }
        }

        // Gradient behind floating toolbar
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(220.dp)
                .background(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            MaterialTheme.colorScheme.background.copy(alpha = 0.9f)
                        )
                    )
                )
        )

        // Floating Input Toolbar
        FloatingInputBar(
            prompt = prompt,
            referenceImages = referenceImages,
            vm = vm,
            settings = settings,
            isGenerating = isGenerating,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }

    if (showSettingsSheet) {
        SettingsBottomSheet(
            vm = vm,
            settings = settings,
            numberOfImages = numberOfImages,
            sizeOptions = sizeOptions,
            scope = scope,
            sheetState = sheetState,
            onDismiss = onDismissSettings
        )
    }
}

@Composable
private fun FloatingInputBar(
    prompt: String,
    referenceImages: List<String>,
    vm: ImgGenVM,
    settings: Settings,
    isGenerating: Boolean,
    modifier: Modifier = Modifier
) {
    val cornerRadius = 28.dp
    val innerCornerRadius = 20.dp
    val haptics = rememberPremiumHaptics()
    val scope = rememberCoroutineScope()

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(ImgGenVM.MAX_REFERENCE_IMAGES)
    ) { uris ->
        if (uris.isNotEmpty()) {
            vm.importReferenceImages(uris)
        }
    }

    Column(
        modifier = modifier
            .imePadding()
            .navigationBarsPadding()
            .padding(bottom = 8.dp, start = 16.dp, end = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(cornerRadius),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 8.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (referenceImages.isNotEmpty()) {
                    ReferenceImagesRow(
                        images = referenceImages,
                        removable = !isGenerating,
                        onRemove = { path ->
                            haptics.perform(HapticPattern.Pop)
                            vm.removeReferenceImage(path)
                        }
                    )
                }

                // Prompt text input
                Surface(
                    shape = RoundedCornerShape(innerCornerRadius),
                    color = if (LocalDarkMode.current) Color.Black.copy(alpha = 0.4f) else Color.Black.copy(alpha = 0.08f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    TextField(
                        value = prompt,
                        onValueChange = vm::updatePrompt,
                        placeholder = {
                            Text(
                                stringResource(R.string.imggen_page_prompt_placeholder),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 1,
                        maxLines = 4,
                        colors = TextFieldDefaults.colors(
                            unfocusedIndicatorColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            cursorColor = MaterialTheme.colorScheme.primary,
                        ),
                        textStyle = MaterialTheme.typography.bodyMedium
                    )
                }

                // Bottom toolbar: Quick Model Selector + Multi-Reference Image Picker + Generate Button
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ModelSelector(
                        modelId = settings.imageGenerationModelId,
                        providers = settings.providers,
                        type = ModelType.IMAGE,
                        onlyIcon = true,
                        onSelect = { model ->
                            haptics.perform(HapticPattern.Pop)
                            scope.launch {
                                vm.settingsStore.update { oldSettings ->
                                    oldSettings.copy(imageGenerationModelId = model.id)
                                }
                            }
                        }
                    )

                    IconButton(
                        onClick = {
                            haptics.perform(HapticPattern.Pop)
                            launcher.launch(
                                PickVisualMediaRequest(
                                    ActivityResultContracts.PickVisualMedia.ImageOnly
                                )
                            )
                        },
                        enabled = !isGenerating && referenceImages.size < ImgGenVM.MAX_REFERENCE_IMAGES
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Photo,
                            contentDescription = stringResource(R.string.imggen_page_add_reference_image),
                            tint = if (referenceImages.isNotEmpty()) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        )
                    }

                    val interactionSource = remember { MutableInteractionSource() }
                    val isPressed by interactionSource.collectIsPressedAsState()
                    val scale by animateFloatAsState(
                        targetValue = if (isPressed) 0.97f else 1f,
                        animationSpec = spring(dampingRatio = 0.4f, stiffness = 400f),
                        label = "generate_scale"
                    )

                    Button(
                        onClick = {
                            if (!isGenerating) {
                                haptics.perform(HapticPattern.Pop)
                                vm.generateImage()
                            } else {
                                haptics.perform(HapticPattern.Thud)
                                vm.cancelGeneration()
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                            },
                        interactionSource = interactionSource,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isGenerating) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primary,
                            contentColor = if (isGenerating) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimary
                        ),
                        shape = RoundedCornerShape(innerCornerRadius),
                        enabled = prompt.isNotBlank() || isGenerating
                    ) {
                        if (isGenerating) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.imggen_page_cancel))
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.imggen_page_generate_image))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReferenceImagesRow(
    images: List<String>,
    removable: Boolean,
    onRemove: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        images.forEach { imagePath ->
            Surface(
                modifier = Modifier.size(56.dp),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Box {
                    AsyncImage(
                        model = File(imagePath),
                        contentDescription = stringResource(R.string.a11y_selected_image),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )

                    if (removable) {
                        Surface(
                            onClick = { onRemove(imagePath) },
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(3.dp)
                                .size(20.dp),
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.scrim.copy(alpha = 0.6f),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.a11y_remove_image),
                                    tint = MaterialTheme.colorScheme.inverseOnSurface,
                                    modifier = Modifier.size(12.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ImageGalleryScreen(
    vm: ImgGenVM,
) {
    val generatedImages = vm.generatedImages.collectAsLazyPagingItems()
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val toaster = LocalToaster.current
    val haptics = rememberPremiumHaptics()
    val pullToRefreshState = rememberPullToRefreshState()

    var selectionMode by remember { mutableStateOf(false) }
    var selectedImages by remember { mutableStateOf<Map<Int, GeneratedImage>>(emptyMap()) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    val isDeleting by vm.isDeletingImages.collectAsStateWithLifecycle()

    fun clearSelection() {
        selectionMode = false
        selectedImages = emptyMap()
        showDeleteDialog = false
    }

    fun toggleSelection(image: GeneratedImage) {
        if (!isDeleting) {
            haptics.perform(HapticPattern.Pop)
            selectedImages = if (image.id in selectedImages) {
                selectedImages - image.id
            } else {
                selectedImages + (image.id to image)
            }
        }
    }

    BackHandler(enabled = selectionMode) {
        if (!isDeleting) clearSelection()
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text(stringResource(R.string.imggen_page_delete_images_title)) },
            text = { Text(stringResource(R.string.imggen_page_delete_images_message, selectedImages.size)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        haptics.perform(HapticPattern.Thud)
                        showDeleteDialog = false
                        val images = selectedImages.values.toList()
                        scope.launch {
                            val failed = vm.deleteImages(images)
                            selectedImages = failed.associateBy { it.id }
                            selectionMode = failed.isNotEmpty()
                            if (failed.isEmpty()) {
                                haptics.perform(HapticPattern.Success)
                            }
                            toaster.show(
                                message = if (failed.isEmpty()) {
                                    context.getString(R.string.imggen_page_delete_images_success, images.size)
                                } else {
                                    context.getString(
                                        R.string.imggen_page_delete_images_failed,
                                        images.size - failed.size,
                                        failed.size
                                    )
                                },
                                type = if (failed.isEmpty()) ToastType.Success else ToastType.Error
                            )
                        }
                    }
                ) {
                    Text(
                        text = stringResource(R.string.imggen_page_delete),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text(stringResource(R.string.imggen_page_cancel))
                }
            }
        )
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (selectionMode) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                TextButton(onClick = { clearSelection() }, enabled = !isDeleting) {
                    Text(stringResource(R.string.imggen_page_cancel))
                }
                Text(
                    text = if (isDeleting) {
                        stringResource(R.string.imggen_page_deleting)
                    } else {
                        stringResource(R.string.imggen_page_selected_count, selectedImages.size)
                    },
                    style = MaterialTheme.typography.titleSmall
                )
                TextButton(
                    onClick = { showDeleteDialog = true },
                    enabled = selectedImages.isNotEmpty() && !isDeleting
                ) {
                    Text(
                        text = stringResource(R.string.imggen_page_delete),
                        color = if (selectedImages.isNotEmpty() && !isDeleting) {
                            MaterialTheme.colorScheme.error
                        } else {
                            Color.Unspecified
                        }
                    )
                }
            }
        }

        PullToRefreshBox(
            isRefreshing = false,
            onRefresh = { generatedImages.refresh() },
            state = pullToRefreshState,
            modifier = Modifier.fillMaxSize()
        ) {
            if (generatedImages.itemCount == 0) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Collections,
                            contentDescription = null,
                            modifier = Modifier.size(64.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = stringResource(R.string.imggen_page_no_generated_images),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(
                        count = generatedImages.itemCount,
                        key = generatedImages.itemKey { it.id },
                        contentType = generatedImages.itemContentType { "GeneratedImage" }
                    ) { index ->
                        val image = generatedImages[index]
                        image?.let {
                            var showPreview by remember { mutableStateOf(false) }
                            val isSelected = it.id in selectedImages

                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .combinedClickable(
                                        onClick = {
                                            if (selectionMode) {
                                                toggleSelection(it)
                                            } else {
                                                showPreview = true
                                            }
                                        },
                                        onLongClick = {
                                            if (!isDeleting) {
                                                haptics.perform(HapticPattern.Thud)
                                                selectionMode = true
                                                selectedImages = selectedImages + (it.id to it)
                                            }
                                        },
                                        onLongClickLabel = stringResource(R.string.imggen_page_select_image)
                                    ),
                                shape = RoundedCornerShape(16.dp),
                                border = if (isSelected) {
                                    BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                                } else null
                            ) {
                                Column {
                                    Box {
                                        AsyncImage(
                                            model = File(it.filePath),
                                            contentDescription = null,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .aspectRatio(1f),
                                            contentScale = ContentScale.Crop
                                        )
                                        if (selectionMode) {
                                            Checkbox(
                                                checked = isSelected,
                                                onCheckedChange = { _ -> toggleSelection(it) },
                                                enabled = !isDeleting,
                                                modifier = Modifier.align(Alignment.TopEnd)
                                            )
                                        }
                                    }

                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Column {
                                            Text(
                                                text = it.model,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                            Text(
                                                text = it.prompt.take(20) + if (it.prompt.length > 20) "..." else "",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 2
                                            )
                                        }

                                        if (!selectionMode) {
                                            Row {
                                                IconButton(
                                                    onClick = {
                                                        haptics.perform(HapticPattern.Pop)
                                                        scope.launch {
                                                            clipboard.setClipEntry(
                                                                ClipEntry(
                                                                    ClipData.newPlainText(null, it.prompt)
                                                                )
                                                            )
                                                            toaster.show(
                                                                message = context.getString(R.string.imggen_page_prompt_copied),
                                                                type = ToastType.Success
                                                            )
                                                        }
                                                    },
                                                    modifier = Modifier.size(32.dp)
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.ContentCopy,
                                                        contentDescription = stringResource(R.string.a11y_copy_prompt),
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }

                                                IconButton(
                                                    onClick = {
                                                        haptics.perform(HapticPattern.Pop)
                                                        scope.launch {
                                                            try {
                                                                context.saveMessageImage("file://${it.filePath}")
                                                                haptics.perform(HapticPattern.Success)
                                                                toaster.show(
                                                                    message = context.getString(R.string.imggen_page_image_saved_success),
                                                                    type = ToastType.Success
                                                                )
                                                            } catch (e: Exception) {
                                                                toaster.show(
                                                                    message = context.getString(
                                                                        R.string.imggen_page_save_failed,
                                                                        e.message
                                                                    ),
                                                                    type = ToastType.Error
                                                                )
                                                            }
                                                        }
                                                    },
                                                    modifier = Modifier.size(32.dp)
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Save,
                                                        contentDescription = stringResource(R.string.imggen_page_save),
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }

                                                IconButton(
                                                    onClick = {
                                                        haptics.perform(HapticPattern.Thud)
                                                        vm.deleteImage(it)
                                                    },
                                                    modifier = Modifier.size(32.dp)
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Delete,
                                                        contentDescription = stringResource(R.string.imggen_page_delete),
                                                        modifier = Modifier.size(16.dp),
                                                        tint = MaterialTheme.colorScheme.error
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            if (showPreview) {
                                ImagePreviewDialog(
                                    images = listOf("file://${it.filePath}"),
                                    onDismissRequest = { showPreview = false },
                                    prompt = it.prompt
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsBottomSheet(
    vm: ImgGenVM,
    settings: Settings,
    numberOfImages: Int,
    sizeOptions: ImageSizeOptions,
    scope: CoroutineScope,
    sheetState: SheetState,
    onDismiss: () -> Unit
) {
    val haptics = rememberPremiumHaptics()

    // 当前选中的模型 (用于按能力过滤可选的比例/档位/质量)
    val currentModel = remember(settings) {
        settings.providers
            .flatMap { it.models }
            .firstOrNull { it.id == settings.imageGenerationModelId }
    }
    val caps = currentModel?.effectiveImageGenCapabilities()
    // 能力为 null 时退回默认三档: 1:1/16:9/9:16, 仅 1K, 不支持 quality
    val availableRatios = caps?.aspectRatios?.takeIf { it.isNotEmpty() }
        ?: listOf("1:1", "16:9", "9:16")
    val availableTiers = caps?.resolutionTiers?.takeIf { it.isNotEmpty() }
        ?: listOf(ResolutionTier.T1K)
    val supportsQuality = caps?.supportsQuality ?: false
    val customSizeSupported = remember(settings) { supportsCustomSize(settings) }
    val hasCustomSize = customSizeSupported && sizeOptions.customSize.isNotBlank()

    // 切换模型后, 若未使用自定义尺寸且当前选项不在新能力范围内, 退回第一个可用值
    LaunchedEffect(availableRatios, availableTiers, customSizeSupported) {
        if (!customSizeSupported && sizeOptions.customSize.isNotBlank()) {
            vm.updateCustomSize("")
        }
        if (!customSizeSupported || sizeOptions.customSize.isBlank()) {
            if (sizeOptions.aspectRatio !in availableRatios) {
                vm.updateAspectRatio(availableRatios.first())
            }
            if (sizeOptions.resolutionTier !in availableTiers) {
                vm.updateResolutionTier(availableTiers.first())
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = { BottomSheetDefaults.DragHandle() }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .imePadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = stringResource(R.string.imggen_page_settings_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )

            FormItem(
                label = { Text(stringResource(R.string.imggen_page_model_selection)) },
                description = { Text(stringResource(R.string.imggen_page_model_selection_desc)) }
            ) {
                ModelSelector(
                    modelId = settings.imageGenerationModelId,
                    providers = settings.providers,
                    type = ModelType.IMAGE,
                    onlyIcon = false,
                    onSelect = { model ->
                        haptics.perform(HapticPattern.Pop)
                        scope.launch {
                            vm.settingsStore.update { oldSettings ->
                                oldSettings.copy(imageGenerationModelId = model.id)
                            }
                        }
                    }
                )
            }

            // 生成数量
            FormItem(
                label = { Text(stringResource(R.string.imggen_page_generation_count)) },
                description = { Text(stringResource(R.string.imggen_page_generation_count_desc)) }
            ) {
                OutlinedNumberInput(
                    value = numberOfImages,
                    onValueChange = vm::updateNumberOfImages,
                    modifier = Modifier.width(120.dp)
                )
            }

            // 宽高比
            FormItem(
                label = { Text(stringResource(R.string.imggen_page_aspect_ratio)) },
                description = { Text(stringResource(R.string.imggen_page_aspect_ratio_desc)) }
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    availableRatios.forEach { ratio ->
                        FilterChip(
                            selected = !hasCustomSize && sizeOptions.aspectRatio == ratio,
                            onClick = {
                                haptics.perform(HapticPattern.Pop)
                                vm.updateAspectRatio(ratio)
                            },
                            label = { Text(ratio) }
                        )
                    }
                }
            }

            // 分辨率档位
            FormItem(
                label = { Text(stringResource(R.string.imggen_page_resolution)) },
                description = { Text(stringResource(R.string.imggen_page_resolution_desc)) }
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    availableTiers.forEach { tier ->
                        FilterChip(
                            selected = !hasCustomSize && sizeOptions.resolutionTier == tier,
                            onClick = {
                                haptics.perform(HapticPattern.Pop)
                                vm.updateResolutionTier(tier)
                            },
                            label = {
                                Text(
                                    when (tier) {
                                        ResolutionTier.T1K -> "1K"
                                        ResolutionTier.T2K -> "2K"
                                        ResolutionTier.T4K -> "4K"
                                    }
                                )
                            },
                            leadingIcon = if (tier == ResolutionTier.T4K) {
                                {
                                    Text(
                                        text = stringResource(R.string.imggen_page_resolution_experimental),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.outline
                                    )
                                }
                            } else null
                        )
                    }
                }
            }

            // 质量 (仅支持的模型显示)
            if (supportsQuality) {
                FormItem(
                    label = { Text(stringResource(R.string.imggen_page_quality)) },
                    description = { Text(stringResource(R.string.imggen_page_quality_desc)) }
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ImageQuality.entries.forEach { quality ->
                            FilterChip(
                                selected = sizeOptions.quality == quality,
                                onClick = {
                                    haptics.perform(HapticPattern.Pop)
                                    vm.updateQuality(quality)
                                },
                                label = {
                                    Text(
                                        when (quality) {
                                            ImageQuality.LOW -> stringResource(R.string.imggen_page_quality_low)
                                            ImageQuality.MEDIUM -> stringResource(R.string.imggen_page_quality_medium)
                                            ImageQuality.HIGH -> stringResource(R.string.imggen_page_quality_high)
                                        }
                                    )
                                }
                            )
                        }
                    }
                }
            }

            // 自定义尺寸 (仅 OpenAI / OpenRouter 等支持自由尺寸参数的模型显示，Google 与 Grok 接口不支持)
            if (customSizeSupported) {
                FormItem(
                    label = { Text(stringResource(R.string.imggen_page_custom_size)) },
                    description = { Text(stringResource(R.string.imggen_page_custom_size_desc)) }
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            CUSTOM_SIZE_PRESETS.forEach { preset ->
                                val selected = sizeOptions.customSize.trim().equals(preset, ignoreCase = true)
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        haptics.perform(HapticPattern.Pop)
                                        vm.updateCustomSize(if (selected) "" else preset)
                                    },
                                    label = { Text(preset) }
                                )
                            }
                        }

                        OutlinedTextField(
                            value = sizeOptions.customSize,
                            onValueChange = vm::updateCustomSize,
                            placeholder = { Text(stringResource(R.string.imggen_page_custom_size_placeholder)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            textStyle = MaterialTheme.typography.bodySmall,
                            trailingIcon = if (hasCustomSize) {
                                {
                                    IconButton(
                                        onClick = {
                                            haptics.perform(HapticPattern.Pop)
                                            vm.updateCustomSize("")
                                        }
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = stringResource(R.string.imggen_page_clear)
                                        )
                                    }
                                }
                            } else null
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

private fun supportsCustomSize(settings: Settings): Boolean {
    val model = settings.findModelById(settings.imageGenerationModelId) ?: return false
    if (model.imageGenerationMethod == ImageGenerationMethod.MULTIMODAL) return false
    val provider = model.findProvider(settings.providers) as? ProviderSetting.OpenAI ?: return false
    val host = provider.baseUrl.toHttpUrlOrNull()?.host?.lowercase()
    val isOpenRouter = host == "openrouter.ai" || host?.endsWith(".openrouter.ai") == true
    val isXai = host == "x.ai" || host?.endsWith(".x.ai") == true ||
        model.modelId.contains("grok", ignoreCase = true)
    return isOpenRouter || !isXai
}

private fun parsePreviewAspectRatio(
    sizeOptions: ImageSizeOptions,
    allowCustomSize: Boolean = true,
): Float {
    val custom = if (allowCustomSize) sizeOptions.customSize.trim() else ""
    if (custom.isNotEmpty()) {
        val parts = custom.lowercase().split("x").mapNotNull { it.toFloatOrNull() }
        if (parts.size == 2 && parts[0] > 0f && parts[1] > 0f) {
            return (parts[0] / parts[1]).coerceIn(0.25f, 4f)
        }
    }
    return parseAspectRatioFloat(sizeOptions.aspectRatio)
}

// 把 "1:1"/"16:9"/"9:16"/"4:3"/"3:4"/"3:2"/"2:3"/"21:9" 解析成 Compose aspectRatio 用的 float (宽/高)
private fun parseAspectRatioFloat(ratio: String): Float {
    val (w, h) = ratio.split(":").mapNotNull { it.toFloatOrNull() }
        .takeIf { it.size == 2 } ?: return 1f
    return if (h != 0f) (w / h).coerceIn(0.25f, 4f) else 1f
}
