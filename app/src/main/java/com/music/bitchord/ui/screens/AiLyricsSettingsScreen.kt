package com.music.bitchord.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.lyrics.AiLyricsConfig
import com.music.bitchord.data.lyrics.AiLyricsProvider
import com.music.bitchord.data.lyrics.AiLyricsTranslator
import com.music.bitchord.data.lyrics.AiModelInfo
import com.music.bitchord.data.lyrics.KeyTestResult
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.icons.SfIcons
import kotlinx.coroutines.launch

/**
 * Full configuration screen for AI-powered lyrics translation:
 * supports Google Translate (Built-in), Gemini AI Studio API, and any OpenAI-compatible endpoint,
 * including online model fetching, live model search, and API key verification.
 */
@Composable
fun AiLyricsSettingsScreen(
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val provider by AppSettings.aiLyricsProvider.collectAsStateWithLifecycle()
    val savedKey by AppSettings.aiLyricsApiKey.collectAsStateWithLifecycle()
    val savedBaseUrl by AppSettings.aiLyricsBaseUrl.collectAsStateWithLifecycle()
    val savedModel by AppSettings.aiLyricsModel.collectAsStateWithLifecycle()

    var keyInput by remember(savedKey) { mutableStateOf(savedKey) }
    var baseUrlInput by remember(savedBaseUrl) { mutableStateOf(savedBaseUrl) }
    var modelInput by remember(savedModel) { mutableStateOf(savedModel) }
    var showKey by remember { mutableStateOf(false) }

    var testingKey by remember { mutableStateOf(false) }
    var fetchingModels by remember { mutableStateOf(false) }
    var testStatus by remember { mutableStateOf<KeyTestResult?>(null) }
    var models by remember { mutableStateOf<List<AiModelInfo>>(emptyList()) }
    var modelSearch by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    val filteredModels = remember(models, modelSearch) {
        val q = modelSearch.trim()
        if (q.isEmpty()) models else models.filter {
            it.id.contains(q, ignoreCase = true) || it.displayName.contains(q, ignoreCase = true)
        }
    }

    fun currentConfig(): AiLyricsConfig = AiLyricsConfig(
        provider = provider,
        apiKey = keyInput.trim(),
        baseUrl = baseUrlInput.trim().ifBlank { AiLyricsTranslator.DEFAULT_OPENAI_BASE_URL },
        model = modelInput.trim(),
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding),
    ) {
        SettingsPageTitle(stringResource(R.string.ai_lyrics_settings_title))

        SettingsGroup(
            header = stringResource(R.string.ai_lyrics_provider),
            footer = when (provider) {
                AiLyricsProvider.GOOGLE_DEFAULT ->
                    "Uses built-in Google Translate without requiring an API key."
                AiLyricsProvider.GEMINI_AI_STUDIO ->
                    "Connects directly to Google AI Studio (generativelanguage.googleapis.com) using your Gemini API key."
                AiLyricsProvider.OPENAI_COMPATIBLE ->
                    "Connects to OpenAI, OpenRouter, DeepSeek, Groq, or any custom OpenAI-compatible v1 endpoint."
            },
            topSpacing = 0.dp,
        ) {
            AiLyricsProvider.entries.forEachIndexed { index, entry ->
                if (index > 0) RowDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            AppSettings.setAiLyricsProvider(entry)
                            testStatus = null
                            models = emptyList()
                            if (entry == AiLyricsProvider.GEMINI_AI_STUDIO && modelInput.isBlank()) {
                                modelInput = AiLyricsTranslator.DEFAULT_GEMINI_MODEL
                                AppSettings.setAiLyricsModel(modelInput)
                            }
                        }
                        .heightIn(min = 52.dp)
                        .padding(horizontal = ROW_INSET, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = entry.label,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                    if (provider == entry) {
                        Icon(
                            imageVector = SfIcons.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }

        if (provider != AiLyricsProvider.GOOGLE_DEFAULT) {
            SettingsGroup(
                header = "Credentials & Model",
                footer = "Your API key is encrypted at rest in BitChord's AuthStore and never included in cloud backups.",
            ) {
                Column(Modifier.padding(ROW_INSET)) {
                    if (provider == AiLyricsProvider.OPENAI_COMPATIBLE) {
                        Text(
                            text = "Quick presets",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(
                                "OpenAI" to "https://api.openai.com/v1",
                                "OpenRouter" to "https://openrouter.ai/api/v1",
                                "DeepSeek" to "https://api.deepseek.com/v1",
                                "Groq" to "https://api.groq.com/openai/v1",
                            ).forEach { (name, url) ->
                                FilterChip(
                                    selected = baseUrlInput.trimEnd('/') == url,
                                    onClick = {
                                        baseUrlInput = url
                                        AppSettings.setAiLyricsBaseUrl(url)
                                    },
                                    label = { Text(name) },
                                )
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(
                            value = baseUrlInput,
                            onValueChange = {
                                baseUrlInput = it
                                AppSettings.setAiLyricsBaseUrl(it)
                            },
                            label = { Text(stringResource(R.string.ai_lyrics_base_url)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(10.dp))
                    }

                    OutlinedTextField(
                        value = keyInput,
                        onValueChange = {
                            keyInput = it
                            AppSettings.setAiLyricsApiKey(it)
                            testStatus = null
                        },
                        label = { Text(stringResource(R.string.ai_lyrics_api_key)) },
                        singleLine = true,
                        visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            Text(
                                text = if (showKey) "Hide" else "Show",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .clickable { showKey = !showKey }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = modelInput,
                        onValueChange = {
                            modelInput = it
                            AppSettings.setAiLyricsModel(it)
                        },
                        label = { Text(stringResource(R.string.ai_lyrics_model)) },
                        placeholder = {
                            Text(
                                if (provider == AiLyricsProvider.GEMINI_AI_STUDIO) {
                                    "gemini-2.5-flash"
                                } else {
                                    "gpt-4o-mini"
                                },
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            onClick = {
                                scope.launch {
                                    testingKey = true
                                    testStatus = null
                                    AppSettings.setAiLyricsApiKey(keyInput)
                                    AppSettings.setAiLyricsBaseUrl(baseUrlInput)
                                    val result = AiLyricsTranslator.testKey(currentConfig())
                                    testStatus = result
                                    if (result is KeyTestResult.Success) {
                                        AiLyricsTranslator.fetchModels(currentConfig())
                                            .onSuccess { fetched ->
                                                models = fetched
                                                if (modelInput.isBlank() && fetched.isNotEmpty()) {
                                                    modelInput = fetched.first().id
                                                    AppSettings.setAiLyricsModel(modelInput)
                                                }
                                            }
                                    }
                                    testingKey = false
                                }
                            },
                            enabled = !testingKey && !fetchingModels && keyInput.isNotBlank(),
                            modifier = Modifier.weight(1f),
                        ) {
                            if (testingKey) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                                Spacer(Modifier.width(8.dp))
                            }
                            Text(stringResource(R.string.ai_lyrics_test_key))
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    fetchingModels = true
                                    testStatus = null
                                    AppSettings.setAiLyricsApiKey(keyInput)
                                    AppSettings.setAiLyricsBaseUrl(baseUrlInput)
                                    AiLyricsTranslator.fetchModels(currentConfig())
                                        .onSuccess { fetched ->
                                            models = fetched
                                            testStatus = KeyTestResult.Success(
                                                fetched.size,
                                                "Loaded ${fetched.size} online models",
                                            )
                                        }
                                        .onFailure { err ->
                                            testStatus = KeyTestResult.Failure(
                                                err.message ?: "Could not fetch models",
                                            )
                                        }
                                    fetchingModels = false
                                }
                            },
                            enabled = !testingKey && !fetchingModels && keyInput.isNotBlank(),
                            modifier = Modifier.weight(1f),
                        ) {
                            if (fetchingModels) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                )
                                Spacer(Modifier.width(8.dp))
                            }
                            Text(stringResource(R.string.ai_lyrics_fetch_models))
                        }
                    }

                    testStatus?.let { status ->
                        Spacer(Modifier.height(10.dp))
                        val isOk = status is KeyTestResult.Success
                        val message = when (status) {
                            is KeyTestResult.Success -> status.message
                            is KeyTestResult.Failure -> status.error
                        }
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = if (isOk) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }

            if (models.isNotEmpty()) {
                SettingsGroup(header = "Available Online Models (${models.size})") {
                    Column(Modifier.padding(horizontal = ROW_INSET, vertical = 10.dp)) {
                        OutlinedTextField(
                            value = modelSearch,
                            onValueChange = { modelSearch = it },
                            label = { Text(stringResource(R.string.ai_lyrics_search_models)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    filteredModels.take(80).forEach { model ->
                        RowDivider()
                        val selected = modelInput == model.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    modelInput = model.id
                                    AppSettings.setAiLyricsModel(model.id)
                                }
                                .padding(horizontal = ROW_INSET, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = model.displayName,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = model.id,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (selected) {
                                Spacer(Modifier.width(8.dp))
                                Icon(
                                    imageVector = SfIcons.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(32.dp))
    }
}
