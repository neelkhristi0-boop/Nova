package com.laughterlabs.nova

/** Pure decisions (no Android code), so they can be unit-tested. */
object AgentRules {

    /** Money buttons: Boba never presses these. The user does the last tap. */
    private val money = Regex(
        "\\b(pay|buy|purchase|place (your )?order|order now|check ?out|transfer|send money|subscribe|recharge|book now|donate|place bid|invest|withdraw|deposit)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** Hard-to-undo or public buttons: Boba asks "yes or no" first. */
    private val risky = Regex(
        "\\b(delete|remove|uninstall|erase|reset|format|post|publish|share|unfriend|unfollow|block|sign out|log ?out|accept|agree|allow|install)\\b",
        RegexOption.IGNORE_CASE,
    )

    private val send = Regex("^send\\b", RegexOption.IGNORE_CASE)
    private val asksToSend = Regex(
        "\\b(send|message|msg|reply|mail|email|tell|text|write|ask|whatsapp|chat|dm|bhej|bhejo|bol|bolo|likh|likho|mokal|moklo)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** Bank, payment, trading, password and permission screens: never read, never touched, never sent to the AI. */
    private val privateApp = Regex(
        "bank|paisa|phonepe|paytm|one97|\\bupi|npci|bhim|mobikwik|dreamplug|groww|zerodha|upstox|angelbroking|wallet|authenticator|bitwarden|lastpass|1password|permissioncontroller|packageinstaller",
        RegexOption.IGNORE_CASE,
    )

    enum class Tap { OK, ASK, USER_MUST_DO }

    fun judgeTap(label: String, task: String): Tap = when {
        money.containsMatchIn(label) -> Tap.USER_MUST_DO
        risky.containsMatchIn(label) -> Tap.ASK
        send.containsMatchIn(label.trim()) && !asksToSend.containsMatchIn(task) -> Tap.ASK
        else -> Tap.OK
    }

    fun isPrivateApp(pkg: String) = privateApp.containsMatchIn(pkg)

    private val oneAction = Regex("^(?:send |write )?(?:a |an )?(?:whatsapp|message|msg|text|sms|tell|call|phone|dial|ring|type|mail|email)\\b")
    private val secondStep = Regex(
        "\\b(?:and|then|after that)\\s+(?:then |also )?(?:open|search|send|write|type|message|tell|call|play|find|click|tap|go|ask|post|reply|read|scroll|make|create|set|turn|show|check|copy|like|follow|comment)\\b",
    )

    /** "open Claude and write hello" = several steps. "message Rahul saying come and call me" = one. */
    fun isMultiStep(t: String) = !oneAction.containsMatchIn(t) && secondStep.containsMatchIn(t)

    private val quick = Regex(
        "^(?:(?:open|launch|start) \\S+(?: \\S+)?|(?:turn )?(?:on |off )?(?:the )?(?:flash ?light|torch)(?: on| off)|(?:go )?(?:home|back)|recent apps|(?:show )?notifications|" +
            "scroll (?:up|down)|volume (?:up|down)|mute|battery|what(?:'s| is) the time|take a screenshot|lock the phone)$",
    )

    /** Complete short commands that can run before the speech engine is finished. */
    fun isQuick(spoken: String): Boolean {
        val t = spoken.lowercase().trim()
        return quick.matches(t) && !Regex("\\b(and|then|the|my|a)$").containsMatchIn(t)
    }

    /** "open Instagram and search CNC" -> "instagram": Boba opens it at once while the AI plans the rest. */
    fun firstApp(t: String): String? =
        Regex("^(?:open|launch|start) (?:the |my )?(.+?)(?: app)? (?:and|then) ").find(t.lowercase())?.groupValues?.get(1)

    data class OpenAndType(val app: String, val text: String)

    /** Works without any AI: "open Claude and write a message hello there". */
    fun openAndType(t: String): OpenAndType? =
        Regex("^(?:open|launch|start) (?:the |my )?(.+?)(?: app)? and (?:write|type)(?: a message| message)?(?: saying| that)? (.+)$")
            .find(t)?.let { OpenAndType(it.groupValues[1], it.groupValues[2]) }

    data class Mail(val to: String, val subject: String, val body: String)

    /** "write a mail to Rahul about drawing saying please check it" */
    fun mail(t: String): Mail? =
        Regex("^(?:(?:open gmail and )?(?:write|send|compose|make) )?(?:a |an )?(?:e-?mail|mail|gmail)(?: to (.+?))?(?: about (.+?))?(?: (?:saying|that says|that) (.+))?$")
            .find(t)?.let { Mail(it.groupValues[1], it.groupValues[2], it.groupValues[3]) }

    /** The text exactly as spoken (matching is done in lower case, which would lose capitals). */
    fun original(raw: String, lower: String): String {
        val at = raw.indexOf(lower, ignoreCase = true)
        return if (lower.isNotEmpty() && at >= 0) raw.substring(at, at + lower.length) else lower
    }

    /** The AI sometimes wraps its JSON in extra words or ``` marks. */
    fun jsonIn(s: String): String {
        val a = s.indexOf('{'); val b = s.lastIndexOf('}')
        if (a < 0 || b <= a) throw IllegalArgumentException("no JSON in the AI's answer")
        return s.substring(a, b + 1)
    }
}
