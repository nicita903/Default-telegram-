package com.vector.messenger.signal

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ComponentName
import android.content.pm.PackageManager
import android.provider.ContactsContract.RawContacts
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.vector.messenger.design.DefaultAction
import com.vector.messenger.design.DefaultDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale

// The browser callback is only a challenge response. It cannot verify a number or register a device.
class SignalCaptchaActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val raw = intent.dataString.orEmpty()
        intent.data = null
        if (intent.action == Intent.ACTION_VIEW && raw.startsWith("signalcaptcha://") && raw.length in 17..16384) {
            val engine = Session.instance
            if (engine != null && pending === engine.state.value) {
                listen(this, null)
                engine.captcha(raw.removePrefix("signalcaptcha://"))
            }
        }
        finish()
    }
    companion object {
        internal var pending: LinkState.Phone? = null
        internal fun listen(context: Context, state: LinkState.Phone?) {
            pending = state
            context.packageManager.setComponentEnabledSetting(
                ComponentName(context, SignalCaptchaActivity::class.java),
                if (state == null) PackageManager.COMPONENT_ENABLED_STATE_DEFAULT else PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )
        }
    }
}

private val addressBookTypes = setOf(null, "", "com.google", "com.android.localphone",
    "vnd.sec.contact.phone", "vnd.sec.contact.phone_personal", "com.android.contacts",
    "com.samsung.android.contacts", "com.osp.app.signin", "vnd.sec.contact.sim",
    "vnd.sec.contact.sim2", "com.android.sim", "com.android.sim2", "com.android.local", "vnd.sec.contact.sim1", "com.android.phone",
    "com.samsung.android.contacts.local", "com.samsung.android.contacts.sim")

internal fun phoneContacts(context: Context, region: String): Map<String, String> {
    if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED)
        throw SecurityException()
    val result = mutableMapOf<String, String>()
    // Do not feed contact rows synchronized by Telegram or other messaging apps into CDSI.
    val accounts = mutableSetOf<Long>()
    val projection = arrayOf(RawContacts._ID, RawContacts.ACCOUNT_TYPE)
    checkNotNull(context.contentResolver.query(RawContacts.CONTENT_URI, projection, "${RawContacts.DELETED}=0", null, null)).use { cursor ->
        while (cursor.moveToNext()) {
            if (cursor.getString(1) in addressBookTypes) {
                accounts.add(cursor.getLong(0))
            }
        }
    }
    val columns = arrayOf(Phone.NORMALIZED_NUMBER, Phone.NUMBER, Phone.DISPLAY_NAME, Phone.RAW_CONTACT_ID)
    checkNotNull(context.contentResolver.query(Phone.CONTENT_URI, columns, null, null, null)).use { cursor ->
        while (cursor.moveToNext()) {
            if (cursor.getLong(3) !in accounts) continue
            val number = SignalNumbers.contactNumber(cursor.getString(1), cursor.getString(0), region) ?: continue
            val name = cursor.getString(2)?.trim()?.take(128).orEmpty()
            if (name.isNotEmpty() || number !in result) result[number] = name.ifEmpty { number }
        }
    }
    return result
}

private class Country(val code: String, val label: String)

@Composable
private fun signalCountries(): List<Country> {
    val locale = Locale.getDefault()
    val countries by produceState<List<Country>>(emptyList(), locale) {
        value = withContext(Dispatchers.IO) {
            SignalNumbers.regions().map { (code, dial) ->
                Country(code, Locale.Builder().setRegion(code).build().getDisplayCountry(locale) + "  +" + dial)
            }.sortedBy { it.label }
        }
    }
    return countries
}

@Composable
internal fun ContactRegion(region: String, select: (String) -> Unit) {
    CountryPicker(signalCountries(), region, select)
}

@Composable
private fun CountryPicker(countries: List<Country>, region: String, select: (String) -> Unit) {
    var show by remember { mutableStateOf(false) }
    DefaultAction(countries.find { it.code == region }?.label ?: "Choose country", { show = true },
        modifier = if (countries.isNotEmpty()) Modifier.testTag("signal_country") else Modifier, enabled = countries.isNotEmpty())
    if (show) DefaultDialog("Choose country", { show = false }) {
        var query by remember { mutableStateOf("") }
        OutlinedTextField(query, { query = it }, singleLine = true, label = { Text("Country or calling code") })
        LazyColumn(Modifier.heightIn(max = 300.dp)) {
            items(countries.filter { it.label.contains(query.trim(), true) }, key = { it.code }) { item ->
                TextButton(onClick = { select(item.code); show = false }, modifier = Modifier.fillMaxWidth()) { Text(item.label) }
            }
        }
    }
}

@Composable
private fun NumberForm(engine: SignalLink) {
    val locale = Locale.getDefault()
    val countries = signalCountries()
    val context = LocalContext.current
    var region by remember { mutableStateOf(locale.country) }
    var number by remember { mutableStateOf("") }
    var sync by remember { mutableStateOf(false) }
    var denied by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        sync = it
        denied = !it
    }
    Text("Register a primary device", style = MaterialTheme.typography.titleLarge)
    Text("Registering this number may unregister your existing primary Signal app. Previous history won’t transfer. Use QR linking to keep that phone active.",
        color = MaterialTheme.colorScheme.error)
    CountryPicker(countries, region) { region = it }
    OutlinedTextField(number, { number = it.take(40) }, Modifier.fillMaxWidth(), singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), label = { Text("Signal phone number") })
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Find Signal users in phone, SIM, Samsung and Google contacts", Modifier.weight(1f))
        Switch(sync, {
            if (it) permission.launch(Manifest.permission.READ_CONTACTS) else sync = false
        })
    }
    Text(if (denied) "Contact access denied. You can continue without contacts."
        else "Optional. Signal checks numbers using private contact discovery. Names stay on this device.",
        style = MaterialTheme.typography.bodySmall)
    val selected = countries.any { it.code == region }
    DefaultAction("Continue", { engine.startPhone(number, region, sync) },
        enabled = selected && number.isNotBlank(), emphasized = true)
}

@Composable
private fun CodeForm(engine: SignalLink, state: LinkState.Phone) {
    var code by remember { mutableStateOf("") }
    val started = remember(state) { SystemClock.elapsedRealtime() }
    var elapsed by remember(state) { mutableLongStateOf(0) }
    LaunchedEffect(state) {
        val max = listOfNotNull(state.callMs, state.smsMs, state.verifyMs).maxOrNull() ?: 0L
        while (elapsed < max) {
            delay(1000)
            elapsed = SystemClock.elapsedRealtime() - started
        }
    }
    fun seconds(ms: Long) = (ms - elapsed + 999).coerceAtLeast(0) / 1000
    Text("Verify the number ending in " + state.suffix, style = MaterialTheme.typography.titleMedium)
    state.verifyMs?.let {
        OutlinedTextField(code, { text -> code = text.filter { c -> c in '0'..'9' }.take(6) }, Modifier.fillMaxWidth(),
            singleLine = true, label = { Text("Signal verification code") }, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
        val wait = seconds(it)
        DefaultAction(if (wait == 0L) "Verify code" else "Verify in ${wait}s", { engine.checkCode(code); code = "" },
            enabled = code.length == 6 && wait == 0L, emphasized = true)
    }
    for ((voice, ms) in listOf(false to state.smsMs, true to state.callMs)) {
        if (ms == null) continue
        val wait = seconds(ms)
        val title = if (voice) "Call me" else "Send SMS code"
        DefaultAction(if (wait == 0L) title else "$title in ${wait}s", { engine.sendCode(voice) },
            enabled = wait == 0L, emphasized = !voice && state.verifyMs == null)
    }
    if (state.verifyMs == null && state.smsMs == null && state.callMs == null) Text("Signal has no verification methods available right now.")
}

@Composable
internal fun PhoneRegistration(engine: SignalLink, state: LinkState.Phone) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    when (state.step) {
        PhoneStep.Number -> NumberForm(engine)
        PhoneStep.Busy, PhoneStep.Registering -> {
            CircularProgressIndicator(Modifier.size(28.dp))
            Text(if (state.step == PhoneStep.Busy) "Contacting Signal…" else "Registering this primary device…")
        }
        PhoneStep.Captcha -> {
            var failed by remember { mutableStateOf(false) }
            DisposableEffect(state) {
                onDispose {
                    if (SignalCaptchaActivity.pending === state) SignalCaptchaActivity.listen(context, null)
                }
            }
            Text("Complete Signal’s CAPTCHA in your browser. Choose DEFAULT when asked to open the result.")
            DefaultAction("Open Signal CAPTCHA", {
                SignalCaptchaActivity.listen(context, state)
                failed = runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://signalcaptchas.org/registration/generate.html")))
                }.isFailure
            }, emphasized = true)
            if (failed) Text("No browser could open Signal’s challenge.")
        }
        PhoneStep.Code -> CodeForm(engine, state)
        PhoneStep.Confirm, PhoneStep.Pin -> {
            val locked = state.step == PhoneStep.Pin
            var pin by remember { mutableStateOf("") }
            Text("Make DEFAULT your primary Signal app?", style = MaterialTheme.typography.titleLarge)
            Text("This may unregister your current Signal app and disconnect linked devices. A new identity will be created. Previous messages won’t transfer. Phone number discovery will be off.",
                color = MaterialTheme.colorScheme.error)
            if (locked) {
                Text("Registration lock is active. Enter your existing Signal PIN. Wrong attempts can exhaust recovery.")
                OutlinedTextField(pin, { pin = it.take(256) }, Modifier.fillMaxWidth(), singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), label = { Text("Signal PIN") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false))
            }
            DefaultAction(if (locked) "Unlock and register" else "Register primary device", {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                engine.registerPrimary(if (locked) pin else null)
                pin = ""
            }, enabled = !locked || pin.isNotBlank(), destructive = true)
        }
        PhoneStep.Blocked -> if (state.error == null) Text("Signal requires a challenge this device cannot complete without push verification.")
    }
    if (state.step != PhoneStep.Registering) DefaultAction("Cancel registration", engine::cancelPhone)
}
