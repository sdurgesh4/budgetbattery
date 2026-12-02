package com.budgetbattery

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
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
val PAL = listOf(Color(0xFF22D3A6), Color(0xFF5B8DEF), Color(0xFFFFB020), Color(0xFFFF5470),
    Color(0xFFB07CFF), Color(0xFF2BC4E8), Color(0xFFFF8A4C), Color(0xFF9BE15D))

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

fun smsOn(c: Context): Boolean =
    c.checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

fun permsNeeded(c: Context): Array<String> {
    val all = mutableListOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS)
    if (Build.VERSION.SDK_INT >= 33) all.add(Manifest.permission.POST_NOTIFICATIONS)
    return all.filter { c.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }.toTypedArray()
}

fun startImport(c: Context) {
    val app = c.applicationContext
    Thread {
        val n = SmsImport.run(app, 90)
        Store.imported = true
        Store.save()
        Store.addLog("Scan done: $n new bank SMS from the last 90 days")
    }.start()
}

fun addManual(a: String, who: String, debit: Boolean) {
    val v = a.toDoubleOrNull() ?: return
    val name = who.ifBlank { "Cash" }
    val now = System.currentTimeMillis()
    Store.add(Txn(now, now, v, debit, "Cash", name, Parser.categorize(name, name.lowercase(), debit), "manual"), false)
}

@Composable
fun App() {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    var tab by remember { mutableIntStateOf(0) }
    var off by remember { mutableIntStateOf(0) }
    var setup by remember { mutableStateOf(!Store.ready) }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (smsOn(ctx)) startImport(ctx)
    }
    val askPerm = {
        val need = permsNeeded(ctx)
        if (need.isEmpty()) startImport(ctx) else perm.launch(need)
    }
    LaunchedEffect(Unit) {
        val need = permsNeeded(ctx)
        if (need.isNotEmpty()) perm.launch(need) else if (!Store.imported) startImport(ctx)
        while (true) { delay(2000); tick++ }
    }
    Box(Modifier.fillMaxSize().background(BG)) {
        if (setup) {
            Setup { setup = false }
        } else {
            Scaffold(
                containerColor = BG,
                bottomBar = {
                    NavigationBar(containerColor = CARD) {
                        val names = listOf("Home", "Spends", "Budget", "Banks", "Settings")
                        val icons = listOf("🔋", "🧾", "🎯", "🏦", "⚙️")
                        names.forEachIndexed { i, n ->
                            NavigationBarItem(selected = tab == i, onClick = { tab = i }, icon = { Text(icons[i]) }, label = { Text(n, fontSize = 10.sp) })
                        }
                    }
                }
            ) { pad ->
                Box(Modifier.padding(pad)) {
                    when (tab) {
                        0 -> Home(tick, off, { off = it }, askPerm)
                        1 -> Spends(tick, off) { off = it }
                        2 -> Budgets(tick, off) { off = it }
                        3 -> Banks(tick)
                        else -> SettingsTab(tick, askPerm) { setup = true }
                    }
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
            Text(v, color = c, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun MonthBar(off: Int, set: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = { set(off - 1) }) { Text("‹", color = GREEN, fontSize = 24.sp) }
        Text(Forecast.monthLabel(off), color = Color.White, fontWeight = FontWeight.Bold)
        TextButton(onClick = { if (off < 0) set(off + 1) }) { Text("›", color = if (off < 0) GREEN else TRACK, fontSize = 24.sp) }
    }
}

@Composable
fun Donut(rows: List<Pair<String, Double>>) {
    val tot = rows.sumOf { it.second }.coerceAtLeast(1.0)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(130.dp)) {
            var a = -90f
            rows.forEachIndexed { i, r ->
                val sw = (r.second / tot * 360).toFloat()
                drawArc(PAL[i % PAL.size], a, maxOf(sw - 2f, 0.5f), false, Offset(14f, 14f), Size(size.width - 28f, size.height - 28f), style = Stroke(28f))
                a += sw
            }
        }
        Column(Modifier.padding(start = 16.dp)) {
            rows.forEachIndexed { i, r ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
                    Box(Modifier.size(10.dp).clip(RoundedCornerShape(5.dp)).background(PAL[i % PAL.size]))
                    Text("  " + r.first + "  " + Notifier.fmt(r.second), color = Color.White, fontSize = 13.sp)
                }
            }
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
fun Home(tick: Int, off: Int, setOff: (Int) -> Unit, askPerm: () -> Unit) {
    val ctx = LocalContext.current
    val r = Forecast.compute()
    val col = if (r.pct > 40) GREEN else if (r.pct > 15) AMBER else RED
    val d = SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(r.date))
    val m = Forecast.month(off)
    val out = m.filter { it.debit }
    val spent = out.sumOf { it.amount }
    val got = m.filter { !it.debit }.sumOf { it.amount }
    val unk = Store.all().count { it.debit && it.category == "Unknown" }
    val missN = Store.misses().size
    val short = r.days < r.daysToIncome
    val cats = out.groupBy { it.category }.map { e -> Pair(e.key, e.value.sumOf { it.amount }) }.sortedByDescending { it.second }
    val top = cats.take(6) + (if (cats.size > 6) listOf(Pair("Others", cats.drop(6).sumOf { it.second })) else emptyList())
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!smsOn(ctx)) item { Banner("Allow SMS to read every bank message. If no popup shows, use Settings, Open app permissions.", "Allow") { askPerm() } }
        if (!listenerOn(ctx) && !smsOn(ctx)) item { Banner("Or turn on notification access.", "Open") { openAccess(ctx) } }
        if (missN > 0) item { Banner("$missN bank SMS were not understood. Open Spends to review.", null) { } }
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
                            Text(Notifier.fmt(Store.balanceNow()), color = MUTED)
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
        item { MonthBar(off, setOff) }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Stat("Spent", Notifier.fmt(spent), RED, Modifier.weight(1f))
                Stat("Received", Notifier.fmt(got), GREEN, Modifier.weight(1f))
                Stat("Net", Notifier.fmt(got - spent), if (got >= spent) GREEN else RED, Modifier.weight(1f))
            }
        }
        item {
            Panel {
                Text("Where your money went", color = Color.White, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                if (top.isEmpty()) Text("No spends this month", color = MUTED) else Donut(top)
            }
        }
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
fun AmountDialog(m: Miss, debit: Boolean, close: () -> Unit) {
    var a by remember { mutableStateOf(Parser.loose(m.body)) }
    var v by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close, containerColor = CARD,
        title = { Text(if (debit) "Add as spend" else "Add as received") },
        text = {
            Column {
                Field("Amount (₹)", a) { a = it }
                OutlinedTextField(v, { v = it }, label = { Text("Shop or person") }, singleLine = true)
            }
        },
        confirmButton = { TextButton(onClick = { Store.addFromMiss(m, a.toDoubleOrNull(), debit, v); close() }) { Text("Add") } },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } }
    )
}

@Composable
fun Missed(list: List<Miss>, back: () -> Unit) {
    var dlg by remember { mutableStateOf<Pair<Miss, Boolean>?>(null) }
    dlg?.let { AmountDialog(it.first, it.second) { dlg = null } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Messages the app did not understand", color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = back) { Text("Back", color = GREEN) }
            }
        }
        if (list.isEmpty()) item { Text("Nothing to review.", color = MUTED) }
        items(list) { m ->
            Panel {
                Text(m.body.take(220), color = Color.White, fontSize = 13.sp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { dlg = Pair(m, true) }) { Text("Spent", color = RED) }
                    TextButton(onClick = { dlg = Pair(m, false) }) { Text("Received", color = GREEN) }
                    TextButton(onClick = { Store.dismissMiss(m.body) }) { Text("Dismiss", color = MUTED) }
                }
            }
        }
    }
}

@Composable
fun Spends(tick: Int, off: Int, setOff: (Int) -> Unit) {
    var f by remember { mutableIntStateOf(0) }
    var q by remember { mutableStateOf("") }
    var review by remember { mutableStateOf(false) }
    var pick by remember { mutableStateOf<Txn?>(null) }
    val df = remember { SimpleDateFormat("d MMM, h:mm a", Locale.getDefault()) }
    val misses = Store.misses()
    val base = if (f == 3) Store.all() else Forecast.month(off)
    val rows = base.filter {
        when (f) {
            1 -> it.debit
            2 -> !it.debit
            3 -> it.debit && it.category == "Unknown"
            else -> true
        }
    }.filter { q.isBlank() || it.vendor.contains(q, true) || it.category.contains(q, true) || it.bank.contains(q, true) }
    pick?.let { LabelDialog(it) { pick = null } }
    if (review) {
        Missed(misses) { review = false }
    } else {
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.padding(horizontal = 16.dp)) {
                MonthBar(off, setOff)
                OutlinedTextField(q, { q = it }, label = { Text("Search shop, category or bank") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(f == 0, { f = 0 }, { Text("All") })
                    FilterChip(f == 1, { f = 1 }, { Text("Spent") })
                    FilterChip(f == 2, { f = 2 }, { Text("Received") })
                    FilterChip(f == 3, { f = 3 }, { Text("Label") })
                }
            }
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (misses.isNotEmpty()) item { Banner("${misses.size} bank SMS were not understood.", "Review") { review = true } }
                if (rows.isEmpty()) item { Text("No transactions here.", color = MUTED) }
                items(rows) { t ->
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
}

@Composable
fun BudgetDialog(cat: String, close: () -> Unit) {
    var v by remember { mutableStateOf(Store.budgets[cat]?.toLong()?.toString() ?: "") }
    AlertDialog(
        onDismissRequest = close, containerColor = CARD,
        title = { Text("$cat budget per month") },
        text = { Field("Amount (₹)", v) { v = it } },
        confirmButton = { TextButton(onClick = { Store.setBudget(cat, v.toDoubleOrNull() ?: 0.0); close() }) { Text("Save") } },
        dismissButton = { TextButton(onClick = { Store.setBudget(cat, 0.0); close() }) { Text("Remove") } }
    )
}

@Composable
fun Budgets(tick: Int, off: Int, setOff: (Int) -> Unit) {
    var pick by remember { mutableStateOf<String?>(null) }
    val m = Forecast.month(off)
    val by = m.filter { it.debit }.groupBy { it.category }.mapValues { e -> e.value.sumOf { it.amount } }
    val spent = by.values.sum()
    val got = m.filter { !it.debit }.sumOf { it.amount }
    val names = (Parser.names() + by.keys + Store.budgets.keys).distinct().sortedByDescending { by[it] ?: 0.0 }
    pick?.let { BudgetDialog(it) { pick = null } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { MonthBar(off, setOff) }
        item {
            Panel {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column { Text("Income", color = MUTED, fontSize = 12.sp); Text(Notifier.fmt(got), color = GREEN, fontWeight = FontWeight.Bold) }
                    Column { Text("Spent", color = MUTED, fontSize = 12.sp); Text(Notifier.fmt(spent), color = RED, fontWeight = FontWeight.Bold) }
                    Column { Text("Saved", color = MUTED, fontSize = 12.sp); Text(Notifier.fmt(got - spent), color = Color.White, fontWeight = FontWeight.Bold) }
                }
            }
        }
        items(names) { c ->
            val sp = by[c] ?: 0.0
            val b = Store.budgets[c] ?: 0.0
            val ratio = if (b > 0) (sp / b).toFloat() else 0f
            val bc = if (ratio >= 1f) RED else if (ratio >= 0.8f) AMBER else GREEN
            Panel(Modifier.clickable { pick = c }) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(c, color = Color.White, fontWeight = FontWeight.SemiBold)
                    Text(Notifier.fmt(sp) + (if (b > 0) " / " + Notifier.fmt(b) else ""), color = MUTED)
                }
                if (b > 0) {
                    LinearProgressIndicator(progress = { ratio.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp), color = bc, trackColor = TRACK)
                } else {
                    Text("Tap to set a monthly budget", color = MUTED, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
fun Banks(tick: Int) {
    val a = Store.accounts()
    var auto by remember { mutableStateOf(Store.autoBal) }
    val df = remember { SimpleDateFormat("d MMM, h:mm a", Locale.getDefault()) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Panel {
                Text("Total in banks", color = MUTED)
                Text(Notifier.fmt(a.sumOf { it.bal }), color = Color.White, fontSize = 32.sp, fontWeight = FontWeight.Bold)
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Battery uses bank balances", color = Color.White, modifier = Modifier.weight(1f))
                    Switch(checked = auto, onCheckedChange = { auto = it; Store.autoBal = it; Store.save() })
                }
            }
        }
        if (a.isEmpty()) item { Text("No balances yet. They come from the Bal amount in bank SMS. Open Settings and allow SMS.", color = MUTED) }
        items(a) { x ->
            Panel {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(x.bank, color = Color.White, fontWeight = FontWeight.SemiBold)
                        Text((if (x.acct.isNotBlank()) "A/c ••" + x.acct else "Account") + " · " + df.format(Date(x.ts)), color = MUTED, fontSize = 12.sp)
                    }
                    Text(Notifier.fmt(x.bal), color = Color.White, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
fun SettingsTab(tick: Int, askPerm: () -> Unit, edit: () -> Unit) {
    val ctx = LocalContext.current
    var amt by remember { mutableStateOf("") }
    var who by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Panel {
            Text("SMS permission: " + (if (smsOn(ctx)) "ON" else "OFF"), color = Color.White)
            TextButton(onClick = { askPerm() }) { Text("Allow SMS and scan last 90 days", color = GREEN) }
            TextButton(onClick = { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + ctx.packageName))) }) {
                Text("Open app permissions", color = GREEN)
            }
            Text("Notification access: " + (if (listenerOn(ctx)) "ON" else "OFF"), color = Color.White)
            TextButton(onClick = { openAccess(ctx) }) { Text("Open access settings", color = GREEN) }
            TextButton(onClick = edit) { Text("Edit income and balance", color = GREEN) }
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
        Panel {
            Text("Diagnostics", color = Color.White, fontWeight = FontWeight.Bold)
            val ls = Store.lastSeen
            Text("Last message seen: " + (if (ls == 0L) "none yet" else SimpleDateFormat("d MMM, h:mm:ss a", Locale.getDefault()).format(Date(ls))),
                color = MUTED, fontSize = 12.sp)
            val lg = Store.logs()
            if (lg.isEmpty()) Text("No money messages seen yet.", color = MUTED, fontSize = 12.sp)
            lg.forEach { Text(it, color = MUTED, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp)) }
        }
    }
}
