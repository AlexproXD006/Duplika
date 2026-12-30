package dev.duplika.engine

import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import com.reandroid.arsc.chunk.xml.ResXmlDocument
import com.reandroid.arsc.chunk.xml.ResXmlElement
import com.reandroid.arsc.value.ValueType

/** Atributos android: usados. Se trabaja con los ids porque los nombres pueden venir borrados u ofuscados. */
enum class Attr(val id: Int) {
    label(0x01010001), icon(0x01010002), named(0x01010003), manageSpaceActivity(0x01010004), permission(0x01010006),
    readPermission(0x01010007), writePermission(0x01010008), sharedUserId(0x0101000b), hasCode(0x0101000c), enabled(0x0101000e),
    debuggable(0x0101000f), exported(0x01010010), process(0x01010011), taskAffinity(0x01010012), authorities(0x01010018),
    screenOrientation(0x0101001e), targetPackage(0x01010021), `value`(0x01010024), targetActivity(0x01010202),
    versionCode(0x0101021b), versionName(0x0101021c), sharedUserLabel(0x01010261), testOnly(0x01010272), backupAgent(0x0101027f),
    allowBackup(0x01010280), largeHeap(0x0101035a), parentActivityName(0x010103a7), usesCleartextTraffic(0x010104ec),
    resizeableActivity(0x010104f6), roundIcon(0x0101052c), appComponentFactory(0x0101057a), isSplitRequired(0x01010591),
    requiredSplitTypes(0x0101064e);

    val xml get() = if (this == named) "name" else name
}

fun ResXmlElement.str(a: Attr): String? = searchAttributeByResourceId(a.id)?.takeIf { it.valueType == ValueType.STRING }?.valueAsString
fun ResXmlElement.ref(a: Attr): Int = searchAttributeByResourceId(a.id)?.takeIf { it.valueType == ValueType.REFERENCE }?.data ?: 0
fun ResXmlElement.bool(a: Attr): Boolean? = searchAttributeByResourceId(a.id)?.takeIf { it.valueType == ValueType.BOOLEAN }?.valueAsBoolean
fun ResXmlElement.setStr(a: Attr, v: String) = getOrCreateAndroidAttribute(a.xml, a.id).setValueAsString(v)
fun ResXmlElement.setBool(a: Attr, v: Boolean) = getOrCreateAndroidAttribute(a.xml, a.id).setValueAsBoolean(v)
fun ResXmlElement.setRef(a: Attr, id: Int) { getOrCreateAndroidAttribute(a.xml, a.id).let { it.setTypeAndData(ValueType.REFERENCE, id) } }
fun ResXmlElement.drop(a: Attr) { removeAttributesWithId(a.id) }
fun ResXmlElement.children(vararg tags: String): List<ResXmlElement> =
    iterator().asSequence().filterIsInstance<ResXmlElement>().filter { tags.isEmpty() || it.getName(false) in tags }.toList()
fun ResXmlDocument.allElements(): List<ResXmlElement> = recursive().asSequence().filterIsInstance<ResXmlElement>().toList()

val COMPONENT_TAGS = arrayOf("activity", "activity-alias", "service", "receiver", "provider")

/** Actividades (o alias) que aparecen como icono en el lanzador. */
fun AndroidManifestBlock.launcherActivities(): List<ResXmlElement> =
    applicationElement?.children("activity", "activity-alias").orEmpty().filter { a ->
        a.children("intent-filter").any { f ->
            f.children("action").any { it.str(Attr.named) == "android.intent.action.MAIN" } &&
                f.children("category").any { it.str(Attr.named) in setOf("android.intent.category.LAUNCHER", "android.intent.category.LEANBACK_LAUNCHER") }
        }
    }
