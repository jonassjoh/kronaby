package io.github.jonassjoh.kronaby.android.ui.settings

import android.widget.Toast
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.android.app.WatchRuntime
import io.github.jonassjoh.kronaby.android.persistence.ProfileCodec
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionRow
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionSection
import io.github.jonassjoh.kronaby.android.ui.designsystem.PageTitle
import io.github.jonassjoh.kronaby.android.ui.diagnostics.buttonLabel
import io.github.jonassjoh.kronaby.android.ui.shell.LocalUndo

/** Pusher profiles per watch: gestures for the three pushers, chosen per pusher. */
@Composable
internal fun ProfilesScreen(model: WatchRuntime) {
    val profiles by model.profiles.collectAsStateWithLifecycle()
    val active by model.activeProfiles.collectAsStateWithLifecycle()
    val state by model.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var name by rememberSaveable { mutableStateOf("") }
    val undo = LocalUndo.current
    val resources = LocalResources.current
    PageTitle(stringResource(R.string.profiles_title))
    Text(stringResource(R.string.profiles_description), style = MaterialTheme.typography.bodySmall)
    if (!state.hasSelectedWatch) {
        // Profiles are stored with a watch: without one, whatever is made here would be gone again.
        Text(stringResource(R.string.save_blocked_no_watch))
        return
    }
    CompanionSection(stringResource(R.string.profiles_save_heading)) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it.take(40) },
            label = { Text(stringResource(R.string.profiles_name)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        CompanionRow(stringResource(R.string.profiles_save_current), enabled = name.isNotBlank(), onClick = {
            if (!ProfileCodec.validName(name.trim())) {
                Toast.makeText(context, R.string.profiles_name_invalid, Toast.LENGTH_SHORT).show()
            } else if (model.saveCurrentAsProfile(name)) {
                name = ""
            } else {
                Toast.makeText(context, R.string.profiles_name_taken, Toast.LENGTH_SHORT).show()
            }
        })
    }
    profiles.forEach { profile ->
        ProfileCard {
            ProfileName(profile.name, active.uses(profile.name))
            Text(
                (
                    listOf(stringResource(R.string.profiles_buttons, profile.assignments.size)) +
                        active.usedOn(profile.name).map { buttonLabel(it) }
                    ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
            )
            CompanionRow(
                stringResource(R.string.profiles_delete),
                onClick = {
                    undo.offer(
                        resources.getString(R.string.undo_removed, profile.name),
                        model.deleteProfileWithUndo(profile.name),
                    )
                },
                divider = false,
            )
        }
    }
    Text(stringResource(R.string.profiles_guide), style = MaterialTheme.typography.bodySmall)
}

/** A framed card for one profile. */
@Composable
internal fun ProfileCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
            .padding(start = 16.dp, top = 12.dp, end = 16.dp),
        content = content,
    )
}

@Composable
internal fun ProfileName(name: String, active: Boolean) {
    Text(
        name + if (active) " · " + stringResource(R.string.profiles_active) else "",
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.SemiBold,
    )
}
