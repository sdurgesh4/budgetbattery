package com.budgetbattery

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

val BG = Color(0xFF0B0F1A)
val CARD = Color(0xFF151B2B)
val TRACK = Color(0xFF232B40)
val GREEN = Color(0xFF22D3A6)
val AMBER = Color(0xFFFFB020)
val RED = Color(0xFFFF5470)
val MUTED = Color(0xFF8B93A7)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(applicationContext)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = GREEN, background = BG, surface = CARD, onSurface = Color.White)) { App() }
        }
    }
}

fun listenerOn(c: Context): Boolean =
    Settings.Secure.getString(c.contentResolver, "enabled_notification_listeners")?.contains(c.packageName) == true

fun openAccess(c: Context) {
    c.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

fun addManual(a: String, who: String, debit: Boolean) {
    val v = a.toDoubleOrNull() ?: return
    val name = who.ifBlank { "Cash" }
    val now = System.currentTimeMillis()
    Store.add(Txn(now, now, v, debit, "Cash", name, Parser.categorize(name, name.lowercase(), debit), "manual"), false)
}

@Composable
fun App() {
    var tick by remember { mutableIntStateOf(0) }
    var tab by remember { mutableIntStateOf(0) }
    var setup by remember { mutableStateOf(!Store.ready) }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) perm.launch(Manifest.permission.POST_NOTIFICATIONS)
        while (true) { delay(2000); tick++ }
    }
    Box(Modifier.fillMaxSize().background(BG)) {
        if (setup) Setup { setup = false }
        else Scaffold(
            containerColor = BG,
            bottomBar = {
                NavigationBar(containerColor = CARD) {
                    val names = listOf("Home", "Spends", "Settings")
                    val icons = listOf("🔋", "🧾", "⚙️")
                    names.forEachIndexed { i, n ->
                        NavigationBarItem(selected = tab == i, onClick = { tab = i }, icon = { Text(icons[i]) }, label = { Text(n) })
                    }
                }
            }
        ) { pad ->
            Box(Modifier.padding(pad)) {
                when (tab) {
                    0 -> Home(tick)
                    1 -> Spends(tick)
                    else -> SettingsTab(tick) { setup = true }
                }
            }
        }
    }
}

@Composable
fun Panel(mod: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier = mod.fillMaxWidth(), shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = CARD)) {
        Column(Modifier.padding(18.dp), content = content)
    }
}

@Composable
fun Field(label: String, v: String, set: (String) -> Unit) {
    OutlinedTextField(v, set, label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
}

@Composable
fun Setup(done: () -> Unit) {
    var inc by remember { mutableStateOf(if (Store.ready) Store.income.toLong().toString() else "") }
    var bal by remember { mutableStateOf(if (Store.ready) Store.balance.toLong().toString() else "") }
    var day by remember { mutableStateOf(Store.incomeDay.toString()) }
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
        Text("Budget Battery", color = Color.White, fontSize = 32.sp, fontWeight = FontWeight.Bold)
        Text("Set your income to start tracking.", color = MUTED)
        Spacer(Modifier.height(24.dp))
        Field("Monthly income (₹)", inc) { inc = it }
        Field("Current balance (₹)", bal) { bal = it }
        Field("Income day of month", day) { day = it }
        Button(
            onClick = {
                Store.income = inc.toDoubleOrNull() ?: 0.0
                Store.balance = bal.toDoubleOrNull() ?: Store.income
                Store.incomeDay = (day.toIntOrNull() ?: 1).coerceIn(1, 31)
                Store.ready = true
                Store.save()
                done()
            },
            enabled = inc.toDoubleOrNull() != null,
            colors = ButtonDefaults.buttonColors(containerColor = GREEN, contentColor = BG),
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp).height(52.dp)
        ) { Text("Start tracking") }
    }
}

@Composable
fun Banner(t: String, btn: String?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Color(0xFF3A2A10)).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(t, color = AMBER, modifier = Modifier.weight(1f))
        if (btn != null) TextButton(onClick = onClick) { Text(btn, color = AMBER) }
    }
}

@Composable
fun Stat(t: String, v: String, c: Color, mod: Modifier) {
    Card(mod, shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = CARD)) {
        Column(Modifier.padding(14.dp)) {
            Text(t, color = MUTED, fontSize = 12.sp)
            Text(v, color = c, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun Breakdown(title: String, data: Map<String, Double>) {
    val rows = data.entries.sortedByDescending { it.value }
    val tot = rows.sumOf { it.value }.coerceAtLeast(1.0)
    Panel {
        Text(title, color = Color.White, fontWeight = FontWeight.Bold)
        if (rows.isEmpty()) Text("No spends yet", color = MUTED)
        rows.forEach { e ->
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(e.key, color = Color.White)
                Text(Notifier.fmt(e.value), color = MUTED)
            }
            LinearProgressIndicator(progress = { (e.value / tot).toFloat() },
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp), color = GREEN, trackColor = TRACK)
        }
    }
}

@Composable
fun Home(tick: Int) {
    val ctx = LocalContext.current
    val r = Forecast.compute()
    val col = if (r.pct > 40) GREEN else if (r.pct > 15) AMBER else RED
    val d = SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(r.date))
    val m = Forecast.month()
    val out = m.filter { it.debit }
    val unk = Store.all().count { it.debit && it.category == "Unknown" }
    val short = r.days < r.daysToIncome
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!listenerOn(ctx)) item { Banner("Turn on notification access to track spends.", "Open") { openAccess(ctx) } }
        if (unk > 0) item { Banner("$unk spends need a label. Tap them in Spends.", null) { } }
        item {
            Panel {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(210.dp), contentAlignment = Alignment.Center) {
                        Canvas(Modifier.fillMaxSize()) {
                            val w = 24f
                            val tl = Offset(w, w)
                            val sz = Size(size.width - 2 * w, size.height - 2 * w)
                            drawArc(TRACK, 135f, 270f, false, tl, sz, style = Stroke(w, cap = StrokeCap.Round))
                            drawArc(col, 135f, 270f * r.pct / 100f, false, tl, sz, style = Stroke(w, cap = StrokeCap.Round))
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("${r.pct}%", color = col, fontSize = 46.sp, fontWeight = FontWeight.Bold)
                            Text(Notifier.fmt(Store.balance), color = MUTED)
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(if (r.days >= 365) "365+ days left" else "${r.days} days left", color = Color.White,
                    fontSize = 26.sp, fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                Text(
                    if (short) "Runs out about $d. Next income in ${r.daysToIncome} days. You are short by ${r.daysToIncome - r.days} days."
                    else "Safe until next income in ${r.daysToIncome} days.",
                    color = if (short) RED else GREEN, modifier = Modifier.fillMaxWidth().padding(top = 6.dp), textAlign = TextAlign.Center
                )
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Stat("Spent", Notifier.fmt(out.sumOf { it.amount }), RED, Modifier.weight(1f))
                Stat("Received", Notifier.fmt(m.filter { !it.debit }.sumOf { it.amount }), GREEN, Modifier.weight(1f))
                Stat("Avg per day", Notifier.fmt(r.avg), Color.White, Modifier.weight(1f))
            }
        }
        item { Breakdown("By category", out.groupBy { it.category }.mapValues { e -> e.value.sumOf { it.amount } }) }
        item { Breakdown("By bank", out.groupBy { it.bank }.mapValues { e -> e.value.sumOf { it.amount } }) }
    }
}

@Composable
fun LabelDialog(t: Txn, close: () -> Unit) {
    var custom by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close, containerColor = CARD,
        title = { Text("${t.vendor} · ${Notifier.fmt(t.amount)}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(custom, { custom = it }, label = { Text("Custom label") }, singleLine = true)
                Parser.names().forEach { c ->
                    TextButton(onClick = { Store.label(t.id, c); close() }) { Text(c, color = GREEN) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { if (custom.isNotBlank()) Store.label(t.id, custom.trim()); close() }) { Text("Save") }
        }
    )
}

@Composable
fun Spends(tick: Int) {
    var only by remember { mutableStateOf(false) }
    var pick by remember { mutableStateOf<Txn?>(null) }
    val df = remember { SimpleDateFormat("d MMM, h:mm a", Locale.getDefault()) }
    val rows = Store.all().filter { !only || it.category == "Unknown" }
    pick?.let { LabelDialog(it) { pick = null } }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!only, { only = false }, { Text("All") })
            FilterChip(only, { only = true }, { Text("Needs label") })
        }
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (rows.isEmpty()) item { Text("No transactions yet.", color = MUTED) }
            items(rows, key = { it.id }) { t ->
                val unknown = t.category == "Unknown"
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(CARD).clickable { pick = t }.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(t.vendor, color = Color.White, fontWeight = FontWeight.SemiBold)
                        Text("${t.bank} · ${if (unknown) "Tap to label" else t.category} · ${df.format(Date(t.ts))}",
                            color = if (unknown) AMBER else MUTED, fontSize = 12.sp)
                    }
                    Text((if (t.debit) "-" else "+") + Notifier.fmt(t.amount), color = if (t.debit) RED else GREEN, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
fun SettingsTab(tick: Int, edit: () -> Unit) {
    val ctx = LocalContext.current
    var amt by remember { mutableStateOf("") }
    var who by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Panel {
            Text("Notification access: " + (if (listenerOn(ctx)) "ON" else "OFF"), color = Color.White)
            TextButton(onClick = { openAccess(ctx) }) { Text("Open access settings", color = GREEN) }
            TextButton(onClick = edit) { Text("Edit income and balance", color = GREEN) }
        }
        Panel {
            Text("Diagnostics", color = Color.White, fontWeight = FontWeight.Bold)
            val ls = Store.lastSeen
            Text("Last notification seen: " + (if (ls == 0L) "none yet" else SimpleDateFormat("d MMM, h:mm:ss a", Locale.getDefault()).format(Date(ls))),
                color = MUTED, fontSize = 12.sp)
            val lg = Store.logs()
            if (lg.isEmpty()) Text("No money notifications seen yet.", color = MUTED, fontSize = 12.sp)
            lg.forEach { Text(it, color = MUTED, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp)) }
        }
        Panel {
            Text("Add cash entry", color = Color.White, fontWeight = FontWeight.Bold)
            Field("Amount (₹)", amt) { amt = it }
            OutlinedTextField(who, { who = it }, label = { Text("Note or shop") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(true, false).forEach { dbt ->
                    Button(onClick = { addManual(amt, who, dbt); amt = ""; who = "" },
                        colors = ButtonDefaults.buttonColors(containerColor = if (dbt) RED else GREEN, contentColor = BG)) {
                        Text(if (dbt) "Spent" else "Received")
                    }
                }
            }
        }
    }
}
