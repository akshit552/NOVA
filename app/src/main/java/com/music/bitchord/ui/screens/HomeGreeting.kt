package com.music.bitchord.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.music.bitchord.R
import java.util.Calendar

enum class GreetingPeriod {
    MORNING,
    AFTERNOON,
    EVENING,
}

/**
 * Maps a 24-hour clock hour (`0..23`) to morning (`5..11`), afternoon (`12..16`),
 * or evening (`17..23` and `0..4`).
 */
fun greetingPeriodForHour(hourOfDay: Int): GreetingPeriod = when (hourOfDay) {
    in 5..11 -> GreetingPeriod.MORNING
    in 12..16 -> GreetingPeriod.AFTERNOON
    else -> GreetingPeriod.EVENING
}

/**
 * Formats the Home screen title using [name] and [hourOfDay] when a name is set,
 * or returns [fallbackTitle] when [name] is blank.
 */
fun formatHomeGreeting(
    name: String,
    hourOfDay: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
    morningTemplate: String = "Good morning, %s",
    afternoonTemplate: String = "Good afternoon, %s",
    eveningTemplate: String = "Good evening, %s",
    fallbackTitle: String = "Listen Now",
): String {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return fallbackTitle
    val template = when (greetingPeriodForHour(hourOfDay)) {
        GreetingPeriod.MORNING -> morningTemplate
        GreetingPeriod.AFTERNOON -> afternoonTemplate
        GreetingPeriod.EVENING -> eveningTemplate
    }
    return String.format(template, trimmed)
}

/**
 * First-launch prompt asking for the user's name so the Home screen can greet
 * them by time of day.
 */
@Composable
fun WelcomeNamePromptDialog(
    initialName: String,
    onSave: (String) -> Unit,
    onSkip: () -> Unit,
) {
    var nameInput by remember { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onSkip,
        title = { Text(stringResource(R.string.welcome_name_title)) },
        text = {
            Column {
                Text(
                    text = stringResource(R.string.welcome_name_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    label = { Text(stringResource(R.string.enter_your_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(nameInput) },
                enabled = nameInput.isNotBlank(),
            ) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = {
            TextButton(onClick = onSkip) {
                Text(stringResource(R.string.skip))
            }
        },
    )
}
