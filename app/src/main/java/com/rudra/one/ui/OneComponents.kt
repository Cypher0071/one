package com.rudra.one.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rudra.one.KeepAwakeUiState
import com.rudra.one.R
import com.rudra.one.timeout.KeepAwake
import com.rudra.one.timeout.KeepAwakeEngine
import com.rudra.one.update.ReleaseInfo

internal object OneTokens {
    val Bg = Color(0xFF0D0D0D)
    val Surface = Color(0xFF161616)
    val SurfaceElevated = Color(0xFF202020)
    val SurfaceAccent = Color(0xFF141D17)
    val SurfaceAccentPill = Color(0xFF1A281E)
    val SurfaceWarning = Color(0xFF211B13)
    val SurfaceWarningButton = Color(0xFF2C2316)

    val Border = Color(0xFF242424)
    val BorderSubtle = Color(0xFF2E2E2E)
    val BorderStrong = Color(0xFF3A3A3A)
    val BorderAccent = Color(0xFF2A4532)
    val BorderWarning = Color(0xFF4A3921)
    val Divider = Color(0xFF222222)

    val TextPrimary = Color(0xFFF5F5F5)
    val TextMutedLight = Color(0xFFC8C8C8)
    val TextSecondary = Color(0xFF9A9A9A)
    val TextTertiary = Color(0xFF6F6F6F)
    val InkOnLight = Color(0xFF0D0D0D)

    val Accent = Color(0xFF59C173)
    val Warning = Color(0xFFE5A048)

    val JosefinSans = FontFamily(
        Font(R.font.josefin_sans_light, FontWeight.Light),
        Font(R.font.josefin_sans_medium, FontWeight.Medium)
    )
    val WorkSans = FontFamily(
        Font(R.font.work_sans_regular, FontWeight.Normal),
        Font(R.font.work_sans_semibold, FontWeight.SemiBold)
    )

    val HeroShape = RoundedCornerShape(20.dp)
    val CardShape = RoundedCornerShape(16.dp)
    val ControlShape = RoundedCornerShape(12.dp)
    val PillShape = RoundedCornerShape(999.dp)

    val EaseOut = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)
    const val MotionDurationMs = 220
    val ExpandSpec = tween<IntSize>(durationMillis = MotionDurationMs, easing = EaseOut)
    val ColorSpec = tween<Color>(durationMillis = MotionDurationMs, easing = EaseOut)
    val FloatSpec = tween<Float>(durationMillis = MotionDurationMs, easing = EaseOut)

    val ColorScheme = darkColorScheme(
        primary = TextPrimary,
        onPrimary = InkOnLight,
        secondary = Accent,
        onSecondary = InkOnLight,
        background = Bg,
        onBackground = TextPrimary,
        surface = Surface,
        onSurface = TextPrimary,
        surfaceVariant = SurfaceElevated,
        onSurfaceVariant = TextSecondary,
        outline = Border,
        outlineVariant = Divider
    )

    fun textStyle(
        size: TextUnit,
        weight: FontWeight = FontWeight.Normal,
        color: Color = TextPrimary,
        lineHeight: TextUnit = TextUnit.Unspecified,
        letterSpacing: TextUnit = 0.sp,
        tabular: Boolean = false
    ): TextStyle = TextStyle(
        fontFamily = WorkSans,
        fontWeight = weight,
        fontSize = size,
        color = color,
        lineHeight = lineHeight,
        letterSpacing = letterSpacing,
        fontFeatureSettings = if (tabular) "tnum" else null
    )
}

internal data class SetupPermissionItem(
    @DrawableRes val iconRes: Int,
    val title: String,
    val missingHint: String,
    val isGranted: Boolean,
    val onGrantClick: () -> Unit
)

@Composable
internal fun OneHeader(
    missingCount: Int,
    onStatusClick: () -> Unit
) {
    val allReady = missingCount == 0
    val pillBg by animateColorAsState(
        targetValue = if (allReady) OneTokens.SurfaceAccent else OneTokens.SurfaceWarning,
        animationSpec = OneTokens.ColorSpec,
        label = "headerPillBg"
    )
    val pillBorder by animateColorAsState(
        targetValue = if (allReady) OneTokens.BorderAccent else OneTokens.BorderWarning,
        animationSpec = OneTokens.ColorSpec,
        label = "headerPillBorder"
    )
    val accentColor by animateColorAsState(
        targetValue = if (allReady) OneTokens.Accent else OneTokens.Warning,
        animationSpec = OneTokens.ColorSpec,
        label = "headerPillTint"
    )
    val label = if (allReady) {
        stringResource(R.string.header_status_ready)
    } else {
        pluralStringResource(R.plurals.header_status_left, missingCount, missingCount)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp, bottom = 20.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(R.string.app_name),
            style = TextStyle(
                fontFamily = OneTokens.JosefinSans,
                fontWeight = FontWeight.Medium,
                fontSize = 36.sp,
                lineHeight = 40.sp,
                letterSpacing = (-0.5).sp,
                color = OneTokens.TextPrimary
            ),
            modifier = Modifier.semantics { heading() }
        )

        Box(
            modifier = Modifier
                .heightIn(min = 44.dp)
                .clip(OneTokens.PillShape)
                .clickable(
                    role = Role.Button,
                    onClickLabel = if (allReady) {
                        stringResource(R.string.permissions_section_title)
                    } else {
                        label
                    },
                    onClick = onStatusClick
                )
                .padding(horizontal = 2.dp),
            contentAlignment = Alignment.Center
        ) {
            StatusDotPill(
                text = label,
                dotColor = accentColor,
                textColor = accentColor,
                containerColor = pillBg,
                borderColor = pillBorder,
                tabular = !allReady
            )
        }
    }
}

@Composable
internal fun UpdateBannerCard(
    release: ReleaseInfo,
    currentVersion: String,
    onDownloadClick: () -> Unit,
    onLaterClick: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = OneTokens.HeroShape,
        color = OneTokens.SurfaceAccent,
        border = BorderStroke(1.dp, OneTokens.BorderAccent)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_ui_download),
                    contentDescription = null,
                    tint = OneTokens.Accent,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = stringResource(R.string.update_card_title),
                    style = OneTokens.textStyle(
                        size = 15.sp,
                        weight = FontWeight.SemiBold,
                        color = OneTokens.TextPrimary
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 10.dp)
                )
                Surface(
                    shape = OneTokens.PillShape,
                    color = OneTokens.SurfaceAccentPill,
                    border = BorderStroke(1.dp, OneTokens.BorderAccent)
                ) {
                    Text(
                        text = stringResource(R.string.update_version_badge, release.versionName),
                        style = OneTokens.textStyle(
                            size = 12.sp,
                            weight = FontWeight.SemiBold,
                            color = OneTokens.Accent,
                            tabular = true
                        ),
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.update_installed_version, currentVersion),
                style = OneTokens.textStyle(
                    size = 13.sp,
                    color = OneTokens.TextSecondary,
                    tabular = true
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            val notes = release.releaseNotes.trim()
            if (notes.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = notes,
                    style = OneTokens.textStyle(
                        size = 13.sp,
                        color = OneTokens.TextMutedLight,
                        lineHeight = 19.sp
                    ),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onDownloadClick,
                    shape = OneTokens.ControlShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = OneTokens.TextPrimary,
                        contentColor = OneTokens.InkOnLight
                    ),
                    elevation = null,
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                ) {
                    Text(
                        text = stringResource(
                            if (release.isDirectApk) R.string.update_btn_download else R.string.update_btn_view_release
                        ),
                        style = OneTokens.textStyle(
                            size = 14.sp,
                            weight = FontWeight.SemiBold,
                            color = OneTokens.InkOnLight
                        ),
                        maxLines = 1,
                        softWrap = false
                    )
                }

                OutlinedButton(
                    onClick = onLaterClick,
                    shape = OneTokens.ControlShape,
                    border = BorderStroke(1.dp, OneTokens.BorderAccent),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = Color.Transparent,
                        contentColor = OneTokens.TextSecondary
                    ),
                    contentPadding = PaddingValues(horizontal = 18.dp),
                    modifier = Modifier.height(44.dp)
                ) {
                    Text(
                        text = stringResource(R.string.update_btn_later),
                        style = OneTokens.textStyle(
                            size = 14.sp,
                            weight = FontWeight.SemiBold,
                            color = OneTokens.TextSecondary
                        ),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

@Composable
internal fun KeepAwakeHeroCard(
    state: KeepAwakeUiState,
    showExactAlarmHint: Boolean,
    onToggleClick: () -> Unit,
    onRestoreClick: () -> Unit,
    onResetTimeoutClick: () -> Unit,
    onOverlayClick: () -> Unit,
    onWriteSettingsClick: () -> Unit,
    onAddTileClick: () -> Unit
) {
    val containerColor by animateColorAsState(
        targetValue = if (state.active) OneTokens.SurfaceAccent else OneTokens.Surface,
        animationSpec = OneTokens.ColorSpec,
        label = "keepAwakeBg"
    )
    val borderColor by animateColorAsState(
        targetValue = if (state.active) OneTokens.BorderAccent else OneTokens.Border,
        animationSpec = OneTokens.ColorSpec,
        label = "keepAwakeBorder"
    )
    val iconTint by animateColorAsState(
        targetValue = if (state.active) OneTokens.Accent else OneTokens.TextPrimary,
        animationSpec = OneTokens.ColorSpec,
        label = "keepAwakeIcon"
    )
    val statusLabel = if (state.active) {
        stringResource(R.string.keep_awake_status_active, state.endTime)
    } else {
        stringResource(
            R.string.keep_awake_status_inactive,
            state.systemTimeoutMs?.let { KeepAwake.formatTimeout(it) } ?: "?"
        )
    }
    val addTileCd = stringResource(R.string.keep_awake_add_tile_cd)
    val isStuckAt30m = !state.active &&
        state.restorePendingMs == null &&
        state.systemTimeoutMs == KeepAwakeEngine.DEFAULT_TARGET_TIMEOUT_MS
    val hasWarning = state.restorePendingMs != null || (state.active && !state.serviceRunning) || isStuckAt30m
    val hasHint = showExactAlarmHint

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(animationSpec = OneTokens.ExpandSpec),
        shape = OneTokens.HeroShape,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_screen_timeout),
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = stringResource(R.string.keep_awake_card_title),
                    style = OneTokens.textStyle(
                        size = 18.sp,
                        weight = FontWeight.SemiBold,
                        color = OneTokens.TextPrimary
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 10.dp)
                )
                StatusDotPill(
                    text = statusLabel,
                    dotColor = if (state.active) OneTokens.Accent else OneTokens.TextSecondary,
                    textColor = if (state.active) OneTokens.Accent else OneTokens.TextSecondary,
                    containerColor = if (state.active) OneTokens.SurfaceAccentPill else OneTokens.SurfaceElevated,
                    borderColor = if (state.active) OneTokens.BorderAccent else OneTokens.BorderSubtle,
                    tabular = true
                )
            }

            if (state.restorePendingMs != null) {
                Spacer(modifier = Modifier.height(14.dp))
                WarningBannerRow(
                    message = stringResource(
                        R.string.keep_awake_restore_pending,
                        KeepAwake.formatTimeout(state.restorePendingMs)
                    ),
                    actionLabel = stringResource(R.string.keep_awake_btn_restore),
                    onActionClick = onRestoreClick
                )
            } else if (state.active && !state.serviceRunning) {
                Spacer(modifier = Modifier.height(14.dp))
                WarningBannerRow(
                    message = stringResource(R.string.keep_awake_service_missing),
                    actionLabel = null,
                    onActionClick = null
                )
            } else if (isStuckAt30m) {
                Spacer(modifier = Modifier.height(14.dp))
                WarningBannerRow(
                    message = stringResource(R.string.keep_awake_stuck_30m),
                    actionLabel = if (state.canWriteSettings) {
                        stringResource(R.string.keep_awake_btn_reset_30s)
                    } else {
                        null
                    },
                    onActionClick = if (state.canWriteSettings) onResetTimeoutClick else null
                )
            }

            if (hasHint) {
                Spacer(modifier = Modifier.height(if (hasWarning) 10.dp else 12.dp))
                Text(
                    text = stringResource(R.string.keep_awake_exact_alarm_hint),
                    style = OneTokens.textStyle(
                        size = 12.sp,
                        color = OneTokens.TextSecondary,
                        lineHeight = 17.sp
                    ),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.height(if (hasWarning || hasHint) 16.dp else 20.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (state.active) {
                    OutlinedButton(
                        onClick = onToggleClick,
                        shape = OneTokens.ControlShape,
                        border = BorderStroke(1.dp, OneTokens.BorderStrong),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = OneTokens.SurfaceElevated,
                            contentColor = OneTokens.TextPrimary
                        ),
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.keep_awake_btn_stop),
                            style = OneTokens.textStyle(
                                size = 15.sp,
                                weight = FontWeight.SemiBold,
                                color = OneTokens.TextPrimary
                            ),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                } else {
                    Button(
                        onClick = onToggleClick,
                        shape = OneTokens.ControlShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = OneTokens.TextPrimary,
                            contentColor = OneTokens.InkOnLight
                        ),
                        elevation = null,
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.keep_awake_btn_start),
                            style = OneTokens.textStyle(
                                size = 15.sp,
                                weight = FontWeight.SemiBold,
                                color = OneTokens.InkOnLight
                            ),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                OutlinedButton(
                    onClick = onAddTileClick,
                    shape = OneTokens.ControlShape,
                    border = BorderStroke(1.dp, OneTokens.BorderSubtle),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = OneTokens.SurfaceElevated,
                        contentColor = OneTokens.TextPrimary
                    ),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    modifier = Modifier
                        .height(48.dp)
                        .semantics { contentDescription = addTileCd }
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_ui_tile),
                        contentDescription = null,
                        tint = OneTokens.TextPrimary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(7.dp))
                    Text(
                        text = stringResource(R.string.keep_awake_btn_add_tile),
                        style = OneTokens.textStyle(
                            size = 14.sp,
                            weight = FontWeight.SemiBold,
                            color = OneTokens.TextPrimary
                        ),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
            HorizontalDivider(thickness = 1.dp, color = OneTokens.Divider)
            Spacer(modifier = Modifier.height(4.dp))

            HoldModeRow(
                iconRes = R.drawable.ic_ui_layers,
                title = stringResource(R.string.keep_awake_overlay_title),
                tag = stringResource(R.string.keep_awake_tag_recommended),
                granted = state.canDrawOverlays,
                quietWhenMissing = false,
                emphasizeAllow = !state.canDrawOverlays,
                onClick = onOverlayClick
            )
            HorizontalDivider(
                thickness = 1.dp,
                color = OneTokens.Divider,
                modifier = Modifier.padding(start = 30.dp)
            )
            HoldModeRow(
                iconRes = R.drawable.ic_ui_sliders,
                title = stringResource(R.string.keep_awake_write_title),
                tag = stringResource(R.string.keep_awake_tag_fallback),
                granted = state.canWriteSettings,
                quietWhenMissing = state.canDrawOverlays,
                emphasizeAllow = false,
                onClick = onWriteSettingsClick
            )
        }
    }
}

@Composable
private fun WarningBannerRow(
    message: String,
    actionLabel: String?,
    onActionClick: (() -> Unit)?
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = OneTokens.ControlShape,
        color = OneTokens.SurfaceWarning,
        border = BorderStroke(1.dp, OneTokens.BorderWarning)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = 12.dp,
                    end = if (actionLabel != null && onActionClick != null) 8.dp else 12.dp,
                    top = if (actionLabel != null && onActionClick != null) 4.dp else 10.dp,
                    bottom = if (actionLabel != null && onActionClick != null) 4.dp else 10.dp
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = message,
                style = OneTokens.textStyle(
                    size = 12.sp,
                    color = OneTokens.Warning,
                    lineHeight = 17.sp,
                    tabular = true
                ),
                modifier = Modifier.weight(1f)
            )
            if (actionLabel != null && onActionClick != null) {
                Box(
                    modifier = Modifier
                        .heightIn(min = 44.dp)
                        .clip(OneTokens.PillShape)
                        .clickable(role = Role.Button, onClick = onActionClick),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        shape = OneTokens.PillShape,
                        color = OneTokens.SurfaceWarningButton,
                        border = BorderStroke(1.dp, OneTokens.BorderWarning)
                    ) {
                        Text(
                            text = actionLabel,
                            style = OneTokens.textStyle(
                                size = 12.sp,
                                weight = FontWeight.SemiBold,
                                color = OneTokens.Warning,
                                tabular = true
                            ),
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HoldModeRow(
    @DrawableRes iconRes: Int,
    title: String,
    tag: String,
    granted: Boolean,
    quietWhenMissing: Boolean,
    emphasizeAllow: Boolean,
    onClick: () -> Unit
) {
    val iconColor = when {
        granted -> OneTokens.TextSecondary
        quietWhenMissing -> OneTokens.TextSecondary
        else -> OneTokens.TextPrimary
    }
    val titleColor = when {
        granted -> OneTokens.TextMutedLight
        quietWhenMissing -> OneTokens.TextSecondary
        else -> OneTokens.TextPrimary
    }
    val rowModifier = if (!granted) {
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(OneTokens.ControlShape)
            .clickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.action_allow),
                onClick = onClick
            )
            .padding(vertical = 8.dp)
    } else {
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(vertical = 8.dp)
    }

    Row(
        modifier = rowModifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = iconColor,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        FlowRow(
            modifier = Modifier
                .weight(1f)
                .padding(end = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            Text(
                text = title,
                style = OneTokens.textStyle(
                    size = 14.sp,
                    weight = if (!granted && !quietWhenMissing) FontWeight.SemiBold else FontWeight.Normal,
                    color = titleColor
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = tag,
                style = OneTokens.textStyle(
                    size = 12.sp,
                    color = OneTokens.TextSecondary
                ),
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.align(Alignment.CenterVertically)
            )
        }

        if (granted) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painter = painterResource(R.drawable.ic_ui_check),
                    contentDescription = stringResource(R.string.cd_granted),
                    tint = OneTokens.Accent,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.keep_awake_mode_on),
                    style = OneTokens.textStyle(
                        size = 13.sp,
                        weight = FontWeight.SemiBold,
                        color = OneTokens.Accent
                    ),
                    maxLines = 1,
                    softWrap = false
                )
            }
        } else if (quietWhenMissing) {
            Text(
                text = stringResource(R.string.keep_awake_mode_off),
                style = OneTokens.textStyle(
                    size = 13.sp,
                    color = OneTokens.TextSecondary
                ),
                maxLines = 1,
                softWrap = false
            )
        } else {
            AllowPill(emphasized = emphasizeAllow)
        }
    }
}

@Composable
internal fun PermissionsSectionCard(
    items: List<SetupPermissionItem>,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    modifier: Modifier = Modifier
) {
    val totalCount = items.size
    val grantedCount = items.count { it.isGranted }
    val allGranted = grantedCount == totalCount
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = OneTokens.FloatSpec,
        label = "permissionsChevron"
    )
    val stateDesc = stringResource(if (expanded) R.string.state_expanded else R.string.state_collapsed)
    val clickLabel = stringResource(if (expanded) R.string.action_collapse else R.string.action_expand)

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(animationSpec = OneTokens.ExpandSpec),
        shape = OneTokens.CardShape,
        color = OneTokens.Surface,
        border = BorderStroke(1.dp, OneTokens.Border)
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = clickLabel,
                        onClick = onToggleExpanded
                    )
                    .semantics { stateDescription = stateDesc }
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.permissions_section_title),
                    style = OneTokens.textStyle(
                        size = 15.sp,
                        weight = FontWeight.SemiBold,
                        color = OneTokens.TextPrimary
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.width(10.dp))
                Surface(
                    shape = OneTokens.PillShape,
                    color = if (allGranted) OneTokens.SurfaceAccent else OneTokens.SurfaceWarning,
                    border = BorderStroke(
                        1.dp,
                        if (allGranted) OneTokens.BorderAccent else OneTokens.BorderWarning
                    )
                ) {
                    Text(
                        text = stringResource(R.string.permissions_count, grantedCount, totalCount),
                        style = OneTokens.textStyle(
                            size = 12.sp,
                            weight = FontWeight.SemiBold,
                            color = if (allGranted) OneTokens.Accent else OneTokens.Warning,
                            tabular = true
                        ),
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                Icon(
                    painter = painterResource(R.drawable.ic_ui_chevron),
                    contentDescription = null,
                    tint = OneTokens.TextSecondary,
                    modifier = Modifier
                        .size(18.dp)
                        .graphicsLayer { rotationZ = chevronRotation }
                )
            }

            if (expanded) {
                HorizontalDivider(thickness = 1.dp, color = OneTokens.Divider)
                items.forEachIndexed { index, item ->
                    SetupPermissionRow(item = item)
                    if (index < items.lastIndex) {
                        HorizontalDivider(
                            thickness = 1.dp,
                            color = OneTokens.Divider,
                            modifier = Modifier.padding(start = 52.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SetupPermissionRow(item: SetupPermissionItem) {
    val rowModifier = if (!item.isGranted) {
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.action_allow),
                onClick = item.onGrantClick
            )
            .padding(horizontal = 18.dp, vertical = 10.dp)
    } else {
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(horizontal = 18.dp, vertical = 10.dp)
    }

    Row(
        modifier = rowModifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painter = painterResource(item.iconRes),
            contentDescription = null,
            tint = if (item.isGranted) OneTokens.TextSecondary else OneTokens.TextPrimary,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
            Text(
                text = item.title,
                style = OneTokens.textStyle(
                    size = 15.sp,
                    weight = if (item.isGranted) FontWeight.Normal else FontWeight.SemiBold,
                    color = if (item.isGranted) OneTokens.TextMutedLight else OneTokens.TextPrimary
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!item.isGranted) {
                Spacer(modifier = Modifier.height(1.dp))
                Text(
                    text = item.missingHint,
                    style = OneTokens.textStyle(
                        size = 12.sp,
                        color = OneTokens.TextSecondary
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (item.isGranted) {
            Icon(
                painter = painterResource(R.drawable.ic_ui_check),
                contentDescription = stringResource(R.string.cd_granted),
                tint = OneTokens.Accent,
                modifier = Modifier.size(18.dp)
            )
        } else {
            AllowPill(emphasized = true)
        }
    }
}

@Composable
internal fun GuideAndAppCard(
    guideExpanded: Boolean,
    onToggleGuide: () -> Unit,
    currentVersion: String,
    isCheckingUpdate: Boolean,
    updateStatusText: String?,
    highlightUpdateStatus: Boolean,
    onCheckUpdateClick: () -> Unit
) {
    val chevronRotation by animateFloatAsState(
        targetValue = if (guideExpanded) 180f else 0f,
        animationSpec = OneTokens.FloatSpec,
        label = "guideChevron"
    )
    val stateDesc = stringResource(if (guideExpanded) R.string.state_expanded else R.string.state_collapsed)
    val clickLabel = stringResource(if (guideExpanded) R.string.action_collapse else R.string.action_expand)

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(animationSpec = OneTokens.ExpandSpec),
        shape = OneTokens.CardShape,
        color = OneTokens.Surface,
        border = BorderStroke(1.dp, OneTokens.Border)
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = clickLabel,
                        onClick = onToggleGuide
                    )
                    .semantics { stateDescription = stateDesc }
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.guide_section_title),
                    style = OneTokens.textStyle(
                        size = 15.sp,
                        weight = FontWeight.Normal,
                        color = OneTokens.TextPrimary
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    painter = painterResource(R.drawable.ic_ui_chevron),
                    contentDescription = null,
                    tint = OneTokens.TextSecondary,
                    modifier = Modifier
                        .size(18.dp)
                        .graphicsLayer { rotationZ = chevronRotation }
                )
            }

            if (guideExpanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 18.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    GuideStepRow(number = "1.", text = stringResource(R.string.guide_step_1))
                    GuideStepRow(number = "2.", text = stringResource(R.string.guide_step_2))
                }
            }

            HorizontalDivider(thickness = 1.dp, color = OneTokens.Divider)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(start = 18.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.update_footer_version, currentVersion),
                        style = OneTokens.textStyle(
                            size = 14.sp,
                            weight = FontWeight.Normal,
                            color = OneTokens.TextPrimary,
                            tabular = true
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!updateStatusText.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = updateStatusText,
                            style = OneTokens.textStyle(
                                size = 12.sp,
                                color = if (highlightUpdateStatus) OneTokens.Accent else OneTokens.TextSecondary,
                                lineHeight = 16.sp,
                                tabular = true
                            ),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .heightIn(min = 44.dp)
                        .clip(OneTokens.ControlShape)
                        .clickable(
                            enabled = !isCheckingUpdate,
                            role = Role.Button,
                            onClick = onCheckUpdateClick
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        modifier = Modifier.height(36.dp),
                        shape = OneTokens.ControlShape,
                        color = Color.Transparent,
                        border = BorderStroke(1.dp, OneTokens.BorderSubtle)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            if (isCheckingUpdate) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 1.5.dp,
                                    color = OneTokens.TextSecondary
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.update_btn_checking),
                                    style = OneTokens.textStyle(
                                        size = 13.sp,
                                        weight = FontWeight.SemiBold,
                                        color = OneTokens.TextSecondary
                                    ),
                                    maxLines = 1,
                                    softWrap = false
                                )
                            } else {
                                Text(
                                    text = stringResource(R.string.update_btn_check),
                                    style = OneTokens.textStyle(
                                        size = 13.sp,
                                        weight = FontWeight.SemiBold,
                                        color = OneTokens.TextPrimary
                                    ),
                                    maxLines = 1,
                                    softWrap = false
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
private fun GuideStepRow(
    number: String,
    text: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = number,
            style = OneTokens.textStyle(
                size = 13.sp,
                color = OneTokens.TextSecondary,
                lineHeight = 19.sp,
                tabular = true
            ),
            modifier = Modifier.width(18.dp)
        )
        Text(
            text = text,
            style = OneTokens.textStyle(
                size = 13.sp,
                color = OneTokens.TextSecondary,
                lineHeight = 19.sp
            ),
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun StatusDotPill(
    text: String,
    dotColor: Color,
    textColor: Color,
    containerColor: Color,
    borderColor: Color,
    tabular: Boolean
) {
    Surface(
        shape = OneTokens.PillShape,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .background(color = dotColor, shape = CircleShape)
            )
            Text(
                text = text,
                style = OneTokens.textStyle(
                    size = 12.sp,
                    weight = FontWeight.SemiBold,
                    color = textColor,
                    tabular = tabular
                ),
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun AllowPill(emphasized: Boolean) {
    Surface(
        shape = OneTokens.PillShape,
        color = if (emphasized) OneTokens.TextPrimary else OneTokens.SurfaceElevated,
        border = if (emphasized) null else BorderStroke(1.dp, OneTokens.BorderSubtle)
    ) {
        Text(
            text = stringResource(R.string.action_allow),
            style = OneTokens.textStyle(
                size = 12.sp,
                weight = FontWeight.SemiBold,
                color = if (emphasized) OneTokens.InkOnLight else OneTokens.TextPrimary
            ),
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }
}
