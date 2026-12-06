package com.xrero.office.qa

/**
 * Registry of the hand-written step implementations, one [ControlSpec] per control key of docs/qa/controls.json.
 *
 * Add a screen's steps in qa-tests/src/main/java/com/xrero/office/qa/steps/<Screen>Steps.kt as
 * `object <Screen>Steps { fun all(): List<ControlSpec> = listOf(...) }` and register it in the init block.
 * Keys that are not registered stay UNTESTED in the matrix report.
 */
object ControlSteps {
    private val specs = LinkedHashMap<String, ControlSpec>()

    init {
        // Screens register here as they are built (plan milestones M2-M7), for example:
        // AccountWallSteps.all().forEach(::add)
    }

    fun add(spec: ControlSpec) {
        require(spec.key !in specs) { "two ControlSpecs for ${spec.key}" }
        specs[spec.key] = spec
    }

    fun find(key: String): ControlSpec? = specs[key]

    val keys: Set<String> get() = specs.keys
}
