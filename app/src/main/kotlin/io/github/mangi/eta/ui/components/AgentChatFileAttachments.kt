package io.github.mangi.eta.ui.components

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text as M3Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.mangi.eta.ui.adaptive.EtaDialog
import io.github.mangi.eta.ui.adaptive.EtaDialogActions
import io.github.mangi.eta.ui.adaptive.EtaMenuGroup
import io.github.mangi.eta.ui.adaptive.EtaMenuItemShape
import io.github.mangi.eta.ui.adaptive.EtaMenuPopup
import io.github.mangi.eta.ui.adaptive.EtaType
import io.github.mangi.eta.ui.adaptive.etaTextStyle
import io.github.mangi.eta.ui.adaptive.EtaDimens
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.ui.haptics.TouchHaptics
import io.github.mangi.eta.agent.model.AgentFileReference
import io.github.mangi.eta.agent.model.AgentFileReferenceKind
import io.github.mangi.eta.ui.model.PendingFileReferenceUi
import androidx.compose.material3.Icon
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.ui.window.PopupPositionProvider
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

internal val ChatInputPopupMargin = 8.dp
/** 主页 / 侧边栏按钮统一档：官方 Small 图标按钮容器（40dp），尺寸只引用 IconButtonDefaults 令牌。 */
internal val ChatInputActionSize = IconButtonDefaults.smallContainerSize().height

private const val CAMERA_CAPTURE_PREFS = "eta_camera_capture_pending"
private const val KEY_CAMERA_OUTPUT_PATH = "output_path"
private const val KEY_CAMERA_LAUNCH_ELAPSED_MS = "launch_elapsed_ms"
private const val KEY_CAMERA_PREMATURE_CANCEL = "premature_cancel"
private const val KEY_CAMERA_PAUSE_SEEN = "pause_seen"
private const val PREMATURE_CAMERA_CANCEL_WINDOW_MS = 1_500L

internal data class PendingCameraCapture(
    val path: String,
    val launchedAtElapsedMs: Long,
    val prematureCancelPending: Boolean = false,
    val pauseSeen: Boolean = false,
)

/** 构造相机拍照 Intent：显式附带 ClipData 与读写 URI 授权，兼容多任务/跳板及各类 OEM 相机。 */
internal fun buildTakePictureIntent(outputUri: Uri): Intent =
    Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
        putExtra(MediaStore.EXTRA_OUTPUT, outputUri)
        clipData = ClipData.newRawUri("", outputUri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }

internal fun savePendingCameraCapture(context: Context, capture: PendingCameraCapture) {
    context.applicationContext.getSharedPreferences(CAMERA_CAPTURE_PREFS, Context.MODE_PRIVATE)
        .edit()
        .putString(KEY_CAMERA_OUTPUT_PATH, capture.path)
        .putLong(KEY_CAMERA_LAUNCH_ELAPSED_MS, capture.launchedAtElapsedMs)
        .putBoolean(KEY_CAMERA_PREMATURE_CANCEL, capture.prematureCancelPending)
        .putBoolean(KEY_CAMERA_PAUSE_SEEN, capture.pauseSeen)
        .apply()
}

internal fun readPendingCameraCapture(context: Context): PendingCameraCapture? {
    val prefs = context.applicationContext.getSharedPreferences(CAMERA_CAPTURE_PREFS, Context.MODE_PRIVATE)
    val path = prefs.getString(KEY_CAMERA_OUTPUT_PATH, null)?.takeIf { it.isNotBlank() } ?: return null
    return PendingCameraCapture(
        path = path,
        launchedAtElapsedMs = prefs.getLong(KEY_CAMERA_LAUNCH_ELAPSED_MS, 0L),
        prematureCancelPending = prefs.getBoolean(KEY_CAMERA_PREMATURE_CANCEL, false),
        pauseSeen = prefs.getBoolean(KEY_CAMERA_PAUSE_SEEN, false),
    )
}

internal fun clearPendingCameraCapture(context: Context) {
    context.applicationContext.getSharedPreferences(CAMERA_CAPTURE_PREFS, Context.MODE_PRIVATE)
        .edit()
        .clear()
        .apply()
}

internal fun hasDecodableImageFile(file: File): Boolean {
    if (!file.isFile || file.length() <= 0L) return false
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    return bounds.outWidth > 0 && bounds.outHeight > 0
}

private fun fileProviderUriOrPath(context: Context, file: File): String =
    runCatching {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file).toString()
    }.getOrElse { file.absolutePath }

internal fun resolveCapturedPhotoReference(
    context: Context,
    output: File?,
    resultCode: Int,
    data: Intent?,
): String? {
    if (output != null && hasDecodableImageFile(output)) {
        return fileProviderUriOrPath(context, output)
    }
    if (resultCode != Activity.RESULT_OK) return null
    data?.data?.let { returnedUri ->
        return returnedUri.toString()
    }
    @Suppress("DEPRECATION")
    val thumbnail = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
        data?.getParcelableExtra("data", Bitmap::class.java)
    } else {
        data?.getParcelableExtra("data") as? Bitmap
    }
    if (thumbnail != null && !thumbnail.isRecycled && thumbnail.width > 0 && thumbnail.height > 0) {
        val target = output ?: File(
            File(context.cacheDir, "camera-captures").apply { mkdirs() },
            "Eta-thumb-${UUID.randomUUID().toString().take(8)}.jpg",
        )
        target.parentFile?.mkdirs()
        val saved = runCatching {
            FileOutputStream(target).use { out ->
                thumbnail.compress(Bitmap.CompressFormat.JPEG, 95, out)
            }
        }.getOrDefault(false)
        if (saved && target.length() > 0L) {
            return fileProviderUriOrPath(context, target)
        }
    }
    return null
}

/** 附件动作集：系统选择器、相机拍照与绝对路径输入的统一入口，由 [rememberAgentAttachmentActions] 创建。 */
internal class AgentAttachmentActions(
    val pickImage: () -> Unit,
    val takePhoto: () -> Unit,
    val pickVideo: () -> Unit,
    val pickFiles: () -> Unit,
    val pickFolder: () -> Unit,
    val inputPath: () -> Unit,
)

/**
 * 创建附件动作集并托管「输入绝对路径」弹窗（官方 `AlertDialog`）。
 * 图片 / 视频选择成功后先持久化读取权限再回调；拍照先写入缓存目录的 FileProvider URI，
 * 成功后按同一图片通路回调；文件 / 文件夹 / 路径直接回调。
 */
@Composable
internal fun rememberAgentAttachmentActions(
    onAttachImage: (String) -> Unit,
    onAttachVideo: (String) -> Unit,
    onAttachFiles: (List<String>) -> Unit,
    onAttachFolder: (String) -> Unit,
    onAttachFilePath: (String) -> Unit,
    /** 每次系统选择器/相机跳板发起前的信号：助手弹窗用它让浮窗让位（隐身+触摸穿透）。 */
    onPickerLaunch: (() -> Unit)? = null,
): AgentAttachmentActions {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnAttachImage by rememberUpdatedState(onAttachImage)
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var showPathDialog by remember { mutableStateOf(false) }
    var pathInput by remember { mutableStateOf("") }
    // 相机输出文件路径：同步写入 rememberSaveable 与 SharedPreferences，防止进程重建、
    // 会话键切换或 singleTask 相机早退导致回调丢失输出路径。
    var cameraOutputPath by rememberSaveable { mutableStateOf<String?>(null) }
    var lastRecoveredCameraPath by remember { mutableStateOf<String?>(null) }

    fun recoverPendingPhotoOnResume() {
        val pending = readPendingCameraCapture(context) ?: return
        val elapsed = SystemClock.elapsedRealtime() - pending.launchedAtElapsedMs
        if (!pending.pauseSeen && elapsed < PREMATURE_CAMERA_CANCEL_WINDOW_MS) return
        val output = File(pending.path)
        clearPendingCameraCapture(context)
        cameraOutputPath = null
        if (hasDecodableImageFile(output)) {
            lastRecoveredCameraPath = pending.path
            latestOnAttachImage(fileProviderUriOrPath(context, output))
        } else {
            output.delete()
        }
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    readPendingCameraCapture(context)?.let { pending ->
                        if (!pending.pauseSeen) {
                            savePendingCameraCapture(context, pending.copy(pauseSeen = true))
                        }
                    }
                }
                Lifecycle.Event.ON_RESUME -> {
                    // 延后到消息队列末尾再查：正常流程里 ActivityResult 会先一步消费并清空
                    // pending，这里只接管进程重建/早退取消未能触发正常回调的遗留照片。
                    mainHandler.post { recoverPendingPhotoOnResume() }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val pending = readPendingCameraCapture(context)
        val outputPath = cameraOutputPath ?: pending?.path
        if (lastRecoveredCameraPath != null && (outputPath == null || outputPath == lastRecoveredCameraPath)) {
            cameraOutputPath = null
            lastRecoveredCameraPath = null
            clearPendingCameraCapture(context)
            return@rememberLauncherForActivityResult
        }
        lastRecoveredCameraPath = null
        val output = outputPath?.let(::File)
        val resolved = resolveCapturedPhotoReference(
            context = context,
            output = output,
            resultCode = result.resultCode,
            data = result.data,
        )
        if (resolved != null) {
            cameraOutputPath = null
            clearPendingCameraCapture(context)
            if (output != null && resolved != output.absolutePath && !resolved.contains(output.name)) {
                output.delete()
            }
            latestOnAttachImage(resolved)
        } else if (result.resultCode != Activity.RESULT_OK &&
            pending != null &&
            (SystemClock.elapsedRealtime() - pending.launchedAtElapsedMs) < PREMATURE_CAMERA_CANCEL_WINDOW_MS
        ) {
            // 部分 OEM 相机（如 singleTask 模式）拉起瞬间系统会先派发一次 RESULT_CANCELED；
            // 暂保留输出文件，等用户拍完返回界面 ON_RESUME 时再检查是否已落盘成图。
            savePendingCameraCapture(context, pending.copy(prematureCancelPending = true))
        } else {
            cameraOutputPath = null
            clearPendingCameraCapture(context)
            output?.delete()
            if (result.resultCode == Activity.RESULT_OK) {
                Toast.makeText(
                    context,
                    context.getString(R.string.state_ui_unable_to_read_this_image_please_try_again_or_us_d94978),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }
    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(),
    ) { uris ->
        uris.forEach { uri ->
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            onAttachImage(uri.toString())
        }
    }
    val videoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            onAttachVideo(uri.toString())
        }
    }
    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) onAttachFiles(uris.map { it.toString() })
    }
    val folderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) onAttachFolder(uri.toString())
    }

    if (showPathDialog) {
        EtaDialog(
            show = true,
            title = stringResource(R.string.ui_input_file_path_36d474),
            onDismissRequest = { showPathDialog = false },
            summary = stringResource(R.string.ui_supports_files_and_folders_under_internal_storage_or_520786),
            content = {
                OutlinedTextField(
                    value = pathInput,
                    onValueChange = { pathInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { M3Text(text = stringResource(R.string.ui_absolute_path_9ac6fc)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
            },
            actions = {
                EtaDialogActions(
                    confirmText = stringResource(R.string.attachment_add),
                    onCancel = { showPathDialog = false },
                    onConfirm = {
                        val path = pathInput.trim()
                        showPathDialog = false
                        onAttachFilePath(path)
                    },
                    confirmEnabled = pathInput.trim().startsWith('/'),
                )
            },
        )
    }

    return AgentAttachmentActions(
        pickImage = {
            onPickerLaunch?.invoke()
            photoPicker.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        },
        takePhoto = {
            onPickerLaunch?.invoke()
            val directory = File(context.cacheDir, "camera-captures").apply { mkdirs() }
            val stamp = chatImageFileName("image/jpeg").substringBeforeLast('.')
            val output = File(directory, "$stamp-${UUID.randomUUID().toString().take(8)}.jpg")
            lastRecoveredCameraPath = null
            cameraOutputPath = output.absolutePath
            savePendingCameraCapture(
                context = context,
                capture = PendingCameraCapture(
                    path = output.absolutePath,
                    launchedAtElapsedMs = SystemClock.elapsedRealtime(),
                ),
            )
            runCatching {
                val outputUri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    output,
                )
                cameraLauncher.launch(buildTakePictureIntent(outputUri))
            }.onFailure {
                cameraOutputPath = null
                clearPendingCameraCapture(context)
                output.delete()
                Toast.makeText(
                    context,
                    context.getString(R.string.attachment_camera_unavailable),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        },
        pickVideo = {
            onPickerLaunch?.invoke()
            videoPicker.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
            )
        },
        pickFiles = {
            onPickerLaunch?.invoke()
            filePicker.launch(arrayOf("*/*"))
        },
        pickFolder = {
            onPickerLaunch?.invoke()
            folderPicker.launch(null)
        },
        inputPath = {
            pathInput = ""
            showPathDialog = true
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AgentAttachmentPickerButton(
    onAttachImage: (String) -> Unit,
    onAttachVideo: (String) -> Unit,
    onAttachFiles: (List<String>) -> Unit,
    onAttachFolder: (String) -> Unit,
    onAttachFilePath: (String) -> Unit,
    modifier: Modifier = Modifier,
    icon: androidx.compose.ui.graphics.vector.ImageVector = Icons.Rounded.Add,
    containerShape: androidx.compose.ui.graphics.Shape? = null,
    containerColor: androidx.compose.ui.graphics.Color? = null,
    containerSize: androidx.compose.ui.unit.Dp = ChatInputActionSize,
) {
    val view = LocalView.current
    val menuState = rememberEtaMenuState()
    val keepIme = rememberKeepImeWhenOpeningMenu()
    val actions = rememberAgentAttachmentActions(
        onAttachImage = onAttachImage,
        onAttachVideo = onAttachVideo,
        onAttachFiles = onAttachFiles,
        onAttachFolder = onAttachFolder,
        onAttachFilePath = onAttachFilePath,
    )
    val options = listOf(
        Triple(stringResource(R.string.attachment_image), Icons.Rounded.Image, 0),
        Triple(stringResource(R.string.attachment_video), Icons.Rounded.Videocam, 1),
        Triple(stringResource(R.string.attachment_file), Icons.Rounded.Description, 2),
        Triple(stringResource(R.string.attachment_folder), Icons.Rounded.FolderOpen, 3),
        Triple(stringResource(R.string.attachment_enter_path), Icons.Rounded.Link, 4),
    )
    fun runOption(index: Int) {
        TouchHaptics.click(view)
        menuState.dismiss()
        when (index) {
            0 -> actions.pickImage()
            1 -> actions.pickVideo()
            2 -> actions.pickFiles()
            3 -> actions.pickFolder()
            4 -> actions.inputPath()
        }
    }
    Box(modifier = modifier) {
        ChatInputNonFocusableIconButton(
            onClick = {
                keepIme()
                menuState.onAnchorClick()
            },
            contentDescription = stringResource(R.string.ui_add_attachment_dba9e8),
            containerShape = containerShape,
            containerColor = containerColor,
            containerSize = containerSize,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                // 官方图标按钮图标尺寸令牌。
                modifier = Modifier.size(etaOfficialIconButtonIconSize(containerSize)),
                // 官方图标按钮已通过 LocalContentColor 下发内容色。
                tint = LocalContentColor.current,
            )
        }
        // Material 3 Expressive：官方 DropdownMenuPopup + 官方 DropdownMenuGroup，
        // 行高 / 内边距 / 前置图标尺寸 / 行形状 / 组形状全部取官方默认值。
        EtaMenuPopup(
            expanded = menuState.expanded,
            onDismissRequest = menuState::dismiss,
        ) {
            EtaMenuGroup(index = 0, count = 1) {
                options.forEachIndexed { index, (label, optionIcon, action) ->
                    DropdownMenuItem(
                        text = { M3Text(text = label) },
                        leadingIcon = { Icon(imageVector = optionIcon, contentDescription = null) },
                        shape = EtaMenuItemShape(index, options.size),
                        onClick = { runOption(action) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun PendingFileReferenceStrip(
    references: List<PendingFileReferenceUi>,
    onRemoveReference: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val referenceStripScrollState = rememberScrollState()
    Row(
        modifier = modifier
            .fillMaxWidth()
            // 两端截断淡出带：文件引用横向滚动时，被视口切一半的卡片用 DstIn 蒙版擦掉。
            .horizontalScrollEdgeFade(referenceStripScrollState)
            .horizontalScroll(referenceStripScrollState),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        references.forEach { pending ->
            val reference = pending.reference
            Row(
                modifier = Modifier
                    .height(42.dp)
                    .widthIn(max = 250.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(SentFileChipCornerRadius))
                    .border(0.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f), RoundedCornerShape(SentFileChipCornerRadius))
                    .padding(start = 12.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = if (reference.kind == AgentFileReferenceKind.Directory) {
                        Icons.Rounded.FolderOpen
                    } else {
                        Icons.Rounded.Description
                    },
                    contentDescription = null,
                    modifier = Modifier.size(ButtonDefaults.IconSize),
                    tint = MaterialTheme.colorScheme.primary,
                )
                M3Text(
                    text = reference.displayName +
                        if (reference.kind == AgentFileReferenceKind.Directory) "/" else "",
                    style = etaTextStyle(EtaType.Secondary),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .clickable { onRemoveReference(pending.id) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.ui_remove_file_reference_04bbfc),
                        modifier = Modifier.size(EtaDimens.StatusIconSize),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** 文件 chip 的默认大圆角；发送出去后由调用方统一成用户气泡同档。 */
private val SentFileChipCornerRadius = 12.dp

/** 文件 chip 之间、以及 chip 与气泡相接的接缝角（设置页分段条目内圆角同档）。 */
private val SentFileChipSeamCorner = 4.dp

/**
 * 文件 chip 的四角：整行当成一条横向的分段条，跟横排图片同一套规则——
 * 最左一个 chip 的左侧（上、下）保持大圆角；中间被夹住的四角全收成接缝小圆角；
 * 最右一个 chip 的右上角保持大圆角（顶边永远算自由边，上方就算有图片行，
 * 收角也只收在图片行自己那一侧），右下角只在下面接了东西时收。
 *
 * FlowRow 会换行，这里只能按列表下标认首尾：只有末行铺满时「最右一个」才真贴在右缘，
 * 文件多到换行且末行没铺满时这一点会不准。
 */
private fun sentFileChipShape(
    index: Int,
    count: Int,
    largeCorner: Dp,
    seamCorner: Dp,
    connectsBelow: Boolean,
): Shape {
    val isFirst = index == 0
    val isLast = index == count - 1
    return RoundedCornerShape(
        topStart = if (isFirst) largeCorner else seamCorner,
        topEnd = if (isLast) largeCorner else seamCorner,
        bottomEnd = if (isLast && !connectsBelow) largeCorner else seamCorner,
        bottomStart = if (isFirst) largeCorner else seamCorner,
    )
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun SentFileReferenceFlow(
    references: List<AgentFileReference>,
    modifier: Modifier = Modifier,
    largeCorner: Dp = SentFileChipCornerRadius,
    seamCorner: Dp = SentFileChipSeamCorner,
    connectsBelow: Boolean = false,
) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        references.forEachIndexed { index, reference ->
            val chipShape = sentFileChipShape(
                index = index,
                count = references.size,
                largeCorner = largeCorner,
                seamCorner = seamCorner,
                connectsBelow = connectsBelow,
            )
            Row(
                modifier = Modifier
                    .height(38.dp)
                    .widthIn(max = 280.dp)
                    .background(MaterialTheme.colorScheme.surface, chipShape)
                    .border(0.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), chipShape)
                    .padding(horizontal = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = if (reference.kind == AgentFileReferenceKind.Directory) {
                        Icons.Rounded.FolderOpen
                    } else {
                        Icons.Rounded.Description
                    },
                    contentDescription = null,
                    modifier = Modifier.size(EtaDimens.StatusIconSize),
                    tint = MaterialTheme.colorScheme.primary,
                )
                M3Text(
                    text = reference.displayName +
                        if (reference.kind == AgentFileReferenceKind.Directory) "/" else "",
                    style = etaTextStyle(EtaType.Secondary),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

internal class InputPopupPositionProvider(
    private val inputContainerTopPx: Int,
    private val windowHorizontalInsetPx: Int? = null,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        // 官方接口不提供 alignment / popupMargin；带窗口水平内边距时贴窗口末端，否则贴锚点起始。
        val requestedX = if (windowHorizontalInsetPx != null) {
            windowSize.width - popupContentSize.width - windowHorizontalInsetPx
        } else {
            anchorBounds.left
        }
        val maxX = (windowSize.width - popupContentSize.width).coerceAtLeast(0)
        val requestedY = inputContainerTopPx - popupContentSize.height
        val maxY = (windowSize.height - popupContentSize.height).coerceAtLeast(0)
        return IntOffset(
            x = requestedX.coerceIn(0, maxX),
            y = requestedY.coerceIn(0, maxY),
        )
    }
}
