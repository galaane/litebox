package ai.id.vasperalabs.litebox.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.R
import ai.id.vasperalabs.litebox.core.model.CustomSandboxProfile
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.ui.brand.liteBoxLCornerAccent
import ai.id.vasperalabs.litebox.core.ui.sandbox.SandboxBadge
import ai.id.vasperalabs.litebox.core.ui.theme.liteBoxColors
import ai.id.vasperalabs.litebox.core.ui.R as UiR

private const val LOCK_OUTER_CORNER_PERCENT = 22
private val LOCK_OUTER_SIZE = 84.dp
private val LOCK_CORE_SIZE = 56.dp
private val LOCK_CORE_CORNER = 14.dp
private val LOCK_BUTTON_CORNER = 14.dp

/**
 * Full-screen opaque Material 3 lock shield preventing WebView frame exposure and touch
 * pass-through until biometric/device-credential authentication succeeds (or failing closed
 * with a Security Settings action when no device lock is enrolled).
 */
@Composable
fun SandboxLockShieldOverlay(
    sandboxId: SandboxId,
    customProfile: CustomSandboxProfile?,
    customLabel: String?,
    isEphemeral: Boolean,
    hasProxy: Boolean,
    isHardwareUnavailable: Boolean,
    onUnlockClick: () -> Unit,
    onOpenSecuritySettings: () -> Unit,
    modifier: Modifier = Modifier,
    onBackPressed: (() -> Unit)? = null,
) {
    if (onBackPressed != null) {
        BackHandler(enabled = true, onBack = onBackPressed)
    }

    val interactionSource = remember { MutableInteractionSource() }
    val outerShape = remember { RoundedCornerShape(percent = LOCK_OUTER_CORNER_PERCENT) }
    val outerCornerRadius = LOCK_OUTER_SIZE * (LOCK_OUTER_CORNER_PERCENT / 100f)
    val coreShape = remember { RoundedCornerShape(LOCK_CORE_CORNER) }
    val buttonShape = remember { RoundedCornerShape(LOCK_BUTTON_CORNER) }

    Surface(
        modifier = modifier
            .fillMaxSize()
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = {},
            )
            .semantics(mergeDescendants = false) {},
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Column(
                modifier = Modifier.widthIn(max = 420.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(
                    modifier = Modifier
                        .size(LOCK_OUTER_SIZE)
                        .liteBoxLCornerAccent(
                            color = MaterialTheme.colorScheme.primary,
                            cornerRadius = outerCornerRadius,
                        ),
                    shape = outerShape,
                    color = MaterialTheme.liteBoxColors.frostedOverlay,
                    border = BorderStroke(0.75.dp, MaterialTheme.liteBoxColors.frostedBorder),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Surface(
                            modifier = Modifier.size(LOCK_CORE_SIZE),
                            shape = coreShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    painter = painterResource(UiR.drawable.ic_litebox_lock),
                                    contentDescription = null,
                                    modifier = Modifier.size(28.dp),
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                SandboxBadge(
                    sandboxId = sandboxId,
                    customProfile = customProfile,
                    customLabel = customLabel,
                    isLocked = true,
                    isEphemeral = isEphemeral,
                    hasProxy = hasProxy,
                )

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = stringResource(
                        if (isHardwareUnavailable) {
                            R.string.sandbox_lock_unavailable_title
                        } else {
                            R.string.sandbox_lock_title
                        },
                    ),
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() },
                )

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = stringResource(
                        if (isHardwareUnavailable) {
                            R.string.sandbox_lock_unavailable_body
                        } else {
                            R.string.sandbox_lock_subtitle
                        },
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )

                Spacer(modifier = Modifier.height(24.dp))

                if (isHardwareUnavailable) {
                    Button(
                        onClick = onOpenSecuritySettings,
                        shape = buttonShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(R.string.sandbox_lock_action_security_settings))
                    }
                } else {
                    Button(
                        onClick = onUnlockClick,
                        shape = buttonShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(R.string.sandbox_lock_action_unlock))
                    }
                }
            }
        }
    }
}
