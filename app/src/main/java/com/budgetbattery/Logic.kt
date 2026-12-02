package com.budgetbattery

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Telephony
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class Txn(
    val id: Long, val ts: Long, val amount: Double, val debit: Boolean,
    val bank: String, val vendor: String, val category: String, val raw: String,
    val acct: String = "", val bal: Double = -1.0
)
data class Miss(val ts: Long, val addr: String, val body: String)
data class Acct(val bank: String, val acct: String, val bal: Double, val ts: Long)

object Store {
    private var file: File? = null
    private val list = mutableListOf<Txn>()
    private val miss = mutableListOf<Miss>()
    private val dismissed = mutableSetOf<Int>()
    private val log = mutableListOf<String>()
    val rules = mutableMapOf<String, String>()
    val budgets = mutableMapOf<String, Double>()
    var income = 0.0
    var balance = 0.0
    var incomeDay = 1
    var ready = false
    var imported = false
    var autoBal = true
    var lastSeen = 0L

    @Synchronized fun init(c: Context) {
        if (file != null) return
        val f = File(c.filesDir, "state.json")
        file = f
        try {
            val o = JSONObject(f.readText())
            income = o.optDouble("income", 0.0)
            balance = o.optDouble("balance", 0.0)
            incomeDay = o.optInt("day", 1)
            ready = o.optBoolean("ready", false)
            imported = o.optBoolean("imp", false)
            autoBal = o.optBoolean("auto", true)
            o.optJSONObject("rules")?.let { r -> r.keys().forEach { k -> rules[k] = r.getString(k) } }
            o.optJSONObject("budgets")?.let { r -> r.keys().forEach { k -> budgets[k] = r.getDouble(k) } }
            o.optJSONArray("dis")?.let { a -> for (i in 0 until a.length()) dismissed.add(a.getInt(i)) }
            o.optJSONArray("miss")?.let { a ->
                for (i in 0 until a.length()) {
                    val m = a.getJSONObject(i)
                    miss.add(Miss(m.getLong("ts"), m.getString("addr"), m.getString("body")))
                }
            }
            val a = o.optJSONArray("txns") ?: JSONArray()
            for (i in 0 until a.length()) {
                val t = a.getJSONObject(i)
                list.add(Txn(t.getLong("id"), t.getLong("ts"), t.getDouble("amt"), t.getBoolean("dr"),
                    t.getString("bank"), t.getString("vendor"), t.getString("cat"), t.getString("raw"),
                    t.optString("acct", ""), t.optDouble("bal", -1.0)))
            }
        } catch (e: Exception) { }
    }

    @Synchronized fun all(): List<Txn> = list.sortedByDescending { it.ts }

    @Synchronized fun save() {
        val o = JSONObject().put("income", income).put("balance", balance).put("day", incomeDay)
            .put("ready", ready).put("imp", imported).put("auto", autoBal)
            .put("rules", JSONObject(rules as Map<*, *>)).put("budgets", JSONObject(budgets as Map<*, *>))
            .put("dis", JSONArray(dismissed.toList()))
        val ma = JSONArray()
        miss.forEach { ma.put(JSONObject().put("ts", it.ts).put("addr", it.addr).put("body", it.body)) }
        val a = JSONArray()
        list.forEach {
            a.put(JSONObject().put("id", it.id).put("ts", it.ts).put("amt", it.amount).put("dr", it.debit)
                .put("bank", it.bank).put("vendor", it.vendor).put("cat", it.category).put("raw", it.raw)
                .put("acct", it.acct).put("bal", it.bal))
        }
        o.put("miss", ma).put("txns", a)
        file?.writeText(o.toString())
    }

    @Synchronized fun add(t: Txn, dedupe: Boolean = true, adjust: Boolean = true): Boolean {
        if (dedupe && list.any { (it.raw == t.raw && t.raw != "manual") || (it.debit == t.debit && it.amount == t.amount && Math.abs(it.ts - t.ts) < 90_000) }) return false
        list.add(0, t)
        if (adjust) balance += if (t.debit) -t.amount else t.amount
        save()
        return true
    }

    @Synchronized fun label(id: Long, cat: String) {
        val v = list.firstOrNull { it.id == id }?.vendor ?: return
        for (i in list.indices) {
            val t = list[i]
            if (t.id == id || (v != "Unknown" && t.vendor == v && t.category == "Unknown")) list[i] = t.copy(category = cat)
        }
        if (v != "Unknown") rules[v.lowercase()] = cat
        save()
    }

    @Synchronized fun setBudget(cat: String, v: Double) {
        if (v <= 0) budgets.remove(cat) else budgets[cat] = v
        save()
    }

    @Synchronized fun accounts(): List<Acct> {
        val withBal = list.filter { it.bal >= 0 }
        val known = withBal.filter { it.acct.isNotEmpty() }.groupBy { it.bank }.mapValues { e -> e.value.map { it.acct }.distinct() }
        val keyed = withBal.map { t ->
            val a = if (t.acct.isNotEmpty()) t.acct else (known[t.bank]?.singleOrNull() ?: "")
            Pair(t.bank + "|" + a, t.copy(acct = a))
        }
        return keyed.groupBy { it.first }.map { e ->
            val l = e.value.map { it.second }.maxByOrNull { it.ts }!!
            Acct(l.bank, l.acct, l.bal, l.ts)
        }.sortedByDescending { it.bal }
    }

    @Synchronized fun balanceNow(): Double {
        if (!autoBal) return balance
        val a = accounts()
        if (a.isEmpty()) return balance
        val cash = list.filter { it.raw == "manual" }.sumOf { if (it.debit) -it.amount else it.amount }
        return a.sumOf { it.bal } + cash
    }

    @Synchronized fun addMiss(addr: String, body: String, ts: Long) {
        if (dismissed.contains(body.hashCode()) || miss.any { it.body == body }) return
        miss.add(0, Miss(ts, addr, body))
        if (miss.size > 60) miss.removeAt(miss.size - 1)
        save()
    }

    @Synchronized fun misses(): List<Miss> = miss.toList()

    @Synchronized fun dropMissBody(b: String) {
        if (miss.removeAll { it.body == b }) save()
    }

    @Synchronized fun dismissMiss(b: String) {
        dismissed.add(b.hashCode())
        miss.removeAll { it.body == b }
        save()
    }

    fun addFromMiss(m: Miss, amount: Double?, debit: Boolean, vendor: String) {
        if (amount == null || amount <= 0) return
        val name = vendor.trim().ifBlank { "Unknown" }
        val now = System.currentTimeMillis()
        val t = Txn(Parser.newId(), m.ts, amount, debit, Parser.bankOf("sms", m.addr, m.body.lowercase()), name,
            Parser.categorize(name, m.body.lowercase(), debit), m.body.take(200), Parser.acctOf(m.body), Parser.balOf(m.body))
        add(t, false, now - m.ts < 2 * 86_400_000L)
        dropMissBody(m.body)
    }

    @Synchronized fun addLog(s: String) {
        log.add(0, s.replace(Regex("[0-9]{9,}"), "#"))
        if (log.size > 30) log.removeAt(log.size - 1)
    }

    @Synchronized fun logs(): List<String> = log.toList()
}

object Parser {
    var reason = ""
    private var seq = 0L
    @Synchronized fun newId(): Long = System.currentTimeMillis() * 1000 + (seq++ % 1000)
    private const val N = "([0-9][0-9,]*(?:\\.[0-9]{1,2})?)"
    private const val CUR = "(?:rs[.:]?|inr[.:]?|₹)"
    private val skipRe = Regex("(?i)\\b(otp|one time password|will be debited|will be credited|requested|collect request|due date|apply now|pre-approved|minimum amount due|min amt due|is due|bill generated)\\b")
    private val amt = Regex("(?i)(?:\\brs[.:]?|\\binr[.:]?|₹)\\s*$N")
    private val amt2 = Regex("(?i)\\b(?:debited|credited|dr|cr)\\s*(?:by|with|for|of)?\\s*$CUR?\\s*$N")
    private val amt3 = Regex("(?i)$N\\s*(?:rs|inr)\\b")
    private val amt4 = Regex("(?i)\\b(?:amount|amt)\\s*(?:of|:|-)?\\s*$CUR?\\s*$N")
    private val balRe = Regex("(?i)\\b(?:avl\\.?\\s*bal(?:ance)?|available\\s*bal(?:ance)?|clr\\s*bal|bal(?:ance)?)\\s*(?:is|:|-)?\\s*$CUR?\\s*$N")
    private val acctRe = Regex("(?i)\\b(?:a/c|acct|ac|account|card)\\b[^0-9A-Za-z]{0,3}(?:no\\.?\\s*)?(?:ending(?:\\s+with|\\s+in)?\\s*)?[xX*]*\\s*([0-9]{3,4})\\b")
    private val dr = Regex("\\b(debited|debit|dr|spent|paid|sent|withdrawn|withdrawal|purchase|purchased|deducted|transferred to)\\b")
    private val cr = Regex("\\b(credited|cr|received|deposited|refund|refunded|reversed|reversal|transferred from)\\b")
    private val weak = Regex("\\b(txn of|transaction of|used at|used for|charged|autopay|auto debit|payment successful|paid successfully)\\b")
    private val ven = Regex("(?i)\\b(?:paid to|sent to|trf to|transfer to|to|at|by|from|towards|info[:\\- ]+)\\s+(?:vpa\\s+)?([A-Za-z0-9][A-Za-z0-9 &@._*-]{2,30})")
    private val cut = Regex("(?i)\\s+(on|ref\\w*|via|upi|txn|avl|using|from|for|dated|date|credited|debited)\\b|[.,;(]")
    private val tail = Regex("(?i)\\s+(sms|not|if|call|avl|bal|ref\\w*|ur|dispute|block|txn|on|via)\\b.*$")
    private val fav = Regex("(?i)\\bfv[.:\\s]+([A-Za-z][A-Za-z ]{1,24})")
    private val upiV = Regex("(?i)\\bUPI[/-](?:P2[MA]|DR|CR)?[/-]?[0-9]+[/-]([A-Za-z][A-Za-z0-9 &.]{2,25})")
    private val xfer = Regex("(?i)\\b(by mb|imps|neft|rtgs|mobile banking|fund transfer)\\b")
    private val bad = listOf("your ", "you ", "the ", "my ", "rs ", "account", "bank", "xx", "card", "upi", "ref", "inr", "rs.")
    private val banks = linkedMapOf(
        "hdfc" to "HDFC", "state bank" to "SBI", "sbi" to "SBI", "icici" to "ICICI", "axis" to "Axis",
        "kotak" to "Kotak", "pnb" to "PNB", "punjab national" to "PNB", "baroda" to "BoB", "canara" to "Canara", "canbnk" to "Canara",
        "idfc" to "IDFC First", "yes bank" to "Yes Bank", "yesbnk" to "Yes Bank", "indusind" to "IndusInd",
        "union bank" to "Union Bank", "unionb" to "Union Bank", "paytm payments" to "Paytm Bank", "federal" to "Federal",
        "bank of india" to "BoI", "indian bank" to "Indian Bank", "indbnk" to "Indian Bank", "bandhan" to "Bandhan",
        "idbi" to "IDBI", "central bank" to "Central Bank", "rbl" to "RBL", "au small" to "AU Bank"
    )
    private val apps = mapOf(
        "com.google.android.apps.nbu.paisa.user" to "GPay", "com.phonepe.app" to "PhonePe",
        "net.one97.paytm" to "Paytm", "in.org.npci.upiapp" to "BHIM"
    )
    private val cats = listOf(
        "Grocery" to listOf("bigbasket", "blinkit", "zepto", "dmart", "jiomart", "instamart", "grofers", "reliance fresh", "supermarket", "kirana", "grocer"),
        "Dairy" to listOf("amul", "mother dairy", "milk", "dairy", "gokul", "nandini"),
        "Food" to listOf("swiggy", "zomato", "domino", "mcdonald", "kfc", "pizza", "restaurant", "cafe", "starbucks", "burger", "eatsure"),
        "Travel" to listOf("uber", "ola ", "rapido", "irctc", "redbus", "makemytrip", "goibibo", "indigo", "air india", "fastag", "metro", "cleartrip", "ixigo"),
        "Fuel" to listOf("hpcl", "bpcl", "iocl", "indian oil", "petrol", "fuel", "shell"),
        "Electronics" to listOf("croma", "reliance digital", "vijay sales", "apple", "samsung", "oneplus", "boat", "imagine"),
        "Shopping" to listOf("amazon", "flipkart", "myntra", "ajio", "meesho", "nykaa", "lenskart", "decathlon", "zara", "lifestyle"),
        "Bills" to listOf("jio", "airtel", "vodafone", "bsnl", "electric", "tata power", "adani", "broadband", "recharge", "dth"),
        "Entertainment" to listOf("netflix", "hotstar", "spotify", "prime video", "bookmyshow", "pvr", "inox", "youtube", "sonyliv"),
        "Health" to listOf("apollo", "pharmeasy", "1mg", "netmeds", "hospital", "clinic", "pharmacy", "medical"),
        "Education" to listOf("udemy", "coursera", "school", "college", "fees", "unacademy"),
        "EMI & Rent" to listOf("rent", "emi", "loan", "insurance", "lic ", "premium"),
        "Cash" to listOf("atm ", "atm-", "cash wdl", "cash withdrawal")
    )

    fun names(): List<String> = cats.map { it.first } + listOf("Transfer", "Other")

    private fun firstAmt(re: Regex, text: String): Double? {
        for (m in re.findAll(text)) {
            val pre = text.substring(maxOf(0, m.range.first - 20), m.range.first).lowercase()
            if (pre.contains("bal") || pre.contains("limit") || pre.contains("avl")) continue
            val v = m.groupValues[1].replace(",", "").toDoubleOrNull() ?: continue
            if (v > 0) return v
        }
        return null
    }

    private fun anyAmt(t: String): Double? = firstAmt(amt, t) ?: firstAmt(amt3, t) ?: firstAmt(amt2, t) ?: firstAmt(amt4, t)

    fun loose(body: String): String {
        val a = anyAmt(body)
        if (a != null) return String.format(Locale.US, "%.2f", a).removeSuffix(".00")
        return Regex("[0-9][0-9,]*\\.[0-9]{1,2}").find(body)?.value?.replace(",", "") ?: ""
    }

    fun balOf(t: String): Double = balRe.find(t)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull() ?: -1.0

    fun acctOf(t: String): String = acctRe.find(t)?.groupValues?.get(1) ?: ""

    fun bankOf(pkg: String, title: String, low: String): String =
        banks.entries.firstOrNull { low.contains(it.key) }?.value ?: apps[pkg] ?: title.take(14).ifBlank { "Unknown" }

    fun parse(pkg: String, title: String, body: String, ts: Long): Txn? {
        val text = "$title. $body".replace("\n", " ")
        val low = text.lowercase()
        if (skipRe.containsMatchIn(low)) { reason = "skipped (OTP, due or offer)"; return null }
        val amount = anyAmt(text)
        if (amount == null) { reason = "no amount found"; return null }
        var d = dr.find(low)?.range?.first ?: Int.MAX_VALUE
        val c = cr.find(low)?.range?.first ?: Int.MAX_VALUE
        if (d == Int.MAX_VALUE && c == Int.MAX_VALUE) d = weak.find(low)?.range?.first ?: Int.MAX_VALUE
        if (d == Int.MAX_VALUE && c == Int.MAX_VALUE) { reason = "no debit or credit word"; return null }
        val debit = d < c
        val vendor = vendorOf(text)
        val id = newId()
        reason = "ok"
        return Txn(id, ts, amount, debit, bankOf(pkg, title, low), vendor, categorize(vendor, low, debit),
            body.take(200), acctOf(text), balOf(text))
    }

    private fun clean(s: String): String {
        var v = s.replace(tail, "").trim().trimEnd('-', '.', '*')
        if ('@' in v && v.substringBefore('@').length >= 3) v = v.substringBefore('@')
        return v
    }

    private fun vendorOf(t: String): String {
        fav.find(t)?.let { m -> val u = clean(m.groupValues[1]); if (u.length >= 3) return u.take(24) }
        upiV.find(t)?.let { m -> val u = clean(m.groupValues[1]); if (u.length >= 3) return u.take(24) }
        var pos = 0
        while (pos < t.length) {
            val m = ven.find(t, pos) ?: break
            pos = m.range.first + 1
            var v = m.groupValues[1]
            cut.find(v)?.let { v = v.substring(0, it.range.first) }
            v = clean(v)
            val l = "${v.lowercase()} "
            if (v.length >= 3 && v.any { it.isLetter() } && !l.contains("bank") && bad.none { l.startsWith(it) }) return v.take(24)
        }
        return "Unknown"
    }

    fun categorize(vendor: String, low: String, debit: Boolean): String {
        if (!debit) return if ("salary" in low) "Salary" else "Income"
        Store.rules[vendor.lowercase()]?.let { return it }
        val v = "${vendor.lowercase()} "
        cats.firstOrNull { (_, k) -> k.any { v.contains(it) } }?.let { return it.first }
        cats.firstOrNull { (_, k) -> k.any { low.contains(it) } }?.let { return it.first }
        if (xfer.containsMatchIn(low)) return "Transfer"
        return "Unknown"
    }
}

data class Runway(val days: Int, val date: Long, val pct: Int, val avg: Double, val daysToIncome: Int)

object Forecast {
    private const val DAY = 86_400_000L

    private fun dayStart(ts: Long): Long {
        val c = Calendar.getInstance()
        c.timeInMillis = ts
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }

    private fun dow(ts: Long): Int = Calendar.getInstance().apply { timeInMillis = ts }.get(Calendar.DAY_OF_WEEK) - 1

    fun month(off: Int = 0): List<Txn> {
        val c = Calendar.getInstance()
        c.set(Calendar.DAY_OF_MONTH, 1)
        c.add(Calendar.MONTH, off)
        val s = dayStart(c.timeInMillis)
        c.add(Calendar.MONTH, 1)
        val e = dayStart(c.timeInMillis)
        return Store.all().filter { it.ts >= s && it.ts < e }
    }

    fun monthLabel(off: Int): String {
        val c = Calendar.getInstance()
        c.set(Calendar.DAY_OF_MONTH, 1)
        c.add(Calendar.MONTH, off)
        return SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(c.time)
    }

    fun daysToIncome(): Int {
        val c = Calendar.getInstance()
        val today = c.get(Calendar.DAY_OF_MONTH)
        val dim = c.getActualMaximum(Calendar.DAY_OF_MONTH)
        val d = Store.incomeDay.coerceAtMost(dim)
        return if (d > today) d - today else dim - today + Store.incomeDay.coerceAtMost(28)
    }

    fun compute(): Runway {
        val all = Store.all()
        val today = dayStart(System.currentTimeMillis())
        val spends = all.filter { it.debit }
        val first = all.minOfOrNull { it.ts } ?: today
        val span = ((today - dayStart(first)) / DAY + 1).toInt().coerceIn(1, 30)
        val per = DoubleArray(7)
        val cnt = IntArray(7)
        var total = 0.0
        for (d in 0 until span) {
            val s = today - d * DAY
            val w = dow(s)
            val sum = spends.filter { it.ts >= s && it.ts < s + DAY }.sumOf { it.amount }
            per[w] += sum; cnt[w]++; total += sum
        }
        val avg = total / span
        val todayW = dow(today)
        val bal = Store.balanceNow()
        var left = bal
        var n = 0
        while (left > 0 && n < 365) {
            val w = (todayW + n + 1) % 7
            val e = if (span >= 14 && cnt[w] > 0) per[w] / cnt[w] else avg
            if (e > left) break
            left -= e
            n++
        }
        val pct = if (Store.income > 0) (bal / Store.income * 100).coerceIn(0.0, 100.0).toInt() else 0
        return Runway(n, today + n * DAY, pct, avg, daysToIncome())
    }
}

object Notifier {
    fun fmt(v: Double): String = "₹" + "%,.0f".format(v)

    fun alert(c: Context, t: Txn) {
        val r = Forecast.compute()
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("bal", "Balance alerts", NotificationManager.IMPORTANCE_HIGH))
        val d = SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(r.date))
        val span = if (r.days >= 365) "more than a year" else "till $d (${r.days} days)"
        val title = (if (t.debit) "Spent " else "Received ") + fmt(t.amount) + " · " + t.vendor
        var body = "Balance " + fmt(Store.balanceNow()) + ". Lasts " + span + "."
        val b = Store.budgets[t.category]
        if (t.debit && b != null && b > 0) {
            val used = Forecast.month(0).filter { it.debit && it.category == t.category }.sumOf { it.amount } / b * 100
            if (used >= 80) body += "\n" + t.category + " budget " + (if (used >= 100) "exceeded." else used.toInt().toString() + "% used.")
        }
        val pi = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(c, "bal").setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title).setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setContentIntent(pi).setAutoCancel(true).build()
        nm.notify((t.id % 100000).toInt(), n)
    }
}

object Ingest {
    val moneyish = Regex("(?i)\\b(rs|inr|debited|credited|dr|cr)\\b|₹")
    private val activity = Regex("(?i)\\b(a/c|acct|account|card|upi|txn|transaction|imps|neft|rtgs|atm|pos|debit|credit)\\b")

    fun bankSender(a: String): Boolean {
        val x = a.trim()
        return x.isNotEmpty() && !x[0].isDigit() && x[0] != '+' && !x.uppercase().endsWith("-P")
    }

    fun process(c: Context, src: String, who: String, body: String, ts: Long, live: Boolean): Boolean {
        val head = src.substringAfterLast('.') + " | " + who.take(20) + " | " + body.take(150).replace("\n", " ")
        val t = Parser.parse(src, who, body, ts)
        if (t == null) {
            val r = Parser.reason
            if (moneyish.containsMatchIn(body)) {
                if (live) Store.addLog(head + " => " + r)
                if (src == "sms" && r == "no debit or credit word" && activity.containsMatchIn(body)) Store.addMiss(who, body, ts)
            }
            return false
        }
        Store.dropMissBody(body)
        val added = Store.add(t, true, live)
        if (live) {
            Store.addLog(head + " => " + (if (added) "ADDED " + (if (t.debit) "debit " else "credit ") + t.amount + " " + t.vendor else "duplicate ignored"))
            if (added) Notifier.alert(c, t)
        }
        return added
    }
}

object SmsImport {
    fun run(c: Context, days: Int): Int {
        Store.init(c)
        var n = 0
        val since = System.currentTimeMillis() - days * 86_400_000L
        val cur = c.contentResolver.query(Telephony.Sms.Inbox.CONTENT_URI, arrayOf("address", "body", "date"),
            "date > ?", arrayOf(since.toString()), "date ASC") ?: return 0
        cur.use {
            while (it.moveToNext()) {
                val addr = it.getString(0) ?: ""
                if (!Ingest.bankSender(addr)) continue
                if (Ingest.process(c, "sms", addr, it.getString(1) ?: "", it.getLong(2), false)) n++
            }
        }
        return n
    }
}

class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val msgs = Telephony.Sms.Intents.getMessagesFromIntent(i)
        if (msgs == null || msgs.isEmpty()) return
        val app = c.applicationContext
        Store.init(app)
        Store.lastSeen = System.currentTimeMillis()
        if (!Store.ready) return
        val addr = msgs[0].originatingAddress ?: ""
        if (!Ingest.bankSender(addr)) return
        val body = msgs.joinToString("") { it.messageBody ?: "" }
        Ingest.process(app, "sms", addr, body, System.currentTimeMillis(), true)
    }
}

class NotifService : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        Store.init(applicationContext)
        Store.lastSeen = System.currentTimeMillis()
        if (!Store.ready) return
        val e = sbn.notification.extras
        val title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
        var body = (e.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: e.getCharSequence(Notification.EXTRA_TEXT))?.toString() ?: ""
        if (body.isBlank()) {
            val last = e.getParcelableArray(Notification.EXTRA_MESSAGES)?.lastOrNull() as? Bundle
            body = last?.getCharSequence("text")?.toString() ?: ""
        }
        Ingest.process(applicationContext, sbn.packageName, title, body, sbn.postTime, true)
    }
}
