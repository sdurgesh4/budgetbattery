package com.budgetbattery

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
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
    val bank: String, val vendor: String, val category: String, val raw: String
)

object Store {
    private var file: File? = null
    private val list = mutableListOf<Txn>()
    val rules = mutableMapOf<String, String>()
    var income = 0.0
    var balance = 0.0
    var incomeDay = 1
    var ready = false
    var lastSeen = 0L
    private val log = mutableListOf<String>()

    @Synchronized fun addLog(s: String) {
        log.add(0, s.replace(Regex("[0-9]{9,}"), "#"))
        if (log.size > 30) log.removeAt(log.size - 1)
    }

    @Synchronized fun logs(): List<String> = log.toList()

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
            o.optJSONObject("rules")?.let { r -> r.keys().forEach { k -> rules[k] = r.getString(k) } }
            val a = o.optJSONArray("txns") ?: JSONArray()
            for (i in 0 until a.length()) {
                val t = a.getJSONObject(i)
                list.add(Txn(t.getLong("id"), t.getLong("ts"), t.getDouble("amt"), t.getBoolean("dr"),
                    t.getString("bank"), t.getString("vendor"), t.getString("cat"), t.getString("raw")))
            }
        } catch (e: Exception) { }
    }

    @Synchronized fun all(): List<Txn> = list.toList()

    @Synchronized fun save() {
        val o = JSONObject().put("income", income).put("balance", balance)
            .put("day", incomeDay).put("ready", ready).put("rules", JSONObject(rules as Map<*, *>))
        val a = JSONArray()
        list.forEach {
            a.put(JSONObject().put("id", it.id).put("ts", it.ts).put("amt", it.amount).put("dr", it.debit)
                .put("bank", it.bank).put("vendor", it.vendor).put("cat", it.category).put("raw", it.raw))
        }
        o.put("txns", a)
        file?.writeText(o.toString())
    }

    @Synchronized fun add(t: Txn, dedupe: Boolean = true): Boolean {
        if (dedupe && list.any { it.debit == t.debit && it.amount == t.amount && Math.abs(it.ts - t.ts) < 90_000 }) return false
        list.add(0, t)
        balance += if (t.debit) -t.amount else t.amount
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
}

object Parser {
    private val amt = Regex("(?i)(?:\\brs\\.?|\\binr|₹)\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)")
    var reason = ""
    private val skipRe = Regex("(?i)\\b(otp|one time password|will be debited|requested|collect request|due date|apply now|pre-approved)\\b")
    private val amt2 = Regex("(?i)\\b(?:debited|credited|dr|cr)\\s*(?:by|with|for|of)?\\s*([0-9][0-9,]*(?:\\.[0-9]+)?)")
    private val upiV = Regex("(?i)\\bUPI[/-](?:P2[MA][/-])?[0-9]+[/-]([A-Za-z][A-Za-z0-9 &.]{2,25})")
    private val dr = Regex("\\b(debited|debit|dr|spent|paid|sent|withdrawn|withdrawal|purchase|deducted)\\b")
    private val cr = Regex("\\b(credited|cr|received|deposited|refund|refunded)\\b")
    private val ven = Regex("(?i)\\b(?:paid to|sent to|trf to|transfer to|to|at|by|from|towards|info[:\\- ]+)\\s+(?:vpa\\s+)?([A-Za-z0-9][A-Za-z0-9 &@._*-]{2,30})")
    private val cut = Regex("(?i)\\s+(on|ref|via|upi|txn|avl|using|from|for|dated|date|credited|debited)\\b|[.,;(]")
    private val bad = listOf("your ", "you ", "the ", "my ", "rs ", "account", "bank", "xx", "card", "upi", "ref", "inr", "rs.")
    private val banks = mapOf(
        "hdfc" to "HDFC", "sbi" to "SBI", "state bank" to "SBI", "icici" to "ICICI", "axis" to "Axis",
        "kotak" to "Kotak", "pnb" to "PNB", "punjab national" to "PNB", "baroda" to "BoB", "canara" to "Canara",
        "idfc" to "IDFC First", "yes bank" to "Yes Bank", "indusind" to "IndusInd", "union bank" to "Union Bank",
        "paytm payments" to "Paytm Bank", "federal" to "Federal", "bank of india" to "BoI"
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
        "EMI & Rent" to listOf("rent", "emi", "loan", "insurance", "lic ", "premium")
    )

    fun names(): List<String> = cats.map { it.first } + listOf("Transfer", "Other")

    fun parse(pkg: String, title: String, body: String, ts: Long): Txn? {
        val text = "$title. $body".replace("\n", " ")
        val low = text.lowercase()
        if (skipRe.containsMatchIn(low)) { reason = "skipped: OTP, request or offer word"; return null }
        var raw = amt.findAll(text).firstOrNull { r ->
            val pre = text.substring(maxOf(0, r.range.first - 20), r.range.first).lowercase()
            !pre.contains("bal") && !pre.contains("limit")
        }?.groupValues?.get(1)
        if (raw == null) raw = amt2.find(text)?.groupValues?.get(1)
        val amount = raw?.replace(",", "")?.toDoubleOrNull()
        if (amount == null || amount <= 0) { reason = "no amount found"; return null }
        val d = dr.find(low)?.range?.first ?: Int.MAX_VALUE
        val c = cr.find(low)?.range?.first ?: Int.MAX_VALUE
        if (d == Int.MAX_VALUE && c == Int.MAX_VALUE) { reason = "no debit or credit word"; return null }
        val debit = d < c
        val bank = banks.entries.firstOrNull { low.contains(it.key) }?.value ?: apps[pkg] ?: title.take(14).ifBlank { "Unknown" }
        val vendor = vendorOf(text)
        val id = System.currentTimeMillis() * 1000 + (0..999).random()
        reason = "ok"
        return Txn(id, ts, amount, debit, bank, vendor, categorize(vendor, low, debit), text.take(200))
    }

    private fun vendorOf(t: String): String {
        upiV.find(t)?.let { m -> val u = m.groupValues[1].trim(); if (u.length >= 3) return u.take(24) }
        for (m in ven.findAll(t)) {
            var v = m.groupValues[1]
            cut.find(v)?.let { v = v.substring(0, it.range.first) }
            v = v.trim().trimEnd('-', '.', '*')
            if ('@' in v && v.substringBefore('@').length >= 3) v = v.substringBefore('@')
            val l = "${v.lowercase()} "
            if (v.length >= 3 && bad.none { l.startsWith(it) }) return v.take(24)
        }
        return "Unknown"
    }

    fun categorize(vendor: String, low: String, debit: Boolean): String {
        if (!debit) return if ("salary" in low) "Salary" else "Income"
        Store.rules[vendor.lowercase()]?.let { return it }
        val v = "${vendor.lowercase()} "
        cats.firstOrNull { (_, k) -> k.any { v.contains(it) } }?.let { return it.first }
        cats.firstOrNull { (_, k) -> k.any { low.contains(it) } }?.let { return it.first }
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

    fun month(): List<Txn> {
        val c = Calendar.getInstance()
        c.set(Calendar.DAY_OF_MONTH, 1)
        val start = dayStart(c.timeInMillis)
        return Store.all().filter { it.ts >= start }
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
        var left = Store.balance
        var n = 0
        while (left > 0 && n < 365) {
            val w = (todayW + n + 1) % 7
            val e = if (span >= 14 && cnt[w] > 0) per[w] / cnt[w] else avg
            if (e > left) break
            left -= e
            n++
        }
        val pct = if (Store.income > 0) (Store.balance / Store.income * 100).coerceIn(0.0, 100.0).toInt() else 0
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
        val body = "Balance " + fmt(Store.balance) + ". Lasts " + span + "."
        val pi = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(c, "bal").setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title).setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setContentIntent(pi).setAutoCancel(true).build()
        nm.notify((t.id % 100000).toInt(), n)
    }
}

class NotifService : NotificationListenerService() {
    private val moneyish = Regex("(?i)\\b(rs|inr|debited|credited|dr|cr)\\b|₹")

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        Store.init(applicationContext)
        Store.lastSeen = System.currentTimeMillis()
        if (!Store.ready) return
        val e = sbn.notification.extras
        val title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
        val body = (e.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: e.getCharSequence(Notification.EXTRA_TEXT))?.toString() ?: ""
        val head = sbn.packageName.substringAfterLast('.') + " | " + title.take(20) + " | " + body.take(150).replace("\n", " ")
        val t = Parser.parse(sbn.packageName, title, body, sbn.postTime)
        if (t == null) {
            if (moneyish.containsMatchIn("$title $body")) Store.addLog(head + " => " + Parser.reason)
            return
        }
        val added = Store.add(t)
        Store.addLog(head + " => " + (if (added) "ADDED " + (if (t.debit) "debit " else "credit ") + t.amount + " " + t.vendor else "duplicate ignored"))
        if (added) Notifier.alert(applicationContext, t)
    }
}
