package com.phonetts.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormatSymbols
import java.util.Locale

@Composable
internal fun InventorySearch(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier.fillMaxWidth(),
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        modifier = modifier,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        trailingIcon = if (value.isEmpty()) null else {
            { IconButton(onClick = { onChange("") }) { Icon(Icons.Default.Close, "Clear search") } }
        },
    )
}

@Composable
internal fun <T> SearchableOptions(
    title: String,
    options: List<T>,
    selected: T,
    label: (T) -> String,
    searchText: (T) -> String = label,
    onDismiss: () -> Unit,
    onSelect: (T) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val matches = options.filter { searchText(it).contains(query.trim(), ignoreCase = true) }
    InventorySheet(title, onDismiss) {
        InventorySearch(query, { query = it }, "Search options")
        LazyColumn(Modifier.weight(1f, fill = false).selectableGroup()) {
            if (matches.isEmpty()) item { Text("No options match your search.") }
            items(matches) { option ->
                val checked = option == selected
                ListItem(
                    headlineContent = { Text(label(option)) },
                    leadingContent = { RadioButton(selected = checked, onClick = null) },
                    modifier = Modifier.selectable(checked, role = Role.RadioButton) {
                        onSelect(option)
                        onDismiss()
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InventorySheet(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 440.dp).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = onDismiss) { Text("Close") }
            }
            content()
        }
    }
}

internal data class NumericBounds(val minimum: Long?, val maximum: Long?, val error: String? = null)

internal fun parseNumericBounds(min: String, max: String, scale: Long, locale: Locale): NumericBounds {
    val decimal = DecimalFormatSymbols.getInstance(locale).decimalSeparator
    fun parse(text: String): Long? {
        val normalized = text.trim().replace(decimal, '.').map { character ->
            character.digitToIntOrNull()?.digitToChar() ?: character
        }.joinToString("")
        if (!normalized.matches(Regex("[0-9]+(\\.[0-9]+)?|\\.[0-9]+"))) return null
        return runCatching {
            BigDecimal(normalized).multiply(BigDecimal.valueOf(scale)).setScale(0, RoundingMode.HALF_UP).longValueExact()
        }.getOrNull()
    }
    val minimum = parse(min)
    val maximum = parse(max)
    val error = when {
        min.isNotBlank() && minimum == null || max.isNotBlank() && maximum == null -> "Enter non-negative numbers within range."
        minimum != null && maximum != null && minimum > maximum -> "Minimum must be at most maximum."
        else -> null
    }
    return NumericBounds(minimum, maximum, error)
}

internal fun numericBoundText(value: Long?, scale: Long, locale: Locale): String =
    value?.let {
        BigDecimal.valueOf(it).divide(BigDecimal.valueOf(scale)).stripTrailingZeros().toPlainString()
            .replace('.', DecimalFormatSymbols.getInstance(locale).decimalSeparator)
    }.orEmpty()
