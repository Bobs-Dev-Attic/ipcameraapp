package com.bobsdevattic.ipcamera

import kotlin.math.log10
import kotlin.math.sqrt

/** How sure the model must be of a sound. The scores come from tests with recorded sounds. */
enum class Sensitivity(val label: String, val score: Float) {
    LOW("Low", 0.6f),
    MEDIUM("Medium", 0.35f),
    HIGH("High", 0.15f),
}

/** The quietest sound that is looked at, in decibels below the loudest possible one. */
enum class Quiet(val label: String, val decibels: Float) {
    NOTHING("Nothing", -60f),
    FAINT("Faint", -45f),
    QUIET("Quiet", -35f),
    MODERATE("Moderate", -25f),
}

/** Kinds of sound that can be switched on. [names] are the model's names for them, and [word] names a recording. */
enum class SoundGroup(val label: String, val word: String, val names: Set<String>) {
    TALKING(
        "Talking",
        "talking",
        setOf("Speech", "Child speech, kid speaking", "Conversation", "Narration, monologue", "Whispering"),
    ),
    SHOUTING("Shouting", "shouting", setOf("Shout", "Bellow", "Yell", "Children shouting", "Screaming")),
    CRYING("Crying", "crying", setOf("Crying, sobbing", "Baby cry, infant cry", "Whimper", "Wail, moan")),
    DOGS("Dogs", "barking", setOf("Dog", "Bark", "Yip", "Howl", "Bow-wow", "Growling", "Whimper (dog)")),
    CATS("Cats", "meowing", setOf("Cat", "Purr", "Meow", "Caterwaul")),
    BIRDS(
        "Birds",
        "birdsong",
        setOf(
            "Bird", "Bird vocalization, bird call, bird song", "Chirp, tweet", "Squawk", "Pigeon, dove", "Coo",
            "Crow", "Caw", "Owl", "Hoot",
        ),
    ),
    VEHICLES(
        "Cars and other vehicles",
        "vehicle noise",
        setOf(
            "Vehicle", "Motor vehicle (road)", "Car", "Car passing by", "Race car, auto racing", "Truck", "Bus",
            "Motorcycle", "Skidding", "Tire squeal", "Engine", "Medium engine (mid frequency)",
            "Heavy engine (low frequency)", "Engine starting", "Idling", "Accelerating, revving, vroom",
        ),
    ),
    HORNS(
        "Horns, sirens and alarms",
        "alarm",
        setOf(
            "Vehicle horn, car horn, honking", "Toot", "Car alarm", "Air horn, truck horn", "Reversing beeps",
            "Emergency vehicle", "Police car (siren)", "Ambulance (siren)", "Fire engine, fire truck (siren)",
            "Alarm", "Siren", "Civil defense siren", "Buzzer", "Smoke detector, smoke alarm", "Fire alarm",
        ),
    ),
    DOOR("Doorbells and knocking", "knocking", setOf("Doorbell", "Ding-dong", "Knock", "Slam")),
    GLASS("Breaking glass", "breaking glass", setOf("Shatter", "Glass", "Breaking", "Smash, crash")),
}

/** What to listen for. */
data class SoundSettings(
    val on: Boolean = false,
    val wanted: Map<SoundGroup, Sensitivity> =
        listOf(SoundGroup.TALKING, SoundGroup.DOGS, SoundGroup.CATS, SoundGroup.VEHICLES).associateWith { Sensitivity.MEDIUM },
    /** Sounds up to this loud are left out. */
    val ignore: Quiet = Quiet.FAINT,
) {
    val active: Boolean get() = on && wanted.isNotEmpty()
}

/** A sound that was recognised, and how sure the model is of it, from 0 to 1. */
data class Heard(val group: SoundGroup, val score: Float)

/** Picks the wanted sounds out of the model's [scores], one for each of [names]. The surest comes first. */
fun heard(scores: FloatArray, names: List<String>, wanted: Map<SoundGroup, Sensitivity>): List<Heard> =
    wanted.mapNotNull { (group, sensitivity) ->
        val best = names.indices.filter { names[it] in group.names }.maxOfOrNull { scores[it] } ?: 0f
        if (best >= sensitivity.score) Heard(group, best) else null
    }.sortedByDescending { it.score }

/** Loudness in decibels below the loudest possible sound. */
fun decibels(samples: FloatArray): Float {
    var sum = 0.0
    for (sample in samples) sum += sample * sample
    return (20 * log10(sqrt(sum / samples.size) + 1e-6)).toFloat()
}

/**
 * Turns sound of any rate into the rate the model wants, and calls [onWindow] with each full
 * window. The next window starts halfway through the last, so that no sound is cut in two.
 */
class SoundWindow(private val size: Int, private val rate: Int, private val onWindow: (FloatArray) -> Unit) {
    private val window = FloatArray(size)
    private var filled = 0
    private var previous = 0f

    /** Where the next sample to make is, counted in incoming samples from [previous]. */
    private var position = 0.0

    /** [samples] are from -1 to 1. */
    fun add(samples: FloatArray, sampleRate: Int) {
        val step = sampleRate.toDouble() / rate
        var last = previous
        for (sample in samples) {
            while (position < 1) {
                push((last + (sample - last) * position).toFloat())
                position += step
            }
            position -= 1
            last = sample
        }
        previous = last
    }

    private fun push(sample: Float) {
        window[filled++] = sample
        if (filled < size) return
        onWindow(window)
        window.copyInto(window, 0, size / 2, size)
        filled = size - size / 2
    }

    /** Starts over after a gap. */
    fun reset() {
        filled = 0
        position = 0.0
        previous = 0f
    }
}
