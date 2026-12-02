package me.azraftaohid.usagehook.ui.webhooks

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.azraftaohid.usagehook.R
import me.azraftaohid.usagehook.data.CustomHeader
import me.azraftaohid.usagehook.data.UrlValidator
import me.azraftaohid.usagehook.data.ValidationResult
import me.azraftaohid.usagehook.data.WebhookEndpoint

private val CustomHeadersSaver = listSaver<List<CustomHeader>, String>(
    save = { headers ->
        headers.flatMap { listOf(it.name, it.value) }
    },
    restore = { flat ->
        flat.chunked(2).mapNotNull { pair ->
            if (pair.size == 2) CustomHeader(name = pair[0], value = pair[1]) else null
        }
    }
)

internal fun shouldShowCleartextHttpWarning(
    editingWebhookUrl: String?,
    currentUrl: String
): Boolean {
    if (!UrlValidator.isCleartextHttp(currentUrl)) return false
    return editingWebhookUrl == null || currentUrl.trim() != editingWebhookUrl.trim()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebhookEditorSheet(
    editingWebhook: WebhookEndpoint?,
    onSave: (
        id: String?,
        name: String,
        url: String,
        headers: List<CustomHeader>,
        enabled: Boolean
    ) -> ValidationResult,
    onDismiss: () -> Unit
) {
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )
    val sheetKey = editingWebhook?.id ?: "__new__"

    var name by rememberSaveable(sheetKey) { mutableStateOf(editingWebhook?.name.orEmpty()) }
    var url by rememberSaveable(sheetKey) { mutableStateOf(editingWebhook?.url.orEmpty()) }
    var enabled by rememberSaveable(sheetKey) { mutableStateOf(editingWebhook?.enabled ?: true) }
    var headers by rememberSaveable(sheetKey, stateSaver = CustomHeadersSaver) {
        mutableStateOf(editingWebhook?.headers.orEmpty())
    }

    var newHeaderName by rememberSaveable(sheetKey) { mutableStateOf("") }
    val newHeaderValueState = key(sheetKey) { rememberTextFieldState() }
    var nameError by rememberSaveable(sheetKey) { mutableStateOf<String?>(null) }
    var urlError by rememberSaveable(sheetKey) { mutableStateOf<String?>(null) }
    var headerError by rememberSaveable(sheetKey) { mutableStateOf<String?>(null) }

    LaunchedEffect(newHeaderValueState.text) {
        if (headerError != null) {
            headerError = null
        }
    }

    val showCleartextHttpWarning = shouldShowCleartextHttpWarning(
        editingWebhookUrl = editingWebhook?.url,
        currentUrl = url
    )
    val showWatermarkResetNotice = editingWebhook != null &&
        editingWebhook.lastFinalizedDate != null &&
        url.trim() != editingWebhook.url

    fun tryAddHeader(): Boolean {
        val candidate = CustomHeader(
            name = newHeaderName.trim(),
            value = newHeaderValueState.text.toString().trim()
        )
        return when (val result = UrlValidator.validateCustomHeader(candidate, headers)) {
            ValidationResult.Valid -> {
                headers = headers + candidate
                newHeaderName = ""
                newHeaderValueState.clearText()
                headerError = null
                true
            }
            is ValidationResult.Invalid -> {
                headerError = result.reason
                false
            }
        }
    }

    fun submitSave() {
        val nameResult = UrlValidator.validateWebhookName(name)
        val urlResult = UrlValidator.validateWebhookUrl(url)
        nameError = (nameResult as? ValidationResult.Invalid)?.reason
        urlError = (urlResult as? ValidationResult.Invalid)?.reason

        val rawHeaderValue = newHeaderValueState.text.toString()
        var finalHeaders = headers
        if (newHeaderName.isNotBlank() || rawHeaderValue.isNotBlank()) {
            val pending = CustomHeader(
                name = newHeaderName.trim(),
                value = rawHeaderValue.trim()
            )
            when (val headerResult = UrlValidator.validateCustomHeader(pending, headers)) {
                ValidationResult.Valid -> {
                    finalHeaders = headers + pending
                    headers = finalHeaders
                    newHeaderName = ""
                    newHeaderValueState.clearText()
                    headerError = null
                }
                is ValidationResult.Invalid -> {
                    headerError = headerResult.reason
                    return
                }
            }
        }

        if (nameResult !is ValidationResult.Valid || urlResult !is ValidationResult.Valid) {
            return
        }

        when (val saveResult = onSave(editingWebhook?.id, name, url, finalHeaders, enabled)) {
            ValidationResult.Valid -> onDismiss()
            is ValidationResult.Invalid -> {
                urlError = saveResult.reason
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(
                        if (editingWebhook == null) {
                            R.string.webhook_editor_add_title
                        } else {
                            R.string.webhook_editor_edit_title
                        }
                    ),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("editor_close_button")
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_close),
                        contentDescription = stringResource(R.string.cd_close)
                    )
                }
            }

            OutlinedTextField(
                value = name,
                onValueChange = {
                    name = it
                    nameError = null
                },
                label = { Text(stringResource(R.string.webhook_name_label)) },
                placeholder = { Text(stringResource(R.string.webhook_name_placeholder)) },
                singleLine = true,
                isError = nameError != null,
                supportingText = nameError?.let { msg -> { Text(msg) } },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("editor_webhook_name_input")
            )

            OutlinedTextField(
                value = url,
                onValueChange = {
                    url = it
                    urlError = null
                },
                label = { Text(stringResource(R.string.webhook_url_label)) },
                placeholder = { Text(stringResource(R.string.webhook_url_placeholder)) },
                singleLine = true,
                isError = urlError != null,
                supportingText = urlError?.let { msg -> { Text(msg) } },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(onDone = { submitSave() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("editor_webhook_url_input")
            )

            AnimatedVisibility(
                visible = showCleartextHttpWarning,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    border = BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.tertiary.copy(alpha = 0.35f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("editor_cleartext_http_warning")
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_warning),
                            contentDescription = stringResource(R.string.cd_warning_icon),
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .size(18.dp)
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = stringResource(R.string.webhook_http_warning_title),
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = stringResource(R.string.webhook_http_warning_body),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = showWatermarkResetNotice,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                Text(
                    text = stringResource(R.string.webhook_url_changed_watermark_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.webhook_enabled_title),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.webhook_enabled_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = { enabled = it },
                    modifier = Modifier.testTag("editor_webhook_enabled_switch")
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.webhook_headers_section_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "${headers.size}/${UrlValidator.MAX_CUSTOM_HEADERS}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Text(
                text = stringResource(R.string.webhook_headers_section_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (headers.isEmpty()) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.webhook_headers_empty_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    headers.forEachIndexed { index, header ->
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = header.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = UrlValidator.maskHeaderValue(header.value),
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = FontFamily.Monospace
                                        ),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        headers = headers.toMutableList().apply { removeAt(index) }
                                        headerError = null
                                    },
                                    modifier = Modifier.testTag("editor_delete_header_${header.name}")
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_delete),
                                        contentDescription = stringResource(
                                            R.string.cd_delete_header,
                                            header.name
                                        ),
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (headers.size < UrlValidator.MAX_CUSTOM_HEADERS) {
                OutlinedTextField(
                    value = newHeaderName,
                    onValueChange = {
                        newHeaderName = it
                        headerError = null
                    },
                    label = { Text(stringResource(R.string.header_name_label)) },
                    placeholder = { Text(stringResource(R.string.header_name_placeholder)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Ascii,
                        imeAction = ImeAction.Next
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("editor_header_name_input")
                )

                OutlinedSecureTextField(
                    state = newHeaderValueState,
                    label = { Text(stringResource(R.string.header_value_label)) },
                    placeholder = { Text(stringResource(R.string.header_value_placeholder)) },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done
                    ),
                    onKeyboardAction = { tryAddHeader() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("editor_header_value_input")
                )

                if (headerError != null) {
                    Text(
                        text = headerError.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                OutlinedButton(
                    onClick = { tryAddHeader() },
                    enabled = newHeaderName.isNotBlank() && newHeaderValueState.text.isNotBlank(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("editor_add_header_button")
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_add),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.action_add_header))
                }
            } else {
                Text(
                    text = stringResource(R.string.headers_limit_reached),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("editor_cancel_button")
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = { submitSave() },
                    modifier = Modifier.testTag("editor_save_button")
                ) {
                    Text(stringResource(R.string.action_save))
                }
            }
        }
    }
}
