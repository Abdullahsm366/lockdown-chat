package chat.lockdown.core

/** "Who can write to me?" It concerns only people who were not accepted. Nobody else learns the choice. */
enum class OpenTo { EVERYONE, ASK, NOBODY }

/** What becomes of what a person sends me in private. */
enum class Reach { /** It reaches me as usual. */ OPEN, /** It waits as a request, in silence. */ ASK, /** It is taken from the network and dropped. */ SHUT }

/** A person who waits for my answer. [familiar]: this phone knew them for more than a day before they wrote. */
class Waiting(val id: String, val sinceMs: Long, val messages: Int, val bytes: Long, val familiar: Boolean) {
    companion object {
        const val PEOPLE = 50; const val EACH = 5; const val BYTES = 8L * 1024 * 1024; const val DAYS = 30
        /** Anyone can invent people, so those this phone never saw before get only a part of the list. */
        const val UNFAMILIAR = 35
    }
}
