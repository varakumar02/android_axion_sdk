/*
 * Copyright (C) 2025-2026 AxionOS
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.axion.compose.preferences

import android.graphics.drawable.Drawable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * [ListPreference] with the same parameters, but the options open in a menu as wide as the row
 * instead of a dialog. With less than two options there is nothing to pick, so no menu.
 * [optionSummaries] explains options in the menu, by their value.
 */
@Composable
fun DropdownPreference(
    title: String,
    summary: String? = null,
    options: List<Pair<String, String>>,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    customIcon: @Composable (() -> Unit)? = null,
    iconDrawable: Drawable? = null,
    enabled: Boolean = true,
    position: PreferencePosition = LocalPreferencePosition.current,
    optionSummaries: Map<String, String> = emptyMap(),
) {
    var expanded by remember { mutableStateOf(false) }
    var rowWidth by remember { mutableIntStateOf(0) }
    val canPick = enabled && options.size > 1

    Box(modifier = Modifier.onSizeChanged { rowWidth = it.width }) {
        BasePreference(
            title = title,
            summary = options.firstOrNull { it.first == value }?.second ?: summary,
            icon = icon,
            customIcon = customIcon,
            iconDrawable = iconDrawable,
            enabled = enabled,
            position = position,
            modifier =
                modifier.clickable(enabled = canPick, role = Role.DropdownList) { expanded = true },
            widget =
                if (canPick) {
                    {
                        Icon(
                            imageVector = Icons.Filled.ArrowDropDown,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    null
                },
        )
        DropdownMenu(
            expanded = expanded && canPick,
            onDismissRequest = { expanded = false },
            modifier = Modifier.width(with(LocalDensity.current) { rowWidth.toDp() }),
            shape = RoundedCornerShape(PreferenceTokens.CornerRadiusOuter),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            options.forEach { (key, label) ->
                val isSelected = key == value
                val color =
                    if (isSelected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface
                DropdownMenuItem(
                    text = {
                        Column(Modifier.padding(vertical = 8.dp)) {
                            Text(label, style = MaterialTheme.typography.titleMedium, color = color)
                            optionSummaries[key]?.let {
                                Text(
                                    text = it,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                    onClick = {
                        expanded = false
                        onValueChange(key)
                    },
                    modifier = Modifier.heightIn(min = 56.dp).semantics { selected = isSelected },
                    trailingIcon =
                        if (isSelected) {
                            { Icon(Icons.Filled.Check, contentDescription = null, tint = color) }
                        } else {
                            null
                        },
                )
            }
        }
    }
}
