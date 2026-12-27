package com.venusta.app.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.venusta.app.FinanceViewModel
import com.venusta.app.assistant.matches
import com.venusta.app.data.AccountLiquidity
import com.venusta.app.data.AccountNature
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.activeFinancialAccounts
import com.venusta.app.ledger.ledgerCurrencyCodeOrNull
import com.venusta.app.ledger.minorInput
import com.venusta.app.ledger.money
import com.venusta.app.ledger.parseMinor
import com.venusta.app.ui.AccountLedgerSheet
import com.venusta.app.ui.AppCard
import com.venusta.app.ui.LedgerSettingsCard
import com.venusta.app.ui.SectionTitle
import com.venusta.app.ui.entry.DateSelector
import java.time.LocalDate

/** The user's name and currency, and the accounts they own. */
@Composable
internal fun ProfileAndAccountsPage(state: FinanceState, viewModel: FinanceViewModel, onMessage: (String) -> Unit) {
    val sync by viewModel.syncState.collectAsStateWithLifecycle()
    var owner by remember(state.ownerName) { mutableStateOf(state.ownerName) }
    var currency by remember(state.currencyCode) { mutableStateOf(state.currencyCode) }
    var addingFinancialAccount by remember { mutableStateOf(false) }
    var editingFinancialAccount by remember { mutableStateOf<FinancialAccount?>(null) }
    var openAccount by remember { mutableStateOf<FinancialAccount?>(null) }
    SectionTitle("Profile", icon = Icons.Default.Person, description = "Your identity and display currency")
    AppCard(Modifier.fillMaxWidth()) {
        if (sync.accountUsername != null) Text("Signed in as @${sync.accountUsername}", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        OutlinedTextField(owner, { owner = it }, label = { Text("Name") }, supportingText = { Text("Shown to friends inside shared groups") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(10.dp))
        val currencyValid = ledgerCurrencyCodeOrNull(currency) != null
        val currencyError = currency.length == 3 && !currencyValid
        OutlinedTextField(currency, { currency = it.uppercase().take(3) }, label = { Text("Currency code") }, supportingText = { Text(if (currencyError) "Not a known ISO currency code" else "Examples: EUR, GBP, USD") }, isError = currencyError, singleLine = true, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(10.dp))
        Button(
            onClick = {
                viewModel.saveProfile(owner, currency) { result ->
                    result.onSuccess { onMessage("Profile and cloud name updated") }
                        .onFailure { onMessage(it.message ?: "Profile could not be updated") }
                }
            },
            enabled = owner.isNotBlank() && currencyValid,
            modifier = Modifier.align(Alignment.End)
        ) { Text("Save") }
    }
    SectionTitle("Financial accounts", "Add", { addingFinancialAccount = true }, Icons.Default.AccountBalance, "Banks, cash, cards, savings, and wallets you own")
    AppCard(Modifier.fillMaxWidth()) {
        Text("Each transaction uses one account. Add separate records for every bank account so Home shows where your available money is held.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(10.dp))
        state.financialAccounts.sortedWith(compareByDescending<FinancialAccount> { it.active }.thenBy { it.name.lowercase() }).forEachIndexed { index, account ->
            val canToggleActive = !account.active || state.activeFinancialAccounts().size > 1
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    when (account.type) {
                        FinancialAccountType.BANK -> Icons.Default.AccountBalance
                        FinancialAccountType.CASH -> Icons.Default.Payments
                        FinancialAccountType.SAVINGS -> Icons.Default.Savings
                        FinancialAccountType.CREDIT_CARD -> Icons.Default.CreditCard
                        FinancialAccountType.DIGITAL_WALLET -> Icons.Default.AccountBalanceWallet
                        FinancialAccountType.OTHER -> Icons.Default.Wallet
                    }, null, tint = if (account.active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f).clickable { openAccount = account }) {
                    Text(account.name, fontWeight = FontWeight.SemiBold)
                    val code = account.currencyCode ?: state.currencyCode
                    val opening = if (account.openingBalanceMinor == 0L) "" else " • opening ${money(account.openingBalanceMinor, code)}"
                    Text("${account.type.label} • ${account.nature.label}${if (code != state.currencyCode) " • $code" else ""}$opening${if (account.active) "" else " • archived"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = { editingFinancialAccount = account }) { Icon(Icons.Default.Edit, "Edit ${account.name}") }
                IconButton(enabled = canToggleActive, onClick = { viewModel.edits.accounts.setFinancialAccountActive(account.id, !account.active) }) {
                    Icon(if (account.active) Icons.Default.Archive else Icons.Default.Unarchive, if (account.active) "Archive ${account.name}" else "Restore ${account.name}")
                }
            }
            if (index != state.financialAccounts.lastIndex) HorizontalDivider()
        }
        Text("Archiving hides an account from new-entry forms but keeps all of its history and balances. Tap an account for its statement and balance checks.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    LedgerSettingsCard(state, viewModel)

    if (addingFinancialAccount || editingFinancialAccount != null) {
        FinancialAccountDialog(
            existing = editingFinancialAccount,
            existingNames = state.financialAccounts.filterNot { it.id == editingFinancialAccount?.id }.map { it.name },
            onDismiss = { addingFinancialAccount = false; editingFinancialAccount = null },
            homeCurrency = state.currencyCode,
            onSave = { name, type, opening, openingDate, nature, liquidity, currencyCode ->
                viewModel.edits.accounts.saveFinancialAccount(editingFinancialAccount?.id, name, type, opening, openingDate, nature, liquidity, currencyCode)
                addingFinancialAccount = false
                editingFinancialAccount = null
            }
        )
    }

    openAccount?.let { account ->
        val current = state.financialAccounts.firstOrNull { it.id == account.id } ?: account
        AccountLedgerSheet(state, current, viewModel, onDismiss = { openAccount = null })
    }
}

@Composable
private fun FinancialAccountDialog(
    existing: FinancialAccount?,
    existingNames: List<String>,
    homeCurrency: String,
    onDismiss: () -> Unit,
    onSave: (String, FinancialAccountType, Long, LocalDate?, AccountNature, AccountLiquidity, String?) -> Unit
) {
    var currency by remember(existing) { mutableStateOf(existing?.currencyCode ?: homeCurrency) }
    val currencyValid = currency.trim().matches(Regex("[A-Za-z]{3}"))
    var name by remember(existing) { mutableStateOf(existing?.name.orEmpty()) }
    var type by remember(existing) { mutableStateOf(existing?.type ?: FinancialAccountType.BANK) }
    var nature by remember(existing) { mutableStateOf(existing?.nature ?: AccountNature.ASSET) }
    var liquidity by remember(existing) { mutableStateOf(existing?.liquidity ?: AccountLiquidity.LIQUID) }
    var useOpeningBalance by remember(existing) { mutableStateOf(existing?.openingEpochDay != null) }
    var opening by remember(existing) { mutableStateOf(existing?.openingBalanceMinor?.takeIf { it != 0L }?.let { minorInput(it) }.orEmpty()) }
    var openingDate by remember(existing) { mutableStateOf(existing?.openingEpochDay?.let(LocalDate::ofEpochDay) ?: LocalDate.now()) }
    val openingMinor = opening.takeIf { it.isNotBlank() }?.let(::parseMinor) ?: 0L
    val duplicate = existingNames.any { it.equals(name.trim(), true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "Add financial account" else "Edit financial account") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it.take(80) }, label = { Text("Account name") },
                    placeholder = { Text("AIB current account") }, singleLine = true, isError = duplicate,
                    supportingText = { Text(if (duplicate) "That account name already exists" else "Use the name you recognise on statements") },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = currency, onValueChange = { currency = it.take(3).uppercase() }, label = { Text("Currency") },
                    isError = !currencyValid, singleLine = true,
                    supportingText = { Text("Three-letter code, such as INR. Amounts on this account are in this currency.") },
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Account type", style = MaterialTheme.typography.labelLarge)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FinancialAccountType.entries.forEach { option -> FilterChip(selected = type == option, onClick = {
                        type = option
                        if (option == FinancialAccountType.CREDIT_CARD) { nature = AccountNature.LIABILITY; liquidity = AccountLiquidity.NON_LIQUID }
                    }, label = { Text(option.label) }) }
                }
                Text("Balance nature", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AccountNature.entries.forEach { option -> FilterChip(selected = nature == option, onClick = {
                        nature = option
                        if (option == AccountNature.LIABILITY) liquidity = AccountLiquidity.NON_LIQUID
                    }, label = { Text(option.label) }) }
                }
                if (nature == AccountNature.ASSET) {
                    Text("Availability", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { AccountLiquidity.entries.forEach { option -> FilterChip(selected = liquidity == option, onClick = { liquidity = option }, label = { Text(option.label) }) } }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text("Start from a known balance"); Text("Use this for an existing account without replaying older history", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    Switch(useOpeningBalance, { useOpeningBalance = it })
                }
                if (useOpeningBalance) {
                    OutlinedTextField(opening, { opening = it }, label = { Text(if (nature == AccountNature.ASSET) "Opening balance" else "Amount already owed") }, supportingText = { Text("Balance immediately before entries recorded on the chosen date") }, keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal), singleLine = true, modifier = Modifier.fillMaxWidth())
                    DateSelector("Start tracking on", openingDate, { openingDate = it })
                }
            }
        },
        confirmButton = { TextButton(enabled = name.isNotBlank() && !duplicate && openingMinor >= 0 && currencyValid, onClick = { onSave(name.trim(), type, if (useOpeningBalance) openingMinor else 0L, openingDate.takeIf { useOpeningBalance }, nature, liquidity, currency.trim().uppercase()) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
