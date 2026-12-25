package com.noshy.seshat.ui

/**
 * The actions the model may ask for. Nothing here deletes anything: deleting is the user's, always.
 *
 * The declarations are built by hand so their exact shape can be checked on a plain JVM.
 */
object Tools {

    const val LIST_GROUPS = "list_groups"
    const val MOVE_CHAT = "move_chat_to_group"
    const val RENAME_CHAT = "rename_chat"
    const val LIST_FILES = "list_files"
    const val SEARCH_FILES = "search_files"
    const val SEND_FILE = "send_file_to_chat"
    const val OPEN_FILE = "open_file"
    const val ANALYZE = "analyze_current_file"
    const val APPLY_FILTER = "apply_filter"
    const val LIST_CHATS = "list_chats"
    const val CREATE_GROUP = "create_group"
    const val RENAME_GROUP = "rename_group"
    const val MOVE_CHATS = "move_chats_to_group"
    const val ORGANIZE = "organize_chats"
    const val MOVE_GROUP = "move_group_to_group"
    const val REORDER_CHATS = "reorder_chats"
    const val REORDER_GROUPS = "reorder_groups"
    const val INSPECT = "inspect_organization"
    const val UNDO = "undo_last_action"
    const val DELETE_GROUP = "delete_group"
    const val SUGGEST_ORG = "suggest_organization"
    const val DEEP = "analyze_deep"
    const val MERGE = "merge_pdfs"
    const val SPLIT = "split_pdf"
    const val REORDER_PAGES = "reorder_pages"
    const val ROTATE = "rotate_pages"
    const val DELETE_PAGES = "delete_pages"
    const val IMAGES_TO_PDF = "images_to_pdf"
    const val PDF_TO_IMAGES = "pdf_to_images"
    const val ANALYZE_AUDIO = "analyze_audio"
    const val WHITEN = "whiten_background"

    /** every name the dispatcher accepts; anything else is refused */
    val names = listOf(
        LIST_GROUPS, LIST_CHATS, CREATE_GROUP, RENAME_GROUP, MOVE_CHAT, MOVE_CHATS, ORGANIZE,
        MOVE_GROUP, REORDER_CHATS, REORDER_GROUPS, INSPECT, UNDO, DELETE_GROUP, SUGGEST_ORG, DEEP,
        MERGE, SPLIT, REORDER_PAGES, ROTATE, DELETE_PAGES, IMAGES_TO_PDF, PDF_TO_IMAGES, ANALYZE_AUDIO,
        WHITEN,
        RENAME_CHAT, LIST_FILES, SEARCH_FILES, SEND_FILE, OPEN_FILE, ANALYZE, APPLY_FILTER
    )

    /** one declared argument: its name and what it means */
    data class Arg(val name: String, val about: String, val required: Boolean = true)

    /** one declared action, the same facts in both shapes the providers want */
    data class Spec(val name: String, val about: String, val args: List<Arg> = emptyList())

    val specs = listOf(
        Spec(LIST_GROUPS, "أسماء جروبات الشاتات الموجودة وعدد الشاتات في كل واحد"),
        Spec(MOVE_CHAT, "نقل شات إلى جروب موجود بالاسم",
            listOf(Arg("chat", "اسم الشات"), Arg("group", "اسم جروب موجود بالحرف"))),
        Spec(RENAME_CHAT, "تغيير اسم شات",
            listOf(Arg("chat", "اسم الشات"), Arg("name", "الاسم الجديد"))),
        Spec(LIST_FILES, "ملفات التطبيق وأحجامها، واختياريًا ملفات جروب واحد",
            listOf(Arg("group", "اسم الجروب أو اتركه فاضي", required = false))),
        Spec(SEARCH_FILES, "البحث في ملفات التطبيق بالاسم",
            listOf(Arg("query", "جزء من اسم الملف"))),
        Spec(SEND_FILE, "إرسال ملف من ملفات التطبيق كفقاعة في الشات الحالي",
            listOf(Arg("file", "اسم الملف أو جزء منه"))),
        Spec(OPEN_FILE, "فتح ملف من ملفات التطبيق ليكون هو الملف الحالي",
            listOf(Arg("file", "اسم الملف أو جزء منه"))),
        Spec(ANALYZE, "تحليل الملف المفتوح حاليًا"),
        Spec(APPLY_FILTER, "تشغيل فلتر على الملف المفتوح: تحسين أو بدون علامة مائية",
            listOf(Arg("filter", "تحسين أو بدون علامة مائية"))),
        Spec(LIST_CHATS, "أسماء الشاتات والجروب اللي كل واحد فيه",
            listOf(Arg("group", "اسم الجروب أو اتركه فاضي لكل الشاتات", required = false))),
        Spec(CREATE_GROUP, "إنشاء جروب جديد باسم",
            listOf(Arg("group", "اسم الجروب الجديد"))),
        Spec(RENAME_GROUP, "تغيير اسم جروب موجود",
            listOf(Arg("group", "اسم الجروب الحالي"), Arg("name", "الاسم الجديد"))),
        Spec(MOVE_CHATS, "نقل أكتر من شات لجروب واحد مرة واحدة",
            listOf(Arg("chats", "أسماء الشاتات مفصولة بفاصلة"), Arg("group", "اسم جروب موجود"))),
        Spec(ORGANIZE, "تنظيم الشاتات: يقسّمها على جروبات حسب مواضيعها وينقلها"),
        Spec(MOVE_GROUP, "نقل جروب جوه جروب تاني (جروبات متداخلة)",
            listOf(Arg("group", "اسم الجروب اللي هيتنقل"), Arg("parent", "اسم الجروب الأب، أو «الجذر»"))),
        Spec(REORDER_CHATS, "ترتيب الشاتات جوه جروب بالأسماء بالترتيب المطلوب",
            listOf(Arg("chats", "أسماء الشاتات بالترتيب مفصولة بفاصلة"), Arg("group", "اسم الجروب", required = false))),
        Spec(REORDER_GROUPS, "ترتيب الجروبات تحت أب واحد بالأسماء",
            listOf(Arg("groups", "أسماء الجروبات بالترتيب مفصولة بفاصلة"), Arg("parent", "اسم الأب أو «الجذر»", required = false))),
        Spec(INSPECT, "هيكل التنظيم كامل: كل جروب وأبوه وشاتاته — للمراجعة قبل أي قرار"),
        Spec(UNDO, "تراجع عن آخر خطوة تنظيم واحدة"),
        Spec(DELETE_GROUP, "حذف جروب — الشاتات والجروبات اللي جواه بيتنقلوا للمستوى اللي فوق، ومحتاج موافقة المستخدم",
            listOf(Arg("group", "اسم الجروب المطلوب حذفه"))),
        Spec(WHITEN, "تبييض خلفية الصفحات المصوّرة (خفيف/متوسط/قوي) — بيعرض معاينة الأول",
            listOf(Arg("level", "خفيف أو متوسط أو قوي", required = false))),
        Spec(ANALYZE_AUDIO, "سماع آخر تسجيل صوتي في الشات وفهم اللي فيه",
            listOf(Arg("file", "مسار التسجيل أو اتركه فاضي لآخر تسجيل", required = false))),
        Spec(MERGE, "دمج ملفين PDF أو أكتر في ملف واحد بالترتيب",
            listOf(Arg("files", "أسماء الملفات مفصولة بفاصلة"))),
        Spec(SPLIT, "تقسيم الملف المفتوح: صفحات مختارة أو نطاقات في ملف جديد",
            listOf(Arg("ranges", "مثال: 1-3,5,8-9"))),
        Spec(REORDER_PAGES, "ترتيب صفحات الملف المفتوح من جديد",
            listOf(Arg("order", "أرقام الصفحات بالترتيب المطلوب، مثال: 3,1,2"))),
        Spec(ROTATE, "تدوير صفحات الملف المفتوح",
            listOf(Arg("pages", "كل الصفحات أو نطاق مثل 1-3"), Arg("degrees", "90 أو 180 أو 270"))),
        Spec(DELETE_PAGES, "حذف صفحات من الملف المفتوح في ملف جديد",
            listOf(Arg("pages", "أرقام الصفحات أو نطاقات"))),
        Spec(IMAGES_TO_PDF, "تحويل صور إلى ملف PDF واحد",
            listOf(Arg("files", "أسماء الصور مفصولة بفاصلة"))),
        Spec(PDF_TO_IMAGES, "تصدير صفحات الملف المفتوح كصور PNG"),
        Spec(DEEP, "تحليل عميق للملف المفتوح (كلمات، صور، لغة، صفحات فاضية) — بأمر المستخدم"),
        Spec(SUGGEST_ORG, "اقتراح خطة تنظيم كاملة (جروبات مقترحة والشاتات اللي تدخل فيها) من غير تنفيذ",
            listOf(Arg("plan", "الخطة كـJSON: [{group, parent, chats:[...]}]")))
    )

    private fun esc(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"")

    /** the Google shape: an array of functionDeclarations */
    fun declarations(): String = buildString {
        append("[")
        specs.forEachIndexed { i, sp ->
            if (i > 0) append(",")
            append("{\"name\":\"").append(sp.name).append("\",\"description\":\"").append(esc(sp.about)).append("\",")
            append("\"parameters\":{\"type\":\"OBJECT\",\"properties\":{")
            sp.args.forEachIndexed { k, a ->
                if (k > 0) append(",")
                append("\"").append(a.name).append("\":{\"type\":\"STRING\",\"description\":\"").append(esc(a.about)).append("\"}")
            }
            append("}")
            val must = sp.args.filter { it.required }
            if (must.isNotEmpty()) {
                append(",\"required\":[").append(must.joinToString(",") { "\"" + it.name + "\"" }).append("]")
            }
            append("}}")
        }
        append("]")
    }

    /** the OpenAI-compatible shape the other providers want: the same actions, wrapped */
    fun openAi(): String = buildString {
        append("[")
        specs.forEachIndexed { i, sp ->
            if (i > 0) append(",")
            append("{\"type\":\"function\",\"function\":{\"name\":\"").append(sp.name)
            append("\",\"description\":\"").append(esc(sp.about)).append("\",")
            append("\"parameters\":{\"type\":\"object\",\"properties\":{")
            sp.args.forEachIndexed { k, a ->
                if (k > 0) append(",")
                append("\"").append(a.name).append("\":{\"type\":\"string\",\"description\":\"").append(esc(a.about)).append("\"}")
            }
            append("}")
            val must = sp.args.filter { it.required }
            if (must.isNotEmpty()) {
                append(",\"required\":[").append(must.joinToString(",") { "\"" + it.name + "\"" }).append("]")
            }
            append("}}}")
        }
        append("]")
    }

    /** a call the model made: its name and its arguments as raw JSON */
    data class Call(val name: String, val args: String)

    fun known(name: String): Boolean = name in names
}
